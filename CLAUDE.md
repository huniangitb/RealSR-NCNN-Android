# RealSR-NCNN-Android 项目备忘

## 状态
MNNSR:自底向上探测(回退即停, 判据设备自适应)+ 动态切块(吞吐感知形状选择 + 大小块混排, 缓存 v5, 自校正只取最优值)+ GUI `-A` 已验收并提交;缩小插值 `-I`、`[profile] gpu=` 剖面已落地;GUI 主页选图统一多选、目录批处理页已移除;原生 x2 Real-ESRGAN 已入库并端到端验收(2026-09-20)。MNN 运行时 = 主线 **`73d5297b`**(2026-11-28 的 `origin/master`,比 10-22 的 `85c9ba3` 领先 117 个提交)+ **6 项补丁**,NDK 30 重建(见「NDK 30 迁移」与「1.14.3」)。

### 提交与分支
- 分支 `feat/mnn-backend`;近期提交:`59b7f93` 稀疏探测/水位回传/Vulkan maxAlloc 余量 → `842767f` v4 缓存按当前 `-A` 现算 → `a26bf46` GUI `-A` 透传 + 单测 → `f2c09d6` 自底向上探测 + OpenCL 回退即停 → 判据设备自适应 + 回传文件落盘目录修复。
- 旧 MNN fork(`~/MNN-3.6.1-tune`,分支 `mnnsr-accounting` @ `6096114`,基于 3.6.1 `d407447`)**仅作历史备份**,不再构建。
- `app/src/main/assets/` 与 `3rdparty/*` 都被 .gitignore:二进制(mnnsr-ncnn / libMNN*.so / libncnn.so)不入库,由 POST_BUILD 拷入。**改二进制不产生提交,但必须递增 versionCode 才能让已装用户拿到新文件。**

### MNN 运行时:主线 + 6 项补丁
- 补丁/脚本/说明在 `RealSR-NCNN-Android-CLI/MNN-SR/mnn/`(`mnnsr-mainline.patch`、`build-mnn-android.sh`、README)。
- **改动以分支维护(2026-10-22 起)**:事实来源是分支 `feature/mnnsr-runtime`(**6 提交,基于 `73d5297b`;2026-11-28 前是 4 提交/`85c9ba3`**),检出在 worktree **`~/mnn-port-runtime`**;`mnnsr-mainline.patch` 由 `git -C ~/mnn-port-runtime diff origin/master..feature/mnnsr-runtime` 生成(940 行 / 25 文件 +412/−24),打到 `origin/master` 的 `git archive` 快照后与分支工作树 `diff -r` 为空。上游一动就 `git rebase origin/master feature/mnnsr-runtime`(4 个提交彼此不共享文件,冲突可直接定位到其中一项),不必再手工重新适配补丁。**注意默认的 `--src ~/MNN-master` 现在停在 Hexagon 实验分支上,不是本补丁的基线**:重建要用 `--src <feature/mnnsr-runtime 工作树>`(脚本会打印 `patch already applied`)或 `--rev <sha>`。
- **Hexagon 实验分支**同样规范化到 `feature/hexagon-v75`(**15 提交**,51 文件,`+3021/−882`):已可 bisect(`attention_hmx.cc` 与 master 相同)、CI `check-format` 通过、无命名空间级非 POD 对象;功能提交里"会执行"的探针自测已删,只留写 `g_mmq4_dbg` 数组的快照。原先一个提交里混着"反量化修复 + 新 kernel 与路由 + 诊断"三件事,已拆成三个(`e310856` 反量化与 v75 decode GEMV / `4f4783a` m1-rows 预填路由 / `579c092` 探针数组),将来 rebase 冲突可按件定位。旧 `hexagon-wip-20261022` 与拆分前的 13 提交(`backup/series-before-split`)保留作对照。
- **等价性验证(2026-10-22,真机 64a4bad0)**:分支重建的三件套 strip 后与随包库等价 —— `libMNN.so`/`libMNN_Vulkan.so` 除 `.note.gnu.build-id` 完全相同,`libMNN_CL.so` 只少 816B(删掉的死实例回调)。隔离目录 A/B(`/data/local/tmp/ab_old|ab_new`,各自带模型副本、每次运行前删缓存)GPU `-b 3 -T -u 1` 与 CPU `-b 0` 输出 md5 **完全相同**(`6d48b817…` / `6013dd27…`),耗时 36.3 vs 36.8s / 40.4 vs 40.3s,`TUNE_PROGRESS` 均 49 行,显存 928.66MB / 192.73MB 一致;空库负向对照 rc=1。**因此本轮不递增 versionCode、不出新 APK** —— 唯一二进制差异是删掉一个无人调用的死函数,不值得让已装用户重写 ~300MB(与"只删 assets 不递增"同一判据)。
- 脚本用法:`--src DIR`(默认 `$HOME/MNN-master`;脏树默认拒绝,需 `--allow-dirty`)、`--rev SHA`(忽略本地树,从 HTTPS codeload 下 pristine 源码;本机 git 协议被拦)、`--out DIR`、`--jobs N`、`--install`(strip 后装进 `3rdparty/mnn_android/arm64-v8a/` 并刷新 `include/MNN`)、`--clean`。NDK 默认自动取 SDK 下最新的 `ndk/*`(2026-10-22 起;此前硬编码 `29.0.14206865`,该版本被删后脚本直接报错),也可用 `NDK=/path/to/ndk` 覆盖;`--out` 传相对路径也会被转成绝对路径(此前会让 install 阶段静默失败)。任何模式下都先复制到 `.dl-tmp/mnn-build-src` 再打补丁,**绝不改源码树**。
- 4 项仍需的补丁:① 算子调优进度 `setGpuTuneProgressCallback/Total` + `fireGpuTuneProgress`(OpenCL 与 Vulkan 都接,**唯一编译期依赖**);② `SessionInfoCode::MEMORY_LIVE=6/PEAK=7` 进程级显存(`source/core/ProcessMemory.*` + OpenCL 各池注册,池活存复用上游 `residentSize()`);③ `GeometryCrop` 负 pad 裁剪不得走 `makeFullRef`;④ 桌面 Linux 构建去掉 `-D__STRICT_ANSI__`(本机 GCC16 上缺此项直接编译失败)。上游至今没有 ①② 的 API,补丁仍必需。
- 上游已吸收、无需再打:动态池显存计入 `getSessionInfo(MEMORY)`(#4784)、OpenCL int32 Reduction/不支持形状回退(#4695)、Winograd 缓冲上限(#4783)、调优容错与有符号代价(#fe15068b6)、9 处算子内存安全(#4384)。
- 验证手法(可复用):`GeometryCrop` 用**正负对照** —— 打补丁的主线库 `PAD_TEST: PASS`,把该 hunk 回退后同用例段错误 rc=139(证明用例非空);主机 CPU 推理校验和与 3.6.1 fork 桌面库逐位一致;`MEMORY_LIVE/PEAK` 在 CPU 后端返回 0.0(只注册 OpenCL 池,语义正确不报错);`libMNN.so` 导出 `MNNRegisterPool/MNNProcessLiveSize/MNNProcessPeakSize/fireGpuTuneProgress/setGpuTuneProgressCallback`,CL/Vulkan 以未定义符号引用(跨 .so 解析成立)。
- 同步到远程最新对 SR 推理 **≈0 收益**(当时落后 14 个提交,只有 2 个 Vulkan 修复相关,OpenCL/geometry 零改动);真正收益来自「3.6.1 → 主线」这一步。
- **上游同步已做(2026-11-28)**:rebase 到 `73d5297b`(117 提交)、补丁增到 6 项,真机 A/B 零回归(md5 8d226b8a72 不变),详见「1.14.3」。

### 探测缓存 v5 与 `-A` 余量
- v3 的坑:缓存存的是**已扣余量的最终 tile**,命中时新 `-A` 被静默忽略(GUI 余量开关形同虚设)。
- v4 格式 `v4 <maxSafe> <adaptiveMargin> <rung,...>`:读取时按当前 `-A` **现算** —— 生效 tile = 完整已验证集合中 ≤(maxSafe − 余量档×64) 的最大 rung;余量档取 `-A N`(N≥0)或缓存里的自适应档(`-A` 缺省)。改余量立即生效、零重探。
- **v5 格式** `v5 <maxSafe> <margin> <rung:单块ms,...>`(未知记 -1)。v4 仍可读(无耗时 → 退回「最大安全档」= 旧行为),一次真实运行后自动升级 v5;v1/v2/v3 一律重探。
- `safeRungs_` 仍裁剪到 ≤生效 tile(切块 snap 不得越界);未裁剪的完整表只进缓存负载。自适应档尽量在探测时免费算出;固定档不做昂贵的进程内兜底,记 -1,此后请求自适应则重探。
- `-A` 的「档」= **每档 64px,不是 rung 表位置**,故稀疏表有空洞时 `-A 1` 与 `-A 2` 可能同值(与探测期算法一致)。`-A` 是**硬上限**:只允许在 ≤(maxSafe − N×64) 的已验证档内选形状。
- 真机验证(x4.mnn):`-A 1/2/3` → 384/384/256;cap256 下 `-A 0/1/2/3` → 256/128/128/64(adaptive→128);均无重探、缓存不被改写;adaptiveMargin=-1 或 rung 表损坏 → 重探重写。

### 回退崖:OpenCL image2d 准入上限(自动切块「越大越慢」的根因)
- 判据:`imageWidth = 特征图宽 × ceil(通道数/4) ≤ CL_DEVICE_IMAGE2D_MAX_WIDTH`(严格 `>`,分支在 `OpenCLBackend::onCreate` 的 `beyond cl_image creat size! fallback to cpu backend`),超限的**整个算子回退 CPU 后端**。Adreno 750 实测 `IMAGE2D_MAX_WIDTH = 16384`(启动打印 `cl image2d limit`;height 报 1073741824,限制只在 width)。
- 与通道数成正比:x4 大模型 `ceil(c/4)=16`,tile 256 → 1024×16 = 16384 **恰好通过**;320/384 → 20480/24576 越界回退。小模型通道少,2048×8 仍在上限内。
- 后果(1024², `-s 2`):大模型 256 = 18.9s / GPU 77%;384 = **103s / GPU 23%**(比纯 CPU 后端 35.6s 还慢 3 倍)。perf 佐证:384 时 90% CPU 时间在 libMNN.so 的 CPU 汇编(`MNNPackedMatMul`/Winograd),libMNN_CL.so ≈ 0。
- 判据:推理窗口内 `cpu/infer` 比值与**基准档位**比较(见「判据设备自适应」),不用固定阈值;本机 GPU 档 0.06~0.17、部分回退 0.587、完全回退 0.864。

### 形状成本阶梯:snapRung / 单块墙钟 / 设备状态
- 甜点区间与回退崖**可分离**:崖在 shape ≥ 288(本机大模型)造成 3~6 倍劣化,崖以下另有**非单调的形状成本阶梯**。
- `snapRung()` 把每块输入边长上取整到 64 倍数(有探针缓存时取 ≥ 该值的最小已验证 rung),故 `-t` 与实际形状可不同(实测 `-t72`/`-t136`→shape128、`-t160`→192、`-t224`→256)。**GUI 滑杆已强制 64 倍数**(`(v+32)/64*64`)、自动档 tilesize 恒为 rung,故该浪费只影响 CLI 手工传非 64 倍数。
- 单块墙钟(probe 逐档真推理时免费测得,`infer` 字段含 GPU 等待):shape 64/128/192/256 = 63/228/676/681ms(快状态,1024² 输入),慢状态 223/939/1146ms。**192 是严格劣势点**(耗时≈256 而块数更多)。
- 总耗时 = `块数(shape) × 单块耗时(shape)`,`块数 = ceil(W/(shape−2p))²`。1024²:64=44.8 / 128=24.2 / 192=34.2 / 256=18.2s(快)→ 最大安全档最优;**慢状态翻转**:128=26.0 / 192=48.1 / 256=30.4s → 128 最优(热/频率对大形状影响更大,256 涨 68%)。同状态重复性 ±0.5%,跨状态漂移最高 ~1.7 倍;**跨会话同参数输出 md5 完全一致**(确定性不受频率影响)。
- 小图另有点:300² 时 128 需 3×3=9 块(2.1s),192/256 各 2×2=4 块(2.7s)→ 128 更快。即「最大安全档」不是全局最优,只是**后悔值较小**的稳健选择(快状态选 128 亏 33%、慢状态选 256 亏 17%)。
- `[profile]` 的 `gpu=` 才是真推理耗时(`runSession` 异步提交,GPU 完成等待发生在读回输出张量,即 `TensorToCvMat` 含 D2H);`post` 是纯 CPU 后处理。**旧的 `post` 把 GPU 等待算进去了,勿当纯后处理读。**

### 动态切块:吞吐感知形状选择 + v5
- 机制(零额外探测成本):① 探针每档通过时从时序文件读该档单块墙钟(与生产同窗口 = `copyFromHostTensor + runSession + 读回`)→ `rungInferMs_`;② 持久化进 v5;③ `process()` 对 `safeRungs_` 中 ≤tilesize 且有实测耗时的档算 `块数(shape) × 单块耗时(shape)` 取 **argmin**(块数与真实网格同一算法,外侧上下文可降级 → 单块);④ **网格按所选形状算**(修掉旧代码「块数按未 snap 的 tilesize、形状按 snapRung」的不一致:旧 `-t96` 225 块@shape128 → 现 676 块@shape64,53.2s→43.3s);⑤ 每次 `-a` 运行结束用本次实测每形状单块耗时回写(≥8 块才采纳,避免 JIT/启动噪声),**只取最优值**。
- 关键真机数据(大模型 x4 + `-s 2`;日志 `shape pick:` 打印每档 块数×单块=预计总时):probe 64/128/192/256 = 62/230/675/680ms,生产 256 档 gpu=16.83s/25 块 = 673ms(差 1%);1024² 选 256(25×680=17.0s)且**输出 md5 不变**(`c101bdca…`),缓存命中同选同 md5、零重探;**300² 自动改选 128**(9×230=2.1s vs 4×680=2.7s,−23%),输出与 `-t128 -B0` 逐字节一致(`67be46a3…`);小模型 + 300² 选 128(0.6s)而非最大安全档 1024(2.9s),1024² 仍选 1024;CLI `-t300` → shape 256/25 块 25.4s(旧:snap 到 320 → 回退 ~61s)。
- 缓存实例:`v5 256 0 64:62,128:230,192:675,256:680`(大模型)、`v5 1024 0 64:16,128:66,256:175,512:1145,768:1633,1024:2886`(小模型)。
- 已知边界:每档耗时是「快照」,漂移最高 ~1.7 倍;自校正只更新**实际用到**的档,状态突变后可能有一次选择偏差(下次运行即纠正);探针 `infer` 含一次性 JIT(大形状可忽略;小形状偏大,小模型 shape128 probe 66ms vs 生产 31ms);探针跳档(水位低)会漏测某些档 → 不在候选集(安全优先, 不猜代价)。

### 混合切块:同一会话大小块组合
- 结构:`process()` 枚举两方案按实测代价取 argmin —— **A 均匀网格**(1-D 均分 n 段,形状 = snap(max(段长)+2p));**B 大小块混排**(主区 `floor(W/(s1−2p))` 个满容量大块,形状 s1;右侧/下侧余带按 s2 容量均分,形状 ≤ s2)。矩形表按 4 侧上下文生成(图像外侧可降级 `pxe/pye`,接缝侧恒 `p`),与旧「按行列索引判断邻居」等价(现按坐标判断)。
- 为什么省:形状必须 64 倍数,每块计算量由 shape² 决定而内容区最多 (shape−2p)²;均匀网格 colW=W/nx 常明显小于 shape−2p(1024²/t=256 时 205 vs 232),容量被浪费;混排把余量交给小块。
- 实测(1024², `-s 2`,交替两轮):

| 方案 | 块数 | 单块墙钟 | 总 gpu |
|---|---|---|---|
| 均匀 256 | 25 | 1154ms | 28.7s |
| 混排 256+128 | 16+19 | 1155/386ms | **25.5s(−11%)** |

  快状态 16.2 vs 18.4s(−12%);主机侧同模型扫描 512²~1200² 增益 10~16%,1500²/2048² 为 0%(余量已接近满块),4000² ~3% —— 只在更便宜时才用,无回归。
- **关键 bug(已修)**:首 tile 前 `refreshSession()` 会预 resize 到 `groups.begin()`(**最小**形状);改「大形状优先」后与实际首组不一致,首组多吃一次 resize → 会话进「慢窗」,同 shape 单块 674ms → 778~1509ms(+15%~+124%)。修法:预 resize 指向「实际先处理」的那一组(506² 双形状 vs 512² 单形状:783 vs 674ms → 修复后 674 vs 671ms)。
- 形状分桶处理顺序为**大形状优先**(`MNN_SR_ASC=1` 可回升序做对照)。
- 正确性:主机侧穷举 W∈[64,1200) × 多种 p/s 组合验证矩形表**恰好覆盖、无重叠、不越界**;真机 1024² 混排 vs 均匀(`-B0`)PSNR **50.32dB**、maxdiff 40、diff>40 像素 0、零 8×8 黑块、std 一致(77.07/77.06);两次运行 md5 相同(混排 `-B0` `4c24fe70…`、blend `bfa069ac…`),均匀路径 md5 与改动前一致(`7f5ccbc0…`)。
- 边界:实测 `-A1` → mixed(192+64)、`-A2` → uniform(128)。

### 缓存自校正:只取最优值(单调取小, 永不上调)
- 背景:同一配置两次运行总耗时差 47%(26.0 vs 38.1s),单块在 674/1155ms 间跳变。旧实现「实测值直接覆盖」(及后来的 ±25% 限幅)会把**慢状态**测量写进缓存 → 抬高代价模型 → 选择下调到小档(实测一次写入 `256:1306` 后后续全选 128)。
- 规则:**缓存每档耗时 = 历来实测最小值**,只在测得**更小**才改写(死区 2%;同状态重复性 ±0.5%)。两个写入点都遵守:① 生产自校正(process 末尾,≥8 块才采纳);② 探测梯子记录(缓存被拒但已解析出的旧 v5 代价留作下界,更小则保留,日志 `(keep cached best)`)。
- 效果:选择只向更优档移动,单次坏测量被忽略;首跑 JIT 偏大值自然被丢弃(小模型 128:37→34ms、大模型 128:227→218ms)。
- 代价:缓存记「历来最快」而非「当下」;设备**长期**变慢会偏向大档(慢状态 256=30.4s vs 128=26.0s,约 17% 损失)→ 需删 `<model>.tile<tag>` 或 GUI 清空缓存重探。
- 残留边界:被高估的档若**从未被选中**就永不重测(实测手写 `256:1500` 后稳定在 uniform(128)、两次运行都不改写);该高估代码已无法产生,只可能来自旧缓存 → 删缓存重探。
- 诊断:`[shapecost] <shape>: <n> tiles, <ms>/tile (model <ms>)`(括号内是本次实际用的历史最优);慢于最优 ≥5% 打 `shape cost: <s> <ms>ms/tile measured, keep <ms>ms best (<x>xx, slower)`;刷新更优打 `shape cost: <s> <old>ms -> <new>ms/tile (n tiles, new best)`。
- 真机验收(1024², `-a -B0`):慢测量 `256:680` 实测 679 → 保持 680(不上调);更优 224 → `128:224`(new best);探针保留最优(手写 `64:50,256:680` + margin -1)→ 重探并打 `(keep cached best)`,192/256 各降 8ms;v4 兼容(`v4 256 0 64,128,192,256`)→ 选 `uniform(nocost)` 25 块,md5 与 uniform256 一致并升 v5;删缓存全量重探 → mixed(256+128) 35 块,两次 md5 均 `4c24fe70…`,第二次零改写。

### 判据设备自适应:基准档位
- 旧判据硬编码 `cpu/infer ≥ 0.4`,而该比值 ≈ GPU 固有开销 + 回退算子占比(本机大模型 0.065~0.11、小模型 0.065~0.155),固定阈值在别的设备必然偏松(误选回退档)或偏紧(误判 GPU 档)。
- 新判据:**基准** = 梯子上 `infer ≥ 300ms`(比值可信)的档里**最小**的可信比值(取最小而非首个采样,可对「第一档就轻微回退」自纠正);判定余量 `margin = max(0.20, 0.75×基准)`(绝对下限防噪声,相对项让慢设备跟着抬高)。某档 `ratio ≥ 基准 + margin` → 判算子回退 CPU,停在前一档。
- 兜底:基准未建立(首个可信档)而 `ratio ≥ 0.5` → 直接停在该档且不把它当基准(否则判据被抬高、后续漏判)。`infer < 300ms` 的档不参与基准采样。
- 判定位置从子进程移到**父进程**(基准要在更小的已通过档上先测出);子进程退出码回到 0=可用 / 1=失败(不再有 2),父进程从时序文件读每档 cpu/infer。
- 实测分离度:大模型基准 0.083/0.096 → 回退档 0.597/0.619/0.864;小模型基准 0.062/0.082 → 最大 GPU 档 0.111/0.155 仍全通过。验收:大模型探测 9.8s、停 320(ratio 0.619 vs base 0.096)、选 tile 256;小模型 7.6s 选 1024;两模型输出与固定档参照 md5 相同。
- **附带修复(重要)**:时序/水位回传文件原硬编码 `/tmp/mnnsr-probe-water-XXXXXX`,但 Android **app uid 对 `/tmp` 只有 x 无 w**(`run-as` 验证 Permission denied),而 GUI 以 app uid 跑 CLI → 回传静默失败,回退判定与自适应余量**双双失效**(adb shell 下可写,故此前真机验收从未暴露)。现按 **模型同目录 → 工作目录 → `$TMPDIR` → `/tmp`** 依次尝试(GUI 的 cwd 是可写 cacheDir/realsr),全部失败才告警降级。

### 探测梯子:自底向上 + 回退即停
- 旧设计自顶向下先测最贵档:大模型 182s 里只有 45s 花在通过项。
- 新设计:逐档**升序**真推理,某档失败或判回退即停,上一档即最大可用档;下一档跨度按水位自适应(水位 ≤ maxAlloc/2 时跳档,上限 256;`64→128` 恒 64 步)。停止条件成立:回退与显存峰值随 tile 单调。
- 代价:失去「自顶向下对空洞免疫」(448-fail/512-ok 时升序停在空洞选更小档),但空洞只在接近显存上限处出现,那里本就被回退/余量排除。
- **仍保留逐档真实推理**(执行期分配失败/坏核只有真推理能暴露,见「勿重试」)。验收:大模型 182s → 9.8s,停 320、选 256;小模型 10.1→9.1s(仍 1024);自动档输出与固定 256 md5 相同。
- 水位解析改为**锚点宽松解析**(只认 `step <n>` 与 `water live/peak`);原固定 sscanf 因时序行新增 `cpu` 字段就静默失配 → 水位取不到 → 自适应余量退回昂贵重跑(约 +125s)。
- 诊断:启动打印 `cl image2d limit`;`process tiles` 后打印每种推理形状的块数。
- 未复现:用户报告的「运行期显存报错」在固定 384 跑 9 块时未复现(0 条 CL ERROR);若再出现需给模型/tile/图大小/是否开调优。

### 其它实测结论(`-l 1` / `.cache.cl` / CL 错误不传播)
- `-l 1` 把下一块 `convertTile` 与当前推理重叠,收益上限 = `load` 占比;实测大模型 `load` 0.002~0.173s vs 总耗时 2.5~45s → **≤0.4%**,小模型同量级,有时更慢(小模型 64 档 +12%,预取线程抢核)。结论:保持可选,不建议默认。
- `cpu/infer` 是「症状代理」(需基准档位,兼容官方 MNN);fork 里的直接 OpenCL 回退计数是「精确信号」,但只覆盖 image2d 一种原因,且 `OPENCL_FALLBACK_LOG` 未编入当前 `libMNN_CL.so`(strings 为空)。两者互补,不互斥。
- `.cache.cl` 跨进程**确实生效**(暖跑无 `Load Cache file error`):首触 rung 的 resize 冷 2047/1832/1919ms → 暖 971/1096/1078ms(≈减半),同进程二次 resize 恒 ~40ms;探测总耗时 12.74/9.75/12.33s(冷/暖/再冷),infer 合计恒 ~6.2s。结论:探测主体是真实推理,缓存只省 JIT 那一小半,无需改架构。`setCacheFile` 在缓存文件不存在时打印 `Load Cache file error.`(stock,仅日志噪声)。
- CL ERROR -38/-52 根因是显存:Adreno 750 `CL_DEVICE_MAX_MEM_ALLOC_SIZE = 1024MB`(总量 5.7GB 充足);`load()` 按 tilesize² 预分配 → `process()` 换「有效区+2p」形状 → resize 期新旧分配并存 → 撞破单次上限。与调优无关(t=512 单形状、无 `-T` 也炸),`Session_Memory_Collect` 拦不住(回收在 resize 之后)。
- **MNN OpenCL 的 CL 错误不传播**(`MNN_CHECK_CL_SUCCESS` 只打印,`runSession` 恒 NO_ERROR,坏图静默落盘)→ 验收必须查输出像素统计(std/max/黑块),CL 错误数不是充分条件。

### 缩小插值 `-I`(0=AREA 默认 / 1=LANCZOS4 / 2=CUBIC)
- 仅 `interp_scale < 1`(模型倍率 > 目标倍率)生效;放大恒用 CUBIC。默认路径输出与改动前 md5 逐字节一致(`7f5ccbc0…`),零回归。
- 耗时(大模型 x4 + `-s 2`,tile 256,1024²):AREA 18.05 / LANCZOS4 18.32 / CUBIC 18.12s → Lanczos 只贵 1.2%(重采样 ~17ms/块,推理是瓶颈)。
- 画质(2048² 输出):拉普拉斯方差 AREA 739 / LANCZOS4 1041(+41%)/ CUBIC 1037;平均梯度 18.43/18.84/19.03;过冲像素%(T=4)0.074/0.263/0.209;最大过冲 14.4/22.3/21.8。
- **关键事实:OpenCV `resize` 缩小不展宽核**(numpy 复刻对比真机:LANCZOS4 非展宽 54.2dB vs 展宽 37.1dB;CUBIC 77.7 vs 38.4dB;AREA 57.2dB)—— 8 抽头 Lanczos 被当**重建**核用于**抽取**。白噪折叠能量(2 倍抽取):AREA 22.2% / CUBIC 40.9% / LANCZOS4 66.9%(正确展宽只需 2~4%);Lanczos 的「锐」一半来自通带更平(H(.125)=0.994 vs AREA 0.924),一半来自 Nyquist 以上能量折回(H(.375)=0.901),细密纹理易摩尔纹/拉链。
- 结论:**默认保持 AREA**(精确 2×2 面积平均,混叠最小),LANCZOS4 作「想要更锐」的可选档;「又锐又无混叠」需自定义展宽核(支持域 8),OpenCV 不提供,当前不做。
- 真机:`-I 1` 在 tile 128/192/256 下 PSNR 47.7~48.8dB(差异只在模型上下文/接缝,与 blend 量级一致)→ 逐块重采样相位正确、无错位。

### GUI↔CLI 契约
- `COMMAND_0`(预设命令)与 `style_array`(标签)**必须等长**。`StyleArrayConsistencyTest`(4 例)直接读源码用真实两数组构造 `CommandListManager`,校验 ① 等长;② `-m` 文件名内嵌倍率 == `-s` 时标签不得带 `(downsample)`;③ real-esrgan x2/x3/x4 指向正确模型;④ 走完 `expandMnnsrDownsampleVariants` 后 real-esrgan 倍率集恰为 {x2,x3,x4} 且 x2 无参数维度(反向验证:标签改回 `(downsample)` 后 2/4 失败)。
- 参数注入统一入口 `CommandParams.buildMnnsrCommand`(单图运行与基准测试共用,避免历史上 `-p/-P` 分叉):`-b <backend>`、`-d 0`(仅 decensor)、`-t <maxTileSize>`(>0)、`-l <loadOpt>`、`-T` + `-u 1`(tuneMode 1=NORMAL)/ `-T`(tuneMode 2=WIDE;`mnnBackend==7` 即 Vulkan 时整段跳过)、`-a`(autoTile)、`-A N`(仅 autoTile 且 margin≥0;-1 自适应不注入)、`-I n`(仅 1..2)、`-B 0`(仅显式硬拼;1 为 CLI 默认不注入)。**自定义参数优先**:`hasFlag` 左边认串首/空白、右边认空白/串尾/`=`/**紧跟取值**(`-t128`、`-b3` 也算已写;旧正则 `\s$flag(\s|$)` 只认空格分隔,粘连写法会被再追加一个同名 flag,getopt 后者胜出 → 用户设置被静默丢弃),命令里已有的 flag 一律不覆盖、不剥离。非 mnnsr:`-t` + `-g -1`(useCPU);Anime4k:`-p cpu/opencl` 跟随 useCPU。
- `extraCommand`(自定义命令)标签与命令**成对写入**(历史上只写标签 → 命令静默失效)。
- 隐藏程序过滤:命令与标签必须**同源过滤**并按 `rebuildCommandList()` 重建(否则下标错位)。
- 资产:`AssetsCopyer` 对**不存在**的文件无条件拷贝(`writeFile` 只在 `file.exists()` 且 skipExistFile 时跳过),故升级能拿到新模型;369MB 资产异步释放 + `assetsReady` 门禁(未就绪不得运行)。
- 多选导出:`ACTION_GET_CONTENT + EXTRA_ALLOW_MULTIPLE`;选 1 张走单图(`input.png`/`output.png` + 保存按钮存相册),多张复制进 `<cache>/input.png/` 由 `run20` 的 exportDir 整批导出到 `savePath`(空则回落 `galleryPath`=DCIM)。**单选时系统只回 `data` 无 `clipData`**,两种形态都要收(`handleSelectedImages` 分流)。多图文件名 `name2` 数组末尾追加 `原文件名-算法` / `原文件名-算法-时间`(不动既有下标);算法名由 `CommandParams.algorithmNameOf` 给出(`models-<名>/` 约定 → 否则 `extractModelName` 拼 `Classical-nearest`/`Anime4k-ACNet`/`Magick` → 兜底标签;只替换文件名非法字符,中文保留;取不到则不加后缀,避免尾部 `-`)。
- EXIF 摆正:仅 JPEG 需处理 —— **TIFF 已被 OpenCV 摆正,再解析会转两次**。

### GUI 结构:主页多选, 目录批处理页已移除
- 主页「选图」统一多选,替代目录批处理;删除 `MainActivityBatch.kt`、pager 第 2 页(底部栏与宽屏 rail 两处)、`CommandListManager` 的 `supportsDirectoryMode`/`getDirectorySupported*`(67 行死代码)、设置页「一次选择多张图片」开关与「处理目录使用的目录名」(`name3`)下拉、`SELECT_IMAGE` 请求码。
- 保留:`dirOutputFormat` + `R.array.dir_output_format`(设置标题改名 `multi_output_format`)、`name2`、`savePath`。
- 文案:中英各删约 30 条(`dir_*` 29 条 + `choose_mult_files`/`save_name3`/`name3` 数组,其中 7 条本已是死文案);`mnn_load_opt`/`max_tile_size`/`mnn_backend` 去掉括号说明。**关于页/日志的 `default_log`(约 5KB,含完整 CLI 说明)未动。**
- 验证:`assembleDebug` + `testDebugUnitTest` 通过;`resources.arsc` 里「目录批处理/处理目录/一次选择多张图片/处理目录使用的目录名」均 0 处,新标签(切块预加载/最大切块大小/MNN 后端/多图输出格式)各 1 处。

### GUI 细节:持久化 / 宽屏导航 / 未选图 / miuix 六项 / 小窗
- **选择持久化**:主页三个下拉原先只改内存 `selectCommand`,重启即丢。新增 `MainActivity.applySelectCommand(index)`(内存 + sp 同写;命名避开 `internal var selectCommand` 生成的 `setSelectCommand$app` JVM 签名冲突),主页三处与设置页「默认命令」统一走它;设置页加 `LaunchedEffect(selectCommand)` 同步本地显示(否则主页改完再进设置页显示旧值)。**Fork 去括号**:`RealSR放大图片 (Fork)` → `RealSR放大图片 Fork`(同 BigImage)。
- **宽屏侧栏选中无标识**(miuix 用法问题,非主题):`NavigationRailItem` 在 `state == null`(经典路径)时 tint 恒 `onSurfaceContainer`、字重恒 Medium,选中与未选中**完全同色**;必须给 `NavigationRail` 传 `state`(`rememberNavigationRailState`)进入可展开路径,`NavigationRailItemExpandable` 才给选中项画 `surfaceContainerHigh` 胶囊。展开阈值用 demo 的 `shouldExpandNavigationRail`(宽 ≥1200dp;本机 1143dp 为折叠态但胶囊已生效)。底部 `NavigationBar` 本就有选中态(全 alpha + Bold vs 0.4 alpha),未改。取证手法:`uiautomator dump` 里出现 `contentDesc="Expand navigation rail"` 节点即证明已走 `state != null` 的展开路径(该节点只由展开式 rail 渲染);胶囊是否只画在选中项用像素采样确认(选中 rgb 232 vs 未选中/底色 247)。
- **未选图仍能运行**:`inputFile` 非 Compose 状态、启动只删 input.png 而 `imagePath` 指向内置横幅图 → 空输入照跑。新增 `hasInput`(mutableStateOf)+ `refreshHasInput()`(单图看 input.png、多图看 input.png/ 目录非空),在 `saveInputImage()` 成功处与 `handleSelectedImages()` 后刷新;按钮 `enabled = !busy && hasInput`,并在 `runSelectedCommand()` 与 `runMenuCommand()`(只拦命令串含 input.png 的;基准测试自带图/重置缓存/看图不受影响)加同判据 + 文案 `select_image_first`。
- **miuix 六项**:① `BackHandler`(此前全应用 0 个):全屏预览优先退全屏 → 非首页 `animateScrollToPage(0)` → 首页才退出;② `AdaptiveTopAppBar`(宽屏 `SmallTopAppBar`/窄屏大标题 `TopAppBar`),**必须保留 `defaultWindowInsetsPadding`**(外层 Scaffold 是 `WindowInsets(0,0,0,0)`,顶部 inset 只能由标题栏处理;demo 宽屏传 false 是因为它的 Scaffold 已把 inset 交给页面);③ 三页挂 `VerticalScrollBar(rememberScrollBarAdapter(listState))`(`@file:OptIn(ExperimentalScrollBarApi::class)`);④ 三页 `Column+verticalScroll` → `LazyColumn` + `contentPadding`,每段 `item(key=...)`(条件项写 `if (cond) item(key=...) { ... }` —— item 自带收尾括号,多补一个 `}` 会报 `Unresolved reference` 且 `Modifier.align` 收到 ColumnScope);⑤ 联动设置项用 `AnimatedVisibility`(自动择优 ↔ 探测余量/最大切块大小);⑥ 标题栏分享/停止/更多用 `TooltipBox(text=...)`。
- **小窗/全屏切换后布局不跟随(已修)**:根因不是配置没更新(`mGlobalConfig` 正确),而是 Compose 的 `LocalWindowInfo.containerSize` 停在小窗值(只在配置派发到 Compose 视图时刷新,OEM 小窗路径没走到)→ 永久错,只能重启。修复:宽屏判定改用 `BoxWithConstraints` 的**真实测量约束**(`maxWidth/maxHeight`,阈值同 `shouldShowSplitPane`:≥840dp,或 ≥600dp 且纵横比 <1.2)。两个坑:① `BoxWithConstraintsScope` 的 maxWidth/maxHeight 在嵌套 lambda(Scaffold content/bottomBar)不能隐式访问(Kotlin `cannot be called in this context with an implicit receiver`)→ 在顶层取出 `containerWidth/containerHeight`(侧栏 `expandRail >= 1200dp` 同样提到顶层);② 删 `LocalWindowInfo`/`LocalDensity` import。验证:`wm size` 3000×2120→PAD、1000×1400/1100×1800→PHONE、reset→PAD 双向跟随。adb 触发不了 OPPO 小窗(`am task resize` 对 fullscreen 是 no-op、`am start --windowingMode 5` 被忽略、最近任务卡 ⋮ 点不到),该路径由用户手验。
- 全屏对比层改由**状态订阅**驱动重绘:绘制 lambda 读取 `bottomScale/bottomCenter`(读取即订阅),回调里的 `PointF` 必须**拷贝**再存(库会复用实例,直接赋值 Compose 认为没变),初值 0 = 未上报(本机未能复现「冻住」,属把实现细节换成契约的加固)。预览 `SubsamplingScaleImageView` 加 `onRelease = { recycle() }`。通知 id:结果通知改 2(与前台服务 1 冲突会顶掉「处理中」)。`UriUntils.queryAbsolutePath` 用 try-with-resources(原先成功返回时 Cursor 泄漏)。`values-zh` 补 `format` 数组(否则中文界面「保存格式」回退英文)。删死设置「输入命令」(`defaultCommand`:只写 sp、全仓库无读取方,与 `extraCommand` 重复)。`LabelEditorActivity` 用 `items(..., key = { it.model })`。
- 底部手势提示线:应用在亮/暗、横/竖屏都把整屏(含 42px 导航区)画成自己背景色,内容不与提示线重叠;全屏预览 `hide(systemBars())` 生效(底部 45px 纯黑)。用户确认属系统适配,不改。

### 原生 x2 Real-ESRGAN 入库 + 倍率档位盘点
- 现状:入库 ESRGAN 系里只有 v2-anime(x2+x4)与 SourceBook(x2)有原生小倍率;`models-Real-ESRGAN`(x4plus)的 x2 原由 `-s 2` 降采样得到(`real-esrgan-x2(downsample)`)。官方也只有 x2plus 一个非 x4 权重。
- 修复:补官方 `RealESRGAN_x2plus.pth`(67,061,725B,sha256 `49fafd45…`,与 OpenModelDB `2x-realesrgan-x2plus` 逐字节一致)→ `models-Real-ESRGAN/x2.mnn`(33,583,912B);`COMMAND_0` 第 2 条 `x4.mnn -s 2` → `x2.mnn -s 2`,style_array 第 2 条 `real-esrgan-x2(downsample)` → `real-esrgan-x2`。x3 无原生模型,仍由 x4 降采样。默认 `selectCommand=2` 因此从「x4 降采样到 x2」变成原生 x2(名义倍率不变、画质更好)。
- 转换工具链:`/home/bdy/mnn-convert/convert.py` + `/home/bdy/mnn-venv`(mnnconvert 3.6.1);参数与 Space 一致:**ONNX dynamic axes + MNN convert `--fp16`**(fp16 只减体积);产物 `RRDBNet scale=x2 channel=3`,opset 18。
- 数值:同一 256² 随机输入 vs PyTorch/spandrel → 1×3×512×512,**PSNR 59.84dB、maxdiff 0.0023**(fp16 量级)。真机:`in512.png -s 2` → 1024×1024、零 8×8 黑块、std 70.6(输入 71.5);与「x4 降采样到 2」的 mean|diff|=17.6。往返保真:x2plus PSNR 17.4dB/锐度 601 vs x4 降采样 18.2dB/1725 —— x2plus 偏软是模型性格(保真向),非转换问题。
- 端到端真机:`style_array` size=54 且 [2]=`real-esrgan-x2`;dex 含 `-m models-Real-ESRGAN/x2.mnn -s 2 -P 10`;资产释放后 cache 里 `x2.mnn` md5 与构建内资产一致(`57784c13…`),x4.mnn 因已存在被跳过;`uiautomator dump` 显示「当前选择模型 real-esrgan / 放大倍率 x2」且**无「其他参数」下拉**;真跑日志 `process tiles: 25 infer ... maxTile: 128`、`finish, use 16.687 second`。注:x2 模型内部特征图宽只有 2×tile,故探测在 shape 192 判回退(选 128)—— 同一判据在不同倍率下的正确表现,与 x4 停在 320/选 256 不冲突。
- 倍率盘点(OpenModelDB 671 个:x1 158 / x2 166 / x3 8 / x4 324 / x8 13 / x16 2;配套仓库 `tumuyan2/realsr-models`):本应用**无 x1 与 x8 档**。候选(均原生、需自行转换):x8 = `models-ESRGAN-8x_NMKD-Typescale_175k`、`models-ESRGAN-TGHQFace`、OpenModelDB 的 `8x-ESRGAN` 等 11 个 ESRGAN 系;x1 = `models-ESRGAN-MangaJPEGHQ-fp16`(去 JPEG 伪影)等 107 个 1x 系。**每个 mnn ≈33MB,全量入库会显著增大 APK**,本次只补 x2,其余按需。

### 审查修复批次 1–3(2026-10-18~19,详见 .review/FIXES-batch1/2/3.md)
- 审查明细见 `.review/`(REVIEW.md + frontend/backend/crosscut),去重后 P0=1、P1=18、P2≈27、P3≈19。
- 批次 1(数据正确性 + 崩溃):`runGroup` 失败传播(此前失败仍写半成品并 exit 0)/预取死锁;MNNSR+DCP 指针初值与 `load()` 返回值检查(坏模型 SIGSEGV → rc=255);`char modelpath[256]+sprintf` 改 `path_t`;`system("mkdir -p")` 改 `std::filesystem`;退出码契约(解码/写盘失败计 `g_failed_results`);FileProvider root + 分享兜底;资产 `.tmp+rename`;「重置缓存」只删探测/调优缓存。真机 A/B:注入 tile 失败时旧代码 exit 0 + 全黑图,新代码 exit 1 不写输出。
- 批次 2(GUI 生命周期 + 静默失效 + 构建):停止按钮杀整棵进程树(shell 自报 pid → /proc 收后代 → SIGKILL);任务令牌取代共享 `taskCancelled`;转屏不再删 input/output;369MB 资产异步释放 + `assetsReady` 门禁;隐藏程序下标错位(命令/标签同源过滤)+ `rebuildCommandList()`;`extraCommand` 成对写入;HEIF 4096 尺寸保护;`-I` GUI 入口;JPEG EXIF 摆正;`assets.cmake` 不再 `copy_directory` 整个构建目录(assets −38.4MB/687 文件);CI 触发修正 + 产物断言。
- 批次 3(健壮性/交互/工程化):`-P` 0..64 校验 + tile 几何防御;缓存 `ifstream+getline` + 原子写;`-a` 尊重显式 `-t`(`userTileCap`);探测 `waitpid` 超时;`runCommand` 补 cwd/退出码;`onError` 不再被 `onCompleted` 覆盖;基准测试可停止且不覆盖输入;`onNewIntent`;「保持屏幕常亮」生效;CI libc++ ABI 断言;proguard 死规则清理。versionCode 54→55。
- 真机关键数据:停止后 1s 内无 CLI 进程;转屏保留输入;隐藏程序后命令与显示一致;EXIF=6 的 480×640 JPEG 输出 1920×1440(旧 1440×1920),无 EXIF 图 md5 不变。

### 审查修复批次 4(2026-10-22)
- **CPU 后端 `-a` 改进程内**(mnnsr.cpp):fork 出的探测子进程在 CPU 后端会卡死(继承 MNN CPU 线程池),批次 3 只能靠 60s 超时白等。现按「会话实际解析出的后端」二分:GPU 保持 fork 隔离(已验收的安全边界,逐字未改),CPU 直接进程内 `runRung`。配套三点必须一起改:① `cpu/infer` 回退判据**只对 GPU 生效**(CPU 上该比值 ≈ 线程数,实测 7.06,第一档就误判 → `no rung usable`);② CPU 余量恒 0(LIVE/PEAK 恒 0,余量语义无对象,省掉一次进程内重跑);③ CPU 探测 20s 预算(`kCpuProbeBudgetMs`,按上一档墙钟 × r² 外推;跑满 64..1024 要 16 分钟)。
- 真机 A/B(同一命令 `-b 0 -s 4 -P 10 -a -i in.jpg`):批次 3 `shape 64 TIMEOUT after 60.0s` → give up,回落 `-t` 256、无 rung 表、**106.1s**;批次 4 64/128/192/256 全 ok **16.46s**,`use tile 256` + 代价表 → 选 **shape 192**(12 块)、**52.2s(−51%)**。缓存 `v5 256 0 64:388,128:1395,192:2698,256:5483`;`-a` 输出 md5 == `-t 192`(逐字节);`-t 128` 仍 `6013dd27…`;GPU `-b 3 -a -t 256` 的 rung/水位/margin/最终 tile 与批次 3 逐行一致。
- **随包 ncnn 运行时与链接期对齐**:assets 的 `libncnn.so` 曾是 ncnn 1.0.20250503(10,223,936B),而二进制实际链接 3rdparty 的 1.0.20260526(9,968,704B)—— APK 一直在跑一年前的 ncnn(没炸只因 5 个二进制所需符号两库都齐,54/54)。修复:新增 `RealSR-NCNN-Android-CLI/CMake/sync-runtime-libs.cmake`(同步 `libncnn.so`/`libc++_shared.so`;`-DCHECK=ON` 只检查漂移),挂到 `assets.cmake` 的 POST_BUILD,以后构建 ncnn 模块自动把**本次链接的**库同步进 assets;`libomp.so` 刻意不同步(只有预编译 magick 需要,仓库无权威来源,只告警)。真机 A/B(4 后端 × CPU/GPU,`LD_LIBRARY_PATH` 切库 + 空库负向对照):`resize` 与 `srmd-gpu` 逐字节相同;`realsr` 52.31/55.85dB、`realcugan` 93.29/61.92dB(maxdiff ≤15/255),均小于同一库内 CPU↔GPU 差异(realsr 50.4dB、realcugan 7.05dB)→ 无质量回归。**副作用**:realsr/realcugan 输出 md5 会变(像素级,PSNR ≥52dB);srmd/resize 不变。
- 版本:versionCode 55 → **56**(assets 的 `libncnn.so` 变了,不递增则已装用户拿不到新库);真机覆盖安装后启动刷新 65 个 assets、无 ANR。CI 的 `NCNN_URL` 从 `ncnn-20250503` 更新到 `ncnn-20260526`。
- SRMD 的 `-g -1` 曾改为明确报错(`load()` 无条件建 Vulkan Pipeline,`-g -1` 实测 SIGSEGV);versionCode 56→**57**。**该模块已于同日整体删除(见下),仅作历史记录。** 仍未覆盖:全屏对比层「缓慢 pinch 缩放」(adb 注入不了双指)。

### 死代码清理(dead code/死代码,2026-10-22)
- **删 `Resize-CLI/`**:旧 demo 副本,长期构建不了(CMake 4.x 拒 3.4.1、缺 libwebp、`stbi_write_jpg` 参数量不符),功能已由 Resize 覆盖。
- **删 `Waifu2x` 模块 + 资产**:GUI 从未接入(无预设/无隐藏项/`buildExtraCommands` 不生成),5.3MB 白躺;模型仍可走 MNN-SR 的 `.mnn`。连带 settings.gradle、构建脚本、README 与 assets 树。
- **删 `RealSR/`(10 文件)、`SRMD/`(18 文件) + `realsr-ncnn`(5,366,104B)、`srmd-ncnn`(5,428,312B)**:`COMMAND_0` 从无这两个预设,assets 也无 `models-RealSR`/`models-SRMD`(无模型可用),而「自定义模型目录」只认 `.mnn` 并只生成 `mnnsr-ncnn` → 应用内**完全不可达**(推翻第一轮「仍出现在隐藏程序里」的保留判断)。GUI 同步删 `PROGRAM_REALSR`/`PROGRAM_SRMD`/`ALL_PROGRAMS`、两个隐藏程序开关(`hide_realsr`/`hide_srmd`)、`run20` 与 `injectParams` 的正则分支、「srmd 不注入 `-g -1`」特例;`verifyBundledAssets` 与 CI 必需清单同步;删 4 个构建/测试脚本并改 `test-all.{sh,bat}`。
- GUI 死代码:15 条无引用字符串、`name3`/`previewHeight` 只写不读字段、`CommandListManager.genCmdFromModel()`、`CommandBuilder.buildArray()`、`Theme.kt` 的 `isInDarkTheme/KeyColors/keyColorFor`、未引用 drawable。**`command_warn` 没删**(「添加命令」框原样交给 sh 执行,风险提示显示在该框下方)。
- 结果:release APK 268,390,810B → **264,247,822B**(解压后 −10.8MB);单测 20/20;`assembleRelease` 通过;真机覆盖安装 `base.apk` md5 与本地一致;隐藏程序只剩 5 项(realcugan/mnnsr/resize/magick/anime4k),主页模型下拉 8 项不变,跑 real-esrgan x2 exit 0。
- **versionCode 仍为 57**:本轮只从 assets 删除、不新增需释放的文件,递增只会让已装用户白重写 300MB;已装用户 cache 里残留的旧二进制无害(无人调用)。
- 当前 CLI 模块:`MNN-SR`(mnnsr-ncnn,唯一走 MNN 的后端)、`RealCUGAN`、`Resize`、`Anime4k`;随包二进制另有预编译 `magick`。本地顺手清理 `.dl-tmp/build-RealSR`、`build-SRMD`、`build-srmd-b5`(共 95MB)。

### 调优档位 `-T`/`-u`(2026-09-13 真机实测,`-u 1`=NORMAL 已落地)
- WIDE 118.1s vs NORMAL 18.8s(load 阶段单形状调优,快 6.3 倍);稳态热跑 16.4s vs 17.9s(NORMAL 慢 ~9%);输出 4096² 逐像素完全一致(max diff=0)。
- 冷跑时调优与图片处理交错(process 遇新形状继续调优,`TUNE_PROGRESS` 与 tile 百分比/ETA 交替,ETA 锯齿)—— 对比结论只看稳态。
- `-u` 现有三档:`0`=WIDE(CLI 缺省)/ `1`=NORMAL / `2`=FAST;GUI 通过 `-T [-u N]` 注入(默认 FAST,见「1.14.2」)。

### 勿重试:两次探测提速方案均被真机证伪
- 方案A「候选轮只查 `RESIZE_STATUS`、赢家才推理」:status 全过但执行期失败不可见(768 误判可用,实跑 73 次 CL 错误、输出全黑),且降档循环多次大尺寸推理更慢(234s vs 完整验证 51s)。
- 方案B「`runSession` 返回后扫描 stderr 管道的提交期 CL ERROR(fail-fast)」:t=64(一直可用)误判 fail → 放弃回落 t=512 → 73 次 CL 错误 + 段错误 + 残留进程(子进程读自己的 stderr 与父进程排空竞争,语义不可靠)。
- 终局(已验收):错误直接注册为**退出码** —— 分配失败/推理返回错误/输出统计异常(全零、NaN)任一命中即 `_exit(1)`,父进程只看 `waitpid`,无管道、无日志解析。probe5:39.8s、probed=384、零 CL 错误、std=75.45 零黑块。
- 探测耗时结构:大尺寸 fail 候选(576/448)的完整推理是必要成本。验收测试图已从 2048² 换成 `t1024.png`(1024²)。

### 已落地并真机验收的补丁(均已提交)
1. 健壮性:`runSession`/`copyFromHostTensor` 返回值检查、失败中止并打印 tile 坐标、失败不写 cache/`.tuned`、`dcp.cpp` 同样检查、`main.cpp` 失败时 `outimage.release()` 走既有 save 路径、`process` 入口重置 `cancelFlag_`(防 `-l 1` 预取死锁)。
2. 边界:`512` 图 + `t=512` 不再切 2×2 —— 外侧上下文 `pxe/pye` 可降级(只影响边缘画质),接缝上下文 `p` 不可减(拼接正确性),PSNR 验证通过。
3. fork 隔离探测:`-a` 每候选 fork 子进程、父进程按退出码判定(OpenCL 分配失败会崩在驱动内部,进程内无法捕获,连 tombstone 都没有)。
4. 两步分配模拟:探测内先 resize T²(模拟 load)再 resize T−64(模拟 process 换形状)捕捉峰值叠加 —— 单形状会误报 704 可用,两步后探得 384。
5. 余量 `-A`:默认 -1=自适应(实测水位/单次分配上限 ≥0.9 才扣 1 档);N≥0 固定扣 N 档(每档 64px,取 ≤maxSafe−N×64 的最大已验证 rung);极端场景加大档数换稳健性。
6. 加载期 `loadTile=64` 占位尝试已撤销(flops 2.84T→23.44G,session 被钉死在占位形状,输出全黑)。
- 验收(大模型 x4,骁龙 8 Gen3):冷探测 probed 384 → use 320(margin 1),43.1s,零 CL 错误;输出 8192² std=76.67、零 8×8 黑块、与 t=256 多块参照 PSNR 48.41dB;热跑读缓存(`probe: tile 320 (cached)`)。

### 待办(未做)
1. 上游遗留:`MNN_CHECK_CL_SUCCESS` 错误传播(fork 内改宏 + `getLastClError()`);MNN 侧 tune progress total 语义(`OpenCLBackend.cpp:752` 的 `<0` 保护使 done/total 恒等,GUI 调优进度条从第二形状起恒 100%)。
2. 调优通用化(讨论过未实施):`TUNING_NONE` 处理 + 预调优形状阶梯(NONE 走 `exactMatch`,不会误用近邻 LWS;`localWSTune` 近邻无距离阈值且不校验合法性)。
3. Windows 分支:`main.cpp` 的 `_WIN32` getopt 串缺 `a/A/T/P/l/B/R/r/I/u`(仅 POSIX 分支完整);Android/GUI 不受影响。
4. `-A` 下拉(「探测余量」)尚未真机目视验证(本机无 OCR,Compose 不暴露语义,只能靠单测 + 人工确认)。
5. Vulkan 下自动切块**本就不可用**(既有缺陷):`-b 7 -a` 实测每档都 fail(旧二进制八档全 fail),最终回落 `-t`;新梯子第一档即停(5s vs 走满八档)。已排除内存模式位(去掉 `MNN_GPU_MEMORY_IMAGE` 仍 fail),疑与 fork + Vulkan 驱动交互有关,待查。
6. 动态切块遗留:探针跳档会漏测部分档(候选集不全);v4 旧缓存的未测档耗时保持未知;**未被选中的档拿不到新代价**(旧缓存高估无法自愈,需删缓存重探;若要自动化,可对「从未被选中的最大档」做一次廉价单块校准 —— 必须放在所有 tile 处理完之后,否则会改变首窗包络/输出 md5)。
7. 待真机:上游 OpenCL 调优改动后,自动切块/探测的形状代价是否漂移需 Adreno A/B。
8. ~~GUI「内存峰值」实为 GUI 进程 PSS 增量~~ **已修(1.14.3)**:CLI 打印 `[memory] gpu live/peak`,GUI 解析该行。仍待做的是让 CPU 后端也有值(现在只注册 OpenCL 池,CPU 上恒 0,故 CLI 在 CPU 后端不打印)。

### 设备与工具
- 真机 adb(USB):`64a4bad0`(OPD2404,骁龙 8 Gen3,横屏 3000×2120);测试环境 `/data/local/tmp/mnnsr_test/`(mnnsr-diag=已验收二进制、mnnsr-v4=v4 验证二进制、模型、测试图)。旧记录 192.168.6.106:46115 已不适用。
- CLI 交叉编译:`cmake -G "Unix Makefiles" -DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DCMAKE_BUILD_TYPE=Release -S RealSR-NCNN-Android-CLI/MNN-SR/src/main/jni -B .dl-tmp/mnnsr-build-mainline && make -j4`(产物 mnnsr-ncnn;POST_BUILD 自动把 mnnsr-ncnn + libMNN*.so 拷进 GUI assets,无需手动)。
- MNN 运行时重建见 `MNN-SR/mnn/build-mnn-android.sh`(NDK 自动取 SDK 下最新版;本机为 `30.0.16248370`);GUI 构建 `./gradlew :app:assembleRelease`;单测 `./gradlew :app:testDebugUnitTest`。
- 本机 Linux:无 OCR(Vision 需 macOS)。**但 `uiautomator dump` 能读到 Compose 的文本/状态**(模型名、倍率、按钮 enabled),配合 **`input swipe X Y X Y 60`**(同点按下/抬起,能触发 Compose 点击;**`input tap` 无效**)即可做 GUI 真机自动化验收;截图只用于像素取证(如选中胶囊底色)。长按(`input swipe ... 900`)不被 Compose 识别,故 tooltip 类只能人工目视。
- 发布:`./gradlew :app:assembleRelease` → `adb install -r`(release 用 debug 签名,与已装版本签名一致、数据保留);上传资产 `gh release upload v1.14.0 RealSR-NCNN-Android-GUI-armv8a-1.14.0.apk --clobber`,装完核对设备 `base.apk` 与本地构建 md5 逐字节一致。
- 探测缓存 `.tile<tag>` 现为 v5,语义见「探测缓存 v5 与 `-A` 余量」。

### NDK 30 迁移(2026-10-22,已真机验收)
- **工具链**:NDK `30.0.16248370` 的 clang 自报 **21.0.0 (r574158c)**;旧随包 .so 是 **NDK 29 的 clang 21.0.0 (r563880c)** —— 同主版本、不同快照。`llvm-readelf -p .comment` 里出现的 `clang version 22.0.1` 来自链接进去的**预编译第三方目标文件**(OpenCV 静态库 / libyuv),**不是** NDK 编译器版本,别写成「NDK30 是 clang22」。
- **MNN 来源**:上游主线 **`85c9ba3`**(2026-10-22 从 origin/master 快进;本地 51 个未提交的 Hexagon 改动已 stash 保留)+ `mnnsr-mainline.patch`(**49 hunks / 21 文件**,四类:① 算子调优进度 `setGpuTuneProgressCallback/Total` + `fireGpuTuneProgress`(OpenCL/Vulkan 都接)② 进程级显存 `MEMORY_LIVE=6/PEAK=7` ③ `GeometryCrop` 负 pad 不走 `makeFullRef` ④ 桌面构建去 `-D__STRICT_ANSI__`)。上游至今没有 ①② 的 API,补丁仍必需。
- **必须连带换 libc++**:新 `libMNN_CL.so`/`libMNN_Vulkan.so` 需要 `std::__ndk1::__hash_memory`,NDK 29 的 `libc++_shared.so` **不导出**它(只换 3 个 .so 会在 dlopen 时 cannot locate symbol);NDK 30 的 libc++ 是超集 —— 实测现有 mnnsr/realcugan/resize/magick 对它的 `__ndk1` 缺口均为 **0**。故 `libc++_shared.so` 1,794,776 → **1,423,696B**(llvm-strip 后)。
- **公开 ABI**:`include/MNN` 在 `9c17887..85c9ba3` 之间**零改动**,只换 .so 不破坏 mnnsr-ncnn 的编译期假设;但本轮按「全面 NDK 30」仍重编了 `mnnsr-ncnn`/`realcugan-ncnn`/`resize-ncnn`(旧二进制 md5 均已变;旧 resize 27.5MB → 新 6.2MB,已真机冒烟通过)。
- 产物已装进 `3rdparty/mnn_android/arm64-v8a/` 并同步进 GUI assets(四个 .so 与 3rdparty md5 一致);旧版备份 `*.bak-ndk29-2026102216…`。
- **真机 A/B(已做, 64a4bad0)** ——
  - mnnsr GPU 同参数 `-b 3 -s 4 -P 10 -t 256 -T -u 1`(in.jpg 640×480 → 2560×1920):旧二进制(NDK 29)与新二进制输出 **md5 完全一致** `6d48b817…`;热跑 20.9s(旧)/ 21.0s(新)。
  - mnnsr CPU 参考档 `-b 0 -s 4 -P 10 -t 128` → `6013dd27…`,与历史参照**逐字节一致**。
  - 补丁功能在:冷跑输出 `TUNE_PROGRESS: 45..49/1026`;`session memory 928.66MB`(GPU 冷跑)/ `130.64MB`(x2 模型)说明 `MEMORY_LIVE/PEAK` 正常。
  - realcugan CPU(`-m models-se -s 2 -n 0 -g -1`)RC=0;resize(`-m bicubic -s 2`)RC=0 且输出 1280×960。
  - GUI v58 覆盖安装:`base.apk` 与本地构建 md5 一致;APK 内 7 个资产与本地 md5 逐一一致;导入 640×480 → 运行 `finish, use 6.408 second`、标题「完成」、无崩溃。
  - **注意**:GUI 的 `内存峰值: 约 N MB` 是 **GUI 进程 PSS 增量**(`ImageProcessor` 里 `Debug.getMemoryInfo` 前后差),不含 CLI 子进程 → 常显示 0~3MB,该显示本身无意义(既有缺陷,见待办)。
- APK:264,247,822 → **257,665,418B**(主因 resize-ncnn 27.5MB → 6.2MB)。

### 1.14.1 预发布(2026-10-22)
- 补丁改由 `feature/mnnsr-runtime` 生成后,按该分支重建运行时(`libMNN.so` 2,493,696 / `libMNN_CL.so` 2,322,312 / `libMNN_Vulkan.so` 785,320)并重编 `mnnsr-ncnn`,再打 release 包。
- **等价性**:去 `.note.gnu.build-id` 后 `libMNN.so`/`libMNN_Vulkan.so` 与 58 逐字节相同,`libMNN_CL.so` 只少 816B;`mnnsr-ncnn` 只因内嵌 `__TIME__` 变 md5 → 推理不变;四个二进制未解析符号均为 0。
- 包 `…-1.14.1.apk` **257,665,422B**,sha256 `1f57ea93…`,versionCode **59**;已上传 GitHub 预发布 `v1.14.1`(asset digest 与本地一致)。58→59 的理由:二进制确实变了,不递增已装 58 的用户拿不到。**打包时无设备,未做真机安装验证**,库侧等价性沿用隔离目录 A/B。

### 1.14.2(2026-11-28):FAST 默认调优档 + 首跑省 12s + 审查修复
- 包:versionCode **60** / versionName 1.14.2;`mnnsr-ncnn` md5 **125f393ce57a1e78c384ddb184602128**(6,540,216B)。**运行时库回退**:仓库里 11-16 那份是 Hexagon 实验分支构建(libMNN.so 2,944,632B,启动会打印 `[MNN::Hexagon] Open libMNN_htpops.so, error=dlopen failed`),已换回 Oct-22 权威三件套(`libMNN.so` 2,493,696 md5 85c79f92… / `libMNN_CL.so` 2,322,312 md5 3fc6830a… / `libMNN_Vulkan.so` 785,320 md5 58137a00…),wip 版留 `*.bak-wiphex-20261128`。
- **调优档位 `-u`**:0=WIDE(CLI 默认)/1=NORMAL/**2=FAST**(GUI 默认)。GUI 下拉显示顺序「关 / 快速(推荐) / 标准 / 深度」,存储值是 `TUNE_OFF=0, TUNE_FAST=1, TUNE_WIDE=2, TUNE_NORMAL=3`(**WIDE 故意保持 2**:旧 sp 里 1=NORMAL、2=WIDE,保序才不会让显式选深度的用户被静默换档;旧值 1 的用户现在读作 FAST)。默认档 = `DEFAULT_TUNE_MODE = TUNE_FAST`,注入 `-T -u 2`。
- 实测(8 Gen 3 / Adreno 750,x4.mnn,`-t 256 -s 2 -P 10`,每配置 4 跑):800x600 NORMAL 42.89/27.37/27.60/27.26 vs **FAST 30.38/27.83/27.97/28.19**;1024x768 NORMAL 60.22/45.01/44.93/44.73 vs **FAST 47.96/45.79/45.83/46.23**。即首跑省 12.2~12.5s、稳态只慢 0.6~1.1s(≈2%),累计约 20 次以上才被反超;**三档输出逐字节相同**(8d226b8a72 / f7ceace236)。
- **首跑白扔 16.6s 的根因(已修)**:`load()` 已 resizeSession 到 tilesize²(mnnsr.cpp:412 附近),但 `process()` 的 `resizeTo` 从 `curW=curH=0` 起步 → 首组形状相同也会再 resize 一次 → OpenCL 重跑算子调优。新增成员 `sessionW_/sessionH_`(mnnsr.h;load/setInputSize/resizeTo 写,refreshSession 清零),首组形状相同则跳过。冷跑 42.7s ≈ 关调优 43.2s(单次不亏),第二跑 27.3s。
- 否决的方案(数据在 `.dl-tmp/perf/ab2.csv`、`ab3.csv`):`MNN_GPU_MEMORY_BUFFER` 慢 45%(且输出像素不同);`RECORD_OP`/`RECORD_BATCH` 在 Adreno 上零收益。诊断开关 `MNNSR_GPU_MODE` 保留(env 覆盖模式位,不需要重编译就能做真机 A/B)。
- **CPU 缓存分家**:`gpuBackendTag()` 增加 `.cpu`。此前 CPU 与 AUTO 共用 `<model>.tile`/`.cache`/`.tuned`,CPU 探测出的 rung 表+每档 ms 会被 GPU 运行直接复用(单块 2700ms vs 680ms,数量级不同)。代价:既有 CPU 缓存失效一次(重探)。
- 审查修复(明细 `.review/REVIEW-2026-11-28.md`,两轮子代理 26 项):`-c 5/6` 输出方向改为 `YCrCb2BGR`/`YUV2BGR`(旧代码把已是 YCrCb 的输出再 BGR→YCrCb);`Gray2YUV/Gray2YCbCr` 不再整幅丢弃模型输出(只搬 Cb/Cr,4 通道走 BGRA2BGR + 并回 alpha);`copyToHostTensor` 返回值检查(失败置 `runFailed_` 并返回空 Mat,调用方中止);blend 阈值 `w>0.5f`→`1e-6f`(`-P 48..64` 时互补斜坡总和最小 0.405,未覆盖像素会读未初始化内存);`outimage` 显式清零;`-s` 校验 1..16;`decensor()` 返回值改成 0/1/<0(**1=未检测到马赛克**,旧代码与真错误同为 -1,`main.cpp` 只能一律保存);GUI `hasFlag` 认粘连写法(`-t128` 不再被追加 `-t 256` 覆盖);`stopCommand()` 无条件复位 busy(服务解绑后按钮不再卡住);自定义模型路径 shellQuote。
- **真机新发现(P1,GUI 选图在 ColorOS 16 上不可用,已修)**:系统 PhotoPicker 返回 `content://media/picker_get_content/0/<pkg>/media/<id>`,其 `_data` 指向 `/sdcard/.transforms/synthetic/...`(**该文件在本机不存在**),`openInputStream` 抛 `FileNotFoundException: open failed: ENOENT`;旧代码只 `printStackTrace`,用户点"选图"后毫无反应。修法 `openImageStream()`:直读 uri → 用末段 MediaStore id 重开 → DATA 路径兜底,全失败才 `cannot_read_image` 提示。
  - **补测结论**:直读 picker uri 在本 ROM 上 **100% 失败**(合成目录 `.transforms/synthetic/picker_get_content` 根本不存在),所以"按 id 重开"是**实际生效**路径而非罕见兜底;picker 的 id 就是 MediaStore 行 id(探针图 `_id=9709` 逐字段核对)。已知残留:相册会留**已删文件**的缩略图,选中这种幽灵条目时 id 在 MediaStore 已无对应行(实测 9706/9707),三级降级全落空 → 弹 `cannot_read_image`(旧代码此场景是静默无反应)。
- **导出文件名双重扩展名(P3,已修)**:`inputFileName = getFileName(uri)?.replaceFirst("\\.[^.]+$", "")` 里的 `replaceFirst(String, String)` 走的是**字面量**重载(不认正则),匹配不到就把原名原样返回 → 多图导出成 `9710.png_1128_213844.png`。改用新增的 `baseNameOf()`(按最后一个 `.` 截断,`.hidden` 原样,`null`→空)在 `MainActivityFiles.kt` 三处替换(分享/单选/多选);单测 `BaseNameOfTest` 6 例覆盖。真机验证:导出 `/sdcard/DCIM/RealSR/9715_1128_215325.png`(旧 build 同一路径为 `9715.png_1128_215325.png`)。
- 悬案:`-c 5`(YCbCr)/`-c 6`(YUV) 端到端仍不可用 —— 用恒等模型(`x*1.0`,opset 18 → /tmp/identity.mnn 404B)验证:`-c 1` 逐像素相同,`-c 5/6` 输出与输入**不相关**(luma corr 0.087,通道均值 [19.9,132.4,19.6] 饱和),numpy 复刻 MNN 的 BGR→YCrCb 整型公式比对 6 种候选组合都不匹配 → 输入侧 pretreat 或 tensor→Mat 装配另有缺陷。GUI 从不传 `-c`,内置模型全是 RGB,不影响发行物。另:`-c 2`(BGR) 被白名单直接拒(`color space error`),帮助文本已改为"不支持 BGR=2"。
- APK:`RealSR-NCNN-Android-GUI-armv8a-1.14.2.apk` **257,669,790B**,md5 **f16394c816b20f99ac7b15789b4654f7**(设备 `base.apk` 与之逐字节一致;含 `baseNameOf` 修复,先前同尺寸的 a077f4a2… 是未修文件名那一版,已作废)。未出 GitHub release。
- 验证:`testDebugUnitTest` **30 例全绿**(CommandParamsTest 14 + CommandParams 相关 5 + BaseNameOfTest 6 含新增);真机 GUI(v60 覆盖安装)设置页显示 MNN 后端 OPENCL(3) / **GPU 算子调优「快速(推荐)」** / 最大切块 自动择优 / 探测余量 自适应;设备上 assets 的 libMNN.so = 2,493,696(权威库)。CLI 回归:GPU `-u 2` 30.36/30.53s、`-u 1` 42.91s、旧二进制 42.74s,**三者 md5 均 8d226b8a72**;CPU(`-b 0 -t 128 -s 2`)新旧二进制均 65.3s / md5 a0c7b2ba。
- **GUI 端到端真机跑通(v60, 8 Gen 3)**:选图(经修好的 `openImageStream`)→ 主页显示 800x600 → 运行 → `完成`;命令串 `./mnnsr-ncnn -i input.png -o output.png -m models-Real-ESRGAN/x2.mnn -s 2 -P 10 -b 3 -t 256 -l 0 -T -u 2 -a`;`probe: tile 128 (cached, margin 0, adaptive, cap 256)`、`process tiles: 48 infer ... maxTile: 128`、`Total use time: 8.968`、输出 1600x1200 RGB、`shape cost: 128 161ms -> 156ms/tile (48 tiles, new best)`。即默认档位、自动切块、自校正、颜色管线在真机 GUI 全链路一致。
- `-b` 的取值解析同样认粘连(`-b7`):`hasFlag` 认了粘连却解析不出值,就会回落设置项把 `-T -u 2` 注进 Vulkan 命令 —— 两处必须同步(单测 `tuneGateFollowsEffectiveBackend` 覆盖)。
- 真机坑:`com.hymt2.translate` 会反复抢前台把 adb 输入吃掉(测 GUI 时临时 `pm disable-user`,测完已 `pm enable` 恢复);应用启动会删 `input.png`,所以直接往 cache 里拷图**不会**让「运行」可用(`hasInput` 仍是 false),必须走一次真实选图。

### 1.14.3(2026-11-28):运行时同步上游 117 提交 + `-c 5/6` 修好 + 显存峰值改由 CLI 上报
- **上游同步**:`origin/master` 已是 `73d5297b`(比旧基线 `85c9ba38` 领先 **117 个提交**);`feature/mnnsr-runtime` `git rebase origin/master` **4/4 零冲突**,新 SHA `1c2e7d47`(调优进度回调)/ `d1825459`(进程级显存)/ `d7854ed7`(负 pad 不走恒等)/ `d923c2f5`(Linux 去 `-D__STRICT_ANSI__`)。117 个提交里与 SR 沾边的只有 `280da73e`(OpenCL int4 反量化偏移)与 `bc8f8843`(flash attention prefill 保 fp32)—— 都是 int4/注意力,SR 的 fp16/int8 卷积用不到;`git grep setGpuTuneProgress|fireGpuTuneProgress|MEMORY_LIVE origin/master` 仍无输出 → 我们的 4 项补丁继续必需。上游改到了 `OpenCLBackend.cpp`(新增 `onCanShareBuffer` 与 `static size_t _bufferElementCount(const Tensor*)`)与 `CMakeLists.txt`,rebase 未冲突。
- **同步对 SR 推理零收益、零回归**(真机 8 Gen 3,800x600 + x4.mnn + `-s 2 -P 10 -b 3 -t 256 -l 0 -T -u 2`):输出 md5 **8d226b8a72bb71195e74e8dfcb75392b** 与 1.14.2 逐字节相同(冷/暖 × 新旧四跑);冷跑 30.9s(新)/30.4s(旧),暖跑 27.7/27.8s;`session memory 928.66MB`、`flops 1.18 T`、`shape pick: uniform(nocost), 12 tiles` 全一致。真正收益仍来自早期「3.6.1 → 主线」那一步。
- **`-c 5`(YCbCr)/`-c 6`(YUV) 端到端修好** —— 三个叠加 bug,两个在 MNN 侧:① `ImageProcessUtils::choose()` 不给 YCrCb/YUV/XYZ/HSV 返回 float blitter(`mBlitFloat = nullptr`),而 `ImageProcess::convert` 丢掉 `selectImageProcer` 的错误 → 把 uint8 样本直接写进 float 张量(每像素 3 字节、步长 12)→ 模型输入近似全零;② 只补 `MNNC3ToFloatC3` 还不够 —— NCHW 目的地会经 **CAFFE_C4 中转张量**,那里 bpp==4,必须返回 `MNNC3ToFloatRGBA`(第 4 通道写 0),否则输出呈**周期 3 旋转**;③ `source/backend/cpu/arm/arm64/MNNC3ToYUVFast.S` 用 `uqrshrn/uqxtn`(无符号饱和)收窄**可为负**的色度差 → 负色度全塌成 128(纯绿解码成灰),改 `sqrshrn`+`sqxtun`(Y 仍无符号),标量尾部 `dest[...] = u` 在 u=256 时回绕成 0 改为 clamp(该 .S 没有 OpenCV,不能写 `saturate_cast<uchar>`)。验收:**色条图往返每段 ±1**;`color256` `-c 5` mean|diff| **0.346/max 1**、`-c 6` **0.336/max 1**(`-c 6` 对饱和色偏差更大,与自写 numpy 参考逐像素一致 = YUV 色度范围窄的固有裁剪);真实图 + x4:27.88s/27.99s(与 `-c 1` 同速)。**`-c 1` 输出与历史参照逐字节不变。**
- **GUI「内存峰值」不再是 GUI 进程 PSS 差**:CLI 在 `resizeTo` 末尾与每 tile 之后采样 `MEMORY_LIVE/PEAK`(注意 `getSessionInfo` 返回 **bool**,写成 `== MNN::NO_ERROR` 会恒假、永远采样 0;`MNNProcessPeakSize()` 只在被查询时更新,必须周期采样),成功路径打印 `[memory] gpu live %.1fMB peak %.1fMB`(仅 GPU 后端);`ImageProcessor.runProcess` 匹配该行 → `parseMemoryPeak()` → `内存峰值: 约 N MB`。真机 `[memory] gpu live 928.7MB peak 928.7MB`(与 `session memory 928.66MB` 一致)。
- **Vulkan 自动切块为何不可用(已诊断, 决定不修)**:`-b 7 -t 64` 进程内 12 块完全正常(13.1s),但 `-b 7 -a` 第一档就 fail —— 父进程在探测前已 `createSession` 把 Vulkan 驱动初始化,子进程继承的状态不可用(OpenCL 在 Adreno 上碰巧能容忍)。且 Vulkan 本身不适合 SR:`-t 256` 800x600 **54.3s / 2569MB** vs OpenCL **27.7s / 928MB**。为它做 fork+exec 重建(每 rung 重载模型 +3.5s)不值得。
- **单块耗时随设备状态漂移巨大(测量纪律)**:本轮同机同配置实测 **2.24s/块**(1 块 3.449s、2 块 5.69s、12 块 27.75s 一致),而 CLAUDE.md 早前记录的是 0.673s/块 —— 差 **3.3 倍**,不是代码回归(输出 md5 与历史一致)。**判读耗时必须在同会话内 A/B,不能跨会话比绝对值。**
- 运行时产物(NDK 30,strip 后):`libMNN.so` **2,521,584B** md5 `049544240efdbec85f5f3a927a2b7aa5` / `libMNN_CL.so` 2,328,320B `64968e9456fe01c6b477f8e70c140a62` / `libMNN_Vulkan.so` 785,832B `7208323a5441680cbc6b8fa14c92f362`;`mnnsr-ncnn` **6,540,736B**。补丁重生成后 `mnnsr-mainline.patch` **940 行 / 25 文件 +412/−24**。
- 版本 versionCode **60→61** / versionName **1.14.2→1.14.3**(运行时二进制变了);APK `RealSR-NCNN-Android-GUI-armv8a-1.14.3.apk` **257,703,374B** md5 **37d3b759e695351c81d7449bc8f6c1be**,装后设备 `base.apk` 与之逐字节一致。提交见 `git log --grep 1.14.3`(本轮多次 amend,不记死 SHA)。
- **GUI 真机端到端(v61)**:选图 800x600 → 运行 → 出图 1600x1200;日志出现 `[memory] gpu live 130.6MB peak 130.6MB` → 界面显示「内存峰值: 约 130.6 MB」,`finish, use 9.382 second`(x2 模型,probe 命中缓存 tile 128)。

### 1.14.4(2026-11-29):调优进度契约重写 + CLI/GUI 体检(各 8 条)
- **`TUNE_PROGRESS` 为什么是假的**(别再"修数字"):done/total 在 **`OpenCLRuntime`** 上(生命周期比 backend 长,二次 resize 继续累加),total 唯一来源是 `OpenCLBackend::onExecuteBegin` 用 `mTuneExecCount`(**execution 数**)设的一次 —— 实测 **49 个真实 session vs total=1026**,`done>total ⇒ total=done` 兜底把假 100% 焊死。时间上 3 个 session 占 73%(34.3/20.5/16.7s),其余 ≤4.6s → **按 session 数画进度条会在 20/49 处卡 71 秒**。
- **新契约** `struct GpuTuneProgress { sessions; sessionsTotal; candidates; elapsedMs; }`:`sessionsTotal` 恒 **-1=unknown**(宿主可 `setGpuTuneProgressTotal`,钳位已删);`candidates` = 本 session 候选数(`exchange(0)` 边界清零);`elapsedMs` 单调不复位。tick = 4 处 tuning 会话 + gemm 候选准备;Vulkan 同契约(仅 session)。**不做 pre-count pass**:pass A 可能污染 `tunedLws`/`mTunedGemmParams` 让 pass B 跳过调优 → 稳态从 30.3s 掉回 43.4s,只表现"变慢",极难发现。
- CLI 打 `TUNE_PROGRESS: sessions=%d total=-1 cand=%d elapsed=%.1fs`;GUI `ProgressLogHelper.TUNE_PATTERN` → total>0 显示「调优中 s/t (p%)」,否则「调优中 N 个算子 · Xs」(标题栏与通知共用)。真机:WIDE 冷跑 105 行 / `sessions=49 elapsed=107.2s` / load 108.8s;FAST 53 行 / load 3.3s;缓存命中零调优行;**四档输出 md5 全 `8d226b8a72…`**。
- **CLI 体检 8 条**:① blend 缓冲 19B/px 预检(`MemAvailable` 75%)+ proc/load try-catch → 不再 SIGABRT;② `-t` 1025..2047 报错;③ `-i`/`-o` 同 inode 拒跑(顺带修 `-o out/` 拼 `out/.png`、不存在目录自动建);④ `-f` 冲突时改扩展名;⑤ `-A` 校验 -1..16,余量扣穿时**回落最小已验档并写缓存**(旧:清空 → `-a` 静默关闭 + 每次白探);⑥ `TensorToCvMat` 未知颜色空间以前返回未赋值空 Mat → 补 `C<=0`/`C==2`/`C>3`/未知 color 兜底;⑦ `-b`/`-u`/`-I`/`-B` 越界一律报错;⑧ DCP 通道 copyFrom/copyTo 返回值与空输出检查。
- **GUI 体检 8 条**:多选+自动导出误报失败(用未替换的 `cmd` 判 `output.png` → `cp` 已删文件)、转屏重建后 busy 归零(`ImageProcessor.isRunning()` + `onServiceConnected` 回填)、导入失败 hasInput 残留、设置页三开关只写 sp、0 字节流崩溃、路径非法时整批丢弃、通知滑不掉无停止、基准第 2 步标题仍是"完成"。
- **通知栏"停止"**:以前只杀进程 → 界面永久"处理中"。现 `addAction(notification_stop → ACTION_STOP_TASK)` + `setStopListener(Runnable)` 回调 `stopCommandState()`;`onDestroy` 前 `setStopListener(null)`。
- 版本 **62 / 1.14.4**(运行时三件套 + mnnsr-ncnn 都变)。取证见 `.review/REVIEW-2026-11-28.md` §5.1。
- **包**:APK **257,708,198B** md5 `06610c47…`,设备 `base.apk` 逐字节一致;真机冒烟 2120x3000 → 560 tiles/4240x6000 完成,通知栏「停止」动作在,发 `ACTION_STOP_TASK` 后 4s 内进程与通知全清、界面回空闲。
