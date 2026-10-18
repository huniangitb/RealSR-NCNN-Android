# 批次 2 修复记录(2026-10-19)

修的是 [REVIEW.md](REVIEW.md) 里的生命周期 / 功能静默失效 / 构建类问题:
A1 停止不杀进程树、A2 取消/重跑竞态、A3 转屏丢输入、D1 隐藏程序下标错位、D2 extraCommand 失效、
D4 `-I` 无入口、C5 HEIF OOM、C7 资产拷贝 ANR、D3 EXIF 方向、E3 CI、P2-1 assets 构建垃圾。

## 一、改动

| 文件 | 改动 | 对应 |
|---|---|---|
| `ImageProcessor.java` | shell 自写 pidfile 取根 pid → `/proc` 收后代 → 从叶子 `SIGKILL`;`taskSeq` 令牌 + 回调 guard;`ProcessBuilder.directory` 统一设置 | A1/A2 |
| `MainActivity.kt` | `onCreate` 仅冷启动删残留、`onDestroy` 仅 `isFinishing && !isChangingConfigurations`;重建恢复预览;assets 释放移入 `lifecycleScope+IO` + `assetsReady` 守卫;`rebuildCommandList()`(过滤同源 + 按命令串保持选择) | A3/C7/D1 |
| `MainActivityHome.kt` | baseLabels 改用 `getFilteredLabels`;运行按钮加 `assetsReady` | D1 |
| `MainActivitySettings.kt` | 默认命令下拉改过滤列表;隐藏/备注开关后立即 `rebuildCommandList()`;新增"缩小插值"下拉 | D1/D4 |
| `CommandListManager.java` | extraCommand 成对写入命令+标签(标签用指纹) | D2 |
| `CommandParams.kt` | `downscaleInterp`/`blendMode` 参数位,仅非默认时注入 `-I`/`-B 0` | D4 |
| `MainActivityFiles.kt` | HEIF 先 `inJustDecodeBounds` 判长边 ≤4096、`catch(OutOfMemoryError)`、`removeSuffix`、失败留 PNG | C5 |
| `MNN-SR/jni/main.cpp` | JPEG EXIF tag 0x0112 → `cv::rotate/flip`(仅 JPEG;TIFF 交给 OpenCV) | D3 |
| `CMake/assets.cmake` | 只拷 `$<TARGET_FILE>`;configure 期断言 assets 无构建垃圾 | E3/P2-1 |
| `app/build.gradle` | `verifyBundledAssets` 挂 preBuild(10 个必需文件,`-PskipAssetCheck`) | E3 |
| `.github/workflows/android.yml` | branches `[main]`→`[master, 'feat/**']`、加跑单测、产物断言、资产包过期 warning | E3 |
| 测试 | `CommandListManagerTest`(+5)、`CommandParamsTest`(+2,共 10) | — |

## 二、真机验证(64a4bad0)

| 场景 | 结果 |
|---|---|
| 点"停止"(2000×1500 输入,GPU 跑着) | **1s 后 `ps` 里 mnnsr-ncnn/nsrun 全空**(修复前只杀 sh);`.task-shell.pid` 已清理;UI 回"运行"可用 |
| 停止后立刻重跑 | 仍只有 **1 个** mnnsr-ncnn;`content-desc="停止"` 保持(旧任务完成回调未翻转 busy) |
| 转屏 | 输入 2000×1500 在横/竖两次旋转后都保留、运行可用(修复前会被删) |
| 隐藏 Anime4K 后运行 | 实际命令 `models-Real-ESRGAN-anime/x4.mnn -s 3`,与界面显示一致(修复前会跑别的命令) |
| EXIF=6 的 480×640 JPEG | 日志 `exif: orientation 6, 480x640 -> 640x480`;输出 **1920×1440**(旧二进制 1440×1920) |
| 无 EXIF 的 in.jpg | 输出 md5 `6013dd278d253bf76e461e69fe9bfebf`,与改动前逐字节相同 |
| `-I 1` | `[downscale] model x4.00 -> target x3 (interp x0.75, LANCZOS4)` |
| 清数据重装(assets 异步释放) | 304MB / 65 文件 / 0 个 .tmp / version=54;**无 ANR** |
| 单元测试 | **20 例全绿**(CommandListManagerTest 5 / CommandParamsTest 10 / StyleArray 4 / Example 1) |

CLI 侧(EXIF,由 be-reviewer 实测,同一设备 CPU `-b 0 -s 4 -P 10 -t 128`):
无 EXIF 的 jpg 与 8 种方向的 TIFF **全部 `6013dd27…`**(证明 TIFF 没有被重复旋转);
orientation=6 的 JPEG 与参照 PSNR **49.41dB**、maxdiff 32。

## 三、构建

- `mnnsr-ncnn`(NDK 30):6532056B / `2edf8b5a…`(含 EXIF)。
- GUI:`:app:testDebugUnitTest`(20 例)、`:app:assembleDebug`、`:app:assembleRelease` 均通过。
- assets:356,294,587B/752 文件 → 317,832,784B/65 文件(−38.4MB),真产物与 46 个模型 md5 不变。

## 四、已知边界 / 待办

1. **发布仍需 bump versionCode**(与批次 1 同):assets 只在版本变化时覆盖。
2. **libncnn.so 三份不一致**(assets 10,223,936B / 3rdparty 链接 9,968,704B / assets.zip 11,062,000B),
   本次未动 —— 换掉等于静默换运行时,需要单独真机 A/B。
3. **NDK 30 + r29 libc++** 的隐含约束仍未加 CI 断言(建议 `comm -23` 那一步)。
4. **CI 用的 assets.zip 是 1.11.1**:缺 `nsrun`/`libnspatch.so` 与 `.mnn` 模型,CI 产物只能验证编译打包,
   不能当可交付 APK(workflow 里已写 warning)。
5. HEIF 4096 阈值是按 268MB 堆估算的经验值;>4096 时统一回退 PNG(不再尝试分块编码)。
6. EXIF 只处理 JPEG;PNG eXIf / WebP EXIF 未处理(扩展前需先 A/B,避免像 TIFF 那样转两次)。
7. `extraCommand` 现在会参与降采样派生(与手写条目一致);若不希望,可后续在 expand 里排除。
8. 设置页的 `displayLabels` 来自"未保存的"本地 clm(改 extraCommand 但没保存时,与 sp 版本条数可能不同),
   写入下标会被主页 clamp —— 既有模式,未改。
