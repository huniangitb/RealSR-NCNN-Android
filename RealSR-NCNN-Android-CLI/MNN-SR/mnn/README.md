# MNNSR 的 MNN 运行时:主线分支 + 生成式补丁

本目录记录 MNNSR 使用的 MNN 运行时的来源、改动内容与重建方式。

## 来源(2026-11-28 更新)
- **主线**:`alibaba/MNN` `master` @ `73d5297b`(2026-11-28 的 `origin/master`;上一轮基线是
  `85c9ba38`,已落后 117 个提交)。本地克隆 `~/MNN-master` 的主工作树停在 Hexagon 实验分支,
  不是本补丁的基线;分支工作树在 `~/mnn-port-runtime`。
- **改动以 git 分支维护**:`feature/mnnsr-runtime`(基于 `73d5297b`,10 个提交)是**唯一事实来源**;
  `mnnsr-mainline.patch` 由它生成,不再手工维护:
  ```bash
  git -C ~/mnn-port-runtime diff --no-color origin/master..feature/mnnsr-runtime > mnnsr-mainline.patch
  ```
- **主线一动就 rebase,而不是重新适配补丁**:
  ```bash
  git -C ~/MNN-master fetch origin
  git -C ~/MNN-master rebase origin/master feature/mnnsr-runtime   # 冲突按提交意图解决
  ```
  调优进度相关提交会修改相同文件;rebase 时按提交意图解决冲突,通过后重新生成补丁 + 重建。
- 旧的 3.6.1 fork(`~/MNN-3.6.1-tune`,分支 `mnnsr-accounting`)不再用于出包。

## 分支内容(相对 73d5297b 的 10 个提交,24 个文件 +619/−70)
| 提交 | 作用 |
|---|---|
| `[Infra:Chore]` | 桌面(Linux)构建去掉 `-D__STRICT_ANSI__`(现代 libstdc++ 的 `__int128` 重定义;Android 不受影响) |
| `[Core:Bugfix]` | `Pad` 的负 pad(裁剪)不得走 `makeFullRef` 恒等捷径,否则整块切片越界 |
| `[Core:Feature]` | 进程级显存统计 `SessionInfoCode::MEMORY_LIVE=6 / MEMORY_PEAK=7`(`source/core/ProcessMemory.*` + OpenCL 各内存池注册) |
| `[Core:Feature]` | 全局 GPU 调优进度回调 `setGpuTuneProgressCallback/Total`(OpenCL + Vulkan 都接,上报 session 和已测候选) |
| `[CV:Bugfix]` | `ImageProcessUtils::choose(destFormat, dstBpp)` 缺 YCrCb/YUV/XYZ/HSV 的 float blitter,导致 uint8 样本被直接写进 float 张量;顺带给 `bpp == 4`(NC4HW4 的中转张量)返回 C4 版本,并让 `ImageProcess::convert` 不再吞掉 `resizeFunc` 的错误 |
| `[CPU:Bugfix]` | `MNNC3ToYUV` 的 arm64 汇编用 `uqrshrn/uqxtn`(无符号饱和)收窄可为负的色度差,负值全部塌成 128;改用 `sqrshrn` + `sqxtun`,标量尾部路径同样改为 clamp(原来 250 之类会回绕成 0) |

后两项是修 CLI `-c 5`/`-c 6`(YCrCb/YUV 张量)时挖出的上游 bug,与本项目无关但可直接上游。

最后一项是**唯一的编译期依赖**:CLI 的 `TUNING|` / `TUNE_PROGRESS` 输出与 GUI 调优进度条直接调用它;
进程级显存是运行期可选的(链接到官方 .so 时 `getSessionInfo` 返回 false,调用方退回保守余量)。

补丁与分支逐字节对应:把补丁 `patch -p1` 打到 `origin/master` 的 `git archive` 快照上,
结果与分支工作树 `diff -r` 为空。

## 重建
```bash
# 推荐:直接从分支工作树构建(脚本会识别"补丁已应用"并跳过打补丁)
RealSR-NCNN-Android-CLI/MNN-SR/mnn/build-mnn-android.sh --src ~/mnn-port-runtime --install
```
不要用默认的 `--src ~/MNN-master`:那棵树停在 Hexagon 实验分支,内容不是本补丁的基线。

产物 `libMNN.so` / `libMNN_CL.so` / `libMNN_Vulkan.so`(strip 后)写入
`3rdparty/mnn_android/arm64-v8a/`,并刷新 `3rdparty/mnn_android/include/MNN/`。
随后重建 CLI(`mnnsr-ncnn`)时,CMake 的 POST_BUILD 会把这套 .so 复制进
`RealSR-NCNN-Android-GUI/app/src/main/assets/realsr/`。

脚本选项:`--src DIR`(默认 `~/MNN-master`)、`--rev SHA`、`--out DIR`、`--jobs N`、
`--install`、`--clean`;NDK 路径用环境变量 `NDK` 覆盖(默认取 SDK 下最新的 `ndk/*`)。

## 验证(2026-11-28,NDK 30.0.16248370,arm64-v8a Release)
- 补丁 `patch -p1 --dry-run` 对 `73d5297b`(`origin/master`)的 `git archive` 快照无 FAILED。
- 产物 strip 后 `libMNN.so` 2,521,584B / `libMNN_CL.so` 2,328,320B / `libMNN_Vulkan.so` 785,832B;
  真机 800x600 + x4.mnn + `-s 2 -P 10 -b 3 -t 256 -T -u 2` 输出 md5 `8d226b8a72bb71195e74e8dfcb75392b`
  与 1.14.2(旧运行时)逐字节相同,冷/暖跑 30.6s / 27.7s(旧 30.4 / 27.8s,噪声内)。
- `-c 5` / `-c 6` 端到端:恒等模型 + 8 色条图,张量平面值 = 参考整数公式(红 YCrCb 76/255/85、
  绿 150/21/44、蓝 29/107/255);color256 往返 mean |diff| 0.35 / max 1(`-c 6` 的饱和色偏差更大是
  YUV 色度范围本身更窄,与 numpy 参考逐像素一致)。
- 旧基线(2026-10-22):`patch -p1 --dry-run` 对 `85c9ba3` 无 FAILED(只有 offset)。
- `llvm-nm -D --defined-only libMNN.so` 命中 6 个补丁 API:`setGpuTuneProgressCallback`、
  `setGpuTuneProgressTotal`、`fireGpuTuneProgress`、`MNNRegisterPool`、`MNNProcessLiveSize`、`MNNProcessPeakSize`。
- `libMNN_CL.so` / `libMNN_Vulkan.so` 的 `_ZNSt6__ndk1*` 未定义符号对随包 libc++ 的缺口 = 0。

## 已被上游吸收、因此不再需要的 fork 补丁
- 动态池显存计入 `getSessionInfo(MEMORY)`(#4784)—— 上游 `residentSize()` 口径即此。
- OpenCL int32 Reduction 与不支持形状的回退(#4695 / cda4a6f44)。
- Winograd 变换缓冲在 Memory_Low 下的上限(#4783)。
- 调优/权重建立的容错与有符号调优代价选择(#fe15068b6)。
- 多个算子的内存安全修复(#4384)。
- OpenCL 图片池/Buffer 池的存活统计本体(上游 `residentSize()`)。
