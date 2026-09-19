# RealSR-NCNN-Android 项目备忘

## MNNSR 当前状态:动态最大切块探测 + 余量缓存(v4)+ GUI -A 已验收并提交(2026-09-19)

### 提交与分支
- 工作区(feat/mnn-backend):`59b7f93` 稀疏探测/水位回传/Vulkan maxAlloc 余量 → `842767f` v4 切块缓存按当前 -A 现算 → `a26bf46` GUI -A 透传 + 单元测试。
- MNN fork(`~/MNN-3.6.1-tune`,分支 `mnnsr-accounting`,基于 alibaba/MNN 3.6.1 `d407447`):`6096114` 进程级显存统计(MEMORY_LIVE=6/PEAK=7)+ 全局调优进度回调 + Vulkan maxAlloc 暴露 + GeometryCrop 负 pad 修复。
- GUI 资源 `app/src/main/assets/` 被 .gitignore:二进制(mnnsr-ncnn / libMNN*.so)不入库,构建需自行产出并拷入。

### 余量缓存 v4(2026-09-19,已真机验收)
- 背景:v3 缓存存的是**已扣余量的最终 tile**,缓存命中时新 `-A` 被静默忽略(实测 `-A 2` 仍用 256)——GUI 余量开关形同虚设。
- v4 格式:`v4 <maxSafe> <adaptiveMargin> <rung,...>`;读取时按调用方当前 `-A` 现算:
  生效 tile = 完整已验证集合中 ≤(maxSafe - 余量档*64) 的最大 rung;余量档取 `-A N`(N>=0)或缓存里的自适应档(`-A` 缺省)。改余量**立即生效、零重探**。
- 自适应档在每次探测尽量算出(ladder 水位回传免费);固定档不做昂贵的进程内重跑兜底,记 -1,此后请求自适应则重探。旧格式 v1/v2/v3 一律重探。
- safeRungs_ 仍裁剪到 ≤生效 tile(切块 snap 不得越界),未裁剪的完整表只进缓存负载。
- 真机验证(x4.mnn):v3 被拒→重探→`v4 512 1 64,128,256,384,512`;该缓存下 `-A 1/2/3`→384/384/256、cap256 下 `-A 0/1/2/3`→256/128/128/64 且 adaptive→128,均无重探、缓存不被改写;adaptiveMargin=-1 请求自适应 / 损坏 rung 表 → 均重探重写;全量探测仍判 tile 384(margin 1,adaptive),阶梯与决策与验收前一致。
- 注:`-A` 的"档"语义是每档 64px(非 rung 表位置),故稀疏表有空洞时 `-A 1` 与 `-A 2` 可能同值(与探测期算法一致)。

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
3. Windows 分支遗留:main.cpp 的 `_WIN32` getopt 串缺 `a/A/T/P/l/B/R/r/u`(仅 POSIX 分支完整);Android/GUI 不受影响。
4. GUI 目视确认:`-A` 下拉("探测余量")尚未在真机目视验证——本机(Linux)无 OCR、Compose 不暴露语义,只能靠单元测试 + 真机人工确认。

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

### 设备与工具
- 真机 adb(USB):`64a4bad0`(OPD2404,骁龙 8 Gen3,横屏 3000×2120);测试环境 `/data/local/tmp/mnnsr_test/`(mnnsr-diag=已验收二进制、mnnsr-v4=v4 验证二进制、模型、测试图)。旧记录 192.168.6.106:46115 已不适用。
- 本地构建:CLI `cmake --build /tmp/opencode/mnnsr-build`(源目录=MNN-SR/src/main/jni,Release;产物 mnnsr-ncnn);GUI `./gradlew :app:assembleRelease`;单元测试 `./gradlew :app:testDebugUnitTest`。二进制需手动拷入 `RealSR-NCNN-Android-GUI/app/src/main/assets/realsr/`(该目录 gitignore)。
- 探测缓存 `.tile<tag>` 现为 v4(`v4 <maxSafe> <adaptiveMargin> <rungs>`),改 `-A` 立即生效;v1/v2/v3 一律重探。
- 本机为 Linux:无 OCR(Vision 需 macOS),Compose 界面不暴露 accessibility 语义——GUI 只能靠单元测试 + 真机人工目视,不能靠 adb 自动化点按。
