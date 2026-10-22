# RealSR-NCNN-Android 项目备忘

## MNNSR 当前状态:自底向上探测(回退即停,判据设备自适应)+ 动态切块(吞吐感知形状选择 + 大小块混排,缓存 v5,自校正只取最优值)+ GUI -A 已验收并提交;缩小插值 -I 与 gpu= 剖面已落地;GUI 主页选图统一多选、目录批处理页已移除;原生 x2 Real-ESRGAN 已入库并端到端验收(2026-09-20)

### 提交与分支
- 工作区(feat/mnn-backend):`59b7f93` 稀疏探测/水位回传/Vulkan maxAlloc 余量 → `842767f` v4 切块缓存按当前 -A 现算 → `a26bf46` GUI -A 透传 + 单元测试 → `f2c09d6` 自底向上探测 + OpenCL 回退即停 → 判据设备自适应(基准档位)+ 回传文件落盘目录修复。
- MNN 运行时(2026-10-11 起):**主线** `alibaba/MNN master` @ `9c17887` + MNNSR 补丁,见下「MNN 运行时迁移到主线」。旧 fork(`~/MNN-3.6.1-tune`,分支 `mnnsr-accounting`,`6096114`,基于 3.6.1 `d407447`)仅作历史备份:进程级显存统计(MEMORY_LIVE=6/PEAK=7)+ 全局调优进度回调 + Vulkan maxAlloc 暴露 + GeometryCrop 负 pad 修复。
- GUI 资源 `app/src/main/assets/` 被 .gitignore:二进制(mnnsr-ncnn / libMNN*.so)不入库,构建需自行产出并拷入。

### MNN 运行时迁移到主线(2026-10-11)
- **来源变更**:MNNSR 的 MNN 从 3.6.1 fork(`~/MNN-3.6.1-tune` / `mnnsr-accounting`)改为
  **主线** `alibaba/MNN master` @ `9c17887`(2026-10-09)。补丁、构建脚本与说明在
  `RealSR-NCNN-Android-CLI/MNN-SR/mnn/`(`mnnsr-mainline.patch` + `build-mnn-android.sh` + README)。
- **不碰用户的主线克隆**:迁移时 `~/MNN-master` 工作树带有另一项 Hexagon 调试改动(51 文件未提交)、
  且比远程落后 14 个提交,故脚本一律"复制到 `.dl-tmp/mnn-build-src` 再打补丁";`--rev <sha>` 模式
  直接下载该修订的 pristine tarball(本机 git 协议被拦,**HTTPS codeload 可用**)。
- **源码就在本地,无需下载(2026-10-22 复核)**:`~/MNN-master` 现为 `dbf9ba6`(51 改 + 3 未跟踪 = 另一项
  Hexagon 调试),`mnnsr-mainline.patch` 对它 **`git apply --check` 通过**;脚本默认源本就是
  `$HOME/MNN-master`(脏树需 `--allow-dirty`,或先 `git archive` 出干净副本用 `--src`)。
  因此 `.dl-tmp` 里的 tarball / pristine / 源码副本已删除(仅 `--rev` 模式才会重新下载)。
- **仍需的 fork 补丁(4 项)**:① `setGpuTuneProgressCallback/Total` 全局调优进度(OpenCL+Vulkan 触发,
  **唯一编译期依赖**);② `SessionInfoCode::MEMORY_LIVE=6/PEAK=7` 进程级显存
  (`source/core/ProcessMemory.*` + OpenCL 各池注册,池活存复用上游 `residentSize()`);
  ③ `GeometryCrop` 负 pad 裁剪不得走 `makeFullRef`;④ 桌面 Linux 构建去掉 `-D__STRICT_ANSI__`。
- **上游已吸收、不再需要的 fork 补丁**:动态池显存计入 `getSessionInfo(MEMORY)`(#4784)、
  OpenCL int32 Reduction / 不支持形状回退(#4695、cda4a6f44)、Winograd 缓冲上限(#4783)、
  调优容错与有符号代价(#fe15068b6)、9 处算子内存安全(#4384)。
- **产物与验证(2026-10-11)**:`3rdparty/mnn_android/arm64-v8a/` 三个 .so 已换为主线构建
  (strip 后 libMNN.so 2659976B `ac72c540…`、libMNN_CL.so 2323856B `7066bb6a…`、
  libMNN_Vulkan.so 785776B `2b36cc00…`;旧 fork 版存 `*.bak-fork-20261011`),`include/MNN/` 同步刷新;
  `mnnsr-ncnn`(6528104B,`e67dee37…`)用新库重链并已由 POST_BUILD 复制进 GUI assets(与 3rdparty 三件套 md5 一致)。
  上述产物由 `build-mnn-android.sh --rev 9c17887… --install` **端到端复现**(补丁干净应用、体积逐字节相同)。
  - 符号面:`libMNN.so` 导出 `MNNRegisterPool/MNNProcessLiveSize/MNNProcessPeakSize/fireGpuTuneProgress/
    setGpuTuneProgressCallback`,CL/Vulkan 以未定义符号引用它们(跨 .so 解析成立);
    libc++ `std::__ndk1` 未定义符号 29/29 由随包 `libc++_shared.so` 提供。
  - 主机侧(桌面 CPU 构建):大/小模型推理校验和与 3.6.1 fork 桌面库**逐位一致**;
    `MEMORY_LIVE/PEAK` 在 CPU 后端返回 0.0(仅 OpenCL 池注册,语义正确,不报错)。
  - `GeometryCrop` 修复**正负对照**(主机侧):打补丁的主线库 `PAD_TEST: PASS`;**把该 hunk 回退后同一用例
    段错误退出(rc=139)** → 用例非空、修复有效。另:未打补丁的主线在本机 GCC16 上桌面构建
    **直接编译失败**(`__int128`/std::numeric_limits 重定义)→ 第 ④ 项补丁是桌面构建的必需项。
- **同步到远程最新是否有收益:对 SR 推理≈0**。本地 `~/MNN-master`(024a946)落后远程 HEAD(9c17887)
  14 个提交,其中只有 2 个 Vulkan 修复可能相关(`12442442d` 大图描述符池崩溃、`7dd3266fd` 多图 softmax
  走 buffer),其余为 Metal/Converter/LLM/RISC-V/文档;**OpenCL 与 geometry 零改动**,CPU 侧仅
  `CPUDynamicQuant`(LLM 量化算子)。故默认 OpenCL 后端同步与否无差别;Vulkan 后端可顺带拿到那 2 个修复。
  真正收益来自"3.6.1 → 主线"这一步(见上"上游已吸收")。
- **待真机**:上游 OpenCL 调优内部改动较大(`abb40b850` 运行时调优、`fe15068b6` 调优容错/有符号代价),
  自动切块与探测的形状代价是否漂移需在 Adreno 上 A/B。本次**无设备**(adb 无设备、无 AVD),
  故只做到交叉编译 + 链接 + 主机侧功能/数值验证。

### 余量缓存 v4 → v5(2026-09-19 v4 验收;2026-09-20 升 v5 加每档单块耗时)
- 背景:v3 缓存存的是**已扣余量的最终 tile**,缓存命中时新 `-A` 被静默忽略(实测 `-A 2` 仍用 256)——GUI 余量开关形同虚设。
- v4 格式:`v4 <maxSafe> <adaptiveMargin> <rung,...>`;读取时按调用方当前 `-A` 现算:
  生效 tile = 完整已验证集合中 ≤(maxSafe - 余量档*64) 的最大 rung;余量档取 `-A N`(N>=0)或缓存里的自适应档(`-A` 缺省)。改余量**立即生效、零重探**。
- 自适应档在每次探测尽量算出(ladder 水位回传免费);固定档不做昂贵的进程内重跑兜底,记 -1,此后请求自适应则重探。旧格式 v1/v2/v3 一律重探。
- safeRungs_ 仍裁剪到 ≤生效 tile(切块 snap 不得越界),未裁剪的完整表只进缓存负载。
- 真机验证(x4.mnn):v3 被拒→重探→`v4 512 1 64,128,256,384,512`;该缓存下 `-A 1/2/3`→384/384/256、cap256 下 `-A 0/1/2/3`→256/128/128/64 且 adaptive→128,均无重探、缓存不被改写;adaptiveMargin=-1 请求自适应 / 损坏 rung 表 → 均重探重写;全量探测仍判 tile 384(margin 1,adaptive),阶梯与决策与验收前一致。
- 注:`-A` 的"档"语义是每档 64px(非 rung 表位置),故稀疏表有空洞时 `-A 1` 与 `-A 2` 可能同值(与探测期算法一致)。

### 自动切块"越大越慢"的根因(2026-09-19 定性并修复)
- 现象(用户实测):esrgan-anime 大模型 256 正常、384 异常;处理极慢、CPU 单核忙、GPU 几乎空闲、还不如固定切块。
- 根因:**MNN OpenCL 在 IMAGE 内存模式下的 image2d 准入检查**。每个算子创建前按
  `imageWidth = 特征图宽 × ceil(通道数/4) ≤ CL_DEVICE_IMAGE2D_MAX_WIDTH` 判定
  (`OpenCLBackend::onCreate` 的 "beyond cl_image creat size! fallback to cpu backend" 分支),
  超限的算子**整块回退 CPU 后端**。本机 Adreno 750 实测 `IMAGE2D_MAX_WIDTH = 16384`
  (诊断已打印;注意 height 报 1073741824,限制只在 width)。
- 为什么小模型没这问题:**判据与通道数成正比**。x4 模型内部特征图宽 = 4×tile:
  大模型(8.9MB, `ceil(c/4)=16`)→ tile 256 = `1024×16 = 16384` **恰好等于上限**(判定是严格
  `>`,故通过);320/384 = 20480/24576 **越界 → 回退**。小模型(1.2MB, 通道少)同样 tile 乘数
  小得多,2048×8 仍在上限内 → 不触发。
- 实测(1024² 输入, `-s 2`):大模型 256 = 18.9s / GPU 77%;384 = **103s / GPU 23%**——比**纯 CPU
  后端(35.6s)还慢 3 倍**,因为一部分算子 GPU、一部分 CPU,中间来回拷贝+同步。perf 佐证:384 时
  **90% CPU 时间在 libMNN.so 的 CPU 汇编**(`MNNPackedMatMul`/Winograd),libMNN_CL.so ≈ 0;
  小模型同 tile 几乎不占 CPU(GPU 87-88%)。
- **关键判据**:推理窗口内 `cpu/infer` 比值,与**基准档位**比较(见下"判据设备自适应"),不用固定阈值。
  实测本机(infer≥300ms 的档)GPU 侧 0.06~0.17、大模型部分回退 0.587、完全回退 0.864。
- 副作用面:自动切块此前会选中"显存安全但回退 CPU"的档(384/320),这正是"还不如固定切块"的原因。

### 切块"甜点区间"的真正机制:形状成本阶梯 × 块数 × 设备状态(2026-09-20 实测)
- 背景:用户问"目前主要是 CPU 回退导致的,还是存在一个甜点切块区间"。答:**两者都有,且可分离** ——
  回退崖在 shape ≥ 288(本机大模型)造成 3~6 倍劣化;崖以下另有**非单调的形状成本阶梯**。
- **真跑形状恒被 snap**:`snapRung()` 把每块输入边长上取整到 64 倍数(有探针缓存时取 ≥ 该值的
  最小已验证 rung)。故 `-t` 与实际形状可以不同(实测 `-t72→shape128`、`-t136→shape128`、
  `-t160→shape192`、`-t224→shape256`)。块数则按**未 snap** 的 `tilesize` 算,于是非 64 倍数
  的 `-t` 会"用更小的 tile 切更多块、却按更大形状推理"双重浪费(`-t96` 225 块 vs `-t128` 100 块,
  53.2s vs 24.2s)。**GUI 滑杆已强制 64 倍数(`(v+32)/64*64`),自动档 tilesize 恒为 rung,故该
  浪费只影响 CLI 手工传非 64 倍数的场景**。
- **单块墙钟(probe 逐档真推理时免费测得,`infer` 字段含 GPU 等待)**:
  shape 64 = 63ms / 128 = 228ms / 192 = 676ms / 256 = 681ms(快状态,1024² 输入);
  慢状态同档 223 / 939 / 1146ms。**192 是严格劣势点**(单块耗时≈256 而块数更多)。
- 总耗时 = `块数(shape) × 单块耗时(shape)`,`块数 = ceil(W/(shape-2p))²`。1024² 输入实测:
  64=44.8 / 128=24.2 / 192=34.2 / 256=18.2s(快状态)→ 最大安全档 256 最优;
  **慢状态翻转**:128=26.0 / 192=48.1 / 256=30.4s → 128 最优。原因是设备状态(热/GPU 频率)
  对**大形状**的单块耗时影响更大(128 基本不变,256 涨 68%)。同一状态内逐档数据可复现(±0.5%),
  跨状态漂移最高 ~1.7 倍。**跨会话同参数输出 md5 完全一致**(确定性不受频率影响)。
- 小图另有甜点:300² 输入时 128 需 3×3=9 块(2.1s)而 192/256 各需 2×2=4 块(2.7s)→ 128 更快。
  即"最大安全档"不是全局最优,只是**后悔值较小**的稳健选择(实测快状态选 128 亏 33%、
  慢状态选 256 亏 17%)。
- **已落地(2026-09-20,见下「动态切块」一节)**:每档 `infer` 持久化进缓存 v5,`process()` 按
  `argmin 块数(shape) × 单块耗时(shape)` 选形状,切块网格按所选形状计算。
- `[profile]` 新增 `gpu=` 字段:`runSession` 是异步提交,GPU 完成等待发生在读回输出张量时,
  故 `gpu`(TensorToCvMat,含 D2H 拷贝)才是真推理耗时,`post` 是纯 CPU 后处理。**旧的
  `post` 字段把 GPU 等待算进去了,勿再把它当纯后处理读**(对比新旧日志时注意)。

### 动态切块:吞吐感知形状选择 + 缓存 v5 + 真实负载自校正(2026-09-20,已真机验收)
- 起因:用户要求"使切块大小可以根据情况动态改变,配合缓存,最大化收益"。
- 机制(五步,全部零额外探测成本):
  1. **探针顺带测代价**:每档通过时从时序文件读该档"单块墙钟"(`infer` 字段,含 GPU 等待,
     与生产同窗口 = copyFromHostTensor + runSession + 读回),存 `rungInferMs_`。
  2. **缓存 v5**:`v5 <maxSafe> <margin> <rung:inferMs,...>`(未知记 -1)。v4 仍可读:无耗时
     → 退回"最大安全档"(= 旧行为);一次真实运行后自动升级为 v5 并补上所用到档的耗时。
  3. **按图选形状**:`process()` 对 `safeRungs_` 中 ≤tilesize 且有实测耗时的档算
     `块数(shape) × 单块耗时(shape)` 取 argmin。块数与真实网格同一算法(外侧上下文可降级 → 单块)。
  4. **网格按所选形状算**:修掉旧代码"块数按未 snap 的 tilesize 算、形状按 snapRung 算"的不一致
     (旧 `-t96`:225 块@shape128;现在 shape64/26²=676 块,53.2s→43.3s)。
  5. **真实负载自校正**:每次 `-a` 运行结束,用本次实测的每形状单块耗时(≥8 块才采纳,避免
     JIT/启动噪声)回写 v5 缓存,**只取最优值**(单调取小, 永不上调; 见下节)。设备状态漂移
     无需重探即可被跟上, 且单次坏测量无法把选择带偏。
- 关键真机数据(64a4bad0,大模型 x4 + `-s 2`;日志行 `shape pick:` 打印每档 块数×单块=预计总时):
  - 探针代价与生产单块耗时一致:probe 64/128/192/256 = 62/230/675/680ms;
    生产 256 档 gpu=16.83s/25 块 = 673ms(差 1%)。
  - 1024² 输入:选 256(25×680=17.0s),与旧"最大安全档"一致,**输出 md5 不变**
    (`c101bdca88d9cd0298ce7f4b09de9400`);缓存命中同选同 md5,零重探。
  - **300² 输入:自动从 256 改为 128**(9×230=2.1s vs 4×680=2.7s,−23%),且输出与
    `-t128 -B0` **逐字节一致**(`67be46a350ed07a39e556ceb439dd4ef`)——动态选择等价于显式指定该 tile。
  - 小模型(Real-ESRGANv2-anime)+ 300² 输入:选 **128**(9×66=0.6s)而非最大安全档 1024
    (1×2886=2.9s);1024² 输入仍选 1024(单块)。
  - `-A` 余量仍是**硬上限**:只在 ≤(maxSafe − N×64) 的已验证档内选。
  - CLI 显式非 64 倍数:`-t300` → shape 256/5²=25 块(旧:snap 到 320 → CPU 回退 ~61s;
    现在 25.4s(热态),且不再回退)。
  - 缓存内容实例:`v5 256 0 64:62,128:230,192:675,256:680`(大模型)、
    `v5 1024 0 64:16,128:66,256:175,512:1145,768:1633,1024:2886`(小模型)。
- **已知边界(实测)**:
  - 每档耗时是"快照",跨设备状态漂移最高 ~1.7 倍;自校正只更新**实际用到**的档,故状态突变后
    可能有一次选择偏差(下一次运行即纠正并收敛)。v4 旧缓存不重探,其未测档保持未知。
    自校正已改为**只取最优值**(单调取小),故偏差只可能来自"探针在慢状态下的首测",
    不会再由生产运行放大(见「缓存自校正」一节)。
  - 探针 `infer` 含一次性 JIT/惰性初始化:大形状可忽略(256: 680 vs 生产 673),**小形状偏大**
    (小模型 shape128: probe 66ms vs 生产 31ms)→ 代价模型对"小形状+少块"偏高,自校正后修正。
  - 探针跳档(水位低时)可能跳过某些档 → 那些档不在候选集内(安全优先, 不猜代价)。


### 混合切块:同一会话里大小块组合(2026-09-20 已落地并真机验收)
- 起因:用户要求"256/128 切块在一个会话里组合,自动选择总耗时最低的组合"。
- 结构:`process()` 枚举两类方案,用实测代价取 argmin:
  - **A 均匀网格**(旧行为):1-D 均分 n 段,形状 = snap(max(段长)+2p);
  - **B 大小块混排**:主区用 floor(W/(s1-2p)) 个满容量大块(形状 s1),余下的右侧带/下侧带
    按 s2 容量均分(形状 ≤ s2)。矩形表按 4 侧上下文(图像外侧可降级 pxe/pye、接缝侧恒 p)
    生成,与旧的"按行列索引判断邻居"完全等价(现改为按坐标判断)。
- 为什么能省:形状必须是 64 倍数,故每块计算量由 shape² 决定,而内容区最多 (shape-2p)²;
  均匀网格的 colW = W/nx 常明显小于 shape-2p(1024²/t=256 时 205 vs 232),容量被浪费。
  混排把余量交给小块,块数少、总计算量低。
- **实测(1024²,大模型,`-s 2`,交替跑两轮)**:
  | 方案 | 块数 | 单块墙钟 | 总 gpu |
  |---|---|---|---|
  | 均匀 256 | 25 | 256: 1154ms | 28.7s |
  | 混排 256+128 | 16+19 | 256: 1155ms / 128: 386ms | **25.5s(−11%)** |
  快状态下一轮实测混排 16.2s vs 均匀 256 18.4s(−12%);成本模型预测 10~15%,与实测一致。
  主机侧用同一代价模型扫描:512²~1200² 增益 10~16%,1500²/2048² 为 0%(余量已接近满块),
  4000² 约 3% —— 选择器只在混排更便宜时才用,故无回归。
- **关键 bug(本次踩到并修复)**:首 tile 前的 `refreshSession()` 之后会预 resize 到
  `groups.begin()`(**最小**形状)。改成"大形状优先"后预 resize 与实际首组不一致,首组多吃
  一次 resize,会话进入"慢窗":同一 shape 的单块耗时从 674ms 涨到 778~1509ms(+15%~+124%)。
  实测对照(506² 双形状 vs 512² 单形状,同为 shape 256):修复前 783 vs 674ms;修复后
  674 vs 671ms —— **完全消失**。修复方式:预 resize 指向"实际先处理"的那一组。
  注:旧注释早记录过"真跑首窗=2 次 resize 已证实偏色",这里补上它的性能后果。
- 形状分桶处理顺序改为**大形状优先**(`MNN_SR_ASC=1` 可回升序做对照)。
- 正确性:主机侧穷举 W∈[64,1200)、多种 p/s 组合验证矩形表**恰好覆盖、无重叠、不越界**;
  真机 1024² 混排 vs 均匀(`-B0`)PSNR **50.32dB**、maxdiff 40、diff>40 像素 0 个、
  零 8×8 全黑块、std 一致(77.07 vs 77.06);同参数两次运行 md5 完全相同(混排 `-B0`
  `4c24fe70…`、混排 blend `bfa069ac…`),确定性保持。均匀路径 md5 与改动前一致
  (`7f5ccbc0…`)。
- 边界:`-A` 余量仍是硬上限(实测 `-A1` → mixed(192+64)、`-A2` → uniform(128));
  代价模型仍受"探针 infer 含一次性 JIT(大形状+少块时高估)"与设备状态漂移影响,
  故缓存刷新采用**只取最优值(单调取小, 永不上调)**(见下),一次坏测量无法把选择锁死。

### 缓存自校正:只取最优值(单调取小, 永不上调)(2026-09-20)
- 起因:用户要求"缓存结果只取最优值,不会下调"。
- 背景:实测同一配置两次运行总耗时相差 47%(26.0s vs 38.1s),单块耗时在 674ms / 1155ms
  之间跳变(快/慢状态)。旧实现"用本次实测值直接覆盖缓存"(以及后来的 ±25% 限幅)都会把
  **慢状态**的测量写进缓存 → 抬高代价模型 → 把形状选择**下调**到更小的档(实测发生过:
  一次坏测量写入 `256:1306` 后,后续运行全部改选 128)。±25% 限幅只是把这条中毒路径放慢,
  并未消除。
- 现在规则:**缓存里的每档耗时 = 历来实测的最小值**,只在测得**更小**的值时才改写
  (死区 2%:小于此幅度不更新,实测同状态逐档重复性 ±0.5%,避免文件被噪声反复改写)。
  两处写入点都遵守:
  1. 生产自校正(process 末尾,≥8 块才采纳);
  2. 探测梯子记录(缓存被拒但已解析出的旧 v5 代价仍留作下界,更小则保留,日志打
     `(keep cached best)`)。
- 效果:**形状选择只会向更优档移动,单次坏测量只能被忽略**;附带好处是首跑 JIT 造成的偏大
  值自然被丢弃,收敛到暖机稳态代价(实测小模型 shape128:探针 37→生产 34ms;
  大模型 128:探针 227→生产 218ms)。
- 已知代价(实测):缓存记录的是"历来最快"而非"当下"。设备若**长期**变慢,选择会偏向大档
  (慢状态 1024²:256=30.4s vs 128=26.0s,约 17% 损失),需删掉 `<model>.tile<tag>`
  (或 GUI 清空缓存)重新探测才会刷新。取舍:宁可少赚,也不要被一次坏测量锁死在错档。
- **残留边界(实测,非本次代码可产生)**:被高估的档若**从未被选中**就永远不会被重新测量,
  故会一直停在小档 —— 实测手工写入 `256:1500` 后,选择稳定在 uniform(128) 且缓存
  两个运行都不改写(日志只有 `[shapecost] 128:`)。该高估在"只取最优值"规则下**代码已无法
  产生**,只可能来自旧版本遗留的缓存文件,故修复手段就是删缓存重探(见上)。
- 诊断增强:`[shapecost] <shape>: <n> tiles, <ms>/tile (model <ms>)` —— 括号里是代价模型
  本次实际用的值(历史最优),与实测值之差 = 设备状态偏离最优的快照;
  慢于最优 5% 以上时另打 `shape cost: <s> <ms>ms/tile measured, keep <ms>ms best (<x>xx, slower)`;
  刷新为更优值时打 `shape cost: <s> <old>ms -> <new>ms/tile (n tiles, new best)`。
- 真机验收(64a4bad0,大模型 x4,`-s 2`,1024² 输入,`-a -B0`):
  | 测试 | 缓存写入前 | 结果 |
  |---|---|---|
  | 只取最优(慢测量) | `256:680` | 实测 679ms,缓存**保持 680**(不上调) |
  | 只取最优(更优值) | `128:230` | 实测 224ms → `128:224`(new best) |
  | 探针保留最优 | `64:50,256:680` + margin -1 | 重探,`probe: shape 64 -> ok [tile 61ms (keep cached best)]`,192/256 各降 8ms |
  | v4 兼容 | `v4 256 0 64,128,192,256` | 选 `uniform(nocost)` 25 块,md5 与 uniform256 参照一致,升 v5 |
  | 全量重探+确定性 | 删缓存 | 选 mixed(256+128) 35 块,两次运行 md5 均 `4c24fe70…`(与改动前一致),第二次零改写 |

### 切块预加载(-l 1)收益上限:实测 ≤0.4%,不值得依赖(2026-09-20 实测)
- 预取把下一块的 `convertTile`(裁剪/补边/颜色转换)与当前块推理重叠,收益上限 = `load` 占比。
- 实测(`[profile] load=`)大模型 64~256 档 0.002~0.173s,而总耗时 2.5~45s → **≤0.4%**;
  小模型同样量级。`-l 1` 有时反而更慢(小模型 64 档 +12%),因为预取线程与 CPU 后处理抢核。
- 结论:**只有 `convertTile` 相对推理变贵时才有意义**(推理极快的模型、超大 prepadding、
  昂贵重采样)。当前 `-l 1` 保持可选,不建议作为默认。
- 对照:`cpu/infer` 判据是"症状代理"(测 CPU 是否在干活),兼容官方 MNN,但需要基准档位;
  MNN fork 里的直接 OpenCL 回退计数是"精确信号",但只覆盖 image2d 这一种回退原因,
  且 `OPENCL_FALLBACK_LOG` 未编入当前 `libMNN_CL.so`(strings 为空)。两者互补,不互斥。

### 缩小插值 `-I`(AREA / LANCZOS4 / CUBIC):已落地,默认仍是 AREA(2026-09-20 实测)
- 起因:用户反馈"缩小用 Lanczos 似乎更好"。CLI 新增 `-I`(0=AREA 默认,1=LANCZOS4,2=CUBIC),
  仅当 `interp_scale < 1`(模型倍率 > 目标倍率)生效;放大恒用 CUBIC。默认路径输出与改动前
  **md5 逐字节一致**(`7f5ccbc0a9e6999a3783d1be980db624`),零回归。
- 实测(大模型 x4 + `-s 2`,tile 256,1024² 输入):耗时 AREA 18.05s / LANCZOS4 18.32s /
  CUBIC 18.12s → **Lanczos 只贵 1.2%**(重采样在 `post` 里约 17ms/块,推理是瓶颈)。
- 客观画质(同一输出,2048²):
  | 核 | 拉普拉斯方差(锐度) | 平均梯度 | 过冲像素%(T=4) | 最大过冲 |
  |---|---|---|---|---|
  | AREA | 739 | 18.43 | 0.074% | 14.4 |
  | LANCZOS4 | 1041 (+41%) | 18.84 | 0.263% (3.6×) | 22.3 |
  | CUBIC | 1037 | 19.03 | 0.209% | 21.8 |
- **关键事实:OpenCV 的 `resize` 缩小不展宽核**。用 numpy 复刻两种约定并与真机输出比对:
  LANCZOS4 非展宽 54.2dB / 展宽 37.1dB;CUBIC 非展宽 **77.7dB** / 展宽 38.4dB;
  AREA 57.2dB。即 OpenCV 把 8 抽头 Lanczos 当作**重建**核用在**抽取**上。
- 由此算出的白噪输入折叠(混叠)能量占比(2 倍抽取,输出奈奎斯特 0.25 cyc/src-px):
  AREA **22.2%** / CUBIC **40.9%** / LANCZOS4 **66.9%**;而正确展宽的核只要 2~4%。
  Lanczos 的"更锐"一半来自通带更平(H(.125)=0.994 vs AREA 0.924),一半来自把
  Nyquist 以上的能量折回(H(.375)=0.901,本该被抑制)——细密纹理上会出摩尔纹/拉链。
- 结论:**保持 AREA 为默认**(它是精确 2×2 面积平均,三者中混叠最小),LANCZOS4 作为
  "想要更锐"的可选档。若要"又锐又无混叠",需要**展宽核**(自定义可分离 Lanczos,支持域 8),
  OpenCV 不提供;当前不做。
- 真机验证:同一 `-I 1` 在 tile 128/192/256 下输出 PSNR 47.7~48.8dB(差异只在模型上下文/
  接缝处,与接缝 blend 量级一致)→ 逐块重采样**相位正确、无错位**。

### 判据设备自适应:基准档位替代固定阈值(2026-09-20,已真机验收)
- 问题:旧判据是硬编码 `cpu/infer ≥ 0.4`。该比值 ≈ **GPU 固有开销 + 回退算子占比**,固有开销随
  设备/驱动/模型而变(实测本机大模型 0.065~0.11、小模型 0.065~0.155),固定阈值在别的设备上必然
  偏松(误选回退档)或偏紧(误判 GPU 档)。用户要求"按设备实际性能动态调整"。
- 新判据:**基准档位** = 梯子上"推理足够长(infer≥300ms)因而比值可信"的档里**最小**的可信比值
  (取最小值而非首个采样值,可对"第一档就已轻微回退"自纠正)。判定余量
  `margin = max(0.20, 0.75×基准)`:绝对下限保证基准小时不被测量噪声误触,相对项保证慢设备
  (基准大)时判据跟着抬高。某档 `ratio ≥ 基准 + margin` 即认定算子回退 CPU,停在该档前一档。
- 兜底:基准未建立(首个可信档)而 `ratio ≥ 0.5` → 直接停在该档,不把它当基准(否则判据被抬高,
  后续部分回退会漏判)。`infer < 300ms` 的档不参与基准采样(固定开销占比失真)。
- 判定位置从**子进程移到父进程**:基准要在更小的已通过档上先测出来,而 fork 子进程只看得到自己
  这一档。子进程退出码恢复为 0=可用 / 1=失败(不再有 2);父进程从时序文件读每档 cpu/infer 判定。
- 本机实测分离度:大模型基准 0.083/0.096 → 回退档 0.597/0.619/0.864(margin 0.20);
  小模型基准 0.062/0.082 → 最大 GPU 档 0.111/0.155,**仍全部通过**。
- 验收:大模型探测 9.8s、停在 320(ratio 0.619 vs base 0.096)、选 **tile 256**;小模型 7.6s、选
  **1024** 不变。**两模型输出均与固定档参照逐像素一致(md5 相同)**。缓存 v4、`-A 1/2` 现算、
  固定 `-t` 路径均回归通过。
- **附带修复(重要)**:时序/水位回传文件原先硬编码 `/tmp/mnnsr-probe-water-XXXXXX`。实测 Android
  **app uid 对 `/tmp` 只有 x 无 w**(`run-as` 验证 Permission denied),而 GUI 正是以 app uid 运行
  CLI —— 回传文件会静默创建失败,导致回退判定与自适应余量**双双失效**(余量退回昂贵的进程内
  重跑)。adb shell 下 `/tmp` 可写,故此前真机验收从未暴露。现按
  **模型同目录 → 工作目录 → $TMPDIR → /tmp** 依次尝试(GUI 的 cwd 是可写的 cacheDir/realsr),
  全部失败才告警降级。已用 `run-as` 在真机 app uid 下验证文件确实落在模型同目录。

### 探针重写:自底向上 + 回退即停(2026-09-19,已真机验收)
- 旧设计自顶向下先测最大档,而最大档恰恰最贵:实测大模型 182s 里只有 45s 花在通过项上,
  其余全花在 512(回退)+ 1024/384(失败)上。
- 新设计:逐档**升序**真推理;某档失败或命中算子回退 CPU(判据见上,设备自适应)即停,上一档即最大
  可用档;下一档跨度按水位自适应(水位 ≤ maxAlloc/2 时跳档,上限 256;`64→128` 恒 64 步),故没有
  回退崖的模型不必走满全梯。
- 停止条件成立性:回退随 tile 单调(特征图只变大 → image2d 宽度只增),显存峰值同理。
- 代价:放弃旧设计"自顶向下对空洞免疫"(448-fail/512-ok 时仍能选 512),升序会停在空洞处选更小档;
  实测该空洞只在接近显存上限处出现,而那里的档本来就被回退/余量排除,实际影响可忽略。
- **仍保留逐档真实推理**:执行期分配失败/坏核只有真推理能暴露(两次廉价判定的教训见下)。
- 验收:大模型探测 **182s → 9.8s**,正确停在 320(cpu-fallback)、选 **tile 256**;小模型 10.1s → 9.1s
  (选 1024 不变);`-a256` 4.4s。**自动档输出与固定 256 逐像素一致(md5 相同)**。缓存 v4 联动正常
  (`v4 256 0 64,128,192,256`;`-A 1/2` 现算 192/128,零重探)。
- 附带修复:水位解析改为**锚点宽松解析**(只认 `step <n>` 与 `water live/peak`)。原固定 sscanf 因时序行
  新增一个 `cpu` 字段就静默失配 → 水位全取不到 → 自适应余量退回昂贵的进程内重跑(约 +125s)。
- 诊断增强:启动打印 `cl image2d limit`;`process tiles` 后打印每种推理形状的块数。
- 未复现项:用户报告的"运行期显存报错"在固定 384 跑 9 块时未复现(0 条 CL ERROR)。回退修复后
  GPU/CPU 混合执行消失,可能已消除;若仍出现需给出具体模型/tile/图大小/是否开调优。

### .cache.cl(OpenCL program binary)跨进程缓存:已定论——能用且有效(2026-09-19 A/B/C 实测)
- 疑问起点:「探测 379s 里 97% 是驱动首触 JIT、缓存暖不了」——**该判断是错的**。
- 实测(同一已验收二进制,x4.mnn,cap 256,冷/暖/再冷三段;三段输出 md5 完全一致、水位一致):
  - 首次触达 rung 的 resize(=JIT):冷 2047/1832/1919ms → 暖 971/1096/1078ms(**≈减半**);同进程二次 resize 恒 ~40ms。
  - 探测总耗时 12.74s(冷)→ 9.75s(暖)→ 12.33s(再冷);resize 合计 5888→3224ms,而 infer 合计恒 ~6.2s。
  - 结论:程序二进制缓存**确实跨进程生效**(暖跑无 "Load Cache file error"),但探测耗时主体是**真实推理**(安全隔离必须逐 rung 真跑),缓存只能省掉 JIT 那一小半;cap 越大推理占比越高。无需为此改架构。
- 附:`setCacheFile` 在缓存文件不存在时会打印 "Load Cache file error."(stock 行为,仅日志噪声)。

### 根因定性(已实验证实,推翻早期「调优缺陷」假设)
- CL ERROR -38/-52 的真正根因是显存:Adreno 750 的 CL_DEVICE_MAX_MEM_ALLOC_SIZE = 1024 MB(单次分配上限,总量 5.7GB 充足)。
- 峰值叠加机制:load() 按 tilesize² 预分配 → process() 换「有效区+2p」形状 → resize 期新旧分配并存 → 撞破 1GB 单次上限。
- 与调优无关(t=512 单形状、无 -T 也炸);Session_Memory_Collect 拦不住(回收在 resize 之后)。
- MNN OpenCL 的 CL 错误不传播:MNN_CHECK_CL_SUCCESS 只打印,runSession 恒 NO_ERROR,坏图静默落盘——验收必须查输出像素统计(std/max/黑块),CL 错误数不是充分条件。

### 已落地并真机验收(均已提交,见上「提交与分支」)
1. 健壮性补丁:runSession/copyFromHostTensor 返回值检查、失败中止并打印 tile 坐标、失败不写 cache/不写 .tuned、dcp.cpp 同样检查、main.cpp 失败时 outimage.release() 走 save 线程既有路径、process 入口重置 cancelFlag_(防 -l 1 预取死锁)。
2. 边界修复:512 图 + t=512 不再切 2×2——外侧上下文 pxe/pye 可降级(只影响边缘画质),接缝上下文 p 不可减(拼接正确性)。PSNR 验证通过。
3. fork 隔离探测(-a):OpenCL 分配失败会直接崩在驱动内部(进程内无法捕获,连 tombstone 都没有),探测改为每候选 fork 子进程、父进程按退出码判定。
4. 两步分配模拟:探测内先 resize T²(模拟 load)再 resize T-64(模拟 process 换形状),捕捉峰值叠加——单形状探测会误报 704 可用,两步后探得 384。
5. 余量(-A):默认 -1=自适应(实测水位/单次分配上限 ≥0.9 才扣 1 档);N>=0 固定扣 N 档(每档 64px,取 ≤maxSafe-N*64 的最大已验证 rung);极端场景加大档数换稳健性。缓存见上「余量缓存 v4」。
6. 加载期 loadTile=64 占位的尝试已撤销(flops 2.84T→23.44G,session 被钉死在占位形状,输出全黑)。

### 验收结果(大模型 Real-ESRGAN-anime x4,骁龙 8 Gen3 真机 192.168.6.106:46115)
- 冷探测:probed 384 → use 320(margin 1),43.1s,零 CL 错误,exit=0。
- 像素验收:输出 8192² std=76.67 非全黑、零 8×8 黑块、与 t=256 多块参照 PSNR 48.41 dB(接缝 blend 量级,预期)。
- 热跑:-a 二次运行读缓存(probe: tile 320 (cached),load 0.393s);无 -a 普通运行回归正常。

### 下一步(未做)
1. 上游遗留:MNN_CHECK_CL_SUCCESS 错误传播(fork 内改宏 + getLastClError())、MNN 侧 tune progress total 语义(OpenCLBackend.cpp:752 的 <0 保护使 done/total 恒等,GUI 调优进度条从第二形状起恒 100%)。
2. 调优通用化方向(讨论过未实施):TUNING_NONE 处理 + 预调优形状阶梯(NONE 走 exactMatch,不会误用近邻 LWS;localWSTune 近邻无距离阈值且不校验合法性)。
3. Windows 分支遗留:main.cpp 的 `_WIN32` getopt 串缺 `a/A/T/P/l/B/R/r/I/u`(仅 POSIX 分支完整);Android/GUI 不受影响。
4. GUI 目视确认:`-A` 下拉("探测余量")尚未在真机目视验证——本机(Linux)无 OCR、Compose 不暴露语义,只能靠单元测试 + 真机人工确认。
5. Vulkan 下自动切块**本就不可用**(既有缺陷,非本次引入):`-b 7 -a` 实测每一档都 fail(旧二进制八档全 fail), 最终回落 `-t`。新梯子在第一档即停(5s vs 走满八档)。已排除内存模式位因素(去掉 `MNN_GPU_MEMORY_IMAGE` 仍 fail),疑与 fork + Vulkan 驱动交互有关,待查。
6. ~~吞吐感知的形状选择~~ / ~~大小块混排~~ **已完成**(见「动态切块」「混合切块」两节,缓存 v5);
   ~~代价模型 JIT 偏差~~ 已由"只取最优值"缓解(生产实测必然低于探针冷启值,取 min 即自动修正,
   实测小模型 128:37→34ms、大模型 128:227→218ms)。
   遗留可做:探针跳档会漏测部分档(候选集不全);v4 旧缓存的未测档耗时保持未知;
   **未被选中的档拿不到新代价**(只取最优值后代码不再产生高估值,但旧缓存遗留的高估无法自愈,
   需删缓存重探;若要自动化,可考虑对"从未被选中的最大档"做一次廉价的单块校准 —— 注意必须
   放在所有 tile 处理完之后,否则会改变首窗包络/输出 md5)。

### 调优档位对比(2026-09-13 真机实测,-T -u 1=NORMAL 已落地)
- WIDE 118.1s vs NORMAL 18.8s(load 阶段单形状调优,快 6.3 倍);稳态热跑 16.4s vs 17.9s(NORMAL 慢 ~9%);输出 4096² 逐像素完全一致(max diff=0)。
- 注意:冷跑时调优与图片处理交错(process 阶段遇新形状继续调优,TUNE_PROGRESS 与 tile 百分比/ETA 交替出现,ETA 锯齿抖动)——冷跑总耗时受多形状调优支配,对比结论只看稳态。
- `-u` 仅 CLI;GUI 语义不变(勾选模型附加 -T 即 WIDE)。

### 探测提速教训(两次方案均被真机证伪并撤销,勿重试)
- 方案A「候选轮只查 RESIZE_STATUS、赢家才推理」:status 全过但执行期失败不可见,768 误判可用实跑 73 次 CL 错误输出全黑;且降档循环多次大尺寸推理反而更慢(234s vs 完整验证 51s)。
- 方案B「runSession 返回后扫描 stderr 管道的提交期 CL ERROR(fail-fast)」:t=64(一直可用)误判 fail → 探测放弃回落 t=512 → 73 次 CL 错误 + 段错误 + 残留进程。子进程读自己的 stderr 管道与父进程排空竞争,语义不可靠。
- 终局实现(已验收):错误直接注册为退出码 —— 子进程分配失败/推理返回错误/输出统计异常(全零、NaN)任一命中即 `_exit(1)`,父进程只看 waitpid 退出状态,无管道无日志解析。probe5:探测 39.8s(vs 基准 50.9s)、probed=384、零 CL 错误、输出 std=75.45 零黑块。
- 探测耗时结构:~40s 里大尺寸 fail 候选(576/448)的完整推理是必要成本——执行期失败唯有真实推理能暴露。
- 验收测试图已从 2048² 换为 t1024.png(1024²),大幅缩短验证周期。

### GUI 结构:主页选图统一多选, 目录批处理页已移除(2026-09-20)
- 起因:用户要求"主页选图支持批量, 替代目录批处理, 应用文本适当裁剪"。
- 主页"选图"统一走 `ACTION_GET_CONTENT + EXTRA_ALLOW_MULTIPLE`:选 1 张按单图处理
  (input.png/output.png + 保存按钮存相册), 多张则复制进 `<cache>/input.png/` 目录,
  由 `run20` 的 exportDir 分支整批导出到 `savePath`(空则回落 `galleryPath` = DCIM)。
- **关键修复**:多选选择器只选 1 张时系统只回 `data`(无 `clipData`), 旧代码只读 clipData,
  单选时静默无反应。现在两种形态都收, 统一交给 `handleSelectedImages`(内部按 1 张/多张分流)。
- 删除:`MainActivityBatch.kt`(目录输入/输出/自动目录名 UI + `startBatch`)、pager 第 2 页
  (底部导航栏与宽屏 NavigationRail 两处)、`CommandListManager` 的
  `supportsDirectoryMode`/`getDirectorySupported*`(67 行死代码)、设置页"一次选择多张图片"
  开关(多选已是唯一路径)与"处理目录使用的目录名"(`name3`)下拉、`SELECT_IMAGE` 请求码。
- 保留:`dirOutputFormat` + `R.array.dir_output_format`(主页多图导出仍用, 设置标题改名
  `multi_output_format`)、多图文件名 `name2`、`savePath`。
- 文案裁剪:中英各删约 30 条(`dir_*` 29 条 + `choose_mult_files`/`save_name3`/`name3` 数组,
  其中 7 条 `dir_*` 本已是死文案);`mnn_load_opt`/`max_tile_size`/`mnn_backend` 去掉括号说明。
  **关于页/日志的 `default_log`(约 5KB, 含完整 CLI 说明)未动**, 用户若要精简再动。
- 验证:`:app:assembleDebug` 与 `:app:testDebugUnitTest` 均通过;APK 内 aapt2 查 label 仍为
  `RealSR放大图片 (Fork)`;`resources.arsc` 里"目录批处理/处理目录/一次选择多张图片/处理目录
  使用的目录名"均 0 处, 新标签(切块预加载/最大切块大小/MNN 后端/多图输出格式)各 1 处。

### GUI 交互三改:选择持久化 / 多图附加算法名 / Fork 去括号(2026-09-20)
- **当前选择自动持久化**:主页模型/倍率/参数三个下拉原先只改内存里的 `selectCommand`,
  重启即丢(只有设置页写 sp)。新增 `MainActivity.applySelectCommand(index)`(内存 + sp 一起写,
  命名避开 `internal var selectCommand` 生成的 setter `setSelectCommand$app` 的 JVM 签名冲突),
  主页三处与设置页"默认命令"统一走它;设置页加 `LaunchedEffect(selectCommand)` 以类级状态
  同步本地显示(否则主页改完再进设置页会显示旧值)。
- **多图导出附加算法名**:`name2` 数组末尾追加两项(不动既有下标, 老配置不受影响):
  `原文件名-算法` / `原文件名-算法-时间`。算法名由新的纯函数
  `CommandParams.algorithmNameOf(cmd, label)` 给出: `-m` 指向模型文件(含 `/` 或
  .mnn/.bin/.param/.onnx)时取 `models-<名>/` 约定的 `<名>`(无该约定取模型文件名),
  否则交给 `extractModelName`(经典插值的 `-m nearest`、Anime4k 的 `-m ACNet` 是**方法名**,
  不能当路径, 故拼成 `Classical-nearest` / `Anime4k-ACNet`; magick 无 `-m` → `Magick`),
  再兜底到命令标签;只替换文件名非法字符, 中文保留。取不到算法名时不加后缀(避免尾部 `-`)。
- **Fork 标识去括号**:`RealSR放大图片 (Fork)` → `RealSR放大图片 Fork`,
  `RealSR BigImage (Fork)` → `RealSR BigImage Fork`。
- 单测:`CommandParamsTest` 增 2 例共 8 例全绿(覆盖 models- 约定、绝对路径、无约定取文件名、
  中文名、方法名回落、标签非法字符替换)。
- 发布包:`:app:assembleRelease`(R8, 254MB)→ `adb install -r` 覆盖安装(release 用 debug 签名,
  与已装版本签名一致、数据保留), 设备上 `base.apk` 与本地构建 md5 逐字节一致, 启动无异常。

### GUI 修正:宽屏导航选中标识 + 未选图禁止运行(2026-09-20)
- **宽屏侧栏选中项没有标识(根因是 miuix 用法, 不是主题)**:设备 2120×3000 @420dpi →
  横屏宽 1143dp ≥840dp, 实际走的是 `NavigationRail`(竖屏 808dp 才走底部 `NavigationBar`)。
  miuix 的 `NavigationRailItem` 有两条渲染路径: `state == null`(经典)时 tint 恒为
  `onSurfaceContainer`、字重恒 Medium, **选中与未选中完全同色** → 看不出当前页;
  只有给 `NavigationRail` 传 `state`(`rememberNavigationRailState`)进入"可展开"路径后,
  `NavigationRailItemExpandable` 才会给选中项画 `surfaceContainerHigh` 高亮胶囊。
  已按 demo 做法补上, 展开阈值也用 demo 的 `shouldExpandNavigationRail`(宽 ≥1200dp;
  本机 1143dp 故为折叠态, 但胶囊标识已生效)。注: 底部 `NavigationBar` 在 0.9.3 本就有
  选中态(全 alpha + Bold vs 0.4 alpha), 未改。
- **未选图仍能点"运行"**:`inputFile` 是普通 `var`(非 Compose 状态), 启动时只删了 input.png、
  而 `imagePath` 指向内置横幅图, "运行"按钮此前仅按 `!busy` 判断 → 空输入也照跑。
  新增 `MainActivity.hasInput`(mutableStateOf)+ `refreshHasInput()`(单图看 input.png 文件、
  多图看 input.png/ 目录非空), 在 `saveInputImage()` 成功处与 `handleSelectedImages()` 批量写入后
  刷新; 按钮改 `enabled = !busy && hasInput`, 并在 `runSelectedCommand()`(兜住其它调用路径)与
  `runMenuCommand()`(只拦命令串含 input.png 的; 基准测试自带图/重置缓存/看图不受影响)加同判据
  + 新增文案 `select_image_first`(请先选择图片 / Select an image first)。
- 验证:`:app:assembleDebug`、`:app:testDebugUnitTest`(8 例全绿)、`:app:assembleRelease` 均通过,
  发布包覆盖安装到 64a4bad0。真机 adb 取证(本机虽无 OCR, 但 uiautomator 能读到状态):
  ① `uiautomator dump` 里出现 `contentDesc="Expand navigation rail"` 节点 —— 该节点只由
  `state != null` 的展开式 rail 渲染, 证明已进入画胶囊的代码路径; 选中项内层 View 位于
  x=31px(=11.8dp)、宽 148px(=56.4dp), 与 miuix 折叠态公式 `(80-28)/2-14=12dp`、`28+2×14=56dp` 吻合;
  ② 像素采样(3000×2120 截图): 选中项胶囊区 rgb(232,232,232) vs 未选中项/侧栏底色 rgb(247,247,247)
  —— 胶囊确实被绘制且只画在选中项; ③ 未选图时 `运行` 容器 `enabled="false"`(与 `保存` 同为灰),
  用 `am start -a android.intent.action.SEND --eu android.intent.extra.STREAM file://…` 导入一张
  144×144 图后, 日志变 `当前显示处理前的图像 144x144` 且 `运行` 转为可用(只剩 `保存` 仍灰);
  重启(启动即删 input.png)后 `运行` 又回到灰。注: 侧栏项与按钮的点击注入在本机 adb 下不生效
  (事件被系统手势区截走), 故按钮状态是用 dump/像素取证而非点按。
- 发布包同步:`gh release upload v1.14.0 RealSR-NCNN-Android-GUI-armv8a-1.14.0.apk --clobber`
  (原始资产 263,445,933B/`9d7418ab…` → 本次 254,677,773B/`bc353a3f…`, 本地 sha256 与资产 digest 一致)。

### GUI 对齐 miuix demo 的六项(2026-09-20)
- 起因:用户要求照 miuix demo 改善页面布局(1–6); 并确认底部"小白条"属系统适配问题(应用不改)。
- **① 返回键**:新增 `BackHandler`(此前全应用 0 个 BackHandler/onBackPressed)——全屏预览优先退出
  全屏, 否则非首页先 `animateScrollToPage(0)`, 只有首页才真的退出(对应 demo 的
  `MainScreenBackHandler`)。真机:设置页 BACK → 回主页(进程存活); 首页 BACK → 退出到桌面。
- **② 宽屏紧凑标题栏**:新增 `AdaptiveTopAppBar`(照 demo 同名函数), 宽屏 `SmallTopAppBar`、
  窄屏大标题 `TopAppBar`; **保留 `defaultWindowInsetsPadding`**——本应用外层 Scaffold 是
  `WindowInsets(0,0,0,0)`, 顶部 inset 必须由标题栏自己处理(demo 宽屏传 false 是因为它的 Scaffold
  已把顶部 inset 通过 padding 交给页面)。真机:宽屏标题由"左对齐 y=221..319"变为"居中 y=118..180",
  内容整体上移 110px。顺带清掉 `MainActivityUi.kt` 里从未使用的 `SmallTopAppBar` import。
- **③ 滚动条**:三页都挂 `VerticalScrollBar(rememberScrollBarAdapter(listState))`(miuix 的 ScrollBar
  是 `@RequiresOptIn(WARNING)`, 用 `@file:OptIn(ExperimentalScrollBarApi::class)`)。真机像素:
  设置页滚动时右侧 x≈2982..2990 出现 rgb(222) 圆角滑块(y=1199..1702)。
- **④ LazyColumn**:三页由 `Column+verticalScroll` 换成 `LazyColumn` + `contentPadding`, 每段一个
  `item(key=...)`(主页 commands/actions/preview/log; 设置页 8 段; 关于页 2 段)。页面状态本来就
  hoist 在页面级, 故 item 化不影响状态。**条件项写法**:`if (cond) item(key=...) { ... }` —— item
  自带收尾括号, 不要再补一个 `}`(本次多补了一个, 编译报 `Unresolved reference 'item'` 且
  `Modifier.align` 收到 ColumnScope 而报类型不匹配)。
- **⑤ AnimatedVisibility**:联动设置项改淡入淡出(demo 全用这个)。真机双向验证:最大切块模式=
  自动择优 → "探测余量"出现/"最大切块大小"消失; 切回手动固定 → 反之。
- **⑥ 图标按钮 tooltip**:标题栏分享/停止/更多 用 `TooltipBox(text=...)` 包住(demo `MainPage` 做法)。
  注:adb 合成长按(`input swipe x y x y 900`)未弹出 tooltip(截图 diff 只有状态栏时钟与按压态),
  属注入长按不被 Compose 长按识别, 非代码问题——留待人工目视。
- 验证:`:app:assembleDebug` + `:app:testDebugUnitTest`(8 例全绿) + `:app:assembleRelease` 通过,
  发布包覆盖安装 64a4bad0; 另验 LazyColumn 化后 TextField 仍可聚焦输入(`input text "dsh"` 确实插入
  到光标处, IME `mInputShown=true`)、设置页下拉仍能打开并选中。发布资产已同步为本次构建
  (254,710,541B / `21550c5e…`)。
- 底部手势提示线(小白条):实测应用在亮/暗两种模式、横/竖屏下都把整屏(含 42px 导航区)画成自己的
  背景色, 内容不与提示线重叠; 全屏预览里 `hide(systemBars())` 生效(底部 45px 纯黑, 仅剩对比虚线)。
  用户确认"跟系统适配有关, 应用本身没有问题", 故不改。

### 小窗/全屏切换后布局不跟随(2026-09-20 真机复现并修复)
- 现象(用户报告):OPPO Pad 上把应用切到"小窗"再切回全屏后, 布局变成手机布局; 再切小窗又变回 pad
  布局; 再进全屏仍是手机布局, 只能重启应用恢复。
- 真机复现取证(坏状态当时还留着):应用窗口 3000×2120、`mGlobalConfig`/`CurrentConfiguration` 都是
  `w1143dp h776dp ... mWindowingMode=fullscreen` —— **配置是正确的**; 但 uiautomator dump 显示的是
  窄屏分支(无 NavigationRail、有底部导航栏、大标题左对齐于 x=68)。→ 根因不是配置没更新, 而是
  Compose 的 `LocalWindowInfo.containerSize` 停在小窗时的值(它只在配置**派发到 Compose 视图**时刷新,
  这条 OEM 小窗路径没走到), 且此后没有任何事件再刷新它 → 永远错, 只能重启。
- 修复:宽屏判定不再读 `LocalWindowInfo.containerSize`, 改用 `BoxWithConstraints` 的**真实测量约束**
  (`maxWidth`/`maxHeight`, 阈值仍与 miuix demo 的 `shouldShowSplitPane` 一致: >=840dp, 或 >=600dp 且
  纵横比 <1.2)。约束来自每次测量, 窗口一变(哪怕没有配置变更)就跟着变。两个坑:
  ① `BoxWithConstraintsScope` 的 maxWidth/maxHeight 在嵌套 lambda(Scaffold 的 content/bottomBar)里
     不能隐式访问(Kotlin 报 "cannot be called in this context with an implicit receiver"), 故在
     BoxWithConstraints 顶层取出成 `containerWidth`/`containerHeight` 再用; 侧栏展开判定
     (`expandRail >= 1200dp`)也一并提到顶层。
  ② 顺带删掉不再使用的 `LocalWindowInfo`/`LocalDensity` import。
- 验证(真机, 新构建):全屏 3000×2120(1143dp) → PAD(rail + 居中紧凑标题); `wm size` 缩到
  1000×1400(381dp) → PHONE(底部栏 + 大标题); 1100×1800(419dp) → PHONE; `wm size reset` 回
  3000×2120 → PAD。两个方向都跟随、无残留。**OEM"小窗"路径本身由用户在设备上手动验证** ——
  adb 触发不了 OPPO 小窗:`am task resize` 对 fullscreen task 是 no-op(退出码 0 但 bounds 不变)、
  `am start --windowingMode 5` 被忽略(singleTop 且已在栈顶)、最近任务卡的 ⋮ 坐标点不到。

### 原生 x2 Real-ESRGAN 入库 + 其他倍率档位盘点(2026-09-20)
- 起因:用户指出"esrgan 没有 x2 放大倍率",并要求同时搜索其他模型有没有其他倍率档位。
- 现状盘点:入库的 ESRGAN 系里只有 v2-anime(x2+x4)与 SourceBook(x2)有原生小倍率;
  `models-Real-ESRGAN`(RealESRGAN_x4plus)只有 x4 —— 它的 x2 此前是 `-s 2` 由 x4 模型
  **降采样**得到(`real-esrgan-x2(downsample)`),并不是原生 x2 模型。官方也只有 x2plus 一个
  非 x4 权重,故 Nomos8kSC / MoeSR / animevideov3 的 x2 仍只能靠降采样,无法补原生。
- 修复:补入官方 `RealESRGAN_x2plus.pth`(67,061,725B,sha256 `49fafd45…`,与 OpenModelDB
  `2x-realesrgan-x2plus` 记录逐字节一致)→ `models-Real-ESRGAN/x2.mnn`(33,583,912B);
  COMMAND_0 第 2 条 `x4.mnn -s 2` → `x2.mnn -s 2`,style_array 第 2 条
  `real-esrgan-x2(downsample)` → `real-esrgan-x2`。x3 无原生模型,继续由 x4 降采样(不变)。
  默认 `selectCommand=2` 因此从"x4 降采样到 x2"变成"原生 x2":名义倍率不变、画质更好。
- 转换:本地工具链 `/home/bdy/mnn-convert/convert.py` + `/home/bdy/mnn-venv`(mnnconvert 3.6.1),
  参数与 Space 一致:**ONNX dynamic axes + MNN convert `--fp16`**(fp16 只减体积)。产物
  `RRDBNet scale=x2 channel=3`,opset 18。
- 正确性验证:
  - 数值(本机 Python MNN 3.6.1 vs PyTorch/spandrel 原模型,同一 256² 随机输入):输出
    1×3×512×512(恰好 2×),**PSNR 59.84 dB、maxdiff 0.0023**(fp16 量化量级)→ 转换忠实。
  - 真机(64a4bad0,mnnsr-min):`in512.png -s 2` → 1024×1024、零 8×8 黑块、std 70.6
    (输入 71.5);与"x4 降采样到 2"的输出 mean|diff| = 17.6 → 确是另一个模型。
  - 往返保真(256→512 与原 512 比):x2plus PSNR 17.4dB/锐度 601,x4 降采样 18.2dB/锐度 1725。
    x2plus 偏"软"是模型性格(保真向、少锐化),非转换问题——数值一致性已单独证实。
- 端到端真机验收(64a4bad0,`assembleRelease` → `install -r` 覆盖安装,设备 base.apk md5 与本地一致):
  - 资源/dex:APK 内 `style_array` size=54 且 [2]=`real-esrgan-x2`;dex 内出现
    `... -m models-Real-ESRGAN/x2.mnn -s 2 -P 10`。
  - 资产释放:`AssetsCopyer` 对**不存在**的文件无条件拷贝(`writeFile` 只在 `file.exists()`
    且 skipExistFile 时跳过),故升级也能拿到新模型——实测 app cache 下
    `models-Real-ESRGAN/x2.mnn` 已生成且 md5 与构建内资产一致(`57784c13…`),x4.mnn 因已存在被跳过。
  - UI(`uiautomator dump`,本次文本可见):主页显示 `当前选择模型 real-esrgan` / `放大倍率 x2`,
    **没有"其他参数"下拉** → x2 是原生档而非 `(downsample)`;导入 512² 图后"运行"转为可用。
  - 真跑(点"运行",见下 tap 技巧):日志
    `search model: models-Real-ESRGAN/x2.mnn` → `scale=2, w/h/c 512/512/3 -> 1024/1024/3` →
    `process tiles: 25 infer ... maxTile: 128` → `finish, use 16.687 second, MNNSR-Real-ESRGAN-x2`,
    标题栏变"完成"、出现"全屏预览"。**原生 x2 在应用内完整可用**。
    注:该 x2 模型内部特征图宽只有 2×tile,故自适应探测在 shape 192 就判 CPU 回退(选 128);
    与 x4 模型停在 320/选 256 的结论不冲突,是同一判据在不同倍率下的正确表现。
- **修正一条旧结论(adb 点击)**:此前记录"侧栏项与按钮的点击注入在本机 adb 下不生效"——
  实测 `input tap` 确实无效,但 **`input swipe X Y X Y 60`(同点按下/抬起)能正常触发 Compose 点击**
  (本次"运行"就是这样点到的:按钮立刻变 disabled、`mnnsr-ncnn` 子进程出现)。今后 GUI 真机验收
  一律用这个手法,不必再退回纯静态取证。
- 回归测试:`StyleArrayConsistencyTest`(4 例)直接读源码文件并**用真实 COMMAND_0+style_array
  构造 CommandListManager**,校验 ① 两数组等长;② `-m` 文件名内嵌倍率 == `-s` 时标签不得带
  `(downsample)`;③ real-esrgan 的 x2/x3/x4 各指向正确模型;④ 走完
  `expandMnnsrDownsampleVariants` 后 real-esrgan 的倍率集合恰为 {x2,x3,x4} 且 x2 无参数维度。
  已反向验证:把标签改回 `(downsample)` 后 4 例中 2 例失败 → 测试非空。
- 其他倍率档位搜索结论(OpenModelDB 671 个: x1 158 / x2 166 / x3 8 / x4 324 / x8 13 / x16 2;
  配套仓库 `tumuyan2/realsr-models`):本应用目前**完全没有 x1 与 x8 档**。候选(均原生、需自行转换):
  x8 = 仓库的 `models-ESRGAN-8x_NMKD-Typescale_175k`、`models-ESRGAN-TGHQFace`,或 OpenModelDB 的
  `8x-ESRGAN`/`8x-NMKD-Typescale`/`8x-TGHQFace` 等 11 个 ESRGAN 系;x1 = 仓库的
  `models-ESRGAN-MangaJPEGHQ-fp16`(去 JPEG 伪影)与 3 个 1x 去噪/修补模型,OpenModelDB 有
  107 个 ESRGAN 系 1x。**每个 mnn ≈ 33MB,全量入库会让 APK 明显变大**,故本次只补 x2,其余按需再加。

### 审查修复批次 1-3(2026-10-18~19,详见 .review/FIXES-batch1/2/3.md)
- 起因:前后端只读审查(明细见 .review 下的 REVIEW/frontend/backend/crosscut),去重后 P0=1、P1=18、P2≈27、P3≈19。
- **批次 1(数据正确性 + 崩溃)**:`runGroup` 失败传播(此前失败仍写半成品并 exit 0)/预取死锁;
  MNNSR+DCP 指针初值与 `load()` 返回值检查(坏模型从 SIGSEGV 变 rc=255);5 个模块的
  `char modelpath[256]+sprintf` 改 `path_t`;`system("mkdir -p")` 改 `std::filesystem`;
  退出码契约(解码/写盘失败计 `g_failed_results`);FileProvider root + 分享兜底;资产 `.tmp+rename`;
  "重置缓存"只删探测/调优缓存。真机 A/B:注入 tile 失败时旧代码 exit 0 + 全黑图,新代码 exit 1 不写输出。
- **批次 2(GUI 生命周期 + 功能静默失效 + 构建)**:停止按钮杀整棵进程树(shell 自报 pid → /proc 收后代 → SIGKILL),
  任务令牌取代共享 `taskCancelled`;转屏不再删 input/output;369MB 资产释放异步化 + `assetsReady` 门禁;
  隐藏程序下标错位(命令/标签同源过滤)+ `rebuildCommandList()`;`extraCommand` 成对写入(此前只写标签);
  HEIF 4096 尺寸保护;`-I` GUI 入口;JPEG EXIF 摆正(**TIFF 已被 OpenCV 摆正,再解析会转两次**);
  `assets.cmake` 不再 `copy_directory` 整个构建目录(assets 瘦身 −38.4MB/687 文件);CI 触发修正 + 产物断言。
- **批次 3(健壮性/交互/工程化)**:`-P` 0..64 校验 + tile 几何防御;缓存 `ifstream+getline` + 原子写;
  `-a` 尊重显式 `-t`(`userTileCap`);探测 `waitpid` 超时;`runCommand` 补 cwd/退出码;`onError` 不再被
  `onCompleted` 覆盖;基准测试可停止且不覆盖输入;`onNewIntent`;"保持屏幕常亮"生效;
  CI libc++ ABI 断言;proguard 死规则清理。versionCode 54→55。
- 真机关键数据:停止后 1s 内无 CLI 进程;转屏保留输入;隐藏程序后命令与显示一致;
  EXIF=6 的 480×640 JPEG 输出 1920×1440(旧 1440×1920),无 EXIF 图 md5 不变。

### 审查修复批次 4(2026-10-22,CPU 探测/运行时一致性/GUI 收尾)
- **CPU 后端的 `-a` 探测改进程内**(mnnsr.cpp):fork 出的探测子进程在 CPU 后端会卡死(继承 MNN CPU 线程池),
  批次 3 只能靠 60s 超时兜底 → 白等。现在按"会话实际解析出的后端"二分:
  GPU 保持 fork 隔离(已验收的安全边界,逐字未改),CPU 直接进程内 `runRung`。
  配套三点必须一起改(否则进程内探测拿不到结果):① `cpu/infer` 回退判据只对 GPU 生效
  (CPU 上该比值 ≈ 线程数,实测 7.06,第一档就误判"算子回退"→ `no rung usable`);
  ② CPU 的余量恒 0(LIVE/PEAK 在 CPU 恒 0,余量语义无对象,也省掉一次进程内重跑);
  ③ CPU 探测加 20s 时间预算(`kCpuProbeBudgetMs`,按上一档墙钟 × r² 外推预判;跑满 64..1024 要 16 分钟)。
- **真机 A/B**(同一命令 `-b 0 -s 4 -P 10 -a -i in.jpg`):
  | | 批次 3 | 批次 4 |
  |---|---|---|
  | 探测 | `shape 64 TIMEOUT after 60.0s` → give up | 64/128/192/256 全 ok,**16.46s** |
  | 结果 | 回落 `-t` 256,无 rung 表 | `use tile 256` + 代价表 → 选 **shape 192**(12 块) |
  | 总耗时 | **106.1s** | **52.2s(−51%)** |
  缓存 `v5 256 0 64:388,128:1395,192:2698,256:5483`;`-a` 输出 md5 == `-t 192` 输出(**逐字节相同**);
  `-t 128` 仍 `6013dd27…`;GPU `-b 3 -a -t 256` 的 rung/水位/margin/最终 tile 与批次 3 逐行一致。
- **随包 ncnn 运行时与链接期对齐**(这是批次 3 遗留的真问题,根因比预期严重):
  assets 里的 `libncnn.so` 是 **ncnn 1.0.20250503**(10,223,936B),而所有 ncnn 二进制实际链接的是
  3rdparty 的 **1.0.20260526**(9,968,704B) —— 等于 APK 一直在跑一年前的 ncnn;没炸只因
  5 个二进制需要的符号两库都齐(实测 54/54)。
  修复:新增 `RealSR-NCNN-Android-CLI/CMake/sync-runtime-libs.cmake`
  (同步 `libncnn.so`/`libc++_shared.so`;`-DCHECK=ON` 只检查漂移),并挂到 `assets.cmake` 的 POST_BUILD,
  以后构建 ncnn 模块会自动把**本次链接的**库同步进 assets。`libomp.so` 刻意不同步
  (只有预编译 magick 需要,仓库无权威来源,只告警)。
  真机 A/B(4 后端 × CPU/GPU,LD_LIBRARY_PATH 切库,含空库负向对照):`resize` 与 `srmd-gpu` **逐字节相同**;
  `realsr` 52.31/55.85dB、`realcugan` 93.29/61.92dB(maxdiff ≤15/255)—— 均**小于同一库内 CPU↔GPU 的差异**
  (realsr 50.4dB、realcugan 7.05dB),属 ncnn 跨版本 kernel 舍入量级,判定无质量回归。
  **副作用**:realsr/realcugan 的输出 md5 会与旧版本不同(像素级差异,P SNP ≥52dB);srmd/resize 不变。
- **GUI 收尾**:
  - 全屏对比层改由状态订阅驱动重绘:绘制 lambda **读取** `bottomScale/bottomCenter`(读取即订阅),
    回调里的 `PointF` 一律**拷贝**再存(库会复用实例,直接赋值 Compose 认为没变),初值 0 表示"未上报"。
    注:本机**未能复现**"对比层冻住"(旧代码靠 `onDescendantInvalidated` 传播恰好也能重绘,属实现细节),
    故这是"把实现细节换成契约"的加固,不是可复现 bug 的修复。
  - 预览 `SubsamplingScaleImageView` 加 `onRelease = { recycle() }`(退出全屏/换图不等 GC)。
  - `LabelEditorActivity`:`items(..., key = { it.model })`、删私有 `Int.dp`/`Float.sp` 与未用 import。
  - `values-zh` 补 `format` 数组(此前中文界面"保存格式"回退英文)。
  - **删掉死设置"输入命令"输入框**(`defaultCommand`):只写 sp、全仓库无读取方,与
    "在命令列表中添加命令"(`extraCommand`,批次 2 已修好)重复。
  - 通知 id 冲突:结果通知与前台服务通知都用 1 → 结果通知会顶掉"处理中"通知;改为 2。
  - `UriUntils.queryAbsolutePath` 改 try-with-resources(此前成功返回时 Cursor 泄漏)。
- **Resize-CLI 头文件副本**:确认该工程**当前无法构建**(cmake_minimum_required 3.4.1 被 CMake 4.x 拒、
  缺 `libwebp` 子模块、`main.cpp` 的 `stbi_write_jpg` 传了 7 个参数),故不能"删副本改 include";
  改为让副本与公共头**逐字节一致**(补 `<cstring>`/`__APPLE__` 分支/扩展名修复),两处加"镜像/同步"注释
  与同步时公共头 md5,便于漂移检查。**建议后续整个删掉 `Resize-CLI/`**。
- **版本**:versionCode 55 → **56**(assets 的 `libncnn.so` 变了,不递增则已装用户拿不到)。
  真机:覆盖安装后启动即刷新 65 个 assets 文件、无 ANR;分享 orientation=6 的 JPEG 运行正常
  (`exif: orientation 6, 480x640 -> 640x480`,exit 0)。
- **SRMD 的 `-g -1` 改为明确报错**(批次 4 收尾):SRMD 是 Vulkan 专用的 —— `SRMD::load()` 无条件
  `new ncnn::Pipeline(net.vulkan_device())`、`process()` 也直接从 `net.vulkan_device()` 取 allocator 并跑
  自定义 pre/postproc shader,没有 Vulkan 设备就是空指针解引用(实测 `-g -1` 在 `Pipeline::Pipeline` 里 SIGSEGV)。
  现在打印 "srmd-ncnn requires Vulkan: -g -1 (CPU) is not supported..." 并 exit 255(不再是误导性的
  "invalid gpu device");`-g 99` 仍报非法设备,默认 Vulkan 路径不变。**真要支持 CPU 得把 process() 从
  Vulkan allocator/shader 上移植下来, 不在本次范围**。GUI 继续把 srmd 排除在"优先 CPU"之外(注释已写原因)。
  versionCode 56→**57**(srmd-ncnn 资产更新)。
  注:该模块已于同日**整体删除**(见「死代码清理」第二轮), 上述修复与结论仅作历史记录。
- CI 的 `NCNN_URL` 已从 `ncnn-20250503` 更新到 `ncnn-20260526`(与 3rdparty 一致)。
- 仍未覆盖:全屏对比层的"缓慢 pinch 缩放"路径(adb 注入不了双指,只能用双击验)。

### 死代码清理(2026-10-22)
- **删除 `Resize-CLI/`**:它是 `RealSR-NCNN-Android-CLI/Resize` 的旧 demo 副本,长期无法构建
  (cmake_minimum 3.4.1 被 CMake 4.x 拒、缺 `app/src/main/jni/libwebp` 子模块、
  `main.cpp` 的 `stbi_write_jpg()` 传了 7 个参数而 API 是 6 个);功能已由 Resize 模块覆盖。
- **删除 `RealSR-NCNN-Android-CLI/Waifu2x` 模块 + `waifu2x-ncnn` 资产**:GUI 从未接入它
  (无预设命令、无"隐藏程序"项、`buildExtraCommands` 也不会生成),5.3MB 二进制白躺在 assets 里。
  waifu2x 模型仍可通过 MNN-SR 的 `.mnn` 使用(应用内文案本来就这么写)。
  连带删除 `settings.gradle` 条目、`assets/scripts/build-waifu2x.sh`、`test-waifu2x.bat`、
  `test-all.{bat,sh}` 的 waifu2x 分支;README 的"7 个模块"与 assets 树同步更新。
  (当时**保留**了 RealSR / SRMD 模块,理由是“仍出现在隐藏程序里、可手写调用”;该判断在第二轮被推翻,见下。)
- GUI 死代码:15 条无引用字符串(旧线程设置、旧菜单项,以及上一批删掉的"输入命令"框残留)、
  `name3`/`previewHeight` 两个只写不读的字段、`CommandListManager.genCmdFromModel()`(ncnn 模型
  扫描遗留)、`CommandBuilder.buildArray()`、`Theme.kt` 的 `isInDarkTheme/KeyColors/keyColorFor`、
  未引用的 drawable。**`command_warn` 没删**:"添加命令"框确实是原样交给 sh 执行的,现在把这条
  风险提示显示在该输入框下方。
- 结果:release APK 258MB → 256MB;单测 20/20;真机 share→run 仍 exit 0。

#### 第二轮:RealSR / SRMD 后端(2026-10-22 同日)
- **判定依据(推翻了第一轮的“保留”)**:`COMMAND_0` 里从来没有 `realsr-ncnn` / `srmd-ncnn` 预设命令;assets 里也没有 `models-RealSR` /
  `models-SRMD` 模型目录(两个二进制压根没模型可用);而“自定义模型目录”扫描自从全靠 MNN 后只认 `.mnn` 并只生成 `mnnsr-ncnn` 命令。
  即用户手写 `./realsr-ncnn` 也没有可用模型,故两个二进制在应用内**完全不可达**。
- 删除:`RealSR-NCNN-Android-CLI/RealSR/`(10 文件)、`SRMD/`(18 文件)、assets 里的 `realsr-ncnn`(5,366,104B)与 `srmd-ncnn`(5,428,312B)。
- GUI 同步:`PROGRAM_REALSR`/`PROGRAM_SRMD`、`ALL_PROGRAMS`(全仓库无引用)、两个“隐藏程序”开关
  (`hide_realsr`/`hide_srmd` 中英文案)、`run20` 与 `CommandParams.injectParams` 的正则分支、以及
  “srmd 不注入 `-g -1`”的特例。
- 构建/CI:`verifyBundledAssets` 与 `.github/workflows/android.yml` 的必需清单同步去掉两个文件。
- 脚本:删 `build-realsr.sh`/`build-srmd.sh`/`test-realsr.bat`/`test-srmd.bat`;`test-all.{sh,bat}` 去掉对应测试块
  (`bash -n` 通过);`report.md`/`test-windows.md` 同步(顺带清掉 report.md 里早已不存在的
  `test-all-new.bat`/`waifu2xreference.cpp` 条目)。
- **versionCode 仍为 57**:本轮只从 assets **删除**文件、不新增需要释放的东西,递增只会让
  所有已装用户白重写 300MB。已装用户 cache 里残留的旧二进制无害(无人调用),想清可直接清应用数据。
- 结果:release APK 268,390,810B → **264,247,822B**(−3.95MB;解压后 −10.8MB)。
- 验证:`:app:testDebugUnitTest` **20/20**、`:app:assembleRelease` 通过;真机(64a4bad0)覆盖安装后
  `base.apk` 与本地构建 md5 逐字节一致;设置页“隐藏程序”只剩 5 项
  (realcugan/mnnsr/resize/magick/anime4k);主页模型下拉 8 项不变;导入 640×480 图跑 real-esrgan x2
  → `finish, use 6.593 second`, 标题变“完成”, 无崩溃。
- 本地顺手清理:`.dl-tmp/build-RealSR`、`build-SRMD`、`build-srmd-b5`(共 95MB 旧构建产物)。

### 设备与工具
- 真机 adb(USB):`64a4bad0`(OPD2404,骁龙 8 Gen3,横屏 3000×2120);测试环境 `/data/local/tmp/mnnsr_test/`(mnnsr-diag=已验收二进制、mnnsr-v4=v4 验证二进制、模型、测试图)。旧记录 192.168.6.106:46115 已不适用。
- 本地构建:CLI 交叉编译(NDK 29)`cmake -G "Unix Makefiles" -DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DCMAKE_BUILD_TYPE=Release -S RealSR-NCNN-Android-CLI/MNN-SR/src/main/jni -B .dl-tmp/mnnsr-build-mainline && make -j4`(产物 mnnsr-ncnn;POST_BUILD 自动把 mnnsr-ncnn + libMNN*.so 拷进 GUI assets,无需手动);MNN 运行时重建见 `MNN-SR/mnn/build-mnn-android.sh`;GUI `./gradlew :app:assembleRelease`;单元测试 `./gradlew :app:testDebugUnitTest`。GUI 资源目录 `app/src/main/assets/` 仍为 gitignore。
- 探测缓存 `.tile<tag>` 现为 **v5**(`v5 <maxSafe> <adaptiveMargin> <rung:单块ms,...>`,未知记 -1),
  改 `-A` 立即生效、零重探;v4 仍可读(无耗时 → 退回"最大安全档",一次真实运行后自动升级为 v5);
  v1/v2/v3 一律重探。
- 本机为 Linux:无 OCR(Vision 需 macOS)。**但 uiautomator dump 在本机能读到 Compose 的文本/状态**
  (模型名、倍率、按钮 enabled 等),配合 `input swipe X Y X Y 60`(同点按下/抬起,能触发 Compose 点击;
  `input tap` 不行)即可做 GUI 真机自动化验收;截图只用于像素取证(如选中胶囊底色)。
