# MNNSR 的 MNN 运行时:主线分支 + 补丁

本目录记录 MNNSR 使用的 MNN 运行时的来源、补丁内容与重建方式。

## 来源(2026-10-11 迁移)
- **主线**:`alibaba/MNN` `master` @ `9c1788748c4d8aba00f9b644f50f5c15576d7d80`(2026-10-09)。
  用户根目录下的主线克隆为 `~/MNN-master`(迁移时其工作树带有另一项 Hexagon 调试改动,
  故构建**从不修改该树**:脚本先复制到 `.dl-tmp/mnn-build-src`,再在副本上打补丁)。
- **补丁**:`mnnsr-mainline.patch`(`patch -p1`),只包含上游没有、而 MNNSR 确实需要的改动。
- 旧的 3.6.1 fork(`~/MNN-3.6.1-tune`,分支 `mnnsr-accounting`)不再用于出包。

## 补丁内容(相对 9c17887)
1. **全局 GPU 调优进度回调** `setGpuTuneProgressCallback/Total`(OpenCL + Vulkan 触发)。
   CLI 的 `TUNING|` / `TUNE_PROGRESS` 输出与 GUI 调优进度条依赖它 —— **这是唯一的编译期依赖**。
2. **进程级显存统计** `SessionInfoCode::MEMORY_LIVE=6 / MEMORY_PEAK=7`
   (`source/core/ProcessMemory.*` + OpenCL 各内存池注册)。探测的自适应余量(`-A -1`)用它;
   若链接的是官方 .so(无此枚举),`getSessionInfo` 返回 false,水位保持 0,调用方退回保守余量。
3. **`GeometryCrop` 负 pad(裁剪)** 不得走 `makeFullRef` 恒等捷径,否则整块切片越界(OOB/双重释放)。
4. **桌面(Linux)构建** 去掉 `-D__STRICT_ANSI__`(现代 libstdc++ 的 `__int128` 重定义);Android 不受影响。

## 已被上游吸收、因此不再需要的 fork 补丁
- 动态池显存计入 `getSessionInfo(MEMORY)`(#4784)—— 上游 `residentSize()` 口径即此。
- OpenCL int32 Reduction 与不支持形状的回退(#4695 / cda4a6f44)。
- Winograd 变换缓冲在 Memory_Low 下的上限(#4783)。
- 调优/权重建立的容错与有符号调优代价选择(#fe15068b6)。
- 多个算子的内存安全修复(#4384)。
- OpenCL 图片池/Buffer 池的存活统计本体(上游 `residentSize()`)。

## 重建
```bash
# 复制 ~/MNN-master -> .dl-tmp/mnn-build-src、打补丁、交叉编译、strip 并安装
RealSR-NCNN-Android-CLI/MNN-SR/mnn/build-mnn-android.sh --install
```
产物 `libMNN.so` / `libMNN_CL.so` / `libMNN_Vulkan.so`(strip 后)写入
`3rdparty/mnn_android/arm64-v8a/`,并刷新 `3rdparty/mnn_android/include/MNN/`。
随后重建 CLI(`mnnsr-ncnn`)时,CMake 的 POST_BUILD 会把这套 .so 复制进
`RealSR-NCNN-Android-GUI/app/src/main/assets/realsr/`。

脚本选项:`--src DIR`(默认 `~/MNN-master`)、`--out DIR`、`--jobs N`、`--install`、`--clean`;
NDK 路径用环境变量 `NDK` 覆盖(默认 `/home/bdy/Android/Sdk/ndk/29.0.14206865`)。
