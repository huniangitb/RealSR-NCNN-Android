# 批次 1 修复记录(2026-10-18)

修的是 [REVIEW.md](REVIEW.md) 里的 **P0 + 崩溃/数据安全类 P1**(共 12 条),不动 UI 交互类问题。
全部改动未提交,留待 review。

## 一、改了哪些文件

| 文件 | 改动 | 对应问题 |
|---|---|---|
| `MNN-SR/jni/mnnsr.cpp` | `runGroup` 返回值传播 + 失败提前 `return -1`;取消按失败处理;4 处 `cancelFlag_` 补 `pfCv.notify_all()`;`waitPfIdle`/`postJob` 取消谓词;DCP backend 转发 | P0-1、A1 死锁 |
| `MNN-SR/jni/mnnsr.h` | interpreter/session/6 个 tensor/backend_type/cachemodel 全部显式初始化 | P1 C1 |
| `MNN-SR/jni/mnnsr.cpp`(析构/构造) | `~MNNSR` 判空;`delete dcp` 取代 `dcp->~DCP()`;`createPretreat` 失败检查 | P1 C1/C4 |
| `MNN-SR/jni/main.cpp` | 检查 `mnnsr.load()` 返回值;`char modelpath[256]+sprintf` → `path_t`;解码/通道/写盘失败计入 `g_failed_results` | P1 C2/E2 |
| `MNN-SR/jni/dcp.{h,cpp}` | interpreter/session 为空 `return -1`;`backend_type` 默认值 + `setBackend/getBackend`;析构判空;成员初始化 | P1 C4 |
| `common/image_processor.h` | `system("mkdir -p ...")` → `std::filesystem::create_directories`(C++17)/逐级 `mkdir`(更早标准) | P1 C3 |
| `RealSR|RealCUGAN|SRMD|Waifu2x main.cpp` | 模型路径改 `path_t`(RealCUGAN 连 `parampath` 一起);`g_failed_results` + 末尾非零退出 | P1 C2/E2 |
| `res/xml/file_paths.xml` | `<external-path path="."/>` + `<root-path path="/"/>` | P0 C6 |
| `MainActivityFiles.kt` | `uriForShare()`:`getUriForFile` 包 try/catch,失败复制到 cache 再分享 | P0 C6 |
| `AssetsCopyer.java` | `.tmp + rename` 原子写;`releaseAssets` 返回 boolean;`closeQuietly` | P1 B1 |
| `MainActivity.kt` | 仅释放成功才记 version;`resetCacheByApi` 只删探测/调优缓存并返回结果文本 | P1 B1/B2 |
| `CLAUDE.md` | 新增「审查修复批次 1」小节(含证据与发布注意) | — |

## 二、真机验证(64a4bad0,注入故障 A/B)

为验证 P0-1 单独编了两个**带故障注入**的二进制(注入代码只在 /tmp,仓库内已确认零残留):

| 场景 | 旧代码 | 新代码 |
|---|---|---|
| 第 0 个 tile 失败,`-l 0` | **exit 0**,写出 1280×960 **全黑图**(mean/std=0),无 `invalid result` | **exit 1**,不写输出,`[err] invalid result` |
| 第 1 个 tile 失败,`-l 1`(预取) | exit 0 + 部分图 | exit 1,不写输出,**不挂起** |
| 坏模型(`head -c 1M x4.mnn`) | **SIGSEGV(139)** | `interpreter null` + `[err] load model failed` + **RC=255** |
| 成功路径 CPU(x4,`-t 128`) | md5 `6013dd278d253bf76e461e69fe9bfebf` | **同 md5** |
| 成功路径 GPU(OpenCL) | md5 `e740cc68a77ddfe7dd6f269ffef2a285` | **同 md5** |
| `-l 1` vs `-l 0` | — | **同 md5**(预取路径无回归) |

GUI 侧(debug 包 `com.tumuyan.ncnn.realsr.debug`,已装):

- 首启 369MB assets 释放成功:`version=54` 已落盘、`find -name "*.tmp"` = 0;
- app cache 里的 `mnnsr-ncnn` md5 = 构建产物 md5(`a3c57f82…`);
- 经 `nsrun` 在 **app uid** 下 GPU 跑通(`-a` 探测停在 320 → tile 256,与既有结论一致);
- app uid 下坏模型同样 RC=255、无崩溃;
- 重置缓存谓词在真实目录树上的命中集合恰为 `models-Real-ESRGAN/x4.mnn.tile.cl` 与 `x4.mnn.cache.cl`
  —— **二进制、模型、input/output 均不命中**。

## 三、构建

- `mnnsr-ncnn`(NDK 30,候选产线产物):6529544B / `a3c57f8244f79684701a83823aef222c`;
  99 个 `__ndk1` 未定义符号 **全部由随包 r29 `libc++_shared.so` 导出**(无需换 libc++)。
- 其余 4 个 CLI 模块(RealSR/RealCUGAN/SRMD/Waifu2x)NDK 30 交叉编译 **全部成功**。
- GUI:`:app:testDebugUnitTest` 13 例全绿(8+1+4)、`:app:assembleDebug` 成功、
  `:app:assembleRelease`(R8)成功 → `app/build/outputs/apk/release/…-1.14.0.apk` 272MB。

## 四、需要拍板 / 已知边界

1. **发布必须 bump versionCode**:assets 只在 `version != VERSION_CODE` 时覆盖。只换 assets 里的
   `mnnsr-ncnn` 而不递增版本,已装用户升级后仍用旧 CLI。本次未改 versionCode(等你的发版决定)。
2. **提示文案**「资源释放失败,请检查存储空间后重启应用」目前是硬编码中文(未新增 string 资源);
   要双语我可以补 `values/values-zh`。
3. **失败重试是整包覆盖**:原子写保证不会留半截文件,但持续失败时每次启动都会重试 369MB
   (真正的解法是 P1-7 的异步化,属批次 2)。
4. **重置缓存不覆盖 extraPath**:若用户把模型放在外部存储的自定义目录,那里的 `.tile/.cache`
   不在 `cacheDir` 下,不会被清理(需要的话在 reset 里一并遍历 extraPath)。
5. **NDK 30 + r29 libc++** 是目前唯一可用的组合(本机只有 NDK 30);建议 CI 加符号断言
   (`comm -23` 见 REVIEW E1),或整体切 NDK 30 的 libc++。
6. 设备上装了 debug 包用于验证;测试环境仍在 `/data/local/tmp/mnnsr_test/`。

## 五、下一批(未做)

A1 停止杀进程树 / A2 任务 token / A3 转屏清理、D1 隐藏程序下标错位、D2 extraCommand 失效、
C7 资产拷贝异步化、C5 HEIF 尺寸保护、D3 EXIF 摆正、D4 `-I/-B` 入口、E3 CI 修正、
assets 构建垃圾清理(32MB)。
