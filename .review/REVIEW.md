# RealSR-NCNN-Android 前后端审查报告

日期:2026-10-18 · 基线:`4fd8195`(工作区另有 7 个 `build.gradle` 的 ndkVersion 29→30 未提交改动)
方式:只读静态审查 + 关键点实证。前端(GUI,Kotlin/Compose/Miuix + 同包 Java)与后端(MNN-SR C++,
mnnsr.cpp/main.cpp/dcp.cpp + common 头)分别由两名审查员逐文件通读,跨端契约/构建/资产/测试由第三人核对,
Lead 复核了全部 P0/P1 结论并补做两处实证(进程树、NDK 产物)。

明细(含 file:line + 证据代码 + 具体改法):
- [.review/frontend.md](frontend.md) — GUI 前端,496→293 行,P0=1 / P1=8 / P2=13 / P3=8
- [.review/backend.md](backend.md) — MNN-SR 后端,354 行,P0=1 / P1=6 / P2=9 / P3=7
- [.review/crosscut.md](crosscut.md) — 跨端契约/构建/资产,355 行,P0=0 / P1=5 / P2=8 / P3=6

去重合并后:**P0 = 1,P1 = 18,P2 ≈ 27,P3 ≈ 19**。

## 结论摘要

1. **最重的一条在后端**:`process()` 内部的失败被整体吞掉 —— GPU 推理失败后仍跑完剩余 tile、
   返回 0,未初始化像素的半成品被当成功写盘并 `exit 0`(CLAUDE.md 声称的"失败中止"在重构后失效)。
   这是唯一会**静默产出坏图**的问题。
2. **"停止"按钮不停止推理**:`Process.destroy()` 只杀 `sh`,CLI 子进程继续占 GPU 并继续写输出
   (已在 JVM 上实证:子进程被 init 收养、存活)。叠加"取消/重跑共享 taskCancelled"竞态,
   停止后立刻重跑会得到错误状态 + 两个并发推理进程。
3. **两个整块功能是坏的**:① 设置项"在命令列表中添加命令"只写标签不写命令,永远不生效;
   ② 勾选"隐藏程序"后,主页三维下拉的标签与命令按下标错位 → 选 A 跑 B。
4. **数据安全**:资产释放"先删后写 + 无校验 + 无条件记版本号",一次磁盘不足即可把已装模型
   永久写坏且不再修复;"重置缓存"会删掉 `cacheDir/realsr` 下的二进制与模型,不重启就无法再处理。
5. **崩溃面**:坏模型空指针、长 `-m` 路径栈溢出(5 个模块)、`system("mkdir -p ...")` 命令注入
   (所有 CLI 共用)、HEIF 大图 OOM、自定义保存路径下"分享"必崩。
6. **构建链**:工作区把 NDK 升到 30,但随包 `libc++_shared.so` 仍是 r29 的;当前产物恰好没引用
   新增符号,一旦引用就是"构建正常、真机 dlopen 失败"。assets 里还混着 32MB 构建垃圾。

---

## 一、P0:必须最先修

### P0-1 推理失败被吞,半成品当成功写盘(`exit 0`)
- 位置:`MNN-SR/src/main/jni/mnnsr.cpp:2118-2126`、`2279`;`main.cpp:377`
- 证据:5 处失败点 `runFailed_=true; cancelFlag_=true; return -1;` 只退出 lambda;两个调用点
  `runGroup(kv)` / `runGroup(*it)` 丢弃返回值;函数末尾无条件 `return 0;`
- 影响:`outimage` 由 `main.cpp:322` 分配且未清零 → 失败后剩余形状组继续跑,未写到的像素是随机值,
  `-B 1`(默认)只归一化 `weight>0.5` 的像素;最终 `[done]` + 退出码 0,用户得到一张"局部雪花"的图。
  `-l 1` 下还会因 worker 已退出而主线程继续 `postJob`,`waitPfIdle()` 谓词永不成立 → CLI 永久挂起。
- 建议:调用点改 `if (runGroup(x) != 0) break;`;组循环后 `if (runFailed_) return -1;`;
  置 `cancelFlag_` 的 4 处补 `pfCv.notify_all()`;`waitPfIdle` 谓词加 `|| cancelFlag_ || pfQuit`。
- 验收:注入一次 tile 失败(或伪造 `runFailed_`),断言退出码 1、不写 output、GUI 显示失败。

---

## 二、P1(18 条,按主题分组)

### A. 进程 / 任务生命周期(前端)

**A1 "停止"只杀 sh,CLI 继续跑** — `ImageProcessor.java:250-255`、`188-190`
命令以 `cd ...; export ...; ./nsrun -l . ./mnnsr-ncnn ...;cp ...` 写入 sh 的 stdin,CLI 是子进程。
`destroy()` 只 SIGTERM sh。**实证**(同语义 JVM 用例):destroy 后 `sh` 退出、子进程 `sleep` 被 init 收养
继续存活。后果:停止后 GPU 仍在算、仍在写 `output.png`;立刻重跑 = 两个进程抢显存、互相覆盖输出。
改法:`sh -c "cd ...; export ...; exec <cmd>"`(exec 让 CLI 顶替 sh,一杀即中),或
`ProcessHandle.descendants()`(API 26+,minSdk 24 需回退 `android.os.Process.killProcess`)逐个 kill。

**A2 取消/重跑竞态:旧任务的 onCompleted 覆盖新任务** — `ImageProcessor.java:37-41`、`236-238`
`taskCancelled` 是实例级单标志;新任务 `executeCommand` 先 `cancelCurrentTask()`(置 true)再置 false,
旧任务 finally 读到 false → 回调 `onCompleted(success=false)` → `busy=false`、"失败"、日志被旧摘要覆盖,
而新任务正在跑,UI 还允许再排第三个。改法:每任务自增 `taskId`,回调前校验 `taskId == currentTaskId`。

**A3 转屏/重建删掉输入图,运行中删掉正在读写的文件** — `MainActivity.kt:180-184`、`248-258`
Manifest 无 `configChanges` → 转屏必 destroy→create,两处都 `deleteFile(input/output)`。
改法:清理只在 `isFinishing && !isChangingConfigurations` 时做;`hasInput` 由文件存在性派生。

### B. 数据安全(跨端)

**B1 资产释放非原子、无校验、版本号无条件置位** — `AssetsCopyer.java:73-100`、`MainActivity.kt:161-164`
`writeFile` 先 `file.delete()` 再写(无 .tmp/rename);只捕 `FileNotFoundException`,递归层
`catch (Exception) { printStackTrace(); }` 吞掉一切;而 `putInt("version", ...)` 无条件执行 →
磁盘不足/中断留下截断 .mnn,下次启动全量 skip,坏模型永久生效(只能清应用数据)。
改法:tmp+rename;返回 boolean,成功才记版本;关键文件比对 `assets.openFd(name).length`。

**B2 "重置缓存"删掉二进制与模型** — `MainActivity.kt:284-292`
删除 `cacheDir` 下全部内容,而 `dir = cacheDir/realsr` 正是 `mnnsr-ncnn`/`libMNN*.so`/`models-*` 所在。
清空后 `ProcessBuilder.directory()` 抛 IOException,此后每次运行都失败,只能杀进程重启;
且 `hasInput` 仍 true,"运行"照样可点。改法:只删 `*.cache`/`*.tile*` 等探测缓存,或清完立即重新释放资产。

### C. 崩溃 / 内存安全

**C1 坏模型空指针** — `main.cpp:977` 忽略 `mnnsr.load()` 返回值;`mnnsr.cpp:59-79` 构造不初始化
`interpreter/session/input_tensor/output_tensor`,`~MNNSR`(86-89)无条件使用。改法:成员 `= nullptr`、
析构判空、`load() != 0` 时打印并 `return -1`。

**C2 长 `-m` 路径栈溢出** — `char modelpath[256] + sprintf` 在 5 个模块:
`MNN-SR/main.cpp:841-845`、`RealSR:856`、`RealCUGAN:752`、`SRMD:649`、`Waifu2x:760`。
改法:统一 `path_t modelpath = model + PATHSTR("/x") + ...`。

**C3 `system("mkdir -p ...")` 命令注入** — `common/image_processor.h:238-243`,所有 CLI 共用。
`-o` 或 `-p` 派生目录含 `"`/`$`/`;` 即执行任意命令或建错目录。改法:`std::filesystem::create_directories`。

**C4 DCP 分支(-d N)空指针 + backend_type 未初始化** — `dcp.cpp:66-88`(interpreter/session 为空仍继续)、
`dcp.h:76`(`backend_type` 全仓库无赋值,而 `config.type = backend_type` → 随机后端)。
改法:两处 null 后 `return -1`;`MNNSR::load` 转发 `dcp->backend_type`;成员给默认值。

**C5 HEIF 保存对 8192² 输出整幅 decode → OOM** — `MainActivityFiles.kt:86-110`。
`decodeFile` 无 `inSampleSize`(ARGB_8888 约 268MB),`catch (Exception)` 拦不住 `OutOfMemoryError`,
且在主线程。改法:`inJustDecodeBounds` 先判尺寸(>4096 提示或分块);`catch (Throwable)`;
`removeSuffix(".heic")` 取代 `replace`。

**C6 自定义保存路径 + 分享 → 必崩** — `MainActivityFiles.kt:208-215` + `res/xml/file_paths.xml`。
FileProvider 只有 `cache/realsr`、`DCIM/RealSR` 两个 root;保存路径可任意设置 →
`getUriForFile` 抛 `IllegalArgumentException` 且无 try/catch。改法:加 `<external-path path="." />` +
try/catch 回退到复制进 cache 再分享。

**C7 369MB assets 在 onCreate 主线程全量拷贝 → ANR** — `MainActivity.kt:162-164`、`AssetsCopyer.java`。
首装与每次版本号变化都全删重写(实测 `assets/realsr` 369MB / 698 文件)。改法:搬 `Dispatchers.IO` +
进度提示;版本变化只补缺失文件(名称+长度比对)。

### D. 功能静默失效

**D1 "隐藏程序"后主页选 A 跑 B** — `MainActivityHome.kt:184-190`。
`baseLabels = getDisplayLabels(false)`(未过滤、全长,每次 `clone()` 新数组)与 `cmds = command`(已过滤)
按下标配对;`indexOfDims()` 返回全长下标又被 `applySelectCommand` 当过滤下标用(`MainActivityFiles.kt:47-49`)。
注:设置页"默认命令"下拉用的是已过滤的 `displayLabels`,**不存在**该问题(审查报告初稿此处有误,已更正)。
改法:主页改用 `getFilteredLabels(hiddenPrograms, useCustomLabel)` 与 `getFilteredCommands` 成对取数,
或 `applySelectCommand` 改存命令指纹。

**D2 "在命令列表中添加命令"整条失效** — `CommandListManager.java:438-441`。
`extraCommand` 只 `cmdLabel.addAll(...)`,从不 `cmdList.add(...)` → 命令永不出现在下拉、永不执行;
`getFilteredLabels` 按 `commandList.length` 截断,多出的标签被丢弃。改法:成对写入,标签用
`commandFingerprint(c)`;补一条"标签数 == 命令数"的单测。

**D3 竖拍 JPEG 输出方向与预览不一致(EXIF 被丢)** — `main.cpp:264`(`IMREAD_UNCHANGED` 明确忽略
EXIF orientation);GUI 侧 `prePng=false` 原字节复制 JPEG、`prePng=true` 用 `BitmapFactory`(同样忽略
EXIF,`PreprocessToPng.java:5`)。而预览控件(subsampling-scale)按 EXIF 旋转 → 用户看到竖图、输出横图。
改法:CLI 读 EXIF 0x0112 后 `cv::rotate`;或 GUI 入库前统一按 EXIF 摆正像素。

**D4 CLI 已实现能力在 GUI 无入口** — `-I`(缩小插值,Lanczos 实测锐度 +41%、只贵 1.2%)、`-B`、`-R/-r`
均无法从界面开启;唯一旁路"附加命令"又是坏的(D2)。改法:`MnnsrOptions` 加 `downscaleInterp`,
设置页加下拉;或在 README 明确 CLI-only。

### E. 构建 / 发布

**E1 NDK 29→30 与随包 libc++ 不匹配(构建期无感,真机才炸)** — 7 个 `build.gradle`(未提交)+
`MNN-SR/jni/CMakeLists.txt:53,94`。实证:随包 `mnnsr-ncnn` 是 **NDK r29(14206865)** 产物,
`3rdparty/assets/jniLibs` 三份 `libc++_shared.so` 同为 `ab695376…`,NDK 30 的是 `b1586b9b…`
(导出符号多 13 少 5,含 `__hash_memory`/`from_chars`)。当前产物恰好未引用新符号,但一旦引用
(新版 `std::hash<std::string>` 等)即 `dlopen failed: cannot locate symbol`。
改法:CMake 从 `${CMAKE_ANDROID_NDK}` 取 libc++,同步替换 jniLibs;或回退 ndkVersion。
提交前断言:`comm -23 <(nm -D -u mnnsr-ncnn | grep __ndk1 | sort) <(nm -D --defined-only libc++_shared.so | sort)` 为空。

**E2 退出码契约只在 MNN-SR 生效** — `main.cpp:49-52` 注释声称写盘失败计入 `g_failed_results`,
但 `475-481` 只打印、`417` 是唯一自增点;解码失败(266-274)与通道不支持(312-320)也不计数。
其余 4 个模块(RealSR/RealCUGAN/SRMD/Waifu2x)写盘失败直接 `return 0`。
GUI 以 `exitCode == 0` 判成功 → "完成 + 输出不存在"自相矛盾。改法:失败分支统一 `++g_failed_results`,
末尾 `return g_failed_results > 0 ? 1 : 0`。

**E3 GUI 的 CI 从未触发** — `.github/workflows/android.yml:5` `branches: [main]`,而默认分支是 `master`;
只 `assembleDebug`,不跑 `testDebugUnitTest`/lint;资产固定 1.11.1 且无产出 `mnnsr-ncnn` 的步骤。
改法:`branches: [master, 'feat/**']` + `testDebugUnitTest` + 产物齐全断言(E1 的 `nm` 断言也放这里)。

---

## 三、P2(27 条,择要)

前端:
- 设置页改"隐藏程序/自定义备注"后主页不刷新(普通 var + 只在 onResume 重建;同 Activity 内切页不触发)。
- 服务未绑定时 `run20` 已置 `busy=true` 且不回退 → 永久"处理中"。
- 基准测试不置 busy、不可停止,且输出到 `input.png` 覆盖用户输入。
- 菜单"输出→输入"的 `cp` 无 cwd(`ProcessBuilder` 未设 directory)→ 静默无效,`runCommand` 恒返回 true。
- 空输入流 `write(buf,0,-1)` 抛 IndexOutOfBounds;GIF 延时解析遇非数字 token 抛 NumberFormatException。
- `ProgressLogHelper` 的 StringBuilder 跨线程读写无同步;异常路径 onError 被随后的 onCompleted 覆盖。
- 每行进度都让主页重扫 assets(`remember` 键是每次 clone 的新数组)+`log` 整串重建 O(n²)。
- 全屏对比层两个状态只写不读,缩放/平移不重绘(注释声称的"同步"不成立)。
- 无 `onNewIntent` → 应用在前台时再"分享到本应用"被忽略。
- 两个死设置:"保持屏幕常亮"从未用于 `FLAG_KEEP_SCREEN_ON`;"默认命令"输入框无消费者。
- 多图导出后 `outputSavePath` 为空 → 成功提示是空路径、"保存"按钮必弹 output_not_exits。

后端:
- `-P` 未校验(负数/过大 → `cv::Rect` 断言 → 未捕获 `cv::Exception` → `std::terminate`)。
- 缓存读缓冲 `char line[1024]`:大 rung 表被截断 → 每次启动重探。
- `-a` 完全忽略用户 `-t`,缓存命中时也忽略 `-aN` 上限(与 mnnsr.h 契约矛盾)。
- blend 全图浮点缓冲 15B/输出像素(8192² ≈ 1.07GB),归一化逐像素 `at<>` 串行。
- 缓存写非原子;`probedRungs_` 为空时写出 `v5 0 -1`。
- 探测子进程 `waitpid` 无超时(驱动卡死 → CLI 永久挂起)。
- `DCP::process` 忽略 `copyFromHostTensor` 返回值且不按输入尺寸 resize。
- Windows getopt 串缺 `a A T P l B R r I u`:GUI 生成的命令必带 `-P` → Windows 下整体失败。

跨端:
- assets 混入 32MB 构建垃圾(`libwebp` 25M 含 `libwebp.a` 5.5M + 180 个 .o;`CMakeFiles` 6.8M/133 文件;
  `CMakeCache.txt`/`Makefile`),根因 `CMake/assets.cmake:25` 把整个 build 目录 `copy_directory` 进 assets。
- `-a` 是可选参数:只认 `-a256`,`-a 256` 被静默忽略;help 里没列 `-a/-A/-u`。
- `-t 2048..16383` 语义悬崖:`sqrt(2048)=45 → 45/64*64=0 → 64`,要"2048 预算"实际得到 64px 小块。
- Anime4k `System.loadLibrary` 失败抛 `ExceptionInInitializerError`(非 `UnsatisfiedLinkError`),
  且 `reset()` 在 try 外 → `jniLibs` 被 gitignore 的 fresh clone 必现"永久处理中"。
- `jniLibs`/`assets` 双双 gitignore 且无构建期齐全性检查 → 能打出"没有主力后端"的 APK。
- 单测用正则解析源码文本(依赖 4 空格缩进),且不覆盖真正的契约面(命令引用的模型是否存在、注入的 flag 是否在 optstring 里)。

## 四、P3(19 条,略)

`modelName` 兜底正则可能带 `/`;LazyColumn 无 key;私有 dp/sp 扩展;values-zh 缺 `format` 数组;
Cursor 未 finally 关闭;反射 FileProvider 内部 API;预览 View 未 recycle;通知 id 冲突(id=1 两处);
`mnnsr.backend_type` 越界时未初始化;`-j` 在 optstring 里但 case 被注释(传了就 usage+exit);
`-x/-v/-g` 空壳;`-P 10` 硬编码与 CLI 默认 12 矛盾;`.atomcode/` 未 ignore;`hs_err` 日志残留;
`-p→-P` 的隐式改写让 `-p`(命名模板)在 GUI 不可用;proguard 里 `MnnsrProcessor` 规则指向已删除的类;
`cmake_minimum_required(3.5)` 低于 NDK 30 门槛;等。

---

## 五、建议的修复顺序

**第 1 批(数据正确性 + 崩溃,建议先做;改动小、可离线验证)**
1. P0-1 runGroup 失败传播 + `waitPfIdle` 谓词(唯一"静默坏图"路径)
2. C1 `load()` 检查 + 成员初始化;C4 DCP 空指针/backend_type
3. C2 sprintf 5 处;C3 `create_directories`
4. C6 FileProvider root + try/catch
5. B1 资产释放原子化 + 失败不记版本号;B2 重置缓存只删探测缓存
6. E2 失败计数进退出码(MNN-SR 补 3 处,其余 4 模块各 3 行)

**第 2 批(交互可信度,需要真机回归)**
7. A1 进程树 kill(exec 或 descendants)+ A2 任务 token + A3 转屏清理条件
8. D1 过滤/未过滤成对取数;D2 extraCommand 成对写入 + 单测
9. C7 资产拷贝搬后台(顺带 P2 assets 垃圾清理,可少拷 32MB/数百文件)
10. C5 HEIF 尺寸保护;D3 EXIF 摆正

**第 3 批(体验与工程化)**
11. D4 `-I/-B` 入口;E1 NDK 决策与符号断言;E3 CI 修正 + 契约测试
12. P2 里剩下的"设置不刷新 / busy 卡死 / 基准不可取消 / 日志重扫 / 对比层不重绘"等

## 六、已核对无问题(避免误报)

- GUI↔CLI 参数名契约:`-b/-t/-l/-T/-u/-a/-A/-P/-d/-f` 与 `main.cpp:606` optstring 逐项对齐,无拼错、无取值域冲突;
  `<model>.tile<tag>`(.cl/.vk)缓存 tag 与 GUI 内存估算读取端一致。
- 切块网格/混排/缓存 v5 的语义与 CLAUDE.md 记录一致(本次未发现新回归);
  `readTileCache` 对损坏/截断缓存的校验路径是自愈的(重探),只损失时间不损失正确性。
- 设置页"默认命令"下拉的索引与主页一致(仅主页三维选择器有 D1 的错位)。
- `-P 10`/`-l`/`-B` 的传法本身正确(数值取舍见 P3)。

## 七、未能验证(需真机/联网)

- targetSdk 28 在 Android 13+ 上 `WRITE_EXTERNAL_STORAGE`、通知权限、FGS 类型豁免的实际行为。
- 8192² 输出的 HEIF 转码 OOM 阈值;blend 1.07GB 峰值在目标设备上的实际表现。
- MNN 主线 `9c17887` 与 `3rdparty/mnn_android` 三个 .so 是否逐字节对应(需联网/重建)。
- Vulkan 下 `-a` 全档 fail(CLAUDE.md 已记为既有缺陷,本次无设备)。
