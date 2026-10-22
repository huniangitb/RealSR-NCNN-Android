# 批次 4 修复记录(2026-10-22)

对应 REVIEW 遗留的:CPU 后端 `-a` 白等 60s、随包 ncnn 运行时与链接期不一致、Resize-CLI 头文件副本、
GUI 剩余 P2/P3(对比层重绘、View recycle、列表 key、values-zh)、以及两条小的既有 bug
(通知 id 冲突、Cursor 泄漏)和死设置 `defaultCommand`。

## 一、后端:CPU 后端 `-a` 改进程内探测

fork 隔离的初衷是 OpenCL 分配失败会崩在驱动内部(进程内无法捕获);CPU 后端没有这种失败模式,
但 fork 在 CPU 上会死锁(子进程继承 MNN CPU 线程池)。

| | 批次 3 | 批次 4 |
|---|---|---|
| 探测 | `shape 64 TIMEOUT after 60.0s` → give up | 64/128/192/256 全 ok,**16.46s** |
| 结果 | 回落 `-t` 256,无 rung 表 | 代价表 → 选 **shape 192**(12 块) |
| 总耗时 | **106.1s** | **52.2s(−51%)** |

配套三项必须同时改,否则进程内探测拿不到结果:
1. `cpu/infer` 回退判据只对 GPU 生效(CPU 上该比值 ≈ 线程数,实测 7.06 → 第一档就误判);
2. CPU 余量恒 0(LIVE/PEAK 在 CPU 恒 0);
3. CPU 探测 20s 时间预算(跑满 64..1024 要 16 分钟),按上一档墙钟 × r² 外推预判。

等价性:`-a` 选 192 的输出与 `-t 192` **逐字节相同**;`-t 128` 仍 `6013dd27…`;
GPU(`-b 3 -a -t 256`)的 rung/水位/margin/最终 tile 与批次 3 逐行一致。

## 二、构建:随包 ncnn 运行时

assets 的 `libncnn.so` 是 **ncnn 1.0.20250503**,而所有 ncnn 二进制链接的是 3rdparty 的
**1.0.20260526** —— APK 一直在跑一年前的 ncnn,只因两库都导出所需的 54 个符号才没炸。

- 新增 `CMake/sync-runtime-libs.cmake`(同步 + `-DCHECK=ON` 只检查),挂在 `assets.cmake` 的 POST_BUILD;
  `libomp.so` 刻意不同步(只有预编译 magick 需要,仓库无权威来源)。
- 真机 A/B(4 后端 × CPU/GPU,LD_LIBRARY_PATH 切库 + 空库负向对照):
  `resize`/`srmd-gpu` **逐字节相同**;`realsr` 52.31/55.85dB、`realcugan` 93.29/61.92dB
  (maxdiff ≤15/255),均小于同库 CPU↔GPU 差异(realsr 50.4dB、realcugan 7.05dB)→ 无质量回归。
- **副作用**:realsr/realcugan 输出 md5 与旧版本不同;srmd/resize 不变。
- versionCode 55 → **56**(assets 变了)。

## 三、GUI 收尾

- 全屏对比层改由状态订阅驱动重绘(读取 `bottomScale/bottomCenter`;回调 PointF 拷贝;
  初值 0 表示未上报)。**本机未能复现"冻住"**(旧代码靠 `onDescendantInvalidated` 恰好也能重绘),
  故属"把实现细节换成契约"的加固。
- 预览 View `onRelease = recycle()`;LabelEditor 列表加 key、删冗余 dp/sp 扩展;values-zh 补 `format`。
- 删掉死设置"输入命令"(`defaultCommand` 只写不读,与 extraCommand 重复)。
- 通知 id 冲突(结果通知顶掉前台服务通知)→ 改为 2。
- `UriUntils.queryAbsolutePath` 改 try-with-resources(成功路径 Cursor 泄漏)。

## 四、Resize-CLI 头文件副本

该工程**当前无法构建**(cmake_minimum 3.4.1 被 CMake 4.x 拒、缺 libwebp 子模块、
`stbi_write_jpg` 传参数量错),故不改为 include 公共头,而是让副本与公共头**逐字节一致**,
两处加镜像/同步注释(含同步时公共头 md5)。**建议后续整个删掉 `Resize-CLI/`**。

## 五、验证

- 单测 20 例全绿;`:app:assembleRelease` 通过(258MB,versionCode 56)。
- 真机覆盖安装:启动刷新 65 个 assets 文件、无 ANR;分享 orientation=6 的 JPEG 运行正常
  (`exif: orientation 6, 480x640 -> 640x480`,exit 0);APK 内 `libncnn.so` = `45e50be…`(ncnn 2026-05-26)。

## 六、遗留

1. SRMD 的 `-g -1` 未转 CPU(`invalid gpu device`);GUI 本来就把 srmd 排除在 `-g -1` 之外。
2. CI 的 `NCNN_URL` 仍钉 `ncnn-20250503`,与 3rdparty(2026-05-26)不一致。
3. 全屏对比层的"缓慢 pinch 缩放"未覆盖(adb 注入不了双指)。
4. `Resize-CLI/` 建议整体删除。
