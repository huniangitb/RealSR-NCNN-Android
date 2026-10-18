# 跨端审查报告（GUI↔CLI 契约 / 构建 / 资产 / 测试 / 仓库卫生）

范围：GUI 与 7 个 CLI 模块的**交界处**。单文件内部缺陷见 `backend.md` / `frontend.md`，
仅在"与另一侧或构建/发布链相关"时重复并注明。只读审查，未修改任何源码。

## 结论摘要

| P0 | P1 | P2 | P3 |
|---|---|---|---|
| 0 | 5 | 8 | 6 |

**参数名契约基本对得上**：逐条核对 `-b/-t/-l/-T/-u/-a/-A/-P/-d/-f` 与
`MNN-SR/src/main/jni/main.cpp:606` 的 optstring，无拼错、无取值域冲突，`-P`/`-l`/`-B` 传法正确。
**语义/生命周期契约有缺口**：① 一个设置项（附加命令）整条功能静默失效；② 资产释放"先删后写+无校验+先记版本号"，
一次磁盘不足即把已装模型永久写坏；③ 工作区未提交的 NDK 29→30 改动与随包 `libc++_shared.so` 版本不匹配，
只在真机运行期暴露；④ CI 从未在 GUI 上触发、不跑单测、资产版本落后，无法当守门人。
横向看其余后端：`exit 0` 即成功的退出码契约只有 MNN-SR 补齐；`char modelpath[256]+sprintf` 的无界写 5 个模块都有
（MNN-SR 那份已见 backend.md P1-2，此处补横向范围）。

---

## P1

### P1-1 设置项"在命令列表中添加命令"（extraCommand）完全无效：命令没进数组，只往标签数组塞了文本

**位置**：`GUI/app/src/main/java/com/tumuyan/ncnn/realsr/CommandListManager.java:438`（构造器 126-142、`getFilteredLabels` 569-575 为放大效应）

```java
438        if (!extraCommand.isEmpty()) {
439            String[] cmds = extraCommand.split("\n");
440            cmdLabel.addAll(Arrays.asList(cmds));      // 只写标签, 没有 cmdList.add(...)
441        }
```
```java
569    public String[] getFilteredLabels(Set<String> hiddenPrograms, boolean useCustomLabel) {
570        int[] indices = getFilteredIndices(hiddenPrograms);
572        String[] result = new String[indices.length];  // = commandList.length, 尾部标签被截掉
```

**问题**：`buildExtraCommands` 用 `cmdList`（输出参数）装**命令**、返回值装**标签**；经典插值/magick/自定义模型
三条路径都成对写入，只有 extraCommand 只写标签。结果 `commandList.length = 54+N` 而
`defaultLabels.length = 54+N+行数`，`getFilteredLabels` 按 `commandList.length` 取下标，多出的标签被丢弃。
用户可见症状：设置里写的命令**既不出现在下拉里、也永远不会被执行**，且无任何提示
（字符串 `values/strings.xml:73`/`values-zh/strings.xml:96` "在命令列表中添加命令" 证明意图是可执行命令）。

**建议**：成对写入，标签用 `commandFingerprint`（否则下拉里是一长串命令文本）：
```java
if (!extraCommand.isEmpty()) {
    for (String raw : extraCommand.split("\n")) {
        String c = raw.trim();
        if (c.isEmpty()) continue;
        cmdList.add(c);
        cmdLabel.add(commandFingerprint(c));
    }
}
```
加单测：非空 extraCommand → `getCommandCount()` +1 且 `defaultLabels.length == commandList.length`。

### P1-2 资产释放"先删后写 + 无校验 + 先记版本号"：一次磁盘不足就把已装模型永久写坏

**位置**：`GUI/.../MainActivity.kt:161`、`GUI/.../AssetsCopyer.java:78`（删除）、`:63`（吞异常）、`:96`（只捕 FNF）

```kotlin
163        AssetsCopyer.releaseAssets(this, "realsr", cache_dir, version == BuildConfig.VERSION_CODE)
164        sp.edit().putInt("version", BuildConfig.VERSION_CODE).apply()   // 无论拷贝成败都置位
```
```java
78                    file.delete();                 // 旧文件先删, 再写新文件(无 .tmp/rename)
96        } catch (FileNotFoundException e) {        // 只有 FNF 返回 false
63        } catch (Exception e) { e.printStackTrace(); }   // 递归层把一切异常吞掉
```

**问题**：三个缺陷叠加 —— ① 先删后写且非原子，写到一半失败（磁盘不足/进程被杀）留下**截断的 .mnn**；
② 无任何长度/校验和校验，`skipExistFile=true` 时 `file.exists()` 即跳过，坏文件被永久使用；
③ 版本号无条件置位而异常被吞，"失败"与"成功"对上层不可区分 → 下次启动全量跳过 → **坏模型永不修复**（除非清数据）。
CLI 侧表现为 `Unknow scale for the model`（`MNN-SR/main.cpp:876-883`）后 `return -1`，用户只看到"失败"。

**建议**：① `writeFile` 写 `fileName+".tmp"` 再 `renameTo`；② `releaseAssets` 返回 `boolean`，
只有成功才 `putInt("version", ...)`，失败 `showSnackbar("资源释放失败，请检查存储空间")`；
③ 关键文件用 `assets.openFd(name).length` 与 `file.length()` 比对，能挡住截断（成本≈0）。

### P1-3 NDK 29→30 与随包 `libc++_shared.so` 版本不一致：构建不报错，真机运行期才炸

**位置**：`RealSR-NCNN-Android-CLI/MNN-SR/build.gradle:22`（工作区未提交改动，7 个模块全改）、
`MNN-SR/src/main/jni/CMakeLists.txt:53`、`:94`

```cmake
53    set(MNN_CXX_SHARED ${mnn_DIR}/${ANDROID_ABI}/libc++_shared.so)   # 3rdparty 的, 不是当前 NDK 的
94        COMMAND ${CMAKE_COMMAND} -E copy_if_different
95        ${MNN_CXX_SHARED} ${ASSETS_DIR}/libc++_shared.so
```

**实测证据**：
```
ab695376…  3rdparty/mnn_android/arm64-v8a/libc++_shared.so
ab695376…  assets/realsr/libc++_shared.so / jniLibs/arm64-v8a/libc++_shared.so
b1586b9b…  <NDK30>/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so
```
导出符号集：NDK 30 多 13 个（含 `_ZNSt6__ndk113__hash_memoryEPKvm`、`…27__from_chars_floating_pointIdE…`、
`…19__is_posix_terminalEP7__sFILE`），少 5 个（含 `…17declare_reachableEPv`、`…pmr25monotonic_buffer_resource…`）。

**问题**：用 NDK 30 编译时按 NDK 30 的 libc++ 头生成引用，运行期却解析到旧的 `ab695376…`。
当前产物未引用那 13 个新符号（实测 `llvm-nm -D -u mnnsr-ncnn` 的 126 个 `__ndk1` 未定义符号与旧库吻合），
所以现在还能跑；一旦新产物用到 `__hash_memory`（新版 `std::hash<std::string>` 走它）或 `from_chars` 浮点，
真机就是 `dlopen failed: cannot locate symbol`/`signal 6`，**构建期完全正常**。该改动尚未真机验证（CLAUDE.md 记录"本次无设备"）。

**建议**：① 从实际 NDK 拷 libc++（推荐）：
`set(MNN_CXX_SHARED "${CMAKE_ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/${ANDROID_ABI}/libc++_shared.so")`，
并同步替换 `jniLibs/arm64-v8a/libc++_shared.so`；② 或回退 7 个 `ndkVersion`。
提交前跑一次（应输出为空）：`llvm-nm -D -u mnnsr-ncnn` 的 `__ndk1` 符号集 减去
`llvm-nm -D --defined-only libc++_shared.so` 的符号集，用 `comm -23` 求差。

### P1-4 `char modelpath[256]` + 无界 `sprintf`：长 `-m` 路径栈溢出（横向 5 个模块）

**位置**：`MNN-SR/main.cpp:841`、`RealSR/main.cpp:856`、`RealCUGAN/main.cpp:752`、`SRMD/main.cpp:649`、`Waifu2x/main.cpp:760`

```cpp
841    char modelpath[256];
845        sprintf(modelpath, "%s/x%d.mnn", model.c_str(), scale);
```

**问题**：`-m` 完全来自用户输入（GUI "自定义模型路径"、`buildExtraCommands` 拼的 `getAbsolutePath()`）。
超 255 字节即无界写栈，而 `sanitize_filepath` 在 `sprintf` **之后**才调用，救不了。
典型路径 `/storage/emulated/0/Android/data/com.tumuyan.ncnn.realsr/files/models-xxx/x4.mnn` + 中文目录名易接近上限。

**建议**：5 个模块统一改用已有的 `path_t` 抽象：
`path_t modelpath = model + PATHSTR("/x") + std::to_string(scale) + PATHSTR(".mnn");`，再 `sanitize_filepath`。

### P1-5 `-I`/`-B`/`-R` 等新参数在 GUI 无入口，`-I` 已实现的能力完全不可达

**位置**：`GUI/.../CommandParams.kt:93` vs `MNN-SR/main.cpp:606`

```kotlin
 95        if (!hasFlag(b, "-b")) b.append(" -b ").append(o.mnnBackend)
 97        if (o.maxTileSize > 0 && !hasFlag(b, "-t")) b.append(" -t ").append(o.maxTileSize)
 98        if (!hasFlag(b, "-l")) b.append(" -l ").append(o.loadOpt)
```

**问题**：GUI 只能注入 `-b/-t/-l/-d/-T/-u/-a/-A`（`-P` 仅 COMMAND_0 硬编码 `-P 10`）。
CLI 支持但 GUI 触达不到：`-B`、`-I`（缩小插值，CLAUDE.md 记录"已落地并实测，Lanczos 只贵 1.2%、锐度 +41%"）、
`-R/-r`、`-c`、`-e`、`-k`、`-p`、`-g`。用户唯一绕过通道是"附加命令"——而那条路是坏的（P1-1）。

**建议**：`MnnsrOptions` 加 `downscaleInterp: Int = 0`，在 `buildMnnsrCommand` 里
`if (o.downscaleInterp != 0 && !hasFlag(b,"-I")) b.append(" -I ").append(o.downscaleInterp)`；
设置页加"缩小插值（AREA/LANCZOS4/CUBIC）"下拉。`-B` 同理（默认 1）。`-R/-r`、`-c` 若确定 CLI-only，
在 `print_usage`/README 写明，避免"以为 GUI 能开"。

---

## P2

### P2-1 assets 混入 ~16.6MB 构建垃圾，根因是 `copy_directory` 把整个 build 目录当产物

**位置**：`RealSR-NCNN-Android-CLI/CMake/assets.cmake:25`

```cmake
26        COMMAND ${CMAKE_COMMAND} -E copy_directory
27        $<TARGET_FILE_DIR:${PROJECT_NAME}>
28        ${ASSETS_DIR}
```

**证据**（`assets/realsr/` 实测）：`CMakeCache.txt` 26KB、`CMakeFiles/` 6.8MB、`libwebp/` 9.7MB
（含 `libwebp.a`/`libwebpdecoder.a` 与 `libwebp/CMakeFiles/`）、`Makefile`、`cmake_install.cmake` ≈ **16.6MB**。
每次版本号变化都会被 `AssetsCopyer` 递归拷进 `cacheDir/realsr`（数千小文件，拖慢升级）。APK 254MB / assets 369MB。

**建议**：换成显式文件列表（`<exe>`、`libncnn.so`、`libomp.so`、`libc++_shared.so`、`colors.xml`、`delegates.xml`），
并在 `assets.cmake` 末尾加防回归：
`if(EXISTS ${ASSETS_DIR}/CMakeCache.txt OR EXISTS ${ASSETS_DIR}/CMakeFiles) message(FATAL_ERROR "assets 混入构建产物")`。

### P2-2 `-a` 是可选参数，只认贴写：`-a 256` 被静默丢弃（cap 仍 1024），help 又没列 `-a`

**位置**：`MNN-SR/main.cpp:606`（`a::`）、`:672-679`、`print_usage` 131-168

```cpp
675                if (optarg && optarg[0]) {           // 只有 -a256 才有 optarg
677                    if (v >= 64 && v <= 8192) autoTileCap = v;
```

**问题**：`a::` 是 GNU 可选参数扩展，`-a 256` 的 `256` 变成非选项参数，而 `main` 全程不检查 `optind`
→ **静默按 1024 处理**。同时 `print_usage` 只列了 `-T/-P/-l/-B/-R/-I`，`-a/-A/-u` 完全没写。

**建议**：① 把 `a::` 改 `a:`（强制带参），GUI 侧 `CommandParams.kt:109` 同步把 `" -a"` 改成 `" -a256"`；
② 或在解析后加 `if (optind < argc) { fprintf(stderr, "unexpected argument: %s\n", argv[optind]); return -1; }`，
把"静默忽略"变"明确报错"；③ 补 `-a/-A/-u` 的 help 行（含 `-A` 的档位语义）。

### P2-3 `-t` 的"像素预算"语义有悬崖：`-t 2048..16383` 全部塌缩成 64px 切块

**位置**：`MNN-SR/main.cpp:945-955`

```cpp
949            long long edge = (long long)std::llround(std::sqrt((double)tilesize));
950            edge = edge / 64 * 64;
951            if (edge < 64) edge = 64;
```

**问题**：`-t 2048` → `sqrt=45.25 → 45/64*64=0 → 64`，即"要 2048 大块"实际得到 **64px 小块**（块数 1→256，慢两个数量级），
只打一行 `tile pixel budget 2048 -> tile edge 64`。GUI 滑杆被 `coerceIn(128,512)` 挡住
（`MainActivitySettings.kt:394`），但同页的 `tileSize` **自由文本框**（`:237`）无校验，填 2048 后切到 mnnsr 命令即命中。

**建议**：`if (tilesize >= 2048 && tilesize < 16384) { fprintf(stderr,"-t %d: budget too small (min 16384)\n",tilesize); return -1; }`，
或至少 `edge < 64` 时打 `[warn]`（当前那行 budget 日志极易被淹没）。

### P2-4 Anime4k 类初始化失败未被捕获：`libanime4k.so` 缺失时 GUI 永久"处理中"

**位置**：`GUI/.../Anime4kProcessor.kt:12`、`GUI/.../ImageProcessor.java:140`、`:102`

```kotlin
12    init { System.loadLibrary("anime4k") }
```
```java
140            Anime4kProcessor.reset();        // 触发类初始化, 在 try 之外
102        } catch (UnsatisfiedLinkError e) {   // 抓不到 ExceptionInInitializerError
```

**问题**：`loadLibrary` 失败被 JVM 包成 `ExceptionInInitializerError`（Error，非 `UnsatisfiedLinkError`），
`reset()` 在 try 外 → 异常穿出 Runnable 被 `Future` 吞掉 → `onCompleted/onError` 都不调 → `busy` 永远 true。
而 `jniLibs/` 被 `GUI/.gitignore:20` 忽略，**fresh clone 必缺该 .so**，是新环境必现路径。

**建议**：惰性 + 可失败：`private val loadErr = runCatching { System.loadLibrary("anime4k") }.exceptionOrNull()`，
`process()` 在 `loadErr != null` 时直接返回 `"ERR|libanime4k.so 加载失败: …"`；
并把 `reset()` 挪进 `runProcess` 的 try，`catch (Throwable)` 后走 `callback.onError`。

### P2-5 退出码契约不统一：只有 MNN-SR 把写盘失败计入非零退出

**位置**：`MNN-SR/main.cpp:1035`（已修）vs `RealSR/main.cpp:543` + 末尾 `return 0`

```cpp
1035    if (g_failed_results > 0) { ...; return 1; }      // MNN-SR: 正确
543            fprintf(stderr, "save result failed: %s\n", v.outpath.c_str());   // RealSR: 只打印
```

**问题**：GUI 以 `exitCode == 0` 判成功（`ImageProcessor.java:217`）。RealSR/RealCUGAN/SRMD/Waifu2x 在
"全部解码失败跳过"或"写盘失败"时仍 `return 0` → GUI 显示"完成"，再由 `outputFile.exists()` 兜底弹
`output_not_exits`（`MainActivity.kt:645`），出现"完成 + 输出不存在"的自相矛盾提示。

**建议**：把 MNN-SR 的 `static std::atomic<int> g_failed_results` 模式搬到其余 4 个模块的 `load()`
（解码失败 `continue` 处 `++`）与 `save()`（`success == false` 处 `++`），末尾 `return g_failed_results > 0 ? 1 : 0;`。
每文件约 3 行。

### P2-6 CI 对 GUI 实际从未触发（`main` vs 默认分支 `master`），且只 `assembleDebug`

**位置**：`.github/workflows/android.yml:5`、`:13`、`:51`

```yaml
  5    branches: [main]        # 仓库默认分支是 master (origin/HEAD -> master), 该 workflow 不会因 GUI 改动运行
 13    ASSETS_URL: .../releases/download/1.11.1/assets.zip    # 落后于当前 1.14.0
 51        cd RealSR-NCNN-Android-GUI && chmod +x gradlew && ./gradlew assembleDebug
```

**问题**：① 分支名不符 → 只剩 `workflow_dispatch`；② 不跑 `testDebugUnitTest`/lint，
而 `StyleArrayConsistencyTest` 正是 COMMAND_0↔style_array 的守门人；③ 资产固定 1.11.1 且**无产出
mnnsr-ncnn/libMNN*.so 的步骤**（靠本地 CMake POST_BUILD），而 COMMAND_0 54 条里 19 条默认命令是 `./mnnsr-ncnn`、
本轮还新增 `models-Real-ESRGAN/x2.mnn` —— CI 产物是否含这些文件无人校验。

**建议**：`branches: [master, 'feat/**']`；`./gradlew assembleDebug testDebugUnitTest`；
再加一步"契约校验"：
```bash
cd RealSR-NCNN-Android-GUI/app/src/main/assets/realsr
for f in mnnsr-ncnn libMNN.so libMNN_CL.so libc++_shared.so; do test -f $f || exit 1; done
grep -oh 'models-[A-Za-z0-9_./-]*\.mnn' .../CommandListManager.java | sort -u | while read m; do test -f "$m" || exit 1; done
```
（这条同时挡住 P1-1 与"资产换代漏文件"。）

### P2-7 `jniLibs` 与 `assets` 双双被 gitignore，构建期没有"产物是否齐全"的检查

**位置**：`GUI/.gitignore:16`、`:20`

```
16    /app/src/main/assets/
20    /app/src/main/jniLibs/
```

**问题**：二进制不入库是 CLAUDE.md 记录的既有取舍，本身不算 bug；问题是**没有兜底**：
缺 `mnnsr-ncnn` 时 `assembleRelease` 照样成功，产出"254MB 但没有主力后端"的 APK。

**建议**：加 `verifyBundledAssets` 任务挂到 `preBuild`，断言
`['mnnsr-ncnn','libMNN.so','libMNN_CL.so','libMNN_Vulkan.so','libc++_shared.so','realsr-ncnn','srmd-ncnn','realcugan-ncnn','resize-ncnn','magick']`
都存在，缺失则 `throw new GradleException(...)`。

### P2-8 单测是"读源码文本 + 正则"的脆弱断言，且不覆盖真正的契约面

**位置**：`GUI/app/src/test/java/com/tumuyan/ncnn/realsr/StyleArrayConsistencyTest.kt:45-49`

```kotlin
46            "COMMAND_0 = new String\\[\\] \\{(.*?)\\n    \\};",
49        return Regex("\"(.*?)\", ").findAll(block).map { it.groupValues[1] }.toList()
```

**问题**：断言依赖 4 空格缩进、`\n    };` 收尾、字符串内不含 `",`；任何格式化（IDE 重排、改用 `List.of`）
都会让测试报"找不到 COMMAND_0"而非给出有用信息。真正会静默失效的契约（COMMAND_0 引用的模型是否存在、
GUI 注入的 flag 是否都在 CLI optstring 里）**零覆盖**。

**建议**：① COMMAND_0 挪到 `res/raw/commands.txt` 之类纯数据，测试读同一份数据；
② 新增 `CliContractTest`：从 `main.cpp` 读 optstring 字面量，断言 `buildMnnsrCommand` 可能产出的
`{b,d,t,l,T,u,a,A}` 是其子集；③ 新增 `AssetsContractTest`：COMMAND_0 每个 `models-…/*.mnn` 必须存在（无 assets 时 skip）。

---

## P3

### P3-1 `-j` 在 optstring 里但没有 `case`：传了就是"打印用法 + 退出 -1"
`MNN-SR/main.cpp:606` 含 `j:`，`629-632` 的 `case 'j'` 被注释 → 命中 `default:`（`:703`）→ `print_usage(); return -1;`。
其余 6 个模块 `-j` 都可用，按同族习惯写 `-j 1:2:2` 会直接失败。建议恢复 `case 'j'`（解析后忽略）或从 optstring 删掉 `j:`。

### P3-2 `-x`/`-v`/`-g`(非 -1) 是空壳参数
`:642` `case 'x': break;`（TTA 未实现）；`-v` 只影响 `filter_files_by_size_threshold` 与从不被读的
`stp.verbose`（`:401` 已注释）；`-g` 只用于判 `-1`，其余 GPU id 存进 `gpuid` 后无任何使用。
建议在 help 标 `(accepted, ignored)` 或移除。

### P3-3 `-P 10` 硬编码与 CLI 默认 `12` 矛盾
`CommandListManager.java:40-58` 有 16 条带 `-P 10`；`main.cpp:797-801` 对 `.mnn`/`models-*` 默认 **12**，
注释还写"实测 12 接近 P=16 的接缝质量峰值"。于是 GUI 跑与 CLI 直跑用了两个 padding，且后者才是实测更优的。
建议二选一：删掉 COMMAND_0 的 `-P 10`（用 CLI 默认 12），或把 CLI 默认改 10 并删注释——否则接缝 A/B 无法归因。

### P3-4 仓库卫生：`.atomcode/` 未 ignore、`hs_err` 日志残留
`.gitignore:54-57` 只忽略 `/.agents/`、`/.claude/`、`/.zcode/`，`.atomcode/` 每次 `git status` 都是 `??`；
`RealSR-NCNN-Android-GUI/hs_err_pid1302592.log`（270KB）物理残留（被 `*.log` 忽略）。
建议追加 `/.atomcode/` 并删除该日志。

### P3-5 `-p`→`-P` 的隐式改写在 Java 层，使 mnnsr 的 `-p`（命名模板）在 GUI 不可用
`ImageProcessor.java:125` `cmd.replaceAll("(^|\\s)-p\\s+(\\d+)(?=\\s|$)", "$1-P $2")`：
任何数字形式的 `-p` 都被改成 `-P`，于是 `-p 1`（命名模板）永远得不到；且该魔法只在 `ImageProcessor`
对 `./mnnsr-ncnn` 生效，`runCommand` 路径没有，行为不一致。建议把兼容逻辑挪进 CLI
（`-p` 为纯数字且无 `-P` 时视为 prepadding 并 warn），Java 侧只加 nsrun 前缀。

### P3-6 `lanczossharp` 用 `replace` 绕过拼写
`CommandListManager.java:104` `"lanczoss harp".replace(" ", "")` 得到 `lanczossharp`。建议直接写字面量并注释原因。

---

## 待确认（无证据/需真机联网，未计入正式结论）

1. **bionic 是否支持 `a::`**：`-a` 裸用在 CLAUDE.md 真机验收里跑通过（`probe: tile 320 (cached)`），
   推断支持；但非 POSIX 行为，换 libc/交叉编译到别处会退化成"缺参数→usage+exit(-1)"。按 P2-2 改掉最稳。
2. **1.11.1 的 `assets.zip` 具体缺哪些文件**：无网络无法解包，P2-6 只断言"CI 不校验"这一事实。
3. **MNN 主线 `9c17887` 与 `3rdparty/mnn_android` 三个 .so 是否逐字节对应**：需联网/重建，无法复核。
4. **`-A` 下拉真机目视效果**：CLAUDE.md 自述未验证，本次无设备。
5. **`assets/realsr/libncnn.so`（10MB）是否仍被 4 个 ncnn 二进制动态链接**：未逐个 `llvm-readelf -d` 核对，
   若已静态链接则可删。
6. **Vulkan 下 `-a` 全档 fail**：CLAUDE.md 已记为既有缺陷，未重复计入。

---

## 建议的修复顺序（前 5）

1. **P1-1 附加命令**（`CommandListManager.java:438`）：3 行 + 1 条单测，恢复一个整条静默失效的设置项，
   同时解开 `-I/-B` 缺失 UI 时的唯一临时出口。
2. **P1-2 资产释放原子化 + 失败不记版本号**（`AssetsCopyer.java`/`MainActivity.kt:163`）：
   唯一可能"把用户已装模型永久写坏"的路径，改动局部、无需真机即可验证。
3. **P1-3 NDK 30 决策**（7 个 `build.gradle` + `MNN-SR/CMakeLists.txt:53`）：提交前二选一并跑
   `comm -23` 符号断言——这类错配只在真机运行期暴露，越晚发现越贵。
4. **P2-1 清 assets 垃圾 + P2-6/P2-7 构建期校验**：一次改动拿到"APK 少 16.6MB""升级少拷数千文件"
   "CI 守住 COMMAND_0↔资产契约"三个收益，并把"缺文件才暴露"前移到构建期。
5. **P2-2 `-a` 强制带参 + P2-5 退出码统一**：都是契约面小改动，前者消除静默忽略参数，
   后者让 7 个后端成功/失败语义一致，GUI 侧不必再写特例。
