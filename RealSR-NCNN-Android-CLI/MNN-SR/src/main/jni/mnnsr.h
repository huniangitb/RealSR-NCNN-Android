// MNNSR_H implemented with MNN library

#ifndef MNNSR_H
#define MNNSR_H

#include <string>
#include <vector>
#include <map>
#include <functional>
#include <atomic>
#include <mutex>

#include <opencv2/opencv.hpp>

#include <chrono>
#include "MNN/Tensor.hpp"
#include "MNN/Interpreter.hpp"
#include "MNN/ImageProcess.hpp"
#include "utils.hpp"
#include "mnn_utils.hpp"
#include "dcp.h"

using namespace std::chrono;

class MNNSR {
public:
    MNNSR(int color_type, int decensor_mode);

    ~MNNSR();

#if _WIN32
    int load(const std::wstring& modelpath, bool cachemodel, const bool nchw = true,
             const bool planningOnly = false);
#else

    int load(const std::string &modelpath, bool cachemodel, const bool nchw = true,
             const bool planningOnly = false);

#endif

    // Prepare transfer storage and emit the allocation plan without model inference.
    int printMemoryPlan() const;

    int process(const cv::Mat &inimage, cv::Mat &outimage, const cv::Mat &mask = cv::Mat());

    /**
     * 去马赛克。
     * @return 0 = 已处理; 1 = 未检测到马赛克(outimage 为输入的原样副本, 仍是有效结果);
     *         <0 = 失败(空图/不支持的通道数), outimage 不可用。
     */
    int decensor(const cv::Mat &inimage, cv::Mat &outimage, const bool det_box = false);

    /**
     * 调整 session 输入尺寸到 n×n(重建 host tensor 与输入/输出缓冲)。
     * 当 tilesize 在 load 之后被修改(memBudget/探针钳制)时必须调用,
     * 保证 process 的 paddedTile 尺寸与 session 输入一致, 否则输出错位/黑边。
     * @return 0 成功, 非 0 失败
     */
    int setInputSize(int n);

    cv::Mat TensorToCvMat(void);

    /**
     * 注册处理进度回调（JNI 桥接使用；CLI 可不设置）。
     * @param cb 回调函数，参数为 (已完成 tile 数, 总 tile 数, 当前 tile 有效宽, 当前 tile 有效高)；
     *           返回 false 表示请求取消处理（tile 循环提前退出并返回 -1）
     */
    void setProgressCallback(std::function<bool(int, int, int, int)> cb);

    /**
     * 注册文本信息回调（探针测试等场景实时上报进度文本，JNI 转发到 UI 信息框）。
     * @param cb 回调函数，参数为信息文本
     */
    void setInfoCallback(std::function<void(const std::string&)> cb);

public:
    int scale;
    ColorType color;
    int model_channel = 3;
    uint tilesize;
    /**
     * 会话当前输入形状(resizeSession 之后真实的边长, 0 = 未知/新会话默认形状)。
     * 用途: process() 首组形状常与 load() 预分配的 tilesize² 相同, 若从 0 起步会把
     * 同形状再 resize 一次 —— OpenCL 后端每次 resizeSession 都会重跑算子调优
     * (实测 NORMAL 档 16.6s), 同形状的重复调用纯属浪费, 故用成员记录真实形状。
     */
    int sessionW_ = 0, sessionH_ = 0;
    uint prepadding;
    /**
     * 切块加载优化开关:
     *  0 = 同步: 每 tile 裁剪/补边/convert 后立即推理(串行);
     *  1 = 预取流水线: worker 线程把下一 tile 的裁剪/补边/convert 与当前 tile 的推理重叠,
     *      双 host 输入 tensor 交替使用(单 tile/非连续图自动退回同步路径)。
     * 默认 0。
     */
    int load_opt = 0;

    /**
     * 跨 tile 混合开关(CLI -B):
     *  false = 硬裁剪直接拼(5c79fad/官方语义);
     *  true  = 交叉溶解: 写入窗口向相邻 tile 扩 prepadding*scale, 取模型对 padding
     *          上下文的重建参与加权, 接缝两侧线性斜坡互补(权重和恒为 1)。
     * 默认 true(CLI -B 0 关闭)。
     * 注: 曾实现 halo+core(加宽真实上下文+只写有效区, -B 2/-H), 真机 PSNR/SSIM
     * 实测接缝指标反而劣于交叉溶解且 tile 数 +50%(halo 侵占 maxValid), 已移除。
     */
    bool doBlend = true;

    /**
     * 镜像预扩边(CLI -R 默认开启, -r 关闭): process() 开头对整图做一次 prepadding 像素的
     * BORDER_REFLECT 预扩边, 各 tile 的输入上下文(含图像外侧)从扩边图裁取 —— 图像边缘
     * tile 不再零填充, 消除输出四周发暗带(官方 pre_pad 的 reflect 语义)。
     * 切块网格/接缝位置/输出尺寸不受影响(网格仍按原图尺寸计算, 输出裁剪回原尺寸)。
     */
    bool reflectPad = true;

    /**
     * 缩小插值核(CLI -I, 仅在 模型输出倍率 > 目标倍率 即 interp_scale < 1 时生效):
     *  cv::INTER_AREA(默认, 面积平均, 无振铃) / cv::INTER_LANCZOS4(更锐, 高对比边缘可能振铃) /
     *  cv::INTER_CUBIC(旧行为)。放大(interp_scale > 1)恒用 INTER_CUBIC, 不受此项影响。
     * 各 tile 独立重采样, 但切块有 prepadding 上下文, 内容区无接缝。
     */
    int downscaleFilter = cv::INTER_AREA;

    /**
     * GPU 后端调优开关 (OpenCL/Vulkan):
     *  0 = 跳过调优(mode=IMAGE|TUNING_NONE), 首跑只编译 kernel 快速可用, 推理用默认 LWS 参数;
     *  1 = 开启调优(mode=IMAGE|TUNING_WIDE), 首次运行逐算子 GPU benchmark 选最优 LWS(大模型可能极慢),
     *      调优结果存 cache 后秒开且性能最优。
     * 语义统一(CLI 与 GUI 一致): 默认 0(CLI 需 -T 显式开启; GUI 仅对调优管理页勾选的模型附加 -T)。
     * 调优期间会输出 "TUNING|..." 状态行与 "TUNE_PROGRESS: sessions=.. total=.. cand=.. elapsed=.." 进度行
     * (total 恒为 -1: MNN 无法先验得知 session 总数, 不伪造百分比)。
     */
    int tuneMode = 0;
    /**
     * 调优档位 (仅 tuneMode=1 时生效, CLI -u N):
     *  0 = WIDE (默认, 与 GUI 语义一致): 宽扫 benchmark, 调优慢但结果最优;
     *  1 = NORMAL: 有界搜索, 调优时间大减, 性能待实测对比。
     * NORMAL/FAST 仅 OpenCL 有效; Vulkan 只支持 NONE/HEAVY/WIDE。
     */
    int tuneLevel = 0;

    /**
     * 自动探测可用 tile(CLI -a): load 时用 TUNING_NONE 的临时 session 阶梯验证
     * 64~cap 的正方形 rung(64 倍数), 通过的 rung 记入 safeRungs_, 生效值取
     * min(用户 -t, cap) 范围内最大安全 rung, 写入 <model>.tile<backendtag> 缓存。
     * 背景: MNN OpenCL 存在形状相关坏核(267²/268²/280²/312² 定点 -38/-52,
     * 64 倍数方块全过), 按 tile 边长二分judge是错的粒度 —— 384 二分 ok, 真跑
     * 731 图(268/267 形状)180+ CL ERROR。有效性是 per-shape 而非 per-tile,
     * 故探针验证形状集合、切块 snap 只产生集合内形状(自洽, 见 snapRung)。
     * 判据两级: RESIZE_STATUS(分配期 OOM) + 实跑一次推理并检查输出统计(执行期 CL 错误)。
     */
    bool autoTile = false;
    int autoTileCap = 1024;   // 探测上限(-a N 可改), 64 倍数
    /**
     * 用户显式 -t 的切块边长上限(0 = 未显式给)。
     * 为什么需要单独一个成员: main.cpp 里 tilesize 在 -t 缺省时也会被赋成 256(默认值),
     * 所以"tilesize 是多少"无法区分"用户要求 ≤256"与"用户没要求"。而 -a 的语义是
     * "在用户允许的上限内自动择优"(见上面 autoTile 注释的 min(用户 -t, cap)), 故必须
     * 用本成员单独携带"用户真的给了 -t"这一信息; 0 表示没给, 此时只受 autoTileCap 约束
     * (与历史行为一致, 保证 -a 单独使用时探测/选择结果不变)。
     * 生效上限 = min(autoTileCap, userTileCap>0 ? userTileCap : autoTileCap),
     * 缓存命中(读 .tile)与现场探测(probeMaxTileSize)两条路径都必须遵守。
     */
    int userTileCap = 0;
    // 阶梯探针验证通过的正方形边长(升序, 64 倍数)。切块时 inW/inH 取 max 后 snap
    // 到其中最小的 ≥v 者, 真跑形状恒为其子集 —— 探针结论按构造传递, 无覆盖缺口。
    // 为空(未探针/手动 -t)时退化为 64 倍数上取整(形状卫生, 无验证保证)。
    std::vector<int> safeRungs_;
    // 切块边长 snap: 返回 safeRungs_ 中最小的 ≥v 者(必存在调用, v≤tilesize=最大安全值);
    // safeRungs_ 为空时返回 64 倍数上取整。
    int snapRung(int v) const;
    // 形状下限 snap: 返回 safeRungs_ 中最大的 ≤v 者(safeRungs_ 为空时 64 倍数下取整)。
    // 与 snapRung 相对: snapRung 保证"内容装得下", floorRung 保证"形状不超过调用方上限"
    // (tilesize 语义是 max tile size)。形状选择见 process() 的吞吐感知逻辑。
    int floorRung(int v) const;
    /**
     * 探测余量档数(CLI -A N): N>=0 固定扣 N 档; -1 自适应——仅当最大安全 rung
     * 实测水位贴近单次分配上限(usage/vkMaxAlloc>=0.9, 余量不足 10%)才扣 1 档。
     * marginRungsUsed_ 记录实际生效档(供日志打印)。
     */
    int autoTileMargin = -1;
    int marginRungsUsed_ = 0;
    /**
     * v5 探测缓存内容(读取端按调用方当前 -A 现算生效 tile, 改余量无需重探):
     *  probedMaxRung_  探测到的原始最大安全 rung(未扣余量)
     *  adaptiveMargin_ 水位自适应余量档(-1 = 本次探测未能算出: 固定档不做昂贵兜底)
     *  probedRungs_    完整已验证 rung 表(升序, 未按余量裁剪)
     * 注: safeRungs_ 始终是"按余量裁剪后"的 snap 集合(切块形状恒 ≤ tilesize, 防越界),
     *     probedRungs_ 只用于缓存落盘, 不参与 snap。
     */
    int probedMaxRung_ = 0;
    int adaptiveMargin_ = -1;
    std::vector<int> probedRungs_;
    /**
     * 每档实测"单块墙钟"(ms, 含 GPU 等待): probe 逐档真推理时免费测得(infer 字段),
     * 随设备状态(热/GPU 频率)漂移最高 ~1.7 倍。供 process() 按
     * `argmin 块数(shape) × 单块耗时(shape)` 选形状 —— "最大安全档"在慢状态下会明显劣于
     * 更小的档(实测 1024²: 快状态 256=18.2s 最优, 慢状态 128=26.0s 优于 256=30.4s)。
     * 缺失(无 -a / v4 旧缓存 / 探针未走到该档)时退回"≤上限的最大已验证 rung"。
     * 语义 = **历来实测的最优值(单调取小, 永不上调)**: 探测与生产自校正都只在测得**更小**
     * 的值时才改写它。理由见 process() 末尾刷新块的注释(慢状态测量不得把形状选择下调)。
     */
    std::map<int, double> rungInferMs_;

    // 全部显式初始化: load() 失败时 main.cpp 以前会继续调用 process(), 未初始化指针被解引用
    // (换错模型/资产缺失即崩溃)。析构函数也无条件使用这些成员, 必须允许"部分构造"状态。
    float *input_buffer = nullptr;
    float *output_buffer = nullptr;
    MNNForwardType backend_type = MNN_FORWARD_OPENCL;
    MNNForwardType effectiveBackendType_ = MNN_FORWARD_CPU;
    DCP *dcp = nullptr;


private:
    bool invokeProgressCallback(int done, int total, int tileWidth, int tileHeight);

    MNN::Interpreter *interpreter = nullptr;
    MNN::Session *session = nullptr;
    MNN::Tensor *interpreter_input = nullptr;
    MNN::Tensor *interpreter_output = nullptr;
    MNN::Tensor *input_tensor = nullptr;
    MNN::Tensor *output_tensor = nullptr;
    // 预取流水线(load_opt=1)专用: 第二 host 输入 tensor 与独立 ImageProcess,
    // worker 线程写 input_tensor2, 主线程推 input_tensor, 交替角色避免竞争。
    MNN::Tensor *input_tensor2 = nullptr;
    std::shared_ptr<MNN::CV::ImageProcess> pretreat_ = nullptr;
    std::shared_ptr<MNN::CV::ImageProcess> pretreat2_ = nullptr;
    // 按 color 配置新建 ImageProcess(构造函数与预取线程初始化共用), 失败返回 nullptr
    MNN::CV::ImageProcess *createPretreat();
    const float meanVals_[3] = {0, 0, 0};
    const float normVals_[3] = {1.0 / 255, 1.0 / 255, 1.0 / 255};
    // 预取流水线取消标志: 进度回调请求取消时置位, worker 线程感知后提前收尾
    std::atomic<bool> cancelFlag_{false};
    bool cachemodel = false;
    int decensor_mode=-1;
    bool nchw_ = true;   // load 时的 tensor 布局标志(CAFFE=NCHW / TENSORFLOW=NHWC), 重建 host tensor 时必须一致

    std::function<bool(int, int, int, int)> progressCallback_ = nullptr;  // 进度回调 (已完成, 总数, tile宽, tile高); 返回 false 表示取消
    std::function<void(const std::string&)> infoCallback_ = nullptr;       // 文本信息回调 (探针进度等实时上报)
    // MNN GPU tuning callbacks may arrive concurrently from independent tuning workers.
    // Protect the callback object and tuning snapshot; never invoke user code while holding it.
    mutable std::mutex tuneProgressMutex_;
    bool tuningReported_ = false;  // TUNING| 状态行是否已打印(仅实际发生算子调优时置位, 缓存命中二次运行不打印)
    // 调优进度快照(并发回调报告值取最大): 已完成 tuning session 数、运行时累计已测候选数、
    // 累计耗时。MNN 侧不提供 session 总数(要精确知道只能先跑一遍不调优的 resize, 代价与复杂度都不划算),
    // 故没有 done/total 这类"完成度"可判, 只做展示与日志。
    int tuneSessions_ = 0;
    int tuneCandidates_ = 0;
    long long tuneElapsedMs_ = 0;
    bool colorFallbackWarned_ = false;  // TensorToCvMat 落入"未知颜色空间直通"分支时只告警一次(否则每块刷一遍)
    std::atomic<bool> runFailed_{false}; // 本次 process 发生过推理/resize 失败(禁止写 cache 与 .tuned)
    float sessionMemoryMB_ = 0.f;
    bool memoryProfileAttempted_ = false;
    bool memoryProfileEligible_ = true;
    // 会话配置快照(load() 填充): process() 定期重建 session 时复用, 指针挂到成员
    // sessionBackendCfg_(load 内局部 backendConfig 不可外泄)。
    MNN::BackendConfig sessionBackendCfg_;
    MNN::ScheduleConfig sessionCfg_;

    /**
     * 检查 resizeSession 之后的会话状态(resizeSession 返回 void, 失败无直接信号)。
     * RESIZE_STATUS: 0=就绪可执行, 1=需要 malloc, 2=需要 resize —— 非 0 表示 resize 未真正完成,
     * 此时继续推理会读到未分配/陈旧的 GPU buffer(输出为坏块且无报错)。
     * @param where 调用点标识(日志用)
     * @return true 就绪(或后端不支持该查询), false 未就绪
     */
    bool checkResizeStatus(const char *where);

    /**
     * 阶梯验证本机后端上该模型能跑通的正方形 rung 集合(64~capTile, 64 步进)。
     * 在正式 createSession 之前调用(避免两个 session 的显存叠加)。
     * 通过的 rung 记入 safeRungs_(升序); 返回 min(调用方 tilesize, cap) 范围内
     * 最大安全 rung(扣余量后仍取安全 rung, 空洞跳过), 无可用时返回 0。
     * @param probeCfg 探测用配置(GPU 必须是 TUNING_NONE, 否则每步都触发调优)
     * @param capTile  探测上限(64 倍数)
     * @param nchw     host tensor 布局, 与 load 一致
     * @return 生效 tile 边长; 0 表示探测失败(调用方应回退默认值)
     */
    int probeMaxTileSize(const MNN::ScheduleConfig &probeCfg, int capTile, bool nchw);

    // <model>.tile<backendtag> 探测结果缓存读写(v5: "v5 <maxSafe> <margin> <rung:ms,...>");
    // 读失败/被拒绝返回 0(调用方重探)。
    // @param capLimit 生效 tile 上限(调用方 -t / -aN 的较小者; <=0 表示不限制)。
    //                 缓存里的 rung 表可能来自更大的 -aN 或没有 -t 的运行, 生效值必须再
    //                 按它裁剪, 否则"缓存命中时 -aN/-t 被忽略"(旧实现的问题)。
    int readTileCache(const std::string &modelpath, int capLimit = 0);
    void writeTileCache(const std::string &modelpath) const;
    std::string modelpath_;        // load 时的模型路径(UTF-8), 用于写调优标记文件

    bool scale_checked = false; // Flag to check scale only once
    float interp_scale = 1.0f;  // Interpolation factor to match target scale
};

#endif // MNNSR_H
