# RealSR-NCNN-Android 项目备忘

## MNNSR 当前状态:动态最大切块探测已验收(2026-09-13),待提交

### 根因定性(已实验证实,推翻早期「调优缺陷」假设)
- CL ERROR -38/-52 的真正根因是显存:Adreno 750 的 CL_DEVICE_MAX_MEM_ALLOC_SIZE = 1024 MB(单次分配上限,总量 5.7GB 充足)。
- 峰值叠加机制:load() 按 tilesize² 预分配 → process() 换「有效区+2p」形状 → resize 期新旧分配并存 → 撞破 1GB 单次上限。
- 与调优无关(t=512 单形状、无 -T 也炸);Session_Memory_Collect 拦不住(回收在 resize 之后)。
- MNN OpenCL 的 CL 错误不传播:MNN_CHECK_CL_SUCCESS 只打印,runSession 恒 NO_ERROR,坏图静默落盘——验收必须查输出像素统计(std/max/黑块),CL 错误数不是充分条件。

### 已落地并真机验收(工作区未提交,基线 ceb4b84)
1. 健壮性补丁:runSession/copyFromHostTensor 返回值检查、失败中止并打印 tile 坐标、失败不写 cache/不写 .tuned、dcp.cpp 同样检查、main.cpp 失败时 outimage.release() 走 save 线程既有路径、process 入口重置 cancelFlag_(防 -l 1 预取死锁)。
2. 边界修复:512 图 + t=512 不再切 2×2——外侧上下文 pxe/pye 可降级(只影响边缘画质),接缝上下文 p 不可减(拼接正确性)。PSNR 验证通过。
3. fork 隔离探测(-a):OpenCL 分配失败会直接崩在驱动内部(进程内无法捕获,连 tombstone 都没有),探测改为每候选 fork 子进程、父进程按退出码判定。
4. 两步分配模拟:探测内先 resize T²(模拟 load)再 resize T-64(模拟 process 换形状),捕捉峰值叠加——单形状探测会误报 704 可用,两步后探得 384。
5. 余量(-A,默认 0 档=不加余量,用户指定):两步模拟已覆盖最坏情况,探测值直接可用;极端场景可设 1~2 档换稳健性。写 <model>.tile<backendtag> 缓存。
6. 加载期 loadTile=64 占位的尝试已撤销(flops 2.84T→23.44G,session 被钉死在占位形状,输出全黑)。

### 验收结果(大模型 Real-ESRGAN-anime x4,骁龙 8 Gen3 真机 192.168.6.106:46115)
- 冷探测:probed 384 → use 320(margin 1),43.1s,零 CL 错误,exit=0。
- 像素验收:输出 8192² std=76.67 非全黑、零 8×8 黑块、与 t=256 多块参照 PSNR 48.41 dB(接缝 blend 量级,预期)。
- 热跑:-a 二次运行读缓存(probe: tile 320 (cached),load 0.393s);无 -a 普通运行回归正常。

### 下一步(未做)
1. 提交当前改动(5 文件:dcp.cpp / main.cpp / mnn_utils.hpp / mnnsr.cpp / mnnsr.h)。
2. GUI 侧改动(用户已确认:仅在 CLI 验收成功后进行)——加 -a/-A 透传或界面开关。
3. 上游遗留:MNN_CHECK_CL_SUCCESS 错误传播(fork 内改宏 + getLastClError())、MNN 侧 tune progress total 语义(OpenCLBackend.cpp:752 的 <0 保护使 done/total 恒等,GUI 调优进度条从第二形状起恒 100%)。
4. 调优通用化方向(讨论过未实施):TUNING_NONE 处理 + 预调优形状阶梯(NONE 走 exactMatch,不会误用近邻 LWS;localWSTune 近邻无距离阈值且不校验合法性)。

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
- 真机 adb:192.168.6.106:46115,测试环境 /data/local/tmp/mnnsr_test/(mnnsr-probe、两个模型、测试图)。
- 本地构建:~/.dl-tmp/build-mnnsr(可用;仓库内 build-android 的 toolchain 路径已坏)。
- 探测缓存若与真实阈值不符需删除重探(.tile.cl 文件)。
