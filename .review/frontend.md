# GUI 前端审查报告(RealSR-NCNN-Android-GUI,Kotlin/Compose/Miuix + 同包 Java 支撑类)

范围:`app/src/main/java/com/tumuyan/ncnn/realsr/` 全部 Kotlin(11 个)+ 为取证而读的同包 Java
(ProcessingService / ImageProcessor / CommandListManager / ShellUtils / ProgressLogHelper / AssetsCopyer /
UriUntils / PreprocessToPng)、`app/src/test` 两个测试、AndroidManifest.xml、build.gradle、res 关键资源。
只读审查,未改任何源码。CLAUDE.md 里已验收的设计取舍(探针/切块/缓存 v5、`-A` 语义、对比层用降采样
位图、BoxWithConstraints 判宽屏)不计入缺陷。

## 结论摘要

| 严重度 | 数量 | 摘要 |
|---|---|---|
| P0 | 1 | 自定义保存路径 + 分享 → FileProvider 抛异常崩溃 |
| P1 | 8 | 隐藏程序后主页选错命令;停止不杀推理子进程;取消/重跑竞态;旋转丢输入;模型路径未转义;HEIF 大图 OOM;369MB 资源主线程拷贝 ANR;重置缓存删掉二进制 |
| P2 | 13 | 设置不刷新主页、busy 卡死、基准不可取消、cp 无 cwd、空流/GIF 解析崩溃、跨线程 StringBuilder、错误被覆盖、每行进度重扫 assets、对比层不重绘、无 onNewIntent、两个死设置、多图导出空路径 |
| P3 | 8 | modelName 兜底含 "/"、无 key、私有 dp/sp 扩展、zh 缺 format、cursor 泄漏/反射、未 recycle、吞异常、通知 id 冲突 |

总体:shell 注入面**没有覆盖全**(模型绝对路径、经典插值名直接拼命令),但更高频的故障是
"进程生命周期"与"过滤列表/未过滤列表混用"。

---

## P0

### P0-1 自定义保存路径下点"分享"必崩(FileProvider 找不到 root)
位置:`MainActivityFiles.kt:208-215`、`res/xml/file_paths.xml:3-4`

```kotlin
file = File(outputSavePath)
contentUri = FileProvider.getUriForFile(this, BuildConfig.APPLICATION_ID + ".fileprovider", file)
```
```xml
<cache-path name="cache" path="realsr" />
<external-path path="DCIM/RealSR" name="myFile"></external-path>
```

问题:FileProvider 只有 `cache/realsr` 与 `DCIM/RealSR` 两个 root,而设置页"保存路径"允许任意目录
(`MainActivitySettings.kt:727-735` 只校验目录存在)。用户改成 `Pictures`、SD 卡或任意子目录后,
保存成功 → `outputSavePath` 在 root 之外 → `getUriForFile` 抛 `IllegalArgumentException: Failed to
find configured root`,此处无 try/catch → 崩溃;autoSave 打开时同样命中(分享按钮已可点)。
建议:`file_paths.xml` 增加 `<external-path name="ext" path="." />`,并把 `getUriForFile` 包 try/catch,
失败时复制到 `cache/realsr` 再分享。

---

## P1

### P1-1 隐藏程序后主页三维下拉选出的命令与显示不符(过滤列表 × 未过滤标签)
位置:`MainActivityHome.kt:184-190`、`MainActivity.kt:231-235`、`MainActivitySettings.kt:149-152`

```kotlin
val cmds = command                                             // 已按 hiddenPrograms 过滤
val baseLabels = commandListManager?.getDisplayLabels(false) ?: displayLabels   // 未过滤, 全长
val dims = remember(baseLabels, cmds) { baseLabels.mapIndexed { i, l ->
    parseLabelDims(l, cmds?.getOrNull(i) ?: "") } }
```
```kotlin
command = commandListManager?.getFilteredCommands(hiddenPrograms)
displayLabels = commandListManager?.getFilteredLabels(hiddenPrograms, useCustomLabel) ?: emptyArray()
```

问题:`getDisplayLabels(false)` 返回全长 `defaultLabels.clone()`(`CommandListManager.java:269-272`),
`cmds` 是过滤后的短数组,按下标配对即整体错位;`indexOfDims()` 返回**全长下标**,被
`applySelectCommand(idx)` 写进 `selectCommand`,而主页 `cmds[selectCommand]` 是**过滤后下标**
(`MainActivityFiles.kt:47-49`)→ 用户选"Real-ESRGAN x4",实际跑另一条命令。设置页同源:下拉来自未
过滤的 `clm.getDisplayLabels()`,写入的 index 被主页当过滤下标用(`MainActivitySettings.kt:193-201`)。
建议:两页统一用 `getFilteredCommands/getFilteredLabels(hiddenPrograms, ...)` 成对取数(设置页也传
hiddenPrograms),或 `applySelectCommand` 改存命令指纹。

### P1-2 "停止"只杀 `sh`,推理进程(./nsrun → ./mnnsr-ncnn)继续跑
位置:`ImageProcessor.java:250-255`、`ImageProcessor.java:188-190`

```java
synchronized (this) { if (currentProcess != null) { currentProcess.destroy(); currentProcess = null; } }
```
```java
os.write((execCmd + "\n").getBytes());   // 命令写进 sh 的 stdin, CLI 是 sh 的子进程
os.write("exit\n".getBytes());
```

问题:命令形如 `./nsrun -l . ./mnnsr-ncnn ... ;cp ...`,末尾还有 `;cp`,sh 不会 exec 优化,CLI 必为子
进程;`destroy()` 只给 sh 发 SIGTERM,`nsrun/mnnsr-ncnn` 被 init 收养后继续占 GPU、继续写
`output.png`,下次运行与残留进程抢显存/互相覆盖(CLAUDE.md 亦记录过"段错误 + 残留进程")。
建议:杀进程树(`ProcessHandle.descendants()`,minSdk 24 回退 `android.os.Process.killProcess`),或
`sh -c "exec ..."` 让 CLI 顶替 sh。

### P1-3 取消后立即重跑:旧任务的 onCompleted 覆盖新任务状态(共享 taskCancelled)
位置:`ImageProcessor.java:37-41`、`ImageProcessor.java:236-238`、`MainActivity.kt:632-635`

```java
cancelCurrentTask();  taskCancelled = false;  currentTask = executorService.submit(...);
...
} finally { if (!taskCancelled) callback.onCompleted(resultBuilder.toString(), success); }
```

问题:`taskCancelled` 是实例级单标志而非"每任务一个 token"。`stopCommand()`+`run20()` 在同一 UI 线程
连续执行:先置 true,紧接着 `executeCommand` 又置 false,旧任务的 finally 才跑到 → `onCompleted` 触发
→ `busy=false`、`progressText="失败"`、`log` 被旧摘要覆盖,**而新任务正在跑**,UI 还允许再排第三个。
建议:每任务自增 `taskId`,回调前校验 `taskId == currentTaskId`。

### P1-4 旋转/重建会删掉已选输入图;运行中旋转会删掉正在读写的 input.png
位置:`MainActivity.kt:180-184`、`MainActivity.kt:248-258`

```kotlin
deleteFile(outputFile); deleteFile(outputGif); deleteFile(inputFile)   // onCreate
...
override fun onDestroy() { ... deleteFile(outputFile); deleteFile(outputGif); deleteFile(inputFile) }
```

问题:Manifest 未声明 `android:configChanges`(`AndroidManifest.xml:29-33`),转屏必然 destroy→create,
两处各删一次 → **转屏即丢已选图片**(`hasInput` 初始 false,"运行"变灰);若此时有任务在跑,CLI 正在读
`input.png`(多图模式下整目录被递归删),任务必失败;旧 Activity 的 callback 仍被 ImageProcessor 持有
(泄漏),新 Activity `busy=false` 可再起一个任务。
建议:清理只在 `isFinishing && !isChangingConfigurations` 时做;`hasInput` 由文件存在性派生。

### P1-5 自定义模型路径 / 经典插值名未转义就拼进 shell(空格拆参数 + 注入)
位置:`CommandListManager.java:419-423`、`CommandListManager.java:430-431`、`CommandListManager.java:391`

```java
cmdList.add("./mnnsr-ncnn -i input.png -o output.png  -m "
        + file.getAbsolutePath() + " -s " + v[1]);          // 绝对路径原样拼接
cmdList.add("./resize-ncnn -i input.png -o output.png  -m " + f + " -s " + s);
```

问题:`ShellUtils.escapeShellArgument` 只覆盖 `savePath/outputSavePath/inputFileName` 派生路径
(`MainActivityFiles.kt:301,309,467,470`、`MainActivity.kt:507,586`);**模型路径与经典插值名这两个拼接点
完全没转义**。目录名带空格(`/sdcard/My Models`)→ `-m` 被拆成两参、功能失效;含 `;` `$` `'` → 直接
命令注入(模型包文件名可控)。`extraCommand` 按设计是用户自写命令,不计入本条。
建议:两处都套 `escapeShellArgument`;给 `classicalFilters` 加白名单(同 `sanitizeMagickFilters`)。

### P1-6 HEIF 保存对大图整幅 decode,无采样 → OutOfMemoryError 崩溃
位置:`MainActivityFiles.kt:86-89`、`MainActivityFiles.kt:106-110`

```kotlin
val srcPng = dst.replace(".heic", ".png")
val bmp = BitmapFactory.decodeFile(srcPng) ?: return
...
} catch (e: Exception) { e.printStackTrace() }    // OOM 是 Error, 拦不住
```

问题:输出可达 8192²,整幅 ARGB_8888 = 268MB,再叠加编码缓冲;无 `inSampleSize`、`catch (Exception)`
拦不住 `OutOfMemoryError`,且整条路径在主线程(`saveOutput()` 同步调用)。另 `replace(".heic",".png")`
是首次出现即替换,保存目录名含 `heic` 时临时路径算错。
建议:先 `inJustDecodeBounds` 判尺寸,超 4096 直接提示"HEIF 仅支持 ≤4096"或改分块编码;
`catch (Throwable)`;改 `removeSuffix(".heic") + ".png"`。

### P1-7 369MB assets 在 onCreate 主线程全量拷贝(版本变化时全量重拷)→ ANR
位置:`MainActivity.kt:162-164`、`AssetsCopyer.java:73-79`

```kotlin
AssetsCopyer.releaseAssets(this, "realsr", cache_dir, version == BuildConfig.VERSION_CODE)
```
```java
if (file.exists()) { if (skipExistFile) { return bRet; } else { file.delete(); } }
```

问题:`assets/realsr` 实测 **369MB / 698 文件**;首装与**每次版本号变化**(升级安装)都走
`skipExistFile=false` → 全删重写,发生在 `onCreate` 主线程,首帧都画不出来 → 必然 ANR,低端机可能被
系统杀。建议:搬到 `Dispatchers.IO` + Compose 进度提示;版本变化时只补缺失文件(文件名+长度比对)。

### P1-8 "重置缓存"删掉 cacheDir 全部内容(含 CLI 二进制与模型)→ 不重启无法处理
位置:`MainActivity.kt:284-292`

```kotlin
val root = cacheDir
if (root.exists()) { root.listFiles()?.forEach { f -> if (f.deleteRecursively()) count++ } }
```

问题:`dir = cache_dir + "/realsr"`(`MainActivity.kt:175`),`mnnsr-ncnn`、`libMNN*.so`、`models-*` 全在
`cacheDir/realsr/`(P1-7 的拷贝目标就是 cacheDir)。清空后 `dir` 不存在,
`processBuilder.directory(new File(workingDir))` 抛 IOException,此后每次"运行"都失败,只能杀进程
重启(onCreate 重拷);同时 input/output 也被删,而 `hasInput` 仍 true,"运行"依旧可点。
建议:只删 `*.cache`/`*.tile*` 等探测缓存,或清空后立即重新 releaseAssets + `refreshHasInput()`。

---

## P2

### P2-1 设置页改"隐藏程序/自定义备注"后主页不刷新
`MainActivity.kt:231-235` 里 `command/displayLabels` 是普通 var,只在 `onResume` 重建;两页同在一个
Activity 的 Pager 内,**切页不触发 onResume** → 勾选隐藏程序、切换自定义备注后回主页毫无变化。
建议:两个偏好提升为 `mutableStateOf`,主页 `remember(cmds, hiddenPrograms, useCustomLabel)` 现算。

### P2-2 服务未绑定时 run20 已把 busy 置 true 且不回退 → 永久"处理中"
`MainActivity.kt:524` `busy = true` 在绑定检查之前;`697-700` 未绑定分支直接 `return false` 不恢复,
"运行"按钮 `enabled = !busy`(`MainActivityHome.kt:368`)、`stopCommand()` 又要求 `isBound` → UI 卡死。
建议:该分支补 `busy = false; progressText = ""`,或先判绑定再置位。

### P2-3 基准测试不置 busy、无法停止,并覆盖用户输入图
`MainActivity.kt:301-322`:整条链路不设 `busy`,标题栏无进度、停止按钮不可用;且
`BENCH_MARK_COMMANDS[0]` 输出到 `input.png`(`750`),覆盖用户已选输入,`hasInput` 仍为 true。
建议:每步置 `busy` 并响应取消;基准图写到 `img/bench_out.png`。

### P2-4 菜单"输出→输入"的 `cp` 没有 cwd,静默无效
`MainActivityHome.kt:146` `runCommand("cp output.png input.png")`;而 `MainActivity.kt:464-466` 只给
`./magick` 前缀加 `cd $dir`,`ProcessBuilder("sh")` 未设 `directory()`(cwd=`/`)→ 必然失败;
`runCommand` 不查退出码恒返回 true,随后显示的还是旧输入。
建议:公共前缀统一 `cd $dir; export LD_LIBRARY_PATH=$dir;`,并让 `runCommand` 返回 `exitCode == 0`。

### P2-5 空输入流 → `write(buffer, 0, -1)` 抛 IndexOutOfBoundsException 崩溃
`MainActivityFiles.kt:378-404`:`read == -1`(0 字节文件/内容提供方返回空流)时 `outStream.write(buffer,
0, read)` 抛 RuntimeException,外层只 `catch (e: IOException)` → 崩溃。建议首个 `read <= 0` 直接
`return false` 并提示,同时把流放进 `use{}`。

### P2-6 GIF 帧延时解析遇到任何非数字 token 都崩溃
`MainActivityFiles.kt:339-347`:`redirectErrorStream(true)` 会把 magick 报错读进 `con`,`data[1].toInt()`
与后面 `for (s in data) s.toInt()` 均无保护(try 已在 337 行结束)→ `NumberFormatException` 崩溃。
建议改 `mapNotNull { it.toIntOrNull() }`,失败时用默认延时并提示。

### P2-7 ProgressLogHelper 的 StringBuilder 跨线程读写
`MainActivity.kt:609-616`:工作线程 `appendLine`、主线程 `getDisplayText()/toString()`,无同步,长日志
下可能读到中间态。建议 `@Synchronized` 或工作线程只发不可变快照。

### P2-8 onError 之后 onCompleted 又把错误信息覆盖掉
`ImageProcessor.java:226-239` 异常路径先 `onError`(UI 里 `log += "\nError: ..."`),finally 里
`onCompleted` 让 `MainActivity.kt:630` `log = getFullLog()` 整体替换 → 错误原因被抹掉,只剩
"fail, use x second"(典型触发:目录不存在导致 `directory()` 抛 IOException)。建议异常路径只走一个
回调,或保留已有 Error 行。

### P2-9 每行进度都重建整段日志,并让主页每次重扫 assets
`MainActivityHome.kt:187-227`:`getDisplayLabels` 每次返回 `clone()` 新数组(数组 equals 是引用相等)→
`remember(baseLabels, cmds)` 键每次都变 → `dims/models/scalesByModel` 全部重算,其中
`scanModelScales` 对每个模型做 `AssetManager.list`(磁盘 IO);而 `log` 每行进度都变
(`MainActivity.kt:611-616`)→ 推理期间**每行日志都在主线程重扫一遍 assets**,`log` 还整串重建 +
整段 `Text` 重排版(O(n²))。建议:`remember(cmds, hiddenPrograms, useCustomLabel)` 直接算标签;
`log` 只留尾部 N 行。

### P2-10 全屏对比层不随底层缩放/平移重绘(两个状态只写不读)
`MainActivityUi.kt:265-266,327-337` 里 `bottomScale/bottomCenter` 只在回调中**写**;绘制 lambda
(`355-360`)读的是 `bottomView.getScale()`(普通字段,非快照状态)→ 拖动/缩放底层图不会让 Canvas 失效,
对比层停在上一帧,只有拖分隔线(`dividerX`)时才"突然对齐";注释声称的"同步拖动"不成立。
建议:绘制时显式读这两个状态(读取即订阅)。

### P2-11 没有 onNewIntent:应用已在前台时再"分享到本应用"被忽略
`MainActivity.kt:188` 只在 `onCreate` 调 `readFileFromShare()`,而 Manifest 是 `singleTop` + SEND/
SEND_MULTIPLE(`AndroidManifest.xml:31,39-47`),全仓库无 `onNewIntent`(grep 0 命中)→ 第二次分享无效。
建议:覆写 `onNewIntent` → `setIntent(intent); readFileFromShare()`。

### P2-12 两个"死设置":保持屏幕常亮、默认命令输入框
`MainActivityFiles.kt:560` 的 `updateImage(..., keepScreen: Boolean, ...)` 参数函数体内从未使用
(还遮蔽了同名字段),`keepScreen` 字段也没用于 `FLAG_KEEP_SCREEN_ON`(grep 无该 flag);
`MainActivitySettings.kt:685` 写入的 `defaultCommand` 全仓库无读取方(仅本文件自读自写)。
建议:前者在 `onResume` 里按偏好 `window.addFlags/clearFlags`;后者接进 `CommandListManager` 或删除该输入框。

### P2-13 多图导出后 `outputSavePath` 为空:提示空路径、"保存"按钮失效
`MainActivity.kt:590-592` 在 `save == false` 时清空 `outputSavePath`,而 `650-652` 的 exportDir 分支仍
`showSnackbar(save_succeed + "\n" + outputSavePath)` → 空路径;`shareEnabled=true` 让"保存"可点,但
`saveOutput()` 找 `dir/output.png`(CLI 已写到 savePath)→ 只弹 output_not_exits。
建议:exportDir 分支保留 savePath 作提示文本,并禁用"保存"。

---

## P3

- **modelName 兜底正则可能带 "/"** — `MainActivity.kt:533-535` 对 `-m models-X/y.mnn` 得到 `"X/y.mnn"`
  (mnnsr 已被 555-563 覆盖,但 `./realsr-ncnn`/`./srmd-ncnn` 自定义命令会命中),拼进 `saveOutputCmd`
  后保存路径多一级不存在子目录 → cp 失败。建议兜底也走 `getNameFromModelPath`。
- **LazyColumn 无 key** — `LabelEditorActivity.kt:148` `items(items)`;建议 `key = { it.model }`。
- **私有 dp/sp 扩展遮蔽标准扩展** — `LabelEditorActivity.kt:276-279` 自定义 `Int.dp`/`Float.sp` 与
  `androidx.compose.ui.unit.dp` 同名同义;同文件 `Toast`、`MainActivity.kt` 的 `delay/size/More` 等 import 未用。
- **values-zh 缺 `format` 数组** — `res/values/strings.xml:139-152` 有,values-zh 无 → 中文界面"保存格式"
  显示 `PNG/WebP/JPEG 100%...`(name/name2/dir_output_format 已译)。
- **Cursor 未在 finally 关闭** — `UriUntils.java:131-147`,`moveToFirst()` 失败时不 close;建议 try-with-resources。
- **反射 FileProvider 内部 API** — `UriUntils.java:164-174` 反射 `getPathStrategy/getFileForUri`,Android 9+
  隐藏 API 限制下有失败风险;调用方本来只用流,可直接 `ContentResolver.openInputStream`。
- **预览 View 未 recycle** — `MainActivityHome.kt:390-409`、`MainActivityUi.kt:296-340` 的
  `SubsamplingScaleImageView` 缺 `DisposableEffect { onDispose { view.recycle() } }`。
- **通知 id 冲突** — `ProcessingService.java:21` 与 `MainActivity.kt:755` 都用 id=1,结果通知顶掉前台服务
  通知;`MainActivity` 里 `sendNotification(null,...)` 的 cancel 分支是死代码。

---

## 待确认

1. `sh` 读 stdin 时对最后一条命令是否 exec 优化:本仓库命令形如 `A ; cp ...`,CLI 必为子进程,但"停止"
   后实际残留几个进程、是否仍在写 output.png,需真机 `ps -A | grep mnnsr` 验证。
2. targetSdk 28 在 Android 13+ 上 `WRITE_EXTERNAL_STORAGE` 是否仍实际授予(Manifest 未声明
   `requestLegacyExternalStorage`;按文档 targetSdk≤29 默认 legacy,未实测)。
3. targetSdk<33 时系统是否为新通知渠道自动弹 `POST_NOTIFICATIONS`(Manifest 未声明该权限);
   Android 14+ 对 targetSdk 28 的 FGS 类型豁免是否仍成立。
4. `mnnBackend` 存了不在下拉里的旧值(如 1)时,下拉回退显示 OPENCL,但 `activity.mnnBackend` 仍是旧值,
   直到用户重选才一致 —— 需确认 `-b 1` 的实际行为。
5. 8192² 输出在 `largeHeap` 下 HEIF 转码的真实 OOM 阈值(与设备堆上限/碎片有关),建议真机跑一次。

---

## 建议的修复顺序(前 5)

1. **P0-1**:`file_paths.xml` 加 `<external-path path="." />` + `getUriForFile` 包 try/catch(一行消除崩溃)。
2. **P1-1**:主页/设置页统一 `getFiltered*` 成对取数(或改存命令指纹)——否则"隐藏程序"整块功能是错的。
3. **P1-2 + P1-3**:杀进程树 + 每任务 taskId,决定"停止/重跑"是否可信。
4. **P1-4**:清理只在 `isFinishing && !isChangingConfigurations` 时做,`onCreate` 不再无条件删输入。
5. **P1-5 + P1-7**:模型路径转义(修功能失效与注入面)+ 369MB 拷贝搬后台(消除首启/升级 ANR)。
