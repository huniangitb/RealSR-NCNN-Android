// MNNSR_H implemented with MNN library

#ifndef MNNSR_H
#define MNNSR_H

#include <string>
#include <functional>
#include <atomic>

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
    int load(const std::wstring& modelpath, bool cachemodel, const bool nchw = true);
#else

    int load(const std::string &modelpath, bool cachemodel, const bool nchw = true);

#endif

    int process(const cv::Mat &inimage, cv::Mat &outimage, const cv::Mat &mask = cv::Mat());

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
     * GPU 后端调优开关 (OpenCL/Vulkan):
     *  0 = 跳过调优(mode=IMAGE|TUNING_NONE), 首跑只编译 kernel 快速可用, 推理用默认 LWS 参数;
     *  1 = 开启调优(mode=IMAGE|TUNING_WIDE), 首次运行逐算子 GPU benchmark 选最优 LWS(大模型可能极慢),
     *      调优结果存 cache 后秒开且性能最优。
     * 语义统一(CLI 与 GUI 一致): 默认 0(CLI 需 -T 显式开启; GUI 仅对调优管理页勾选的模型附加 -T)。
     * 调优期间会输出 "TUNING|..." 状态行与 "TUNE_PROGRESS: done/total" 进度行。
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
     * 自动探测最大可用 tile(CLI -a): load 时用 TUNING_NONE 的临时 session 二分试探,
     * 找出该模型在本机后端上能真正跑通的最大 tile 边长(64 倍数), 写入
     * <model>.tile<backendtag> 缓存, 后续运行直接读取。
     * 判据两级: RESIZE_STATUS(分配期 OOM) + 实跑一次推理并检查输出统计(执行期 CL 错误)。
     */
    bool autoTile = false;
    int autoTileCap = 1024;   // 探测上限(-a N 可改), 64 倍数
    /**
     * 探测结果保留余量(64 的倍数档数, CLI -A N)。探测已按最坏情况的两步分配模拟
     * (load 预分配 + process 换形状的峰值叠加), 默认 0=不加余量, 探测值直接可用。
     * 真实运行仍有 blend 缓冲/驱动开销等未建模项, 如遇极端场景可设 1~2 档换稳健性。
     */
    int autoTileMargin = 0;

    float *input_buffer;
    float *output_buffer;
    MNNForwardType backend_type;
    DCP *dcp = nullptr;


private:
    MNN::Interpreter *interpreter;
    MNN::Session *session;
    MNN::Tensor *interpreter_input;
    MNN::Tensor *interpreter_output;
    MNN::Tensor *input_tensor;
    MNN::Tensor *output_tensor;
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
    bool cachemodel;
    int decensor_mode=-1;
    bool nchw_ = true;   // load 时的 tensor 布局标志(CAFFE=NCHW / TENSORFLOW=NHWC), 重建 host tensor 时必须一致

    std::function<bool(int, int, int, int)> progressCallback_ = nullptr;  // 进度回调 (已完成, 总数, tile宽, tile高); 返回 false 表示取消
    std::function<void(const std::string&)> infoCallback_ = nullptr;       // 文本信息回调 (探针进度等实时上报)
    bool tuningReported_ = false;  // TUNING| 状态行是否已打印(仅实际发生算子调优时置位, 缓存命中二次运行不打印)
    // 调优进度快照(最后一次 TUNE_PROGRESS 回调的 done/total): 调优中途失败时 done<total,
    // 据此拒绝写 .tuned 标记 —— 否则 GUI 会认为该模型"已调优"而不再重试, 永久卡在半调优状态。
    int tuneDone_ = 0;
    int tuneTotal_ = 0;
    bool runFailed_ = false;       // 本次 process 发生过推理/resize 失败(禁止写 cache 与 .tuned)

    /**
     * 检查 resizeSession 之后的会话状态(resizeSession 返回 void, 失败无直接信号)。
     * RESIZE_STATUS: 0=就绪可执行, 1=需要 malloc, 2=需要 resize —— 非 0 表示 resize 未真正完成,
     * 此时继续推理会读到未分配/陈旧的 GPU buffer(输出为坏块且无报错)。
     * @param where 调用点标识(日志用)
     * @return true 就绪(或后端不支持该查询), false 未就绪
     */
    bool checkResizeStatus(const char *where);

    /**
     * 二分探测本机后端上该模型能跑通的最大 tile 边长。
     * 在正式 createSession 之前调用(避免两个 session 的显存叠加)。
     * @param probeCfg 探测用配置(GPU 必须是 TUNING_NONE, 否则二分每步都触发调优)
     * @param capTile  探测上限(64 倍数)
     * @param nchw     host tensor 布局, 与 load 一致
     * @return 可用的最大 tile 边长; 0 表示探测失败(调用方应回退默认值)
     */
    int probeMaxTileSize(const MNN::ScheduleConfig &probeCfg, int capTile, bool nchw);

    // <model>.tile<backendtag> 探测结果缓存读写; 读失败返回 0
    int readTileCache(const std::string &modelpath) const;
    void writeTileCache(const std::string &modelpath, int tile) const;
    std::string modelpath_;        // load 时的模型路径(UTF-8), 用于写调优标记文件

    bool scale_checked = false; // Flag to check scale only once
    float interp_scale = 1.0f;  // Interpolation factor to match target scale
};

#endif // MNNSR_H
