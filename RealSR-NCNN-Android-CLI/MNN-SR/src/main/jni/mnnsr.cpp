//
// Created by Yazii on 2025/3/16.
//
#include "mnnsr.h"
#include <thread>

// 当前可用内存(MB), 用于在分配大缓冲前给出可读的失败原因。
// Android/Linux 读 /proc/meminfo 的 MemAvailable(内核估算的"还能拿到的"内存, 已扣除
// 不可回收的 page cache); 拿不到时返回 0 = 不做预检(不能因为读不到就拒绝运行)。
static double availableMemMB() {
#if defined(__ANDROID__) || defined(__linux__)
    FILE *fp = fopen("/proc/meminfo", "r");
    if (!fp) return 0.0;
    char line[256];
    double kb = 0.0;
    while (fgets(line, sizeof(line), fp)) {
        if (sscanf(line, "MemAvailable: %lf kB", &kb) == 1) break;
        kb = 0.0;
    }
    fclose(fp);
    return kb / 1024.0;
#else
    return 0.0;
#endif
}

// 切块阶段耗时统计(诊断用): 开启后 process 结束打印 load/infer/post 各阶段累计耗时,
// 用于真机确认"切块加载时间"占比。默认关闭。
// #define MNN_LOAD_PROFILE 1

#include "MNN/ErrorCode.hpp"
#define MNN_USER_SET_DEVICE
#include "MNN/MNNSharedContext.h"
#include "MNN/MNNForwardType.h" // MNN_GPU_TUNING_* / MNN_GPU_MEMORY_IMAGE 常量


#include <opencv2/opencv.hpp>
#include <vector>
#include <string>
#include <cmath>
#include <memory>
#include <functional>   // std::function (forkRun 隔离执行的判定闭包参数)
#include <cstring>      // strstr (探测子进程 CL ERROR 快速扫描)
#include <ctime>        // clock_gettime (探测 CPU 时间测量)
#include <fstream>      // std::ifstream + getline (切块缓存整行读取, 不再用固定 char[1024])
#include <filesystem>   // std::filesystem::rename (缓存原子替换)
#include <cerrno>       // errno / EINTR (waitpid 轮询)
#include <sys/stat.h>
#ifndef _WIN32
#include <unistd.h>
#include <sys/wait.h>
#include <signal.h>     // kill / SIGKILL (探测子进程超时)
#include <fcntl.h>
#endif
#include <algorithm>
#include <vector>
#include <cstdio> // For fprintf
#include <dlfcn.h> // For dlopen (Vulkan 驱动可用性检测)
#include <cstdint> // For uint32_t/uint64_t (vulkan maintenance3 查询)
#include <cstddef> // For NULL
#ifdef __ANDROID__
#include <vulkan/vulkan_core.h> // NDK sysroot 自带, 仅显存上限查询用(动态 dlopen, 不新增链接依赖)
#include <sys/system_properties.h>
#endif

using namespace MNN;

MNN::CV::ImageProcess *MNNSR::createPretreat() {
    // 用旧版 5 参 API 创建 ImageProcess(BGR->目标, /255 归一化)。
    // 此前改用 Config API(create(Config)) 后在设备(Android libMNN)上 convert 输出全 0
    // (本机 Linux libMNN 正常), 旧 API 与 5c79fad 时代(设备验证正常)一致。
    // meanVals_ = {0,0,0}, normVals_ = {1/255,1/255,1/255}(见 mnnsr.h)。
    if (color == ColorType::RGB)
        return MNN::CV::ImageProcess::create(MNN::CV::BGR, MNN::CV::RGB, meanVals_, 3, normVals_, 3);
    if (color == ColorType::GRAY || color == ColorType::Gray2YCbCr ||
        color == ColorType::Gray2YUV)
        return MNN::CV::ImageProcess::create(MNN::CV::BGR, MNN::CV::GRAY, meanVals_, 3, normVals_, 3);
    if (color == ColorType::YCbCr)
        return MNN::CV::ImageProcess::create(MNN::CV::BGR, MNN::CV::YCrCb, meanVals_, 3, normVals_, 3);
    if (color == ColorType::YUV)
        return MNN::CV::ImageProcess::create(MNN::CV::BGR, MNN::CV::YUV, meanVals_, 3, normVals_, 3);
    return nullptr;
}

MNNSR::MNNSR(int color_type, int decensor_mode) {
    this->decensor_mode = decensor_mode;
    if (decensor_mode > 0) {
        dcp = new DCP();
        return;
    }
    color = static_cast<ColorType>(color_type);
    // 统一用 Config 创建 ImageProcess: wrap=ZERO 使 convert 越界采样填 setPadding 值,
    // 配合 setMatrix 平移可从原图直接裁剪+padding, 与 legacy 的
    // copyMakeBorder(BORDER_CONSTANT, 0) 填充语义一致。
    if (color != ColorType::RGB && color != ColorType::GRAY && color != ColorType::Gray2YCbCr &&
        color != ColorType::Gray2YUV && color != ColorType::YCbCr && color != ColorType::YUV) {
        fprintf(stderr, "color space error\n");
        exit(1);
    }
    if (color == ColorType::GRAY || color == ColorType::Gray2YCbCr ||
        color == ColorType::Gray2YUV)
        model_channel = 1;
    pretreat_.reset(createPretreat());
    if (!pretreat_) {   // MNN 创建失败时旧代码直接解引用空指针
        fprintf(stderr, "create ImageProcess failed\n");
        exit(1);
    }
    pretreat_->setPadding(0);
}

MNNSR::~MNNSR() {
    // 析构必须容忍"部分构造"状态: load() 在 interpreter/session 创建失败时返回 -1,
    // 成员此时可能仍为 nullptr(旧代码无条件解引用 -> 换错模型时崩溃)。
    if (decensor_mode > 0) {
        delete dcp;        // 旧代码 dcp->~DCP() 只调析构不释放内存(泄漏)
        dcp = nullptr;
        return;
    }
    MNN::Tensor::destroy(input_tensor);
    MNN::Tensor::destroy(input_tensor2);
    MNN::Tensor::destroy(output_tensor);
    if (interpreter) {
        if (session)
            interpreter->releaseSession(session);
        interpreter->releaseModel();
        MNN::Interpreter::destroy(interpreter);
    }
}

void MNNSR::setProgressCallback(std::function<bool(int, int, int, int)> cb) {
    std::lock_guard<std::mutex> lock(tuneProgressMutex_);
    progressCallback_ = std::move(cb);
}

bool MNNSR::invokeProgressCallback(int done, int total, int tileWidth, int tileHeight) {
    std::function<bool(int, int, int, int)> callback;
    {
        std::lock_guard<std::mutex> lock(tuneProgressMutex_);
        callback = progressCallback_;
    }
    // A progress callback can call back into MNNSR; never invoke it while holding our state lock.
    return !callback || callback(done, total, tileWidth, tileHeight);
}

void MNNSR::setInfoCallback(std::function<void(const std::string&)> cb) {
    infoCallback_ = std::move(cb);
}

// GPU 后端的 cache/tuned 文件后缀: MNN 的 cache 内容与后端绑定, OpenCL/Vulkan
// 交替写同一个 .cache 会在另一后端加载时崩溃, 因此按后端分文件。
// CPU 也要区分: 否则 CPU 的探测结果(.tile rung 表 + 每档 ms)会被 GPU 运行直接复用,
// 反之亦然 —— 两边可用形状与代价数量级都不同(GPU 单块 680ms vs CPU 2700ms), 复用等于
// 用一个后端的形状表去猜另一个后端。改名只让既有 CPU 缓存失效一次(重探), 无副作用。
static std::string gpuBackendTag(MNNForwardType t) {
    if (t == MNN_FORWARD_CPU) return ".cpu";
    if (t == MNN_FORWARD_OPENCL) return ".cl";
    if (t == MNN_FORWARD_VULKAN) return ".vk";
    if (t == MNN_FORWARD_HEXAGON) return ".hx";
    return "";
}

// Cache measured session/pool memory beside the model so the GUI can reuse it for
// the same device, backend, and tile size. MEMORY_PEAK is process-global and never
// resets, so process() writes only the first successful image for this MNNSR instance.
static bool writeMemoryEstimateProfile(const std::string &modelPath, MNNForwardType backend,
                                       int tile, int observedTileEdge, float sessionMB, float peakMB,
                                       uint64_t hostTensorBytes, uint64_t tileOutputBytes) {
    if (modelPath.empty() || tile < 64 || !std::isfinite(sessionMB) ||
        observedTileEdge != tile || !std::isfinite(peakMB) ||
        sessionMB < 0.f || peakMB < 0.f || hostTensorBytes == 0 || tileOutputBytes == 0 ||
        (sessionMB <= 0.f && peakMB <= 0.f))
        return false;

    const std::string backendTag = gpuBackendTag(backend);
    if (backendTag.empty())
        return false;

    std::error_code ec;
    const uintmax_t modelBytes = std::filesystem::file_size(modelPath, ec);
    if (ec || modelBytes == 0)
        return false;

    struct stat modelStat{};
    if (stat(modelPath.c_str(), &modelStat) != 0)
        return false;
    const long long modelMtimeSeconds = static_cast<long long>(modelStat.st_mtime);

    std::string fingerprint = "unknown";
#ifdef __ANDROID__
    char value[PROP_VALUE_MAX] = {};
    if (__system_property_get("ro.build.fingerprint", value) > 0)
        fingerprint = value;
#endif
    if (fingerprint == "unknown")
        return false;

    const std::string path = modelPath + ".memest" + backendTag +
                             ".t" + std::to_string(tile);
#if _WIN32
    const std::string tmp = path + ".tmp";
#else
    const std::string tmp = path + ".tmp." + std::to_string((long)getpid());
#endif
    FILE *fp = fopen(tmp.c_str(), "w");
    if (!fp)
        return false;
    fprintf(fp, "v3 %d %d %llu %lld %s %.3f %.3f %d %llu %llu\n", static_cast<int>(backend), tile,
            static_cast<unsigned long long>(modelBytes), modelMtimeSeconds, fingerprint.c_str(),
            static_cast<double>(sessionMB), static_cast<double>(peakMB), observedTileEdge,
            static_cast<unsigned long long>(hostTensorBytes), static_cast<unsigned long long>(tileOutputBytes));
    bool ok = (fflush(fp) == 0) && !ferror(fp);
#ifndef _WIN32
    if (ok)
        ok = (fsync(fileno(fp)) == 0);
#endif
    if (fclose(fp) != 0)
        ok = false;
    if (!ok) {
        std::filesystem::remove(tmp, ec);
        return false;
    }
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        std::filesystem::remove(tmp, ec);
        return false;
    }
    return true;
}

// 定义见下方(探测区): dlopen 直查 CL_DEVICE_* 64 位值
static unsigned long long queryCLDeviceU64(unsigned param);

// ---- OpenCL 模式位实验开关(诊断用, 不改变默认行为) ----
// MNNSR_GPU_MODE=<bits> 整体覆盖调度模式: 内存模式(MNN_GPU_MEMORY_BUFFER/IMAGE)、
// Qualcomm 记录模式(MNN_GPU_RECORD_OP/RECORD_BATCH)与调优档(MNN_GPU_TUNING_*)的任意组合。
// 目的: 不同 SoC/驱动上最优组合不同(Adreno 的记录模式、image/buffer 各有胜负),
// 有了这个开关就能在同一份二进制上做真机 A/B, 不必为每种组合重新编译。
static int gpuModeOverride() {
    static int cached = -2;
    if (cached == -2) {
        const char* e = getenv("MNNSR_GPU_MODE");
        cached = (e && *e) ? static_cast<int>(strtol(e, nullptr, 0)) : -1;
    }
    return cached;
}

// 去掉调优档位、只留 MNN_GPU_TUNING_NONE: 探测 session 不调优(见 load 内注释),
// 但内存/记录模式必须与正式 session 一致, 否则探测结论与生产路径不是同一个后端配置。
static int withTuningNone(int mode) {
    const int kTuneMask = MNN_GPU_TUNING_NONE | MNN_GPU_TUNING_HEAVY | MNN_GPU_TUNING_WIDE |
                          MNN_GPU_TUNING_NORMAL | MNN_GPU_TUNING_FAST;
    return (mode & ~kTuneMask) | MNN_GPU_TUNING_NONE;
}

#if _WIN32
#include <codecvt>
int MNNSR::load(const std::wstring& modelpath, bool cachemodel,const bool nchw,
                const bool planningOnly)
#else

int MNNSR::load(const std::string &modelpath, bool cachemodel,const bool nchw,
                const bool planningOnly)
#endif
{
    if (planningOnly) {
        cachemodel = false;
        if (decensor_mode > 0) {
            fprintf(stderr, "[err] memory planning does not support decensor models\n");
            return -1;
        }
    }

    if (decensor_mode > 0) {
        if (!dcp) {   // 构造失败(理论上不发生): 明确报错而不是解引用空指针
            fprintf(stderr, "[err] DCP not initialized\n");
            return -1;
        }
        // 后端必须由调用方(-b)传进来: dcp.cpp 的 config.type = backend_type 原先读到的是
        // DCP 的未初始化成员, 之后可能落到不存在的后端。
        dcp->setBackend(backend_type);
        return dcp->load(modelpath, cachemodel, nchw);
    }

    MNN::ScheduleConfig config;
    MNN::BackendConfig backendConfig;
    backendConfig.memory = MNN::BackendConfig::Memory_High;
    backendConfig.power = MNN::BackendConfig::Power_High;
    backendConfig.precision = MNN::BackendConfig::Precision_Low;
//    backendConfig.precision = MNN::BackendConfig::Precision_High;

    //MNNDeviceContext gpuDeviceConfig;
    //// CUDA Backend support user set device_id
    //if (backend_type == MNN_FORWARD_CUDA) {
    //    gpuDeviceConfig.deviceId = 0;
    //    backendConfig.sharedContext = &gpuDeviceConfig;
    //}
    //// OpenCL Backend support user set platform_size, platform_id, device_id
    //if (backend_type == MNN_FORWARD_OPENCL) {
    //    gpuDeviceConfig.platformSize = 1;// GPU Cards number
    //    gpuDeviceConfig.platformId = 1;  // Execute on Which GPU Card
    //    gpuDeviceConfig.deviceId = 0;    // Execute on Which GPU device
    //    backendConfig.sharedContext = &gpuDeviceConfig;
    //}

    config.backendConfig = &backendConfig;
//    config.type = MNN_FORWARD_NN;
//    config.type = MNN_FORWARD_VULKAN;
//    config.type = MNN_FORWARD_OPENCL;
//    config.type = MNN_FORWARD_AUTO;
    // Vulkan 驱动可用性检测: app 进程 dlopen libvulkan.so 可能因 linker namespace 失败,
    // 若不可用则自动降级 CPU, 避免 createSession 在 Vulkan 后端空指针崩溃(SIGSEGV)。
    // (经 nsrun/libnspatch 包装运行时命名空间不受限, 该检测通常能通过)
    if (backend_type == MNN_FORWARD_VULKAN) {
        void* vkLib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (nullptr == vkLib) {
            fprintf(stderr, "Vulkan driver unavailable (dlopen libvulkan.so failed), fallback to CPU\n");
            if (infoCallback_) infoCallback_("Vulkan 驱动不可用, 已自动回退 CPU");
            backend_type = MNN_FORWARD_CPU;
        } else {
            dlclose(vkLib);
        }
    }
    // OpenCL 可用性检测: 设备无 OpenCL 库时自动降级 CPU, 避免 createSession 失败
    // (与 Vulkan 检测对称; 有 nsrun 包装时 vendor libOpenCL.so 可正常加载)
    if (backend_type == MNN_FORWARD_OPENCL) {
        void* clLib = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
        if (nullptr == clLib) {
            fprintf(stderr, "OpenCL driver unavailable (dlopen libOpenCL.so failed), fallback to CPU\n");
            if (infoCallback_) infoCallback_("OpenCL 驱动不可用, 已自动回退 CPU");
            backend_type = MNN_FORWARD_CPU;
        } else {
            dlclose(clLib);
        }
    }
    config.type = backend_type;
    //config.mode = MNN_GPU_TUNING_HEAVY | MNN_GPU_MEMORY_BUFFER;
	if (backend_type == MNN_FORWARD_AUTO)
		config.backupType = MNN_FORWARD_CPU;
	else
        config.backupType = MNN_FORWARD_AUTO;
    int num_threads = std::thread::hardware_concurrency();
    if (backend_type==0) {
        if (num_threads > 1)
            config.numThread = num_threads;
    } else {
        // GPU 后端: union 里 numThread 实际是 mode(见 MNNForwardType.h 的 MNNGpuMode)。
        // MNN_GPU_MEMORY_IMAGE | MNN_GPU_TUNING_WIDE —— WIDE 调优每算子跑 GPU benchmark
        // 选最优 LWS, 大模型首跑极慢且 GPU 满载(用户体验为卡死), 仅 tuneMode=1 时用。
        // MNN_GPU_MEMORY_IMAGE | MNN_GPU_TUNING_NONE —— 跳过调优, 首跑只编译 kernel,
        // 各设备首次运行快速可用(默认)。推理性能略低于调优后, 但可接受。
        // tuneLevel(CLI -u): 0=WIDE(默认), 1=NORMAL(有界搜索), 2=FAST(只调热算子)。
        // 真机(8 Gen 3 / Adreno 750, 800x600 + x4 模型 + tile 256)实测首跑调优耗时:
        // WIDE 未单独测(历史记录 >100s)、NORMAL 16.7s、FAST 3.2s;稳态每块推理
        // NORMAL 27.0s、FAST 27.9s(3% 差), 故 GUI 默认用 FAST(见 CommandParams)。
        int tuningLevel = (tuneLevel == 1) ? MNN_GPU_TUNING_NORMAL
                        : (tuneLevel == 2) ? MNN_GPU_TUNING_FAST
                                           : MNN_GPU_TUNING_WIDE;
        int gpuMode = gpuModeOverride();
        if (gpuMode < 0) {
            gpuMode = tuneMode
                    ? (MNN_GPU_MEMORY_IMAGE | tuningLevel)
                    : (MNN_GPU_MEMORY_IMAGE | MNN_GPU_TUNING_NONE);
        } else {
            fprintf(stderr, "gpu mode override: 0x%x (memory=%s, tuning=%s)\n", gpuMode,
                    (gpuMode & MNN_GPU_MEMORY_BUFFER) ? "buffer" : "image",
                    (gpuMode & MNN_GPU_TUNING_NONE) ? "none"
                        : (gpuMode & MNN_GPU_TUNING_FAST) ? "fast"
                        : (gpuMode & MNN_GPU_TUNING_NORMAL) ? "normal"
                        : (gpuMode & MNN_GPU_TUNING_HEAVY) ? "heavy" : "wide");
        }
        config.numThread = planningOnly
                ? (backend_type == MNN_FORWARD_VULKAN ? MNN_GPU_TUNING_NONE : withTuningNone(gpuMode))
                : gpuMode;
    }

    fprintf(stderr, "set backend: %s, color type: %s, cpu: %d\n", get_backend_name(config.type).c_str(),
            colorTypeToStr(color), num_threads);
    if (backend_type == MNN_FORWARD_OPENCL) {
        // IMAGE 模式算子准入上限: imageWidth = w*ceil(c/4) <= IMAGE2D_MAX_WIDTH。
        // 超限的算子整块回退 CPU —— 这是"tile 越大反而越慢"的根因, 打印出来便于定档。
        unsigned long long wMax = queryCLDeviceU64(0x1011);   // CL_DEVICE_IMAGE2D_MAX_WIDTH
        unsigned long long hMax = queryCLDeviceU64(0x1010);   // CL_DEVICE_IMAGE2D_MAX_HEIGHT
        if (wMax > 0 || hMax > 0)
            fprintf(stderr, "cl image2d limit: width %llu, height %llu (image mode ops fall back to CPU beyond this)\n",
                    wMax, hMax);
    }

    const auto start = std::chrono::high_resolution_clock::now();

#if _WIN32
    interpreter = MNN::Interpreter::createFromFile(std::wstring_convert<std::codecvt_utf8<wchar_t>>().to_bytes(modelpath).c_str());
#else
    interpreter = MNN::Interpreter::createFromFile((modelpath).c_str());
#endif


    if (interpreter == nullptr) {
        fprintf(stderr, "interpreter null (模型文件损坏或无法解析)\n");
        return -1;   // 必须返回: 继续 createSession 会在部分后端(MNN Vulkan)内部空指针崩溃
    }

    this->cachemodel = cachemodel;
#if _WIN32
    this->modelpath_ = std::wstring_convert<std::codecvt_utf8<wchar_t>>().to_bytes(modelpath);
#else
    this->modelpath_ = modelpath;
#endif
    if (cachemodel) {

#if _WIN32
        std::string cachefile = std::wstring_convert<std::codecvt_utf8<wchar_t>>().to_bytes(modelpath + L".cache");
#else
        // cache 按后端分文件(仅 GPU 后端加后缀): MNN 的 cache 内容与后端绑定,
        // OpenCL/Vulkan 交替写同一个 .cache 会在另一后端加载时崩溃(段错误)。
        // CPU 后端保持无后缀 ".cache", 兼容历史缓存。
        std::string cachefile = modelpath + ".cache" + gpuBackendTag(backend_type);
#endif
        interpreter->setCacheFile(cachefile.c_str());
    }

    // OpenCL 调优进度回调(全局 API, MNN 修改版): 开启 WIDE 调优(tuneMode=1)时, MNN 在
    // createSession/resize 阶段就开始逐算子做 GPU benchmark, 通过全局回调上报"已优化算子/总数"。
    // 必须在 createSession 之前注册, 否则首阶段调优进度丢失。
    // CLI 场景: 首次回调时输出 TUNING| 状态行(GUI 据此显示"正在调优", 仅实际调优时打印,
    // 缓存命中二次运行时无调优则不输出)与 TUNE_PROGRESS: sessions=/total=/cand=/elapsed=
    // 机器进度行。**没有可信的百分比**: tuning session 总数(MNN 侧能给的只有实测数)在
    // 调优前无法得知, 故 total 恒 -1, 宿主不得据此画 100% 进度条(GUI 只显示"已调优 N 个
    // 算子 · 耗时", 见 ProgressLogHelper)。
    // 调优状态在每次 load 重置(同一实例换模型时不残留; 粘性标志尤其必须清)
    {
        std::lock_guard<std::mutex> lock(tuneProgressMutex_);
        tuningReported_ = false;
        tuneSessions_ = 0;
        tuneCandidates_ = 0;
        tuneElapsedMs_ = 0;
    }
    MNN::setGpuTuneProgressCallback([this](const MNN::GpuTuneProgress& info) {
        MNN::GpuTuneProgress reported = info;
        bool firstReport;
        {
            std::lock_guard<std::mutex> lock(tuneProgressMutex_);
            firstReport = !tuningReported_;
            tuningReported_ = true;
            // Concurrent reporters may enter this callback out of order after taking their
            // runtime snapshots. Keep the host-visible cumulative progress monotonic.
            tuneSessions_ = std::max(tuneSessions_, info.sessions);
            tuneCandidates_ = std::max(tuneCandidates_, info.candidates);
            tuneElapsedMs_ = std::max(tuneElapsedMs_, info.elapsedMs);
            reported.sessions = tuneSessions_;
            reported.candidates = tuneCandidates_;
            reported.elapsedMs = tuneElapsedMs_;
        }
        if (firstReport) {
            fprintf(stderr, "TUNING|模型算子调优中(首次运行较慢, 进度见下)...\n");
        }
        fprintf(stderr, "TUNE_PROGRESS: sessions=%d total=%d cand=%d elapsed=%.1fs\n", reported.sessions,
                reported.sessionsTotal, reported.candidates, reported.elapsedMs / 1000.0);
        invokeProgressCallback(reported.sessions, reported.sessionsTotal > 0 ? reported.sessionsTotal : 0, 0, 0);
    });

    // 可能对某些硬件取得正确推理结果有帮助
    //interpreter->setSessionHint(Interpreter::GEOMETRY_COMPUTE_MASK, 0);

    // ---- 自动探测最大 tile(-a): 必须在正式 createSession 之前完成 ----
    // 探测用 TUNING_NONE 的临时 session: 开 WIDE 时二分每步都会触发整轮调优(分钟级),
    // 而 tile 上限由显存决定、与调优档位无关, 故探测与调优解耦。
    if (autoTile && !planningOnly) {
        // 生效上限 = min(-aN, 用户显式 -t)。缓存命中与现场探测两条路径都必须遵守:
        // 旧实现里缓存命中直接用缓存值、探测只用 -aN, 于是 "-a256" 命中 -a1024 留下的缓存
        // 仍然用 1024、"-a -t256" 也会探到 1024 —— 用户显式给的内存上限被静默突破。
        // 未显式给 -t 时 userTileCap=0, 上限仍只是 autoTileCap(-a 单独使用的行为不变)。
        const int capLimit = (userTileCap > 0) ? std::min(userTileCap, autoTileCap) : autoTileCap;
        int cached = readTileCache(modelpath_, capLimit);
        if (cached > 0) {
            fprintf(stderr, "probe: tile %d (cached, margin %d%s, cap %d)\n", cached,
                    marginRungsUsed_, autoTileMargin < 0 ? ", adaptive" : "", capLimit);
            tilesize = (uint)cached;
        } else {
            MNN::ScheduleConfig probeCfg = config;
            if (backend_type != MNN_FORWARD_CPU)
                probeCfg.numThread = withTuningNone(config.numThread);
            const auto pstart = std::chrono::high_resolution_clock::now();
            // 余量(-A)在 probeMaxTileSize 内部扣除(含空洞跳过), 返回即生效值
            int probed = probeMaxTileSize(probeCfg, capLimit, nchw);
            const auto pdur = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::high_resolution_clock::now() - pstart);
            if (probed > 0) {
                fprintf(stderr, "probe: use tile %d (margin %d%s) (%.3f s)\n",
                        probed, marginRungsUsed_,
                        autoTileMargin < 0 ? ", adaptive" : "",
                        static_cast<double>(pdur.count()) / 1000);
                tilesize = (uint)probed;
                writeTileCache(modelpath_);
            } else {
                fprintf(stderr, "[warn] probe failed, keep tile %d\n", tilesize);
            }
        }
    }

    // 会话配置快照: process() 定期重建 session 用(指针必须挂到成员, 局部 backendConfig
    // 在 load 返回后失效)。注意 probeCfg 拷贝不受影响(它在之前已按值拷走)。
    sessionBackendCfg_ = backendConfig;
    sessionCfg_ = config;
    sessionCfg_.backendConfig = &sessionBackendCfg_;

    // GPU 后端强制 resize 时回收旧静态内存(默认 Session_Memory_Cache 是缓存不回收)。
    // 必要性: load 按 tilesize x tilesize 预分配, 而 process 用的是"有效区+上下文"形状
    // (如 512 图单块 -> 536x536), 两者不等时旧分配不释放 -> 峰值叠加 -> 撞破
    // CL_DEVICE_MAX_MEM_ALLOC_SIZE(实测 Adreno 750 为 1024MB) -> CL ERROR -38/-52 且
    // 输出坏块无任何返回值异常。实测: 探测判定 t=704 可用, 但处理阶段仍报 19 次 -38,
    // 正是 704^2 的旧分配未释放所致。
    // 注: Collect 释放 churn 嫌疑经两次单变量实验洗清(未 snap 时 band 混杂作废一次;
    // snap-320² 后去 Collect 照挂 144 错)。Collect 保留(704 时代 load 叠加保护)。
    // 必须在 createSession 之前设置。
    if (backend_type != MNN_FORWARD_CPU)
        interpreter->setSessionMode(MNN::Interpreter::Session_Memory_Collect);
    if (planningOnly)
        interpreter->setSessionMode(MNN::Interpreter::Session_Resize_Defer);

    session = interpreter->createSession(config);
    if (session == nullptr) {
        fprintf(stderr, "session null (后端创建会话失败)\n");
        return -1;   // 必须返回: 空 session 后续 resizeSession/推理会崩溃
    }

    interpreter_input = interpreter->getSessionInput(session, nullptr);
    if (!interpreter_input) {
        fprintf(stderr, "[err] model has no input tensor\n");
        return -1;
    }
    auto dims = interpreter_input->shape();
	if (dims.size() != 4) {
		fprintf(stderr, "model input tensor shape error, expect 4 dims, but got %zu\n", dims.size());
		return -1;
	}
	else if (dims[2] > 0 && dims[3] > 0 && dims[2] == dims[3]) {
		if (dims[2] != tilesize) {
			fprintf(stderr, "fix tilesize %d -> %d, model input shape:[%d, %d, %d, %d]\n", tilesize, dims[2], dims[0], dims[1], dims[2], dims[3]);
			tilesize = dims[2];
		}
	}

//    fprintf(stderr, "model input tensor(b/c/h/w): %d/%d/%d/%d -> 1/%d/%d/%d\n"
//            , input_tensor->batch(), input_tensor->channel(), input_tensor->height(), input_tensor->width()
//            ,model_channel, tilesize, tilesize
//            );
    interpreter->resizeTensor(interpreter_input, 1, model_channel, tilesize, tilesize);
    interpreter->resizeSession(session);
    if (planningOnly && !checkResizeStatus("memory plan"))
        return -1;
    interpreter_output = interpreter->getSessionOutput(session, nullptr);
    if (!interpreter_output) {
        fprintf(stderr, "[err] model has no output tensor\n");
        return -1;
    }
    sessionW_ = (int)tilesize;   // 记录真实形状: process() 首组形状相同则跳过重复 resize
    sessionH_ = (int)tilesize;

    if (nchw) {
        input_tensor = new MNN::Tensor(interpreter_input, MNN::Tensor::CAFFE);
        output_tensor = new MNN::Tensor(interpreter_output, MNN::Tensor::CAFFE);
    } else {
        input_tensor = new MNN::Tensor(interpreter_input, MNN::Tensor::TENSORFLOW);
        output_tensor = new MNN::Tensor(interpreter_output, MNN::Tensor::TENSORFLOW);
    }
    nchw_ = nchw;   // 记录布局标志, probeMaxInputSize/setInputSize 重建 host tensor 时保持一致

    input_buffer = input_tensor->host<float>();
    output_buffer = output_tensor->host<float>();

    float memoryUsage = 0.0f;
    interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY, &memoryUsage);
    sessionMemoryMB_ = memoryUsage;
    float flops = 0.0f;
    interpreter->getSessionInfo(session, MNN::Interpreter::FLOPS, &flops);
    MNNForwardType backendType[2] = {backend_type, MNN_FORWARD_CPU};
    interpreter->getSessionInfo(session, MNN::Interpreter::BACKENDS, backendType);
    effectiveBackendType_ = backendType[0] == MNN_FORWARD_CPU_EXTENSION
            ? MNN_FORWARD_CPU : backendType[0];

    if (cachemodel)
        interpreter->updateCacheFile(session);

	auto duration = std::chrono::duration_cast<std::chrono::milliseconds>(
		std::chrono::high_resolution_clock::now() - start);
	fprintf(stderr, "load model %.3f s, session memory %.2fMB, flops %s, "
		, static_cast<double>(duration.count()) / 1000
		, memoryUsage
		, float2str(flops, 6).c_str()
	);


    if (backendType[0] == MNN_FORWARD_CPU)
        fprintf(stderr, "backend: CPU, numThread=%d\n", config.numThread);
    else
        fprintf(stderr, "backend: %s, %s\n", get_backend_name(backendType[0]).c_str(),
                get_backend_name(backendType[1]).c_str());

    return 0;
}

int MNNSR::printMemoryPlan() const {
    if (!interpreter || !session || !input_tensor || !output_tensor)
        return -1;
    if (input_tensor->size() <= 0 || output_tensor->size() <= 0 ||
        !input_tensor->host<void>() || !output_tensor->host<void>()) {
        fprintf(stderr, "[err] invalid memory-plan host tensors\n");
        return -1;
    }
    if (effectiveBackendType_ == MNN_FORWARD_VULKAN) {
        // Allocate actual driver-aligned transfer storage without submitting image work.
        // The second pass retains both converters after output-buffer growth.
        for (int pass = 0; pass < 2; ++pass) {
            if (!interpreter_input->prepareHostCopy(true) ||
                !interpreter_output->prepareHostCopy(false)) {
                fprintf(stderr, "[err] memory-plan transfer preparation failed\n");
                return -1;
            }
        }
    }
    float memoryMiB = 0.f;
    uint64_t retainedStagingBytes = 0;
    if (!interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY, &memoryMiB) ||
        !std::isfinite(memoryMiB) || memoryMiB <= 0.f) {
        fprintf(stderr, "[err] backend did not provide a valid memory plan\n");
        return -1;
    }
    const uint64_t inputBytes = static_cast<uint64_t>(input_tensor->size());
    const uint64_t outputBytes = static_cast<uint64_t>(output_tensor->size());
    uint64_t stagingBytes = 0;
    if (effectiveBackendType_ == MNN_FORWARD_OPENCL) {
        if (!interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY_STAGING,
                                         &retainedStagingBytes)) {
            fprintf(stderr, "[err] backend does not provide transfer memory accounting\n");
            return -1;
        }
        const uint64_t transferBytes = std::max(inputBytes, outputBytes);
        if (transferBytes > retainedStagingBytes)
            stagingBytes = transferBytes - retainedStagingBytes;
    }
    fprintf(stdout, "MNN_MEMORY_PLAN v2 %d %u %.6f %llu %llu %llu %d %d %d %d\n",
            static_cast<int>(effectiveBackendType_), tilesize, static_cast<double>(memoryMiB),
            static_cast<unsigned long long>(inputBytes), static_cast<unsigned long long>(outputBytes),
            static_cast<unsigned long long>(stagingBytes), output_tensor->width(),
            output_tensor->height(), output_tensor->channel(), static_cast<int>(color));
    return fflush(stdout) == 0 ? 0 : -1;
}

// v4 缓存: "v4 <maxSafe> <adaptiveMargin> <rung,...>"
// 生效 tile = 在完整已验证集合中取 ≤(maxSafe - 余量档*64) 的最大 rung; 余量档取调用方
// 当前 -A N(N>=0 固定)或缓存里的自适应档(-A -1)。自适应档需水位才能复算, 若本次探测
// 未算出(-1)而调用方又请求自适应, 则缓存无效 -> 重探。
// 旧格式(裸数字 v1 / 两步模拟 v2 / v3 最终值)一律视为无效强制重探。
// readTileCache 同时恢复 safeRungs_(按余量裁剪, 供 snap)与 marginRungsUsed_, 故取消 const。
int MNNSR::readTileCache(const std::string &modelpath, int capLimit) {
    safeRungs_.clear();
    rungInferMs_.clear();
    std::string f = modelpath + ".tile" + gpuBackendTag(backend_type);
    // 整行读取用 ifstream + getline, 不用 fgets(char[1024]):
    // 实测 -a8192 时 rung 表最多 128 项、整行 >1KB, 固定缓冲会把行截断 -> 末尾 rung != maxSafe
    // -> 缓存每次都被判无效、每次启动都重探(白花 7~10s); 更糟的是截断点可能落在 "64:62"
    // 中间, 若 maxSafe 恰好等于最后一个完整 rung 还能"解析成功"并记入错误的单块耗时。
    std::ifstream ifs(f.c_str());
    if (!ifs)
        return 0;
    std::string line;
    if (!std::getline(ifs, line))
        return 0;
    ifs.close();
    // 防御: 被写坏/伪造的缓存可能是一整行垃圾, 不给 getline 无上限增长的机会
    if (line.size() > 64 * 1024) {
        fprintf(stderr, "[warn] tile cache line too long (%zu bytes), ignored: %s\n",
                line.size(), f.c_str());
        return 0;
    }
    if (line.size() < 3) {
        fprintf(stderr, "[warn] tile cache too short, ignored: %s\n", f.c_str());
        return 0;
    }
    // 头: "v5 <maxSafe> <adaptiveMargin>"(rung 项带实测单块耗时)
    //     "v4 <maxSafe> <adaptiveMargin>"(旧格式, 无耗时 → 形状选择退回最大安全档)
    char *linebuf = &line[0];   // strtol/strtod 需要非 const 的 endptr
    const bool v5 = (linebuf[0] == 'v' && linebuf[1] == '5' && linebuf[2] == ' ');
    const bool v4 = (linebuf[0] == 'v' && linebuf[1] == '4' && linebuf[2] == ' ');
    if (!v5 && !v4)
        return 0;
    char *p = linebuf + 3;
    char *end = nullptr;
    long maxSafe = strtol(p, &end, 10);
    if (end == p)
        return 0;
    p = end;
    long adaptive = strtol(p, &end, 10);
    if (end == p)
        return 0;
    p = end;
    if (maxSafe < 64 || maxSafe > 8192 || maxSafe % 64 != 0)
        return 0;
    if (adaptive < -1 || adaptive > 16)
        return 0;
    // rung 表: 严格升序、64 倍数、≤maxSafe、非空、最大值 == maxSafe。
    // v5 每项形如 "<rung>:<inferMs>"(耗时未知记 -1 或缺省), v4 为裸 "<rung>"。
    std::vector<int> rungs;
    while (*p) {
        while (*p == ' ' || *p == ',')
            p++;
        if (!*p || *p == '\n')
            break;
        long r = strtol(p, &end, 10);
        if (end == p)
            return 0;
        if (r < 64 || r > maxSafe || r % 64 != 0)
            return 0;
        if (!rungs.empty() && r <= rungs.back())
            return 0;
        rungs.push_back((int)r);
        p = end;
        if (*p == ':') {
            char *e2 = nullptr;
            double ms = strtod(p + 1, &e2);
            if (e2 == p + 1)
                return 0;
            if (ms > 0.0)
                rungInferMs_[(int)r] = ms;
            p = e2;
        }
    }
    if (rungs.empty() || rungs.back() != (int)maxSafe) {
        fprintf(stderr, "[warn] tile cache rung table invalid (last=%d, maxSafe=%ld), re-probe: %s\n",
                rungs.empty() ? -1 : rungs.back(), maxSafe, f.c_str());
        return 0;
    }
    // 按调用方当前 -A 现算生效值(改余量无需重探)
    int eff = (autoTileMargin >= 0) ? autoTileMargin : (int)adaptive;
    if (eff < 0)
        return 0;   // 请求自适应但本次探测未算出 -> 重探
    long lim = maxSafe - (long)eff * 64;
    int best = 0;
    for (int r : rungs)
        if (r <= lim)
            best = r;
    if (best < 64)
        return 0;   // 余量扣完无可用 rung -> 重探
    // 再按调用方上限裁剪: 缓存可能来自更大的 -aN 或没有 -t 的运行, 生效值必须服从
    // 本次的 min(用户 -t, -aN)。旧实现直接用缓存值, 于是 "-a256" 命中 -a1024 留下的
    // 缓存时仍然用 1024, 用户显式给的内存上限被静默突破。
    if (capLimit > 0 && best > capLimit) {
        int capped = 0;
        for (int r : rungs)
            if (r <= capLimit)
                capped = r;
        if (capped < 64) {
            fprintf(stderr, "[warn] tile cache %s: no rung <= cap %d (cached %d), re-probe\n",
                    f.c_str(), capLimit, best);
            return 0;
        }
        fprintf(stderr, "probe: cached tile %d limited to %d by cap %d\n", best, capped, capLimit);
        best = capped;
    }
    // safeRungs_ 裁剪到 ≤best: 切块形状恒 ≤tilesize, snap 不得越界
    for (int r : rungs)
        if (r <= best)
            safeRungs_.push_back(r);
    marginRungsUsed_ = eff;
    // 缓存命中也要恢复"完整探测结果": process() 末尾会用真实负载刷新每档单块耗时并重写缓存
    // (见 writeTileCache 的 v5 说明), 重写必须包含完整的 rung 表与探测期的自适应余量,
    // 而不是调用方本次的 -A 取值。
    probedMaxRung_ = (int)maxSafe;
    probedRungs_ = rungs;
    adaptiveMargin_ = (int)adaptive;
    return best;
}

void MNNSR::writeTileCache(const std::string &modelpath) const {
    // 没有探测结果(探测失败 / 未走 -a)时不写: 旧实现会落盘 "v5 0 -1" 这种空 rung 表的垃圾
    // 文件, 下次启动读到后必然判无效再重探, 只是噪声。
    if (probedRungs_.empty() || probedMaxRung_ < 64) {
        fprintf(stderr, "[warn] skip writing tile cache: no probed rungs\n");
        return;
    }
    std::string f = modelpath + ".tile" + gpuBackendTag(backend_type);
    // 原子替换: 直接 fopen(f, "w") 会先截断目标, 写到一半被杀(GUI 停止 / 低内存 / 掉电)就留下
    // 半截缓存。读取端多数能靠"末尾 rung != maxSafe"拒绝, 但 maxSafe=64 时被截断的 "64:62"
    // 仍可能通过校验并记入错误的单块耗时。这里写同目录临时文件, flush+fsync 后 rename 原子替换。
    // 临时文件名带 pid: 两个 CLI 并发跑同一模型时不会互相踩对方的 tmp。
#if _WIN32
    const std::string tmp = f + ".tmp";
#else
    const std::string tmp = f + ".tmp." + std::to_string((long)getpid());
#endif
    FILE *fp = fopen(tmp.c_str(), "w");
    if (!fp) {
        fprintf(stderr, "[warn] write tile cache failed (open %s)\n", tmp.c_str());
        return;
    }
    // v5: rung 表带实测单块墙钟(ms), 供 process() 做吞吐感知形状选择。
    // 未知耗时记 -1(读取端视为缺失, 退回"最大安全档"选择)。
    fprintf(fp, "v5 %d %d ", probedMaxRung_, adaptiveMargin_);
    for (size_t i = 0; i < probedRungs_.size(); i++) {
        const int r = probedRungs_[i];
        auto it = rungInferMs_.find(r);
        if (it != rungInferMs_.end() && it->second > 0.0)
            fprintf(fp, "%s%d:%.0f", i ? "," : "", r, it->second);
        else
            fprintf(fp, "%s%d:-1", i ? "," : "", r);
    }
    fprintf(fp, "\n");
    bool ok = (fflush(fp) == 0) && !ferror(fp);
#ifndef _WIN32
    if (ok)
        ok = (fsync(fileno(fp)) == 0);
#endif
    if (fclose(fp) != 0)
        ok = false;
    if (!ok) {
        fprintf(stderr, "[warn] write tile cache failed (write %s)\n", tmp.c_str());
        std::error_code rmec;
        std::filesystem::remove(tmp, rmec);
        return;
    }
    std::error_code ec;
    std::filesystem::rename(tmp, f, ec);
    if (ec) {
        fprintf(stderr, "[warn] write tile cache failed (rename %s -> %s: %s)\n", tmp.c_str(),
                f.c_str(), ec.message().c_str());
        std::error_code rmec;
        std::filesystem::remove(tmp, rmec);
    }
}

// 切块边长 snap 到安全 rung(见 mnnsr.h safeRungs_ 注释)
int MNNSR::snapRung(int v) const {
    for (int r : safeRungs_)
        if (r >= v)
            return r;
    if (!safeRungs_.empty())
        return safeRungs_.back();   // 防御: v 超出集合(理论上不发生, v≤tilesize)
    return (v + 63) / 64 * 64;      // 未探针: 64 倍数上取整
}

// 形状下限 snap: safeRungs_ 中最大的 ≤v 者; 未探针时 64 倍数下取整。
// tilesize 的语义是"最大切块边长", 故形状选择不得越界(与 snapRung 的上取整相对)。
int MNNSR::floorRung(int v) const {
    int best = 0;
    for (int r : safeRungs_)
        if (r <= v)
            best = r;
    if (best > 0)
        return best;
    const int f = v / 64 * 64;
    return f < 64 ? 64 : f;
}

// 通用 CL 设备查询: 返回 CL_DEVICE_* 的 64 位值(dlopen 直查, 不经 MNN)。
// 用途: 0x1011=IMAGE2D_MAX_WIDTH / 0x1010=IMAGE2D_MAX_HEIGHT —— IMAGE 内存模式下
// MNN 按 imageWidth = w*ceil(c/4) 判定算子能否用 OpenCL, 超限即整算子回退 CPU
// (OpenCLBackend::onCreate 的 "beyond cl_image creat size" 分支), 表现为 GPU 空闲、
// CPU 单核忙、tile 越大越慢。实测确认该上限是自动切块"越大越慢"的根因。
static unsigned long long queryCLDeviceU64(unsigned param) {
    void* h = dlopen("libOpenCL.so", RTLD_NOW);
    if (!h) h = dlopen("/system/vendor/lib64/libOpenCL.so", RTLD_NOW);
    if (!h) return 0;
    typedef int (*PFN_clGetPlatformIDs)(unsigned, void*, unsigned*);
    typedef int (*PFN_clGetDeviceIDs)(void*, unsigned long long, unsigned, void*, unsigned*);
    typedef int (*PFN_clGetDeviceInfo)(void*, unsigned, size_t, void*, size_t*);
    auto pGetPlatform = (PFN_clGetPlatformIDs)dlsym(h, "clGetPlatformIDs");
    auto pGetDevice = (PFN_clGetDeviceIDs)dlsym(h, "clGetDeviceIDs");
    auto pGetInfo = (PFN_clGetDeviceInfo)dlsym(h, "clGetDeviceInfo");
    unsigned long long v = 0;
    if (pGetPlatform && pGetDevice && pGetInfo) {
        unsigned nplat = 0;
        if (pGetPlatform(0, nullptr, &nplat) == 0 && nplat > 0) {
            std::vector<unsigned char> plats(nplat * sizeof(void*));
            if (pGetPlatform(nplat, plats.data(), nullptr) == 0) {
                for (unsigned i = 0; i < nplat && v == 0; i++) {
                    void* plat = nullptr;
                    memcpy(&plat, plats.data() + i * sizeof(void*), sizeof(void*));
                    unsigned char dev[sizeof(void*)] = {0};
                    unsigned ndev = 0;
                    if (pGetDevice(plat, (1ULL << 2), 1, dev, &ndev) == 0 && ndev > 0) {
                        void* device = nullptr;
                        memcpy(&device, dev, sizeof(void*));
                        pGetInfo(device, param, sizeof(v), &v, nullptr);
                    }
                }
            }
        }
    }
    dlclose(h);
    return v;
}

// OpenCL 设备显存信息(MB): dlopen 直查(不经 MNN)。
// param: 0x101F=CL_DEVICE_GLOBAL_MEM_SIZE, 0x1013=CL_DEVICE_MAX_MEM_ALLOC_SIZE.
// 注意: 高通 OpenCL 驱动的 MAX_MEM_ALLOC_SIZE 返回 16KB stub 值, 不可用;
// 单次分配上限以 Vulkan maintenance3 为准(见 queryVkMaxAllocMB)。
static double queryCLDeviceMemMB(unsigned param, const char* what) {
    static double cachedGlobal = -1.0, cachedMaxAlloc = -1.0;
    double& cached = (param == 0x101F) ? cachedGlobal : cachedMaxAlloc;
    if (cached >= 0.0) return cached;
    cached = 0.0;
    void* h = dlopen("libOpenCL.so", RTLD_NOW);
    if (!h) h = dlopen("/system/vendor/lib64/libOpenCL.so", RTLD_NOW);
    if (!h) {
        fprintf(stderr, "[warn] dlopen libOpenCL.so failed, %s unknown\n", what);
        return cached;
    }
    typedef int (*PFN_clGetPlatformIDs)(unsigned, void*, unsigned*);
    typedef int (*PFN_clGetDeviceIDs)(void*, unsigned long long, unsigned, void*, unsigned*);
    typedef int (*PFN_clGetDeviceInfo)(void*, unsigned, size_t, void*, size_t*);
    auto pGetPlatform = (PFN_clGetPlatformIDs)dlsym(h, "clGetPlatformIDs");
    auto pGetDevice = (PFN_clGetDeviceIDs)dlsym(h, "clGetDeviceIDs");
    auto pGetInfo = (PFN_clGetDeviceInfo)dlsym(h, "clGetDeviceInfo");
    if (pGetPlatform && pGetDevice && pGetInfo) {
        unsigned nplat = 0;
        if (pGetPlatform(0, nullptr, &nplat) == 0 && nplat > 0) {
            std::vector<unsigned char> plats(nplat * sizeof(void*));
            if (pGetPlatform(nplat, plats.data(), nullptr) == 0) {
                for (unsigned i = 0; i < nplat; i++) {
                    void* plat = nullptr;
                    memcpy(&plat, plats.data() + i * sizeof(void*), sizeof(void*));
                    // CL_DEVICE_TYPE_GPU = 1<<2
                    unsigned char dev[sizeof(void*)] = {0};
                    unsigned ndev = 0;
                    if (pGetDevice(plat, (1ULL << 2), 1, dev, &ndev) == 0 && ndev > 0) {
                        void* device = nullptr;
                        memcpy(&device, dev, sizeof(void*));
                        unsigned long long bytes = 0;
                        if (pGetInfo(device, param, sizeof(bytes), &bytes, nullptr) == 0 && bytes > 0) {
                            cached = (double)bytes / 1048576.0;
                            break;
                        }
                    }
                }
            }
        }
    }
    if (cached <= 0.0)
        fprintf(stderr, "[warn] clGetDeviceInfo(%s) failed, unknown\n", what);
    dlclose(h);
    return cached;
}

// Vulkan maintenance3 单次分配上限 maxMemoryAllocationSize(MB)。
// OpenCL 的 MAX_MEM_ALLOC_SIZE 在高通驱动上是 16KB stub, 不可用;
// 实测 Adreno 750 上报 1024MB(与 371MB 大张量可跑通一致), 可信。
// 查不到时返回 0, 调用方回退保守余量。
static double queryVkMaxAllocMB() {
    static double cached = -1.0;
    if (cached >= 0.0) return cached;
    cached = 0.0;
#ifdef __ANDROID__
    void* h = dlopen("libvulkan.so", RTLD_NOW);
    if (!h) {
        fprintf(stderr, "[warn] dlopen libvulkan.so failed, maxAlloc unknown\n");
        return cached;
    }
    auto pCreate = (PFN_vkCreateInstance)dlsym(h, "vkCreateInstance");
    auto pEnum = (PFN_vkEnumeratePhysicalDevices)dlsym(h, "vkEnumeratePhysicalDevices");
    auto pProp2 = (PFN_vkGetPhysicalDeviceProperties2)dlsym(h, "vkGetPhysicalDeviceProperties2");
    if (!pCreate || !pEnum || !pProp2) {
        fprintf(stderr, "[warn] vulkan query symbols missing\n");
        dlclose(h);
        return cached;
    }
    VkApplicationInfo app;
    memset(&app, 0, sizeof(app));
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "mnnsr";
    app.apiVersion = VK_API_VERSION_1_0;
    VkInstanceCreateInfo ci;
    memset(&ci, 0, sizeof(ci));
    ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo = &app;
    VkInstance inst = VK_NULL_HANDLE;
    if (pCreate(&ci, NULL, &inst) != VK_SUCCESS) {
        dlclose(h);
        return cached;
    }
    uint32_t n = 0;
    if (pEnum(inst, &n, NULL) != VK_SUCCESS || n == 0) {
        dlclose(h);
        return cached;
    }
    VkPhysicalDevice dev = VK_NULL_HANDLE;
    if (pEnum(inst, &n, &dev) != VK_SUCCESS || !dev) {
        dlclose(h);
        return cached;
    }
    VkPhysicalDeviceMaintenance3Properties m3;
    memset(&m3, 0, sizeof(m3));
    m3.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_3_PROPERTIES;
    VkPhysicalDeviceProperties2 p2;
    memset(&p2, 0, sizeof(p2));
    p2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
    p2.pNext = &m3;
    pProp2(dev, &p2);
    uint64_t maxSize = m3.maxMemoryAllocationSize;
    if (maxSize > 0 && maxSize < (1ULL << 40)) {
        cached = (double)maxSize / 1048576.0;
    } else {
        fprintf(stderr, "[warn] vk maxMemoryAllocationSize implausible (%llu), ignored\n",
            (unsigned long long)maxSize);
    }
    dlclose(h);
#else
    (void)0;
#endif
    return cached;
}

// ---- CPU 回退判定的设备自适应参数(2026-09-20) ----
// 判据见 probeMaxTileSize 的 ladder 注释: cpu/infer 与"基准档位"比较, 不用固定阈值。
// 比值 ≈ GPU 固有开销 + 回退算子占比, 固有开销随机型/驱动/设备而变(实测 0.065~0.18),
// 固定 0.4 在某些设备上必然误判或漏判, 故改为与首个可测档(基准档位)的比值比较。
// 判定余量 = max(绝对下限, 相对系数 × 基准): 绝对下限保证基准很小时不被测量噪声误触,
// 相对项保证基准很大(慢设备)时判据跟着抬高, 不会把正常的 GPU 档误判为回退。
static const long long kRatioMinInferMs = 300;   // 可测档的推理时长下限(排除固定开销污染)
static const double kFallbackMarginAbs = 0.20;   // 判定余量的绝对下限(基准小时抗噪)
static const double kFallbackMarginRel = 0.75;   // 判定余量的相对系数(随基准自适应)
static const double kObviousFallback = 0.5;      // 基准未建立时的明显回退兜底(防基准被污染)
// CPU 后端探测的时间预算(ms): CPU 上"最大安全形状"没有内存/坏核意义(任何形状都能跑),
// 探测只为形状选择采每档代价; 而 CPU 推理约 78us/px(实测), 跑满 64..1024 的梯子约 16 分钟。
// 故用预算截断: 到点即停, 已通过的最大档就是结果(与"某档失败即停"同构, 只是停止理由是时间)。
static const long long kCpuProbeBudgetMs = 20000;

int MNNSR::probeMaxTileSize(const MNN::ScheduleConfig &probeCfg, int capTile, bool nchw) {
    if (!interpreter)
        return 0;

    // 探测模式(GPU=fork 隔离 / CPU=进程内), 由会话实际解析出的后端决定, 见下。
    bool probeForkIsolation = false;
    MNNForwardType probeBackend = backend_type;   // 查询失败时保守沿用请求的后端
    // 模型输入为固定尺寸时无从探测, 直接采用该尺寸
    {
        MNN::Session *s0 = interpreter->createSession(const_cast<MNN::ScheduleConfig &>(probeCfg));
        if (!s0)
            return 0;
        auto *in0 = interpreter->getSessionInput(s0, nullptr);
        MNNForwardType backs[2] = {backend_type, MNN_FORWARD_CPU};
        if (interpreter->getSessionInfo(s0, MNN::Interpreter::BACKENDS, backs))
            probeBackend = backs[0];   // 以实际后端为准(AUTO/回退 CPU 等情形)
        int fixed = 0;
        if (in0) {
            auto d = in0->shape();
            if (d.size() == 4 && d[2] > 0 && d[3] > 0 && d[2] == d[3])
                fixed = d[2];
        }
        interpreter->releaseSession(s0);
        if (fixed > 0) {
            fprintf(stderr, "probe: model has fixed input %dx%d, skip probing\n", fixed, fixed);
            return fixed;
        }
    }
    // 为什么 CPU 后端不能 fork: 实测 fork 出的子进程在 CPU 后端上直接卡死(疑为 fork 继承
    // MNN 的 CPU 线程池后死锁), 以前只能靠 60s 超时兜底 -> 白等 60s 再回落 -t。
    // 而 fork 隔离的初衷是"OpenCL 分配失败会崩在驱动内部, 进程内无法捕获"(见 CLAUDE.md);
    // CPU 后端没有这种失败模式 —— 失败表现为 host<float>() 为空 / bad_alloc / 输出统计异常,
    // runRung 都能返回 false 或抛异常被 try/catch 接住, 因此进程内探测是安全的。
    // GPU 后端**必须保持 fork**(已验收的安全边界, 不要动)。
    probeForkIsolation =
        (probeBackend != MNN_FORWARD_CPU && probeBackend != MNN_FORWARD_CPU_EXTENSION);
    fprintf(stderr, "probe: backend %s -> %s\n", get_backend_name(probeBackend).c_str(),
            probeForkIsolation ? "fork isolation per rung" : "in-process (no fork)");

    // 单个 rung 的实际测试(经 tryRung 执行: GPU 在子进程里, CPU 在进程内)。返回 true 表示该正方形边长可用。
    // 注: 曾试过「runSession 返回后非阻塞扫描 stderr 管道里的提交期 CL ERROR 以跳过
    // GPU 同步等待」的 fail-fast, 真机证伪 —— t=64(一直可用)也误判 fail, 且出现
    // 段错误与残留进程; 子进程读自己的 stderr 管道与父进程排空竞争, 语义不可靠。
    // 撤销为输出统计兜底(推理算完后判定)。
    auto runRung = [&](int r, float* memOut = nullptr, float* liveOut = nullptr, float* peakOut = nullptr) -> bool {
        MNN::Session *sess = interpreter->createSession(const_cast<MNN::ScheduleConfig &>(probeCfg));
        if (!sess)
            return false;

        // 每 rung 测两步 {r, r-64}: 单形状 r 覆盖形状相关坏核(267²/268²/280²/312²
        // 定点失败), 第二步 r-64 覆盖 resize 期新旧分配叠加峰值(单形状探测曾误报
        // 704 可用; 实测 {448,384} 两步挂而 448 单形状过)。任一步失败即 rung 不可用。
        // r=64 时只有一步。
        const auto layout = nchw ? MNN::Tensor::CAFFE : MNN::Tensor::TENSORFLOW;
        const int steps = (r > 64) ? 2 : 1;
        // 相位计时(调优用): MNN_PROBE_TIMING 指向追加文件, 子进程直接写文件
        // (子进程 stderr 已重定向到 /dev/null), 定位 ladder 时间花在哪
        FILE* tlog = nullptr;
        const char* tpath = getenv("MNN_PROBE_TIMING");
        if (tpath && tpath[0]) tlog = fopen(tpath, "a");
        auto tnow = []() {
            return std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::high_resolution_clock::now().time_since_epoch()).count();
        };
        // 进程 CPU 时间(ms): 与 infer 墙钟一起看即可判定算子跑在哪。
        // GPU 执行时 CPU 只做提交/拷贝, cpuInfer ≪ infer; 算子回退 CPU 后端时
        // cpuInfer ≈ infer 甚至更高(线程池并行)。这正是"GPU 空闲、CPU 单核忙"的特征。
        auto cpuNow = []() -> long long {
#if _WIN32
            return 0;   // 诊断用; Windows 探测为同进程路径, 不参与档位决策
#else
            struct timespec ts;
            clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &ts);
            return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
#endif
        };
        for (int k = 0; k < steps; k++) {
            const int ts = (k == 0) ? r : r - 64;
            auto *in = interpreter->getSessionInput(sess, nullptr);
            if (!in)
                return false;
            long long t0 = tnow();
            interpreter->resizeTensor(in, 1, model_channel, ts, ts);
            interpreter->resizeSession(sess);
            long long tResize = tnow();
            int status = 0;
            if (interpreter->getSessionInfo(sess, MNN::Interpreter::RESIZE_STATUS, &status) && status != 0)
                return false;

            auto *out = interpreter->getSessionOutput(sess, nullptr);
            if (!out)
                return false;
            in = interpreter->getSessionInput(sess, nullptr);
            if (!in)
                return false;

            std::unique_ptr<MNN::Tensor> hostIn(new MNN::Tensor(in, layout));
            std::unique_ptr<MNN::Tensor> hostOut(new MNN::Tensor(out, layout));
            if (!hostIn->host<float>() || !hostOut->host<float>())
                return false;

            // 渐变图案: 常量输入在某些模型上可能产出接近常量的结果, 无法与"全零坏块"区分
            float *ib = hostIn->host<float>();
            const int n = hostIn->elementSize();
            for (int i = 0; i < n; i++)
                ib[i] = 0.25f + 0.5f * (float)(i % 997) / 997.0f;
            long long tFill = tnow();

            long long cpu0 = cpuNow();
            if (!in->copyFromHostTensor(hostIn.get()))
                return false;
            if (interpreter->runSession(sess) != MNN::NO_ERROR)
                return false;
            out->copyToHostTensor(hostOut.get());
            long long tInfer = tnow();
            long long cpuInfer = cpuNow() - cpu0;

            // 执行期失败的典型表现: 输出恒零/含 NaN。OpenCL 后端在分配失败后仍返回 NO_ERROR
            // 并打印 CL ERROR -38/-52, 坏块只能靠输出统计识别(实测形状超限时恰是此形态)。
            // 抽样统计(步长 16): 坏块是整块全零/NaN, 抽样效力不变, CPU 开销降一个量级。
            const float *ob = hostOut->host<float>();
            const int m = hostOut->elementSize();
            if (m <= 0)
                return false;
            double sum = 0, sum2 = 0;
            int cnt = 0;
            for (int i = 0; i < m; i += 16) {
                const float v = ob[i];
                if (std::isnan(v) || std::isinf(v))
                    return false;
                sum += v;
                sum2 += (double)v * v;
                cnt++;
            }
            const double mean = sum / cnt;
            const double var = sum2 / cnt - mean * mean;
            if (!(var > 1e-6))
                return false;
            // 算子回退 CPU 的判定不在这里做 —— 判据需要"基准档位"(见 ladder 里的
            // baseRatio), 而基准要在更小的、已通过的 rung 上先测出来; 子进程只看得到
            // 自己这一档, 无从判断本机 GPU 侧的固有 cpu/infer 是多少。因此本函数只负责
            // "真实推理 + 输出统计", 把每档的 cpu/infer 写进时序文件, 由父进程按基准判据
            // 决定是否回退(回退随 tile 单调, 一旦命中即可停止升档)。
            // 本步水位(父进程做余量决策用, 查询免费)。
            // 新口径 LIVE/PEAK 用数值直传(6/7, 见 MNN fork 的 SessionInfoCode):
            // 若链接的是官方版本 .so(无此枚举), getSessionInfo 返回 false,
            // 水位保持 0, 调用方回退保守余量, 不报错不崩溃。
            float stepLive = 0.f, stepPeak = 0.f;
            interpreter->getSessionInfo(sess,
                static_cast<MNN::Interpreter::SessionInfoCode>(6), &stepLive);
            interpreter->getSessionInfo(sess,
                static_cast<MNN::Interpreter::SessionInfoCode>(7), &stepPeak);
            if (tlog)
                fprintf(tlog, "rung %d step %d: resize %lldms fill %lldms infer %lldms cpu %lldms stats %lldms water live %.0fMB peak %.0fMB\n",
                    r, ts, tResize - t0, tFill - tResize, tInfer - tFill, cpuInfer, tnow() - tInfer, stepLive, stepPeak);
        }
        if (tlog) { fclose(tlog); tlog = nullptr; }
        // 全步通过: 回传本 rung 会话显存水位(调用方做自适应余量决策)。
        // MEMORY 为会话池累计(旧口径, 仅日志参考); LIVE/PEAK 为本程序级
        // 存活/峰值(新口径), 余量决策用 PEAK。
        if (memOut) {
            float mu = 0.f;
            interpreter->getSessionInfo(sess, MNN::Interpreter::MEMORY, &mu);
            *memOut = mu;
        }
        if (liveOut) {
            float lv = 0.f;
            interpreter->getSessionInfo(sess,
                static_cast<MNN::Interpreter::SessionInfoCode>(6), &lv);
            *liveOut = lv;
        }
        if (peakOut) {
            float pk = 0.f;
            interpreter->getSessionInfo(sess,
                static_cast<MNN::Interpreter::SessionInfoCode>(7), &pk);
            *peakOut = pk;
        }
        interpreter->releaseSession(sess);
        return true;
    };

    // 每个 rung 都完整验证(resize + 真实推理 + 输出统计)。执行方式按后端二分:
    //   GPU -> fork 子进程隔离(OpenCL 分配失败可能直接崩在驱动内部, 实测子进程 SIGSEGV
    //          且无 tombstone; 执行期分配失败在 RESIZE_STATUS 里也不可见 —— 实测仅查 status
    //          会把 768 误判可用, 实跑 73 次 CL ERROR 输出全黑, 唯有真实推理能暴露);
    //   CPU -> 进程内直接跑(fork 在 CPU 后端会卡死, 且 CPU 无驱动级崩溃风险)。
    // 不要为了省推理而用廉价判定替代。
#ifdef _WIN32
    // Windows 无 fork: 进程内探测(崩溃风险由调用方承担)
    auto tryRung = [&](int r) -> int {
        try {
            return runRung(r, nullptr, nullptr, nullptr) ? 0 : 1;
        } catch (const std::exception &e) {
            fprintf(stderr, "probe: shape %d threw %s -> unusable\n", r, e.what());
            return 1;
        } catch (...) {
            return 1;
        }
    };
#else
    auto tryRung = [&](int r) -> int {
        if (!probeForkIsolation) {
            // ---- CPU 后端: 进程内探测(见上方 probeForkIsolation 的说明) ----
            // 不屏蔽 stderr: CPU 上失败的档通常只有一两行 MNN 报错, 正是需要的诊断。
            // 进程内无法安全中断, 故不做超时 kill; 只在单档墙钟异常长时打一行警告
            // (真正的"卡死"在 CPU 上不存在 —— 它只会算得慢或直接失败)。
            const auto t0 = std::chrono::steady_clock::now();
            int st = 1;
            try {
                st = runRung(r, nullptr, nullptr, nullptr) ? 0 : 1;
            } catch (const std::exception &e) {
                fprintf(stderr, "probe: shape %d threw %s -> unusable\n", r, e.what());
                st = 1;
            } catch (...) {
                fprintf(stderr, "probe: shape %d threw (unknown exception) -> unusable\n", r);
                st = 1;
            }
            const long long ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - t0).count();
            if (ms > 30000)
                fprintf(stderr,
                        "[warn] probe: shape %d in-process took %.1fs (no timeout in CPU mode; "
                        "lower -aN if this is unexpected)\n",
                        r, (double)ms / 1000.0);
            return st;
        }
        fflush(stdout);
        fflush(stderr);
        pid_t pid = fork();
        if (pid < 0) {
            fprintf(stderr, "[warn] probe fork failed, fallback to in-process\n");
            return runRung(r, nullptr, nullptr, nullptr) ? 0 : 1;
        }
        if (pid == 0) {
            // 子进程: 屏蔽 CL ERROR 噪声(失败 rung 会刷几十行), 判定结果用退出码回传
            int devnull = open("/dev/null", O_WRONLY);
            if (devnull >= 0) {
                dup2(devnull, STDERR_FILENO);
                dup2(devnull, STDOUT_FILENO);
                close(devnull);
            }
            int st = 1;
            try {
                st = runRung(r, nullptr, nullptr, nullptr) ? 0 : 1;
            } catch (...) {
                st = 1;
            }
            // _exit: 不跑 atexit/不 flush 父进程继承来的缓冲区
            _exit(st);
        }
        // 超时保护: 子进程可能卡死在驱动里(自旋 / 等 GPU fence), 阻塞式 waitpid 会让整个 CLI
        // 永久挂起(GUI 表现为"探测中"永不结束, 只能杀进程)。改为 WNOHANG 轮询 + 超时;
        // 超时 SIGKILL 并回收子进程(不留僵尸), 该 rung 按 fail 处理 —— 卡死的形状不能当可用。
        const long long timeoutMs = (r <= 512) ? 60000 : 180000;
        const auto tw0 = std::chrono::steady_clock::now();
        int st = 0;
        for (;;) {
            const pid_t w = waitpid(pid, &st, WNOHANG);
            if (w == pid)
                break;
            if (w < 0) {
                if (errno == EINTR)
                    continue;
                return 1;
            }
            // w == 0: 子进程还在跑
            const long long elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - tw0).count();
            if (elapsedMs > timeoutMs) {
                fprintf(stderr,
                        "probe: shape %d TIMEOUT after %.1fs (limit %.0fs), backend %s, "
                        "killing child pid %d\n",
                        r, (double)elapsedMs / 1000.0, (double)timeoutMs / 1000.0,
                        get_backend_name(probeBackend).c_str(), (int)pid);
                kill(pid, SIGKILL);
                while (waitpid(pid, &st, 0) < 0 && errno == EINTR) {
                }
                return 1;
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        if (!WIFEXITED(st))
            return 1;
        return WEXITSTATUS(st);   // 0=可用, 1=失败
    };
#endif

    int top = capTile / 64 * 64;
    if (top < 64)
        top = 64;
    // 水位/时序回传文件: 父进程建临时文件并 export 路径, 子进程追加 rung/step 行,
    // 父解析供余量决策与回退判定(省掉原来 best 处进程内重跑一次, 约省 125s)。
    // 用户自设 MNN_PROBE_TIMING 则复用之(不删除); Windows 无 fork, 同进程直接写。
    // 落盘目录(2026-09-20 修复): 依次尝试 模型同目录 -> 工作目录 -> $TMPDIR -> /tmp。
    // 教训: Android app uid 对 /tmp 只有 x 无 w(实测 Permission denied), 而 GUI 正是以
    // app uid 运行 CLI —— 硬编码 /tmp 会让回传文件静默创建失败, 于是回退判定与自适应
    // 余量全部失效(前者本判定依赖该文件, 后者退回昂贵的进程内重跑)。adb shell 下 /tmp
    // 可写, 故此前真机验收未暴露。模型同目录必然可写: .tile 缓存就写在那里(只读模型
    // 目录的罕见情形由工作目录兜底 —— GUI 的 cwd 就是可写的 cacheDir/realsr)。
    std::string waterPath;
    bool ownWaterFile = false;
#ifndef _WIN32
    if (!getenv("MNN_PROBE_TIMING")) {
        std::vector<std::string> dirs;
        auto slash = modelpath_.find_last_of('/');
        dirs.push_back(slash != std::string::npos ? modelpath_.substr(0, slash + 1) : std::string("./"));
        dirs.push_back("./");
        if (const char* td = getenv("TMPDIR"))
            if (td[0]) dirs.push_back(std::string(td) + "/");
        dirs.push_back("/tmp/");
        for (const auto& d : dirs) {
            std::string tpl = d + "mnnsr-probe-water-XXXXXX";
            std::vector<char> buf(tpl.begin(), tpl.end());
            buf.push_back('\0');
            int wfd = mkstemp(buf.data());
            if (wfd >= 0) {
                close(wfd);
                waterPath.assign(buf.data());
                setenv("MNN_PROBE_TIMING", waterPath.c_str(), 1);
                ownWaterFile = true;
                break;
            }
        }
        if (!ownWaterFile)
            fprintf(stderr, "[warn] probe: cannot create timing temp file; fallback/margin judgement degraded\n");
    }
#endif
    auto cleanupWater = [&]() {
        if (ownWaterFile) {
            remove(waterPath.c_str());
            unsetenv("MNN_PROBE_TIMING");
            ownWaterFile = false;
        }
    };
    // 从水位文件取某形状最后一次记录(同一形状可能被多 rung 测过, 取最新)。
    // 锚点宽松解析: 只认 "step <n>" 与 "water live <f>MB peak <f>MB" 两个锚点。
    // 教训(2026-09-19): 原先用固定 sscanf 格式, 时序行新增一个 cpu 字段就静默失配,
    // 水位全部取不到 → 自适应余量退回昂贵的进程内重跑兜底(约 +125s)。时序行会继续增删
    // 诊断字段, 解析必须与字段顺序解耦。
    auto waterOfShape = [&](int shape, float& live, float& peak) -> bool {
        const char* p = getenv("MNN_PROBE_TIMING");
        if (!p || !p[0]) return false;
        FILE* f = fopen(p, "r");
        if (!f) return false;
        char line[512];
        bool found = false;
        while (fgets(line, sizeof(line), f)) {
            const char* ps = strstr(line, "step ");
            const char* pw = strstr(line, "water live ");
            if (!ps || !pw)
                continue;
            if (atoi(ps + 5) != shape)
                continue;
            float lv = 0.f, pk = 0.f;
            if (sscanf(pw, "water live %fMB peak %fMB", &lv, &pk) != 2)
                continue;
            live = lv;
            peak = pk;
            found = true;
        }
        fclose(f);
        return found;
    };
    // 从水位文件取某形状最后一次记录的 cpu/infer 比值(判据基准用, 与 waterOfShape 同源)。
    // 用锚点解析(同 waterOfShape 的教训): 只认 "step <n>" 与 "infer <n>ms" / "cpu <n>ms",
    // 与字段顺序解耦。返回 false 表示该形状没有可用的比值(如推理过短, 固定开销占比失真)。
    auto ratioOfShape = [&](int shape, double& ratio) -> bool {
        const char* p = getenv("MNN_PROBE_TIMING");
        if (!p || !p[0]) return false;
        FILE* f = fopen(p, "r");
        if (!f) return false;
        char line[512];
        bool found = false;
        while (fgets(line, sizeof(line), f)) {
            const char* ps = strstr(line, "step ");
            const char* pi = strstr(line, "infer ");
            const char* pc = strstr(line, " cpu ");
            if (!ps || !pi || !pc)
                continue;
            if (atoi(ps + 5) != shape)
                continue;
            long long inferMs = 0, cpuMs = 0;
            if (sscanf(pi, "infer %lldms", &inferMs) != 1)
                continue;
            if (sscanf(pc, " cpu %lldms", &cpuMs) != 1)
                continue;
            if (inferMs < kRatioMinInferMs)
                continue;   // 太短: 固定开销(提交/拷贝/同步)占比失真, 不参与判定
            ratio = (double)cpuMs / (double)inferMs;
            found = true;
        }
        fclose(f);
        return found;
    };
    // 从时序文件取某形状最后一次记录的"单块墙钟"(ms, 含 GPU 等待): 吞吐感知形状选择的代价输入。
    // 与 ratioOfShape 同源同解析, 但**不做 300ms 下限过滤** —— 小形状本来就只有几十毫秒,
    // 而那正是要拿来比较的对象。调用时机: 该档刚通过时(此刻文件里只有它自己的 step 行)。
    auto inferOfShape = [&](int shape, double& ms) -> bool {
        const char* p = getenv("MNN_PROBE_TIMING");
        if (!p || !p[0]) return false;
        FILE* f = fopen(p, "r");
        if (!f) return false;
        char line[512];
        bool found = false;
        while (fgets(line, sizeof(line), f)) {
            const char* ps = strstr(line, "step ");
            const char* pi = strstr(line, " infer ");
            if (!ps || !pi)
                continue;
            if (atoi(ps + 5) != shape)
                continue;
            long long inferMs = 0;
            if (sscanf(pi, " infer %lldms", &inferMs) != 1)
                continue;
            if (inferMs <= 0)
                continue;
            ms = (double)inferMs;
            found = true;
        }
        fclose(f);
        return found;
    };
    // 自底向上验证 + 两类停止条件(2026-09-19 重写, 2026-09-20 判据改为设备自适应):
    //   逐档 64,128,... 升序真推理; 一旦某档失败(显存/执行期错误)或命中算子回退 CPU
    //   (见下方 baseRatio 判据)即停, 上一档即最大可用档。
    // 为什么自底向上: 旧的自顶向下必须先测最大的几档, 而最大的几档恰恰最贵 —— 实测大模型
    //   182s 里只有 45s 花在通过项上, 其余全花在 512(回退)+1024/384(失败)上。升序能在
    //   越过"GPU 快档"边界的第一步就停, 既避开昂贵的大档失败, 也避开回退档。
    // 停止条件为何成立: 回退随 tile 单调(特征图只变大 → image2d 宽度只增), 显存峰值同理,
    //   故某档失败/回退后无需再测更大档。
    // 代价: 旧设计"自顶向下对空洞免疫"(448-fail/512-ok 仍能选 512)不再成立, 升序会停在
    //   空洞处选更小档。实测空洞只出现在接近显存上限处, 而那里的档本来就被 CPU 回退或余量
    //   排除, 实际影响可忽略; 换来探测耗时数量级下降。
    // 仍保留逐档真实推理: 执行期分配失败/坏核只有真推理能暴露(两次廉价判定的教训见备忘)。
    safeRungs_.clear();
    int topBest = 0;
    int stopStatus = 0;   // 0=到 cap, 1=失败, 2=回退 CPU
    int step = 64;
    // 基准档位(设备自适应判据的核心): 本机 GPU 侧的固有 cpu/infer —— 取梯子上
    // "推理足够长因而比值可信"的档里最小的那个。之后每档与之比较: 高出判定余量
    // (max(0.20, 0.75×基准)) 即认定有算子回退 CPU。判据随设备/驱动/模型自适应。
    // 为什么需要基准: cpu/infer ≈ GPU 固有开销 + 回退算子占比。固有开销随设备与模型而变
    //   (实测本机大模型 0.065~0.11、小模型 0.17), 固定阈值(旧的 0.4)必然在某个设备上
    //   偏松或偏紧; 而同一台设备上未回退档之间的比值高度一致, 与基准的差才是回退的
    //   可靠信号。实测分离度(本机): 大模型基准 0.083 → 回退档 0.597/0.864;
    //   小模型基准 0.082 → 最大 GPU 档 0.155, 均被 0.20 的余量正确分开。
    double baseRatio = -1.0;   // <0 表示基准尚未建立
    int baseShape = 0;
    int stopShape = 0;         // 触发停止的档位(日志用; 梯子会跳档, 不能用 topBest+64 推算)
    const auto ladderStart = std::chrono::steady_clock::now();
    long long lastRungWallMs = 0;   // CPU 预算预判用: 上一档的实测墙钟
    int lastRungShape = 0;          // 上一档的形状
    for (int r = 64; r <= top; ) {
        const auto rungT0 = std::chrono::steady_clock::now();
        // CPU 预算预判: 用上一档实测墙钟按 r² 外推下一档, 预估会超预算就不再开新档。
        // 只做事后检查(见循环末尾)会"一档超支" —— 实测 20s 预算在 rung 320 上跑到 28.8s
        // 才发现超时, 白白多花 11s。
        if (!probeForkIsolation && lastRungShape > 0) {
            const long long spentMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                rungT0 - ladderStart).count();
            const double growth = (double)r / (double)lastRungShape;
            const long long estMs = (long long)((double)lastRungWallMs * growth * growth);
            if (spentMs + estMs > kCpuProbeBudgetMs) {
                stopStatus = 3;
                stopShape = topBest;
                fprintf(stderr,
                        "probe: CPU ladder stopped by time budget (spent %.1fs + est %.1fs > %.0fs) "
                        "at shape %d\n",
                        (double)spentMs / 1000.0, (double)estMs / 1000.0,
                        (double)kCpuProbeBudgetMs / 1000.0, topBest);
                break;
            }
        }
        const int st = tryRung(r);
        if (st != 0) {
            stopStatus = st;
            stopShape = r;
            fprintf(stderr, "probe: shape %d -> %s (stop)\n", r, st == 2 ? "cpu-fallback" : "fail");
            break;
        }
        // 判定本档是否发生了算子回退 CPU(必须在 push 之前: 回退档不可用)。
        // 阈值 = max(绝对下限, 相对系数×基准): 基准小(快设备)时用绝对下限抗噪,
        // 基准大(慢设备)时按比例抬高, 避免把正常的 GPU 档误判为回退。
        double ratio = 0.0;
        // cpu/infer 判据只对 GPU 后端有意义: 它检测的是"算子被 OpenCL 回退到 CPU"。
        // CPU 后端上该比值 ≈ 线程数(实测 7.06, 多线程 CPU 时间按线程累加), 恒 >= kObviousFallback,
        // 会让第一档就被判成"回退"、探测永远拿不到任何 rung —— 进程内探测跑起来之后这一点才暴露。
        const bool haveRatio = probeForkIsolation && ratioOfShape(r, ratio);
        bool fallback = false;
        const double margin = std::max(kFallbackMarginAbs, kFallbackMarginRel * std::max(baseRatio, 0.0));
        if (haveRatio) {
            if (baseRatio >= 0.0 && ratio >= baseRatio + margin) {
                fallback = true;
            } else if (baseRatio < 0.0 && ratio >= kObviousFallback) {
                // 基准尚未建立而本档已明显回退: 不能把它当作基准(否则判据被抬高,
                // 后续的部分回退会漏判)。直接用绝对兜底停在此档。
                fallback = true;
            } else if (baseRatio < 0.0 || ratio < baseRatio) {
                // 基准取"迄今见过的最小可信比值": 最接近本机 GPU 侧的固有开销。
                // 用最小值而非首个采样值, 是为了对"第一档就已轻微回退"的情形自纠正。
                baseRatio = ratio;
                baseShape = r;
            }
        }
        if (fallback) {
            stopStatus = 2;
            stopShape = r;
            fprintf(stderr, "probe: shape %d -> cpu-fallback (stop) [cpu/infer %.3f vs base %.3f@%d, margin %.3f]\n",
                    r, ratio, baseRatio, baseShape, margin);
            break;
        }
        safeRungs_.push_back(r);
        topBest = r;
        // 记录本档实测单块墙钟: 形状选择的代价输入, 探测本身免费附带(见 mnnsr.h rungInferMs_)。
        // 此刻时序文件里只有本档自己的 step 行(更小的档写的是更小的 step, 更大的档还没跑),
        // 故取到的正是"本档冷启一次真推理"的耗时, 与生产首块同构。
        // 只取最优值: 缓存被拒(如 adaptiveMargin 缺失)但已解析出的旧 v5 代价仍留在
        // rungInferMs_ 里, 若它比本次探测值更小则保留 —— 探测同样受设备状态影响, 一次慢状态
        // 探测不得把已记录的最优值抬高(否则形状选择会被下调, 见 process 末尾刷新块)。
        double rungMs = 0.0, keptMs = 0.0;
        if (inferOfShape(r, rungMs)) {
            keptMs = rungMs;
            auto old = rungInferMs_.find(r);
            if (old != rungInferMs_.end() && old->second > 0.0 && old->second < keptMs)
                keptMs = old->second;
            rungInferMs_[r] = keptMs;
        }
        if (haveRatio && baseRatio >= 0.0)
            fprintf(stderr, "probe: shape %d -> ok [cpu/infer %.3f, base %.3f@%d, tile %.0fms%s]\n",
                    r, ratio, baseRatio, baseShape, rungMs,
                    keptMs > 0.0 && keptMs < rungMs ? " (keep cached best)" : "");
        else
            fprintf(stderr, "probe: shape %d -> ok [tile %.0fms%s]\n", r, rungMs,
                    keptMs > 0.0 && keptMs < rungMs ? " (keep cached best)" : "");
        lastRungShape = r;
        lastRungWallMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - rungT0).count();
        // CPU 后端: 事后检查(兜底 —— 预判失准时仍能停下)。已通过的档仍是有效集合,
        // topBest 即最大可用档, 与 GPU 侧"某档失败即停"的收尾逻辑完全一致。
        if (!probeForkIsolation) {
            const long long spentMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - ladderStart).count();
            if (spentMs > kCpuProbeBudgetMs) {
                stopStatus = 3;
                stopShape = r;
                fprintf(stderr,
                        "probe: CPU ladder stopped by time budget (%.1fs > %.0fs) at shape %d\n",
                        (double)spentMs / 1000.0, (double)kCpuProbeBudgetMs / 1000.0, r);
                break;
            }
        }
        // 下一档跨度: 实测水位远低于单次分配上限时跳档(小模型没有回退崖, 逐档走满会白等
        // 16 档 ~25s), 逼近上限时回到 64 步进以精确定位边界。跳档上限 256, 且 64→128
        // 恒为 64 步(小图 snap 需要 128)。风险: 跳档可能越过回退边界, 此时停在更小的档,
        // 只损失一点档位(仍全 GPU), 不会选到回退档。
        float lv = 0.f, pk = 0.f;
        const double maxAllocMB = queryVkMaxAllocMB();
        if (r >= 128 && maxAllocMB > 0.0 && waterOfShape(r, lv, pk) && pk > 0.f
            && pk <= maxAllocMB * 0.5) {
            step = std::min(step * 2, 256);
        } else {
            step = 64;
        }
        r += step;
    }
    std::sort(safeRungs_.begin(), safeRungs_.end());
    if (stopStatus != 0)
        fprintf(stderr, "probe: ladder stopped by %s at shape %d\n",
                stopStatus == 2 ? "cpu-fallback" : stopStatus == 3 ? "cpu-time-budget" : "failure",
                stopShape);
    if (safeRungs_.empty()) {
        fprintf(stderr, "probe: no rung usable, give up\n");
        cleanupWater();
        return 0;
    }
    // 生效值 = cap 范围内最大安全 rung, 再扣余量档(空洞跳过: 取 ≤限值 的最大安全 rung)。
    // 余量后若无可用(<64)则探测失败, 调用方回退 -t 默认值。
    // 余量模式(-A): N>=0 固定扣 N 档; -1 自适应——仅当最大安全 rung 的实测水位
    // 贴近单次分配上限(usage/vkMaxAlloc >= 0.9, 即余量不足 10%)才扣 1 档,
    // 反之 0 档直取最大值。分母用 Vulkan maintenance3(Adreno 750 上报 1024MB,
    // 可信); OpenCL 的 MAX_MEM_ALLOC_SIZE 在高通驱动上是 16KB stub, 不可用。
    //
    // 自适应值(-1 请求时用, 也写入 v4 缓存供读取端复用)在每次探测都尽量算出:
    // 水位优先取 ladder 子进程回传(best-64 形状处, 与生产峰值同构); 取不到时
    // 只有自适应请求才做进程内重跑兜底(旧路径, 约慢 125s)——固定档不为缓存
    // 多付这笔钱, 记 adaptiveMargin = -1(读取端请求自适应时会重探)。
    int adaptiveMargin = -1;
    if (!probeForkIsolation) {
        // CPU 后端: LIVE/PEAK 只在 OpenCL 池上注册(CPU 恒返回 0), "贴近单次分配上限才扣一档"
        // 的余量语义在这里没有对象 —— 恒取 0(不白丢一档), 同时省掉下面那次"进程内重跑采样"
        // (在 CPU 上那是一次完整推理, 且必然拿不到水位)。
        adaptiveMargin = 0;
        fprintf(stderr, "probe: CPU backend -> margin 0 (no GPU memory reserve)\n");
    } else {
        float liveMB = 0.f, peakMB = 0.f;
        bool haveWater = (topBest >= 128)
            && waterOfShape(topBest - 64, liveMB, peakMB) && peakMB > 0.f;
        if (!haveWater && topBest >= 128 && autoTileMargin < 0) {
            float useMB = 0.f;
            if (runRung(safeRungs_.back(), &useMB, &liveMB, &peakMB) && peakMB > 0.f)
                haveWater = true;
            else
                fprintf(stderr, "probe: usage sample failed, fallback margin 1 rung\n");
        }
        if (haveWater) {
            double maxAllocMB = queryVkMaxAllocMB();
            double ratio = (maxAllocMB > 0.0) ? peakMB / maxAllocMB : 1.0;
            adaptiveMargin = (ratio >= 0.9) ? 1 : 0;
            fprintf(stderr, "probe: live %.0fMB peak %.0fMB / maxAlloc %.0fMB (ratio %.2f) -> margin %d rung(s)\n",
                liveMB, peakMB, maxAllocMB, ratio, adaptiveMargin);
        } else if (topBest >= 128) {
            adaptiveMargin = 1;
        } else {
            adaptiveMargin = 0;
        }
        if (topBest < 128) adaptiveMargin = 0;   // 已是最小 rung, 无档可扣
    }
    int marginRungs = (autoTileMargin >= 0) ? autoTileMargin : adaptiveMargin;
    if (topBest < 128) marginRungs = 0;   // 已是最小 rung, 无档可扣
    // v4 缓存素材: 原始最大安全 rung + 完整已验证集合(裁剪前) + 自适应档
    adaptiveMargin_ = adaptiveMargin;
    probedMaxRung_ = safeRungs_.back();
    probedRungs_ = safeRungs_;
    int lim = safeRungs_.back() - marginRungs * 64;
    marginRungsUsed_ = marginRungs;   // 供 use tile 打印实际生效档
    int best = 0;
    for (int r : safeRungs_)
        if (r <= lim)
            best = r;
    if (best < 64) {
        // 余量把最大安全档整个扣穿(例: x4 大模型 maxSafe=256, -A 4 = 扣 4 档)。
        // 旧实现清空集合并返回 0 → -a 静默关闭、探测结果不写缓存 → 每次运行都白跑
        // 一遍 ~10s 探测, 而且用户看不到任何解释。改为回落到**最小已验档**:语义上最接近
        // "我要更保守", 同时把实际生效档数如实记回, 缓存与日志不再自相矛盾。
        const int smallest = safeRungs_.front();
        fprintf(stderr, "[warn] -A %d leaves no rung under %d (maxSafe %d); "
                        "using smallest verified rung %d\n",
                marginRungs, lim, probedMaxRung_, smallest);
        marginRungsUsed_ = (probedMaxRung_ - smallest) / 64;
        best = smallest;
    }
    // snap 只需要 ≤best 的 rung(切块形状恒 ≤tilesize=best)
    while (!safeRungs_.empty() && safeRungs_.back() > best)
        safeRungs_.pop_back();
    cleanupWater();
    return best;
}

bool MNNSR::checkResizeStatus(const char *where) {
    if (!interpreter || !session)
        return false;
    int status = 0;
    // 后端不支持该 info code 时返回 false, 视为"无信息"而非失败(不误报)
    if (!interpreter->getSessionInfo(session, MNN::Interpreter::RESIZE_STATUS, &status))
        return true;
    if (status != 0) {
        fprintf(stderr, "[warn] resizeSession(%s) status=%d (0=ready/1=need-malloc/2=need-resize)\n",
                where, status);
        return false;
    }
    return true;
}

int MNNSR::setInputSize(int n) {
    if (!interpreter || !session) return -1;
    try {
        interpreter->resizeTensor(interpreter_input, 1, model_channel, n, n);
        interpreter->resizeSession(session);
        interpreter_input = interpreter->getSessionInput(session, nullptr);
        interpreter_output = interpreter->getSessionOutput(session, nullptr);
        MNN::Tensor* newInput = nullptr;
        MNN::Tensor* newOutput = nullptr;
        if (nchw_) {
            newInput = new MNN::Tensor(interpreter_input, MNN::Tensor::CAFFE);
            newOutput = new MNN::Tensor(interpreter_output, MNN::Tensor::CAFFE);
        } else {
            newInput = new MNN::Tensor(interpreter_input, MNN::Tensor::TENSORFLOW);
            newOutput = new MNN::Tensor(interpreter_output, MNN::Tensor::TENSORFLOW);
        }
        // 分配成功后再销毁旧 tensor: 若 new 抛异常(bad_alloc), 旧指针保持有效, 不会悬垂/双重释放
        MNN::Tensor::destroy(input_tensor);
        MNN::Tensor::destroy(output_tensor);
        input_tensor = newInput;
        output_tensor = newOutput;
        input_buffer = input_tensor->host<float>();
        output_buffer = output_tensor->host<float>();
        tilesize = static_cast<uint>(n);
        sessionW_ = n;
        sessionH_ = n;
        fprintf(stderr, "setInputSize: session input resized to %d x %d\n", n, n);
        return 0;
    } catch (const std::exception &e) {
        fprintf(stderr, "setInputSize: exception %s\n", e.what());
        return -1;
    }
}

cv::Mat MNNSR::TensorToCvMat(void) {
    // 读回失败必须硬失败: 失败时 output_tensor 的 host 缓冲仍是**上一块**的内容(非零),
    // 下面的"全零块"检查看不出来, 会静默拼出一块重复的"鬼影"。CL 错误在本项目已知不传播
    // (MNN_CHECK_CL_SUCCESS 只打印), 故这里显式检查返回值并返回空 Mat, 由调用方中止。
    if (!interpreter_output->copyToHostTensor(output_tensor)) {
        fprintf(stderr, "[err] copyToHostTensor failed (device->host readback)\n");
        runFailed_ = true;
        return cv::Mat();
    }
    int C = output_tensor->channel();
    int H = output_tensor->height();
    int W = output_tensor->width();
    float *data = output_tensor->host<float>();

    cv::Mat result;
    if (C <= 0) {
        fprintf(stderr, "[err] output tensor has %d channel(s)\n", C);
        runFailed_ = true;
        return cv::Mat();
    }
    if (C == 2) {
        // 本仓库没有 2 通道模型(灰度走 C==1, 彩色走 C>=3)。真出现说明模型/颜色参数
        // 严重不匹配, 直接报错而不是返回空 Mat 让调用方只看到 "invalid result"。
        fprintf(stderr, "[err] unsupported output tensor with 2 channels\n");
        runFailed_ = true;
        return cv::Mat();
    }
    if (C == 1) {
        // 灰度模式直接处理
        cv::Mat gray = cv::Mat(H, W, CV_32FC1, data);
        gray.convertTo(gray, CV_8UC1, 255.0);
        cv::cvtColor(gray, result, cv::COLOR_GRAY2BGR);
        return result;
    } else {
        // 处理彩色图像
        // 只用前 3 个平面: convertTo(CV_8UC3) 遇到 4 通道会抛 cv::Exception。
        if (C > 3 && !colorFallbackWarned_) {
            fprintf(stderr, "[warn] output tensor has %d channels, using the first 3\n", C);
            colorFallbackWarned_ = true;
        }
        std::vector<cv::Mat> channels;
        for (int i = 0; i < std::min(C, 3); i++) {
            channels.emplace_back(H, W, CV_32FC1, data + i * H * W);
        }

        // 合并通道（注意OpenCV默认是BGR顺序）
        if (color == RGB) {
            // 如果是RGB输入，需要交换R和B通道
            std::swap(channels[0], channels[2]); // RGB -> BGR
            cv::merge(channels, result);
        } else {
            // 先合并为RGB格式
            cv::Mat rgb;
            cv::merge(channels, rgb);
            rgb.convertTo(rgb, CV_8UC3, 255.0);

            // 转换为目标颜色空间: 网络输入就是 YCrCb/YUV(见 createPretreat), 故输出
            // 三个平面已经是 Y/Cb/Cr, 这里必须**反向**转回 BGR。旧代码再做一次
            // BGR->YCrCb, 等于把 YCrCb 当 BGR 解释, 亮度里混进色度(灰阶渐变会出彩色),
            // 且退出码 0、无任何告警。
            if (color == YCbCr) {
                cv::cvtColor(rgb, result, cv::COLOR_YCrCb2BGR);
            } else if (color == YUV) {
                cv::cvtColor(rgb, result, cv::COLOR_YUV2BGR);
            } else {
                // 未知颜色空间(-c 3 GRAY 或 -c 11/12 强制 model_channel=1 却配 3 通道
                // 输出模型): 旧代码这里三个分支都不命中, 紧接着 return 一个**从未赋值**的
                // cv::Mat → 调用方 outputTile.empty() → process 返回 -1 且不打任何日志,
                // 用户只看到 "[err] invalid result"。改为按 BGR 直通并告警一次。
                if (!colorFallbackWarned_) {
                    fprintf(stderr, "[warn] unexpected color space %d for %d-channel output; "
                                    "passing planes through as BGR\n", (int)color, C);
                    colorFallbackWarned_ = true;
                }
                result = rgb;
            }
            return result;
        }

        // 转换为8位
        result.convertTo(result, CV_8UC3, 255.0);
    }

    return result;
}

// In mnnsr.cpp
// Replace the entire MNNSR::process function with this new version.

int MNNSR::process(const cv::Mat& inimage, cv::Mat& outimage, const cv::Mat& mask) {
    runFailed_ = false;   // 成员跨批量图片复用: 不重置会让首张失败后所有后续图片都拒绝写 cache
    bool processSucceeded = false;
    struct MemoryProfileGuard {
        bool &eligible;
        bool &succeeded;
        ~MemoryProfileGuard() { if (!succeeded) eligible = false; }
    } memoryProfileGuard{memoryProfileEligible_, processSucceeded};
    // cancelFlag_ 同样必须重置(它在取消/推理失败时置位且从不清零)。残留 true 时,
    // 下次 process 的预取 worker 会在 pfCv.wait 谓词处立即满足并 break 退出, 而主线程
    // postJob 仍设 pfHasJob=true —— 无人消费, tile 末尾 waitPfIdle() 永久阻塞(死锁)。
    // 仅 -l 1(预取流水线)触发; -l 0 不建 worker 故不受影响。
    cancelFlag_ = false;
    int skiped_tile = 0;
    cv::Mat inMask;
    if (mask.empty()) {
        inMask = cv::Mat();
    }
    else {
        cv::resize(mask, inMask, inimage.size(), 0, 0, cv::INTER_AREA);
    }

    int inWidth = inimage.cols;
    int inHeight = inimage.rows;

    int outWidth = inWidth * scale;
    int outHeight = inHeight * scale;

    // 变长切块: 方案枚举决定矩形表(见下), 每个矩形的输入 = 有效区 + prepadding 上下文,
    // 图像外侧缺上下文的边用 0 填充(reflect 扩边开启时无零填充带)。按输入形状分桶连续推理,
    // 仅形状切换时 resizeTensor/resizeSession(GPU 后端 resize 有重编译开销)。
    int p = prepadding;

    // ---- 切块方案选择: 均匀网格 vs "满容量主区 + 小块补边带" 混排 ----
    // 上限: tilesize 的语义是"最大切块边长", 形状恒 ≤ 它(尊重 -t/-A 的内存约束)。
    int shapeTile = floorRung((int)tilesize);
    // 形状必须是 64 倍数(坏核规避), 每块计算量由 shape² 决定, 而内容区最多 (shape-2p)²。
    // 均匀网格把图等分成 nx 份时 colW = W/nx 常明显小于 shape-2p, 容量被浪费; 混排方案用
    // floor(W/(s1-2p)) 个满容量大块铺主区, 余下的窄带改用小块 s2 铺 —— 块数更少、计算量更低。
    // 例(1024², 大模型, 实测单块 256=680ms / 128=230ms): 均匀 5×5@256 = 17.0s;
    // 混排 4×4@256 + 补边带 21 块@128 = 16×680 + 21×230 = 15.7s。代价是块数上升(接缝变多,
    // 交叉溶解会抹平接缝, 但接缝区始终是"重建上下文"而非原始像素)。
    // 代价模型用 probe 逐档真推理时免费测得的单块墙钟(见 rungInferMs_), 随设备状态漂移,
    // 故"最大安全档"并不总是最快(实测慢状态 1024²: 128=26.0s 优于 256=30.4s)。
    struct TileRect { int x0, y0, w, h; int cl, cr, ct, cb; };
    auto capOf = [&](int s) { const int c = s - 2 * p; return c < 32 ? 32 : c; };
    auto splitEven = [&](int extent, int n, std::vector<int> &out) {
        out.assign(n, 0);
        for (int i = 0; i < n; i++)
            out[i] = extent / n + (i < (extent % n) ? 1 : 0);
    };
    // 四侧上下文: 图像外侧可降级(pxe/pye), 接缝侧恒为 p(拼接正确性)
    auto addContext = [&](std::vector<TileRect> &out, int px, int py) {
        for (auto &r : out) {
            r.cl = (r.x0 == 0) ? px : p;
            r.cr = (r.x0 + r.w == inWidth) ? px : p;
            r.ct = (r.y0 == 0) ? py : p;
            r.cb = (r.y0 + r.h == inHeight) ? py : p;
        }
    };
    // 方案 A: 均匀网格(旧行为)。单块放得下时把外侧上下文降到 (s-尺寸)/2 换取无接缝
    // (修复: 512 图 + t=512 旧式算 ceil(512/(512-2p)) = 2 块, 为凑外侧上下文多切一刀)。
    auto planUniform = [&](int s, std::vector<TileRect> &out, int &px, int &py) {
        px = p; py = p;
        int nx, ny;
        if (inWidth + 2 * p <= s) nx = 1;
        else if (inWidth <= s) { nx = 1; px = (s - inWidth) / 2; }
        else nx = (inWidth + capOf(s) - 1) / capOf(s);
        if (inHeight + 2 * p <= s) ny = 1;
        else if (inHeight <= s) { ny = 1; py = (s - inHeight) / 2; }
        else ny = (inHeight + capOf(s) - 1) / capOf(s);
        std::vector<int> cw, rh, co(nx + 1, 0), ro(ny + 1, 0);
        splitEven(inWidth, nx, cw);
        splitEven(inHeight, ny, rh);
        for (int i = 0; i < nx; i++) co[i + 1] = co[i] + cw[i];
        for (int j = 0; j < ny; j++) ro[j + 1] = ro[j] + rh[j];
        out.clear();
        out.reserve((size_t)nx * (size_t)ny);
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                out.push_back({co[i], ro[j], cw[i], rh[j], 0, 0, 0, 0});
        addContext(out, px, py);
    };
    // 方案 B: 满容量主区(s1) + 右/下补边带(s2)。返回 false = 该组合不适用
    auto planMixed = [&](int s1, int s2, std::vector<TileRect> &out, int &px, int &py) {
        px = p; py = p;
        const int c1 = capOf(s1), c2 = capOf(s2);
        const int k = inWidth / c1, m = inHeight / c1;
        if (k < 1 || m < 1) return false;
        const int mainW = k * c1, mainH = m * c1;
        const int rw = inWidth - mainW, rh = inHeight - mainH;
        if (rw == 0 && rh == 0) return false;   // 退化为满容量均匀方案, 由 A 覆盖
        out.clear();
        for (int j = 0; j < m; j++)
            for (int i = 0; i < k; i++)
                out.push_back({i * c1, j * c1, c1, c1, 0, 0, 0, 0});
        if (rw > 0) {   // 右侧带: [mainW, inWidth) x [0, mainH)
            const int nc = (rw + c2 - 1) / c2, nr = (mainH + c2 - 1) / c2;
            std::vector<int> cw, rrh, co(nc + 1, 0), ro(nr + 1, 0);
            splitEven(rw, nc, cw);
            splitEven(mainH, nr, rrh);
            for (int i = 0; i < nc; i++) co[i + 1] = co[i] + cw[i];
            for (int j = 0; j < nr; j++) ro[j + 1] = ro[j] + rrh[j];
            for (int j = 0; j < nr; j++)
                for (int i = 0; i < nc; i++)
                    out.push_back({mainW + co[i], ro[j], cw[i], rrh[j], 0, 0, 0, 0});
        }
        if (rh > 0) {   // 下侧带: [0, inWidth) x [mainH, inHeight)
            const int nc = (inWidth + c2 - 1) / c2, nr = (rh + c2 - 1) / c2;
            std::vector<int> cw, rrh, co(nc + 1, 0), ro(nr + 1, 0);
            splitEven(inWidth, nc, cw);
            splitEven(rh, nr, rrh);
            for (int i = 0; i < nc; i++) co[i + 1] = co[i] + cw[i];
            for (int j = 0; j < nr; j++) ro[j + 1] = ro[j] + rrh[j];
            for (int j = 0; j < nr; j++)
                for (int i = 0; i < nc; i++)
                    out.push_back({co[i], mainH + ro[j], cw[i], rrh[j], 0, 0, 0, 0});
        }
        addContext(out, px, py);
        return true;
    };
    // 估价: 每块真跑形状 = snap(max(inW,inH)), 代价取该档实测单块耗时; 该形状无实测值时
    // 用方案名义形状的耗时作保守上界, 仍无则放弃该方案(不猜代价)。bestCost 用于提前剪枝。
    double bestCost = -1.0;
    auto costOf = [&](const std::vector<TileRect> &rs, int nominal, double &cost) -> bool {
        double sum = 0.0;
        for (const auto &r : rs) {
            int sn = snapRung(std::max(r.w + r.cl + r.cr, r.h + r.ct + r.cb));
            if (sn > shapeTile) sn = shapeTile;
            auto it = rungInferMs_.find(sn);
            if (it != rungInferMs_.end() && it->second > 0.0) {
                sum += it->second;
            } else {
                auto it2 = rungInferMs_.find(nominal);
                if (it2 == rungInferMs_.end() || it2->second <= 0.0) return false;
                sum += it2->second;
            }
            if (bestCost >= 0.0 && sum > bestCost) return false;   // 剪枝
        }
        cost = sum;
        return true;
    };
    std::vector<TileRect> rects, bestRects;
    int pxe = p, pye = p;
    std::string planName;
    if (rungInferMs_.empty()) {
        // 无实测代价(无 -a / v4 旧缓存): 退回均匀网格 + ≤上限的最大已验证 rung(= 旧行为)
        planUniform(shapeTile, bestRects, pxe, pye);
        planName = "uniform(nocost)";
    } else {
        std::vector<TileRect> cand;
        int cpx = p, cpy = p;
        double cost = 0.0;
        for (int s : safeRungs_) {
            if (s > (int)tilesize || rungInferMs_.find(s) == rungInferMs_.end()) continue;
            planUniform(s, cand, cpx, cpy);
            if (!costOf(cand, s, cost)) continue;
            if (bestCost < 0.0 || cost < bestCost) {
                bestCost = cost; bestRects = cand; pxe = cpx; pye = cpy;
                planName = "uniform";
            }
        }
        for (int s1 : safeRungs_) {
            if (s1 > (int)tilesize || rungInferMs_.find(s1) == rungInferMs_.end()) continue;
            for (int s2 : safeRungs_) {
                if (s2 > s1 || s2 > (int)tilesize) continue;
                if (rungInferMs_.find(s2) == rungInferMs_.end()) continue;
                if (!planMixed(s1, s2, cand, cpx, cpy)) continue;
                if (!costOf(cand, s1, cost)) continue;
                if (bestCost < 0.0 || cost < bestCost) {
                    bestCost = cost; bestRects = cand; pxe = cpx; pye = cpy;
                    char nm[32];
                    snprintf(nm, sizeof(nm), "mixed(%d+%d)", s1, s2);
                    planName = nm;
                }
            }
        }
        if (bestCost < 0.0) {   // 兜底: 估价全部失败
            planUniform(shapeTile, bestRects, pxe, pye);
            planName = "uniform(fallback)";
        }
    }
    if (bestCost >= 0.0)
        fprintf(stderr, "shape pick: %s, %zu tiles, est %.2fs (limit %d, outer %d/%d)\n",
                planName.c_str(), bestRects.size(), bestCost / 1000.0, (int)tilesize, pxe, pye);
    else
        fprintf(stderr, "shape pick: %s, %zu tiles (limit %d, no measured cost)\n",
                planName.c_str(), bestRects.size(), (int)tilesize);

    // 单形状钳制模式(MNN_SR_FIXED_SHAPE=1 环境变量): GPU resizeSession 开销过大的回退开关,
    // 全部 tile 统一 tilesize×tilesize 输入(右侧/下侧多出部分补 0), 块数不变, 输入形状仅 1 种。
    static const bool fixedShape = [] {
        const char *e = getenv("MNN_SR_FIXED_SHAPE");
        return e && e[0] == '1';
    }();

    // 镜像预扩边(-R): 整图一次性扩 p 像素(BORDER_REFLECT), 各 tile 的输入上下文
    // (含图像外侧)全部从扩边图裁取 —— 边缘 tile 不再零填充, 消除输出四周发暗带
    // (官方 pre_pad 的 reflect 语义)。网格/接缝位置/输出尺寸仍按原图计算, 输出无需裁回
    // (写回坐标不变); 扩边图坐标 = 原图坐标 + srcOff。
    // fixedShape 模式(统一 tilesize 输入)可能越界读扩边图, 两者不叠加(fixedShape 优先)。
    cv::Mat paddedRef;
    const cv::Mat *src = &inimage;
    int srcOff = 0;
    if (reflectPad && p > 0 && !fixedShape) {
        cv::copyMakeBorder(inimage, paddedRef, p, p, p, p, cv::BORDER_REFLECT);
        src = &paddedRef;
        srcOff = p;
    }

    struct TileJob {
        uint xi, yi;
        int x0, y0, w, h;      // 有效区(原图坐标)
        int inX0, inY0;        // 输入 ROI 左上(原图坐标)
        int lpad, tpad;        // 图像边缘侧的零填充像素(输入左侧/上侧)
        int inW, inH;          // 模型输入尺寸(有效区 + prepadding 上下文)
    };

    // 生成 tile 序列: mask 全 0 的 tile 直接三次插值放大贴回, 不进推理序列;
    // 其余按输入形状分桶(std::map 同形状连续), 最小化 resizeSession 次数。
    std::map<std::pair<int, int>, std::vector<TileJob>> groups;
    uint totalInfer = 0;
    for (size_t ridx = 0; ridx < bestRects.size(); ridx++) {
        {
            const TileRect &rc = bestRects[ridx];
            TileJob tj;
            tj.xi = (uint)ridx; tj.yi = 0;
            tj.x0 = rc.x0; tj.y0 = rc.y0;
            tj.w = rc.w; tj.h = rc.h;
            if (!inMask.empty()) {
                cv::Mat maskTile = inMask(cv::Rect(tj.x0, tj.y0, tj.w, tj.h));
                if (cv::countNonZero(maskTile) == 0) {
                    cv::Mat inputTile = inimage(cv::Rect(tj.x0, tj.y0, tj.w, tj.h));
                    cv::Mat outputTile;
                    cv::resize(inputTile, outputTile, cv::Size(tj.w * scale, tj.h * scale), 0, 0,
                        cv::INTER_CUBIC);
                    outputTile.copyTo(
                        outimage(cv::Rect(tj.x0 * scale, tj.y0 * scale, outputTile.cols,
                            outputTile.rows)));
                    skiped_tile++;
                    continue;
                }
            }
            // 每侧上下文由方案给定: 图像外侧边用(可降级的) pxe/pye, 接缝侧恒用 p
            int cl = rc.cl, cr = rc.cr, ct = rc.ct, cb = rc.cb;
            tj.inW = fixedShape ? (int)tilesize : tj.w + cl + cr;
            tj.inH = fixedShape ? (int)tilesize : tj.h + ct + cb;
            if (!fixedShape) {
                // 正方形 snap: 真跑形状必须出自探针验证过的集合。MNN OpenCL 存在
                // 形状相关坏核(267²/268²/280²/312² 定点 -38/-52, 64 倍数方块全过),
                // 任意未验证形状都可能中招, 与尺寸大小无关(312 炸而 349 过)。
                // inW/inH 取 max 后统一 snap 到安全 rung(≤shapeTile, 内存不超预算);
                // 多出部分进 rpad/bpad 零填充(已有机制), 有效区与接缝位置不变。
                int sn = snapRung(std::max(tj.inW, tj.inH));
                if (sn > shapeTile) sn = shapeTile;   // 防御: 方案枚举已保证不越界
                // 防御(prepadding 与 tile 形状不匹配): 有效区 + 两侧上下文必须装得进 sn。
                // 例: -P 64 -t 64 时 capOf() 被钳到 32, 内容 32 + 上下文 2*64 = 160 > 64,
                // 后面 cropRect 会越过 outputTile 边界抛 cv::Exception, 而 proc 线程没有
                // try/catch -> std::terminate(实测 SIGABRT / rc=134)。这里按可用空间对称收缩
                // 上下文: 只降级接缝附近的画质(模型看到的上下文变少), 覆盖范围、接缝位置与
                // 输出尺寸都不变; cl 收缩后 inX0 随之右移, 偏移公式自洽(不会错位)。
                const int roomW = sn - tj.w;
                if (roomW >= 0 && cl + cr > roomW) {
                    cl = std::min(cl, roomW / 2);
                    cr = std::min(cr, roomW - cl);   // 保证 cl + cr <= roomW
                }
                const int roomH = sn - tj.h;
                if (roomH >= 0 && ct + cb > roomH) {
                    ct = std::min(ct, roomH / 2);
                    cb = std::min(cb, roomH - ct);   // 保证 ct + cb <= roomH
                }
                tj.inW = sn;
                tj.inH = sn;
            }
            if (reflectPad && !fixedShape) {
                // 扩边图坐标: 图像外侧上下文也真实存在, 张量布局无零填充带
                tj.lpad = 0;
                tj.tpad = 0;
                tj.inX0 = tj.x0 + srcOff - cl;
                tj.inY0 = tj.y0 + srcOff - ct;
            } else {
                tj.lpad = std::max(0, cl - tj.x0);
                tj.tpad = std::max(0, ct - tj.y0);
                tj.inX0 = std::max(0, tj.x0 - cl);
                tj.inY0 = std::max(0, tj.y0 - ct);
            }
            groups[std::make_pair(tj.inW, tj.inH)].push_back(tj);
            totalInfer++;
        }
    }
    if (fixedShape && groups.size() > 1) {
        // 钳制模式全部归并为一组, 避免重复 resize(形状相同)
        std::vector<TileJob> all;
        for (auto &g : groups)
            all.insert(all.end(), g.second.begin(), g.second.end());
        groups.clear();
        groups[std::make_pair((int)tilesize, (int)tilesize)] = std::move(all);
    }

    fprintf(stderr,
        "process tiles: %u infer + %u skipped (plan %s, %zu rects), maxTile: %d, prepadding: %d (outer %d/%d), input shapes: %zu%s\n",
        totalInfer, skiped_tile, planName.c_str(), bestRects.size(), tilesize, p, pxe, pye,
        groups.size(), fixedShape ? " [fixed-shape]" : "");
    // 形状明细: 诊断"同形状不同耗时"必看(实际推理形状 = resizeTensor 的形状)
    for (auto &kv : groups)
        fprintf(stderr, "  shape %dx%d x%zu tiles\n", kv.first.first, kv.first.second, kv.second.size());
#ifdef MNN_LOAD_PROFILE
    const uint shapeCount = (uint)groups.size();
#endif

    high_resolution_clock::time_point begin = high_resolution_clock::now();
    high_resolution_clock::time_point time_print_progress;
#ifdef MNN_LOAD_PROFILE
    double prof_load = 0, prof_infer = 0, prof_post = 0;   // 切块阶段累计耗时(秒): 加载/推理/后处理
#endif

    // 跨 tile 交叉溶解: 写入窗口向相邻 tile 扩 prepadding*scale(取模型对 padding 上下文的
    // 重建), 接缝两侧线性斜坡互补(权重和恒 1), 消除硬拼接的 tile 边界不连续。
    // accum 累积各 tile 的加权输出, weightMap 累积权重, 结束后归一化。
    // doBlend 为成员(CLI -B, 默认开启); 关闭时走硬拷贝(5c79fad/官方语义), 不分配这两个
    // 全图浮点缓冲。
    cv::Mat accum;
    cv::Mat weightMap;
    std::vector<float> wxCache;   // blend 列权重缓存(跨 tile 复用, 避免 tile 循环内反复分配)
    if (doBlend) {
        // 预检: accum(12B/px) + weightMap(4B/px) 加上 main 侧的输出位图(3B/px) = 19B/px。
        // 4000x3000 @ -s 4 → 16000x12000 需要 2.3GB + 0.77GB, 旧实现在 create() 里直接抛
        // cv::Exception, 穿出 proc 线程 → SIGABRT(rc=134), 用户只看到进程消失、没有任何
        // 提示。这里提前算一次并给出可执行的建议(-B 0 或更小的 -s)。
        const double px = (double)outWidth * (double)outHeight;
        const double needMB = px * 19.0 / (1024.0 * 1024.0);
        const double availMB = availableMemMB();
        if (availMB > 0.0 && needMB > availMB * 0.75) {
            fprintf(stderr, "[err] %.0f MB needed for %dx%d output (blend buffers + bitmap), "
                            "%.0f MB available\n", needMB, outWidth, outHeight, availMB);
            fprintf(stderr, "      use -B 0 (hard paste) or a smaller -s / smaller input\n");
            runFailed_ = true;
            return -1;
        }
        accum.create(outHeight, outWidth, CV_32FC3);
        weightMap.create(outHeight, outWidth, CV_32FC1);
        accum.setTo(0);
        weightMap.setTo(0);
    }

    //    cv::Mat imageOut(outHeight, outWidth, inimage.type()); // 填充灰色背景

    // ---- tile 加载原语: 从原图裁 ROI + 图像边缘侧补 0, convert 写入指定 host tensor ----
    // (取代旧 load_opt 矩阵映射路径; 内部 tile 走 ROI+step 紧凑采样, 无中间 Mat 分配)
    auto convertTile = [&](const TileJob &tj, MNN::Tensor *dst) {
        MNN::CV::ImageProcess *ip =
            (dst == input_tensor2 && pretreat2_) ? pretreat2_.get() : pretreat_.get();
        // ROI 右/下边界: 有效区 + prepadding 上下文, 钳到源图内;
        // reflectPad 时 inX0/inY0 为扩边图坐标(srcOff 已计入), 源始终够宽(无零填充带)
        const cv::Mat &S = *src;
        // 通用式: 张量第 lpad 列对应源图 inX0, 故源侧需求右界 = inX0 + (inW - lpad),
        // 钳到源图内, 余量由 rpad 补零。旧式硬编码 +p, 对降级外侧(pxe<p)与 fixedShape 均不成立。
        int roiW = std::min(S.cols, tj.inX0 + tj.inW - tj.lpad) - tj.inX0;
        int roiH = std::min(S.rows, tj.inY0 + tj.inH - tj.tpad) - tj.inY0;
        int rpad = tj.inW - tj.lpad - roiW;
        int bpad = tj.inH - tj.tpad - roiH;
        cv::Mat roi = S(cv::Rect(tj.inX0, tj.inY0, roiW, roiH));
        if (tj.lpad || tj.tpad || rpad || bpad) {
            // 图像外侧缺上下文时补零(未开启 -R 的旧行为);
            // 开启 -R 后此处不会触发(扩边图已提供全部上下文)
            cv::Mat padded;
            cv::copyMakeBorder(roi, padded, tj.tpad, bpad, tj.lpad, rpad,
                cv::BORDER_CONSTANT, cv::Scalar(0));
            if (ip->convert(padded.data, padded.cols, padded.rows, (int)padded.step[0], dst) != MNN::NO_ERROR) {
                MNN_ERROR("ImageProcess convert failed (tile %d,%d %dx%d)\n", tj.inX0, tj.inY0, padded.cols, padded.rows);
                runFailed_ = true;
                return;
            }
        } else {
            if (ip->convert(roi.data, roi.cols, roi.rows, (int)roi.step[0], dst) != MNN::NO_ERROR) {
                MNN_ERROR("ImageProcess convert failed (tile %d,%d %dx%d)\n", tj.inX0, tj.inY0, roi.cols, roi.rows);
                runFailed_ = true;
                return;
            }
        }
    };

    // ---- load_opt=1 预取流水线: worker 线程把下一 tile 的裁剪/补边/convert 与当前 tile 的
    // GPU 推理重叠, 消除"推理等待加载"的串行空档。双 host 输入 tensor 交替使用。
    // 单 tile / 非连续图 / 总块数<2 时自动退回同步路径。
    // (reflectPad 时源为扩边图 paddedRef, copyMakeBorder 输出必连续)
    bool usePipe = (load_opt >= 1) && src->isContinuous() && totalInfer >= 2;
    std::mutex pfMtx;
    std::condition_variable pfCv, pfDoneCv;
    bool pfHasJob = false, pfBusy = false, pfQuit = false;
    TileJob pfJob;
    MNN::Tensor *pfDst = nullptr;
    std::thread pfThread;
    auto waitPfIdle = [&]() {
        std::unique_lock<std::mutex> lk(pfMtx);
        // 必须同时等 pfHasJob=false: 任务已投递但 worker 尚未取走时 pfBusy 仍为 false,
        // 提前返回会导致主线程复用 worker 正在写的 tensor(竞态)。
        // 取消/退出时不得再等: 失败路径上 worker 可能已经 break 退出, 此时 pfHasJob 不会再有
        // 消费者清零, 只按 !pfBusy && !pfHasJob 等待会永久阻塞(CLI 挂死, GUI 卡在进度条)。
        pfDoneCv.wait(lk, [&] { return (!pfBusy && !pfHasJob) || pfQuit || cancelFlag_; });
    };
    auto stopPrefetch = [&]() {
        {
            std::lock_guard<std::mutex> lk(pfMtx);
            pfQuit = true;
        }
        pfCv.notify_all();
        if (pfThread.joinable())
            pfThread.join();
    };
    // RAII: 任意路径退出 process(含出错/取消 return)都先停掉预取线程
    struct PfGuard {
        std::function<void()> fn;
        ~PfGuard() { if (fn) fn(); }
    } pfGuard{stopPrefetch};

    // 形状切换: 仅形状变化时 resizeTensor/resizeSession(GPU 后端 resize 开销大);
    // host input/output tensor 同步重建(与 setInputSize 相同流程, 支持非正方形)。
    // 重建前必须排空预取(在途任务引用旧 host tensor)。
    // 从会话真实形状起步(而非 0): load() 已按 tilesize² 分配并调优过, 首组形状与之相同
    // 时跳过 resize —— OpenCL 的 resizeSession 会重跑调优, 同形状重复一次白花 ~16.6s。
    int curW = sessionW_, curH = sessionH_;
#ifdef MNN_LOAD_PROFILE
    double prof_resize = 0;
    // 真实 GPU 执行时间: runSession 只提交(异步), 完成等待发生在读回输出张量时。
    // 故 gpu(含 D2H 拷贝+通道合并) 才是"推理耗时", 而 post 是纯 CPU 后处理。
    double prof_gpu = 0;
#endif
    // 显存采样: MNN 的 MEMORY_PEAK 只在被查询时更新(取历次查询的最大值), 所以必须在处理
    // 过程中定期采样, 结束才能报出本次真正达到的峰值。GUI 的"内存峰值"原先取的是 GUI 进程
    // 的 PSS 增量(不含本子进程, 恒显示 0~3MB), 现改为解析下面这行输出。
    // CPU 后端恒返回 0(补丁只给 OpenCL 池注册计数), 此时不打印。
    float memLiveMB = 0.f, memPeakMB = 0.f;
    uint64_t hostTensorBytes = 0, tileOutputBytes = 0;
    auto sampleGpuMem = [&]() {
        if (!session) return;
        // Reserve the optional second host input so a synchronous calibration also
        // covers prefetch. Read actual tensor bytes: model scale may differ from -s.
        if (input_tensor && output_tensor) {
            const auto inputBytes = static_cast<uint64_t>(input_tensor->size());
            const auto outputBytes = static_cast<uint64_t>(output_tensor->size());
            hostTensorBytes = std::max(hostTensorBytes, 2 * inputBytes + outputBytes);
            tileOutputBytes = std::max(tileOutputBytes, outputBytes);
        }
        // 注意 getSessionInfo 返回的是 bool(不是 ErrorCode): 早期写成 == MNN::NO_ERROR 恒假,
        // 采样永远为 0, 真机上表现为"一行都不打印"。
        float v = 0.f;
        if (interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY, &v) &&
            std::isfinite(v) && v > sessionMemoryMB_)
            sessionMemoryMB_ = v;
        v = 0.f;
        if (interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY_LIVE, &v) && v > 0.f)
            memLiveMB = v;
        v = 0.f;
        if (interpreter->getSessionInfo(session, MNN::Interpreter::MEMORY_PEAK, &v) && v > memPeakMB)
            memPeakMB = v;
    };
    sampleGpuMem();
    auto resizeTo = [&](int w, int h) {
        if (w == curW && h == curH)
            return;
#ifdef MNN_LOAD_PROFILE
        high_resolution_clock::time_point tp_resize = high_resolution_clock::now();
#endif
        if (pfThread.joinable())
            waitPfIdle();
        // 注意: resizeTensor 参数顺序为 (batch, channel, height, width),
        // 传反会导致非正方形 tile 输出宽高调换(旧代码恒为正方形未暴露)
        interpreter->resizeTensor(interpreter_input, 1, model_channel, h, w);
        interpreter->resizeSession(session);
        // GPU 后端调优失败时 resize 可能未真正完成(见 checkResizeStatus), 仅告警不中止:
        // 真正的硬闸门是下面推理的 runSession 返回值。
        checkResizeStatus("tile-shape-switch");
        interpreter_input = interpreter->getSessionInput(session, nullptr);
        interpreter_output = interpreter->getSessionOutput(session, nullptr);
        MNN::Tensor *newIn = new MNN::Tensor(interpreter_input,
            nchw_ ? MNN::Tensor::CAFFE : MNN::Tensor::TENSORFLOW);
        MNN::Tensor *newOut = new MNN::Tensor(interpreter_output,
            nchw_ ? MNN::Tensor::CAFFE : MNN::Tensor::TENSORFLOW);
        MNN::Tensor::destroy(input_tensor);
        MNN::Tensor::destroy(output_tensor);
        input_tensor = newIn;
        output_tensor = newOut;
        input_buffer = input_tensor->host<float>();
        output_buffer = output_tensor->host<float>();
        if (usePipe) {
            MNN::Tensor *newIn2 = new MNN::Tensor(interpreter_input,
                nchw_ ? MNN::Tensor::CAFFE : MNN::Tensor::TENSORFLOW);
            MNN::Tensor::destroy(input_tensor2);
            input_tensor2 = newIn2;
        }
        curW = w;
        curH = h;
        sessionW_ = w;
        sessionH_ = h;
        sampleGpuMem();   // 换形状是显存峰值的主要来源(新旧分配短暂并存), 必须在此采样
#ifdef MNN_LOAD_PROFILE
        prof_resize += duration_cast<duration<double>>(high_resolution_clock::now() - tp_resize).count();
#endif
    };

    // 会话定期重建: 同 session 连续推理数 tile 后 MNN OpenCL 大概率报 -38/-52
    // (320² 在 2 次以内全过、batch 双份全过, 第 3~4 次起倒下; 探针每 rung 也只验
    // 2 次连续推理)。GPU + 不调优时每 2 个 tile 重建, 把真跑包络压进探针验证范围。
    // CPU 无此问题; 开调优时重建会重跑 benchmark, 跳过。
    // ( imp: 预取 worker 只碰 host tensor, waitPfIdle 后重建无竞态; 重建后 filled=false
    // 强制下块同步加载, 丢弃旧 tensor 上的在途预取结果。)
    uint sessInf = 0;   // 当前 session 已完成的连续推理数(保留统计, 周期性刷新已移除)
    const bool canRefresh = (backend_type != MNN_FORWARD_CPU) && (tuneMode == 0);
    // 重建 session(释放旧会话的累积状态)。只做释放+新建+取输入输出张量,
    // 形状与 host 包装由调用方紧接着调 resizeTo(gw,gh) 完成 —— resizeTo 是按组
    // 调用的, 不会在此后自动再跑一次, 漏调会让新 session 停留在默认形状导致
    // copy 形状失配(已踩坑)。
    auto refreshSession = [&]() -> bool {
        if (pfThread.joinable())
            waitPfIdle();
        interpreter->releaseSession(session);
        session = interpreter->createSession(sessionCfg_);
        if (!session) {
            fprintf(stderr, "[err] refresh session failed\n");
            return false;
        }
        interpreter_input = interpreter->getSessionInput(session, nullptr);
        interpreter_output = interpreter->getSessionOutput(session, nullptr);
        if (!interpreter_input || !interpreter_output) {
            fprintf(stderr, "[err] refresh session tensors null\n");
            return false;
        }
        curW = 0;
        curH = 0;   // 强制下一次 resizeTo 真正 resize(新 session 无形状)
        sessionW_ = 0;
        sessionH_ = 0;
        sessInf = 0;
        return true;
    };

    if (usePipe) {
        if (!pretreat2_) {
            pretreat2_.reset(createPretreat());
            if (pretreat2_)
                pretreat2_->setPadding(0);
        }
        if (!pretreat2_) {
            // 第二 ImageProcess 创建失败(未知 color), 退回同步路径
            usePipe = false;
        } else {
            pfThread = std::thread([&]() {
                std::unique_lock<std::mutex> lk(pfMtx);
                while (true) {
                    pfCv.wait(lk, [&] { return pfQuit || pfHasJob || cancelFlag_; });
                    if (pfQuit || (cancelFlag_ && !pfHasJob))
                        break;
                    if (cancelFlag_ && pfHasJob) {
                        // 取消请求: 丢弃未开始的任务, 主线程 waitPfIdle 直接通过
                        pfHasJob = false;
                        pfBusy = false;
                        pfDoneCv.notify_all();
                        break;
                    }
                    TileJob tj = pfJob;
                    MNN::Tensor *dst = pfDst;
                    pfHasJob = false;
                    pfBusy = true;
                    lk.unlock();
                    convertTile(tj, dst);
                    lk.lock();
                    pfBusy = false;
                    pfDoneCv.notify_all();
                }
            });
        }
    }

    auto postJob = [&](const TileJob &tj, MNN::Tensor *dst) {
        // 已取消/已失败: 不再投递。worker 可能已 break 退出, 投递后无人消费会让
        // pfHasJob 永久为真(waitPfIdle 死锁), 且该任务结果本来也不会被使用。
        if (cancelFlag_)
            return;
        std::unique_lock<std::mutex> lk(pfMtx);
        pfDoneCv.wait(lk, [&] { return (!pfBusy && !pfHasJob) || cancelFlag_; });   // 上一任务必须已结束并被取走
        pfJob = tj;
        pfDst = dst;
        pfHasJob = true;
        lk.unlock();
        pfCv.notify_all();
    };

    uint doneCnt = skiped_tile;   // 已完成 tile 数(含 mask 跳过)
    int maxObservedTileEdge = 0;
    // 形状分桶处理顺序: 默认**大形状优先**。理由: 大形状占绝大部分耗时, 先跑可避开
    // "小形状先跑 → 大形状单块耗时近乎翻倍"的现象(实测 256: 674ms → 778ms 甚至 1509ms)。
    // 机制已定位: 首 tile 前的 refreshSession 之后必须只做**一次** resize; 若预 resize 的
    // 形状与实际首组不一致, 首组就要多吃一次 resize, 会话随之进入"慢窗"
    // (旧注释早已记录"真跑首窗=2 次 resize 已证实偏色", 这里补充其性能后果)。
    // 故预 resize 必须指向**实际先处理**的那一组(见下方 preResize)。
    // MNN_SR_ASC=1 回到升序(诊断对照用)。
    static const bool ascShapeOrder = [] {
        const char *e = getenv("MNN_SR_ASC");
        return e && e[0] == '1';
    }();
    // 首 tile 前刷新: load 会话自带 load 形状(真跑首窗=2 次 resize, 已证实偏色),
    // 刷新后每窗恒为 1 resize + ≤2 推理(已验证干净的包络)。调优/CPU 路径跳过。
    if (canRefresh && !groups.empty()) {
        fprintf(stderr, "[sess-refresh] fresh session before first tile\n");
        if (!refreshSession()) {
            runFailed_ = true;
            cancelFlag_ = true;
            return -1;
        }
        // 首组形状立即 resize(同触发点逻辑, 避免新会话停留默认形状)。
        // 必须与下面的处理顺序一致, 否则首组多吃一次 resize(见上)。
        const std::pair<int, int> &firstKey =
            ascShapeOrder ? groups.begin()->first : groups.rbegin()->first;
        resizeTo(firstKey.first, firstKey.second);
    }
    // 本次运行按形状累计的 {块数, 墙钟秒}: 处理结束后刷新缓存里的单块耗时(设备状态自校正)
    std::map<int, std::pair<long long, double>> shapeCost;
    auto runGroup = [&](std::pair<const std::pair<int, int>, std::vector<TileJob>> &kv) -> int {
        const int gw = kv.first.first, gh = kv.first.second;
        maxObservedTileEdge = std::max(maxObservedTileEdge, std::max(gw, gh));
        std::vector<TileJob> &jobs = kv.second;
        resizeTo(gw, gh);
        MNN::Tensor *cur = input_tensor;
        MNN::Tensor *nxt = input_tensor2;
        const size_t gj = jobs.size();
        bool filled = false;   // cur 是否已含当前 tile 数据(上一轮预取完成)
        for (size_t k = 0; k < gj; k++) {
            TileJob &tj = jobs[k];
#ifdef MNN_LOAD_PROFILE
            high_resolution_clock::time_point tp_stage = high_resolution_clock::now();
#endif
            const bool pipeHere = usePipe && nxt && (k + 1 < gj);
            if (pipeHere)
                postJob(jobs[k + 1], nxt);   // 下一 tile 的加载与本次推理重叠
            if (!filled) {
                convertTile(tj, cur);        // 首 tile/非流水线路径: 同步加载
                if (runFailed_.load()) {
                    cancelFlag_ = true;
                    pfCv.notify_all();
                    return -1;
                }
            }

#ifdef MNN_LOAD_PROFILE
            prof_load += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
            tp_stage = high_resolution_clock::now();
#endif

            // 输入拷贝失败(host/device 布局不符等): 继续推理会把上一 tile 的残留数据当成输入,
            // 输出是"看起来正常"的错块, 必须中止。
            // 计时(功能用, 非诊断, 不受 MNN_LOAD_PROFILE 影响): 与 probe 的 infer 字段同窗口
            // (copyFromHostTensor + runSession + 读回输出), 处理结束后用它刷新缓存里的单块耗时。
            const high_resolution_clock::time_point tp_tile0 = high_resolution_clock::now();
            if (!interpreter_input->copyFromHostTensor(cur)) {
                fprintf(stderr, "\n[err] copyFromHostTensor failed at tile #%u (%d,%d)+%dx%d shape %dx%d\n",
                        tj.xi, tj.x0, tj.y0, tj.w, tj.h, tj.inW, tj.inH);
                runFailed_ = true;
                cancelFlag_ = true;   // PfGuard 负责 join 预取线程
                pfCv.notify_all();    // 唤醒可能正在 wait 的 worker, 让它尽快退出
                return -1;
            }

            // 推理返回值必须检查: OpenCL 后端在 CL ERROR(-38 CL_INVALID_MEM_OBJECT /
            // -52 CL_INVALID_KERNEL_ARGS 等)后仍会返回并继续下一 tile, 坏块被静默写进输出图,
            // 且 process 末尾会把半成品调优结果写进 cache。这里中止, 让失败可见。
            MNN::ErrorCode runRet = interpreter->runSession(session);
            if (runRet != MNN::NO_ERROR) {
                fprintf(stderr, "\n[err] runSession failed: %s, tile #%u (%d,%d)+%dx%d shape %dx%d\n",
                        mnn_error_name(runRet), tj.xi, tj.x0, tj.y0, tj.w, tj.h, tj.inW, tj.inH);
                runFailed_ = true;
                cancelFlag_ = true;
                pfCv.notify_all();
                return -1;
            }
#ifdef MNN_LOAD_PROFILE
            prof_infer += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
            tp_stage = high_resolution_clock::now();
#endif
            cv::Mat outputTile = TensorToCvMat();
            if (outputTile.empty()) {   // 读回失败(TensorToCvMat 已打印原因并置 runFailed_)
                cancelFlag_ = true;
                pfCv.notify_all();
                return -1;
            }
            {
                // 按形状累计"块数 + 墙钟": 缓存自校正的输入(见 process 末尾的刷新)
                const double dt = duration_cast<duration<double>>(
                    high_resolution_clock::now() - tp_tile0).count();
                auto &st = shapeCost[tj.inW];
                st.first++;
                st.second += dt;
            }
            sampleGpuMem();   // 在计时窗口之外: 不影响单块耗时统计
#ifdef MNN_LOAD_PROFILE
            prof_gpu += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
            tp_stage = high_resolution_clock::now();
#endif


            if (!scale_checked) {
                if(scale< 1e-5){
                    fprintf(stderr, "[err] Invalid scale value: %d\n", scale);
                    runFailed_ = true;   // 让 process() 返回非零, 半成品不落盘
                    cancelFlag_ = true;
                    pfCv.notify_all();
                    return -1;
				}

                // 变长切块: 期望输出尺寸随 tile 输入尺寸 (inW/inH) 变化
                if (outputTile.cols != tj.inW * scale || outputTile.rows != tj.inH * scale) {
                    float actual_model_scale = static_cast<float>(outputTile.cols) / static_cast<float>(tj.inW);
                    if (actual_model_scale > 1e-5) { // Avoid division by zero or invalid scale
                        this->interp_scale = static_cast<float>(scale) / actual_model_scale;
                        if (this->interp_scale < 1.0f)
                            fprintf(stderr,
                                "\n[downscale] model x%.2f -> target x%d (interp x%.2f, %s)\n",
                                actual_model_scale, scale, this->interp_scale,
                                this->downscaleFilter == cv::INTER_LANCZOS4 ? "LANCZOS4" :
                                this->downscaleFilter == cv::INTER_CUBIC    ? "CUBIC" : "AREA");
                        else
                            fprintf(stderr,
                                "\n[upscale] model x%.2f -> target x%d (interp x%.2f, INTER_CUBIC)\n",
                                actual_model_scale, scale, this->interp_scale);
                    }
                }
                scale_checked = true; // Mark as checked to avoid re-calculating
            }

            // Apply interpolation if a scale mismatch was found:
            // 缩小用 -I 指定的核(默认 AREA 面积平均, 无振铃), 放大恒用 CUBIC(保持旧行为)
            if (std::abs(this->interp_scale - 1.0f) > 1e-5) {
                cv::Mat tempTile;
                // Resize the model's output to match the target scale
                int interp_flag = (this->interp_scale < 1.0f) ? this->downscaleFilter : cv::INTER_CUBIC;
                cv::resize(outputTile, tempTile, cv::Size(), this->interp_scale, this->interp_scale, interp_flag);
                outputTile = tempTile;
            }

            // After potential resizing, the outputTile should have dimensions corresponding to the target 'scale'.
            // Now, we double-check if the final tile size is as expected before cropping.
            if (outputTile.cols != tj.inW * scale || outputTile.rows != tj.inH * scale) {
                fprintf(stderr,
                    "[err] Post-interpolation tile size is still incorrect. Expected %dx%d, but got %dx%d. Aborting.\n",
                    tj.inW * scale, tj.inH * scale, outputTile.cols, outputTile.rows);
                runFailed_ = true;   // 同上: 失败必须传播到 process() 返回值
                cancelFlag_ = true;
                pfCv.notify_all();
                return -1; // Critical error if even after correction the size is wrong
            }

            // 执行期 CL 分配失败(-38/-52)在 API 层静默(runSession 照常 NO_ERROR),
            // 典型残留是全零坏块(与探针侧判定形态一致)。逐 tile 检查, 命中即中止:
            // main.cpp proc 线程会 release outimage, save 线程跳过写盘并计失败,
            // 坏图不落盘、进程非零退出。真机照片输入经模型不可能产出全零 tile。
            if (cv::countNonZero(outputTile.reshape(1)) == 0) {
                fprintf(stderr,
                    "\n[err] corrupt zero tile #%u (%d,%d)+%dx%d shape %dx%d, likely GPU alloc failure; aborting without output\n",
                    tj.xi, tj.x0, tj.y0, tj.w, tj.h, tj.inW, tj.inH);
                runFailed_ = true;
                cancelFlag_ = true;   // PfGuard 负责 join 预取线程
                pfCv.notify_all();
                return -1;
            }

            // 变长切块: 输出 tile 中有效区的偏移。张量第 0 列对应源图 inX0-lpad(前置零带)
            // 或扩边图 inX0-srcOff(前置真实上下文), 有效区 (x0,y0) 之前恒有 p 列前置区:
            // 偏移 = lpad + (x0+srcOff-inX0) = p。旧公式 (x0-inX0)*scale 在 x0=0 边缘 tile
            // 和 -R 模式(此时 lpad=0, inX0 为扩边图坐标)下算出 0, 导致裁剪内容整体平移
            // +p*scale: 轻则边缘错位, 重则 blend 角点覆盖窗钳位后 w<=0.5 守卫跳过,
            // 暴露未初始化输出(接缝交点黑块)。marker 标记图实测: 修复前过渡 144(应 96)。
            int out_tile_x0 = (tj.lpad + tj.x0 + srcOff - tj.inX0) * scale;
            int out_tile_y0 = (tj.tpad + tj.y0 + srcOff - tj.inY0) * scale;
            int out_tile_w = tj.w * scale;
            int out_tile_h = tj.h * scale;
            int out_x0 = tj.x0 * scale;
            int out_y0 = tj.y0 * scale;

            cv::Rect cropRect(out_tile_x0, out_tile_y0, out_tile_w, out_tile_h);
            cv::Mat croppedTile = outputTile(cropRect);

            if (!doBlend) {
                // 硬裁剪直接拼 (与 5c79fad / Real-ESRGAN 官方一致):
                // padding 只为给网络提供边缘上下文, 结果只取有效区, 不做跨 tile 重叠加权。
                croppedTile.copyTo(outimage(cv::Rect(out_x0, out_y0, croppedTile.cols, croppedTile.rows)));
            }
            else
            {
                // 跨 tile 交叉溶解: 写入窗口在有效区基础上向相邻 tile 方向各扩 Ov(=prepadding*scale),
                // 扩展区取模型对本 tile padding 上下文的重建(padding 是真实上下文, 其重建是合法内容)。
                // 权重为以接缝为中心、宽 2*Ov 的线性斜坡, 相邻 tile 的斜坡互补(重叠区权重和恒为 1);
                // 图像外侧边缘无邻居, 权重保持 1 不衰减。
                // 变长切块下相邻 tile 侧的输入上下文恰为 prepadding, Ov 扩展始终有真实源;
                // 注意: 不能把权重在有效区内衰减到 0(旧实现) —— 接缝两侧同时趋 0 造成零覆盖,
                // 归一化守卫(w>0.5)跳过后暴露未初始化输出, 表现为每条 tile 边界的黑边。
                const int Ov = p * scale;
                int dstX = out_x0 - ((tj.x0 > 0) ? Ov : 0);
                int dstY = out_y0 - ((tj.y0 > 0) ? Ov : 0);
                int dstX2 = out_x0 + out_tile_w + ((tj.x0 + tj.w < inWidth) ? Ov : 0);
                int dstY2 = out_y0 + out_tile_h + ((tj.y0 + tj.h < inHeight) ? Ov : 0);
                if (dstX < 0) dstX = 0;
                if (dstY < 0) dstY = 0;
                if (dstX2 > outWidth) dstX2 = outWidth;
                if (dstY2 > outHeight) dstY2 = outHeight;
                // 期望源矩形(outputTile 坐标)。中段 tile 几何上恰好供满 tilesize*scale,
                // 首/末 tile 单侧不扩; 以下 clamp 仅作防御(不改变正常几何)。
                int reqSrcX0 = (int)out_tile_x0 - (out_x0 - dstX);
                int reqSrcY0 = (int)out_tile_y0 - (out_y0 - dstY);
                int srcX = std::max(0, reqSrcX0);
                int srcY = std::max(0, reqSrcY0);
                int srcX2 = std::min((int)(tj.inW * scale), reqSrcX0 + (dstX2 - dstX));
                int srcY2 = std::min((int)(tj.inH * scale), reqSrcY0 + (dstY2 - dstY));
                if (srcX2 <= srcX || srcY2 <= srcY) {
                    // 兜底: 无源可写, 直接硬拼接
                    croppedTile.copyTo(outimage(cv::Rect(out_x0, out_y0, croppedTile.cols, croppedTile.rows)));
                }
                else {
                    int wW = srcX2 - srcX, wH = srcY2 - srcY;
                    int covDstX = dstX + (srcX - reqSrcX0);
                    int covDstY = dstY + (srcY - reqSrcY0);
                    cv::Mat tileSrc = outputTile(cv::Rect(srcX, srcY, wW, wH));
                    cv::Mat dstAcc = accum(cv::Rect(covDstX, covDstY, wW, wH));
                    cv::Mat dstWm = weightMap(cv::Rect(covDstX, covDstY, wW, wH));
                    // 斜坡锚点(全局输出坐标): 左斜坡区间 [v0-Ov, v0+Ov), 右斜坡区间 [v1-Ov, v1+Ov)。
                    // Ov=0(-P 0)时斜坡退化, 权重恒 1, 等价硬拼。
                    const float v0x = (float)out_x0, v1x = (float)(out_x0 + out_tile_w);
                    const float v0y = (float)out_y0, v1y = (float)(out_y0 + out_tile_h);
                    const float ramp = 2.0f * (float)Ov;
                    // 预计算列权重 wx[xx](行内不变), 内层循环消除乘除与边界钳制
                    if ((int)wxCache.size() < wW)
                        wxCache.resize(wW);
                    for (int xx = 0; xx < wW; xx++) {
                        float wx = 1.0f;
                        if (ramp > 0) {
                            if (tj.x0 > 0)
                                wx = std::min(wx, ((covDstX + xx) - (v0x - Ov)) / ramp);
                            if (tj.x0 + tj.w < inWidth)
                                wx = std::min(wx, ((v1x + Ov) - (covDstX + xx)) / ramp);
                            if (wx < 0) wx = 0; else if (wx > 1) wx = 1;
                        }
                        wxCache[xx] = wx;
                    }
                    // 行指针遍历, 消除 at<> 的每像素边界检查/除法开销
                    const uchar *srcRow = tileSrc.ptr<uchar>(0);
                    float *accRow = dstAcc.ptr<float>(0);
                    float *wmRow = dstWm.ptr<float>(0);
                    const size_t srcStep = tileSrc.step[0];
                    const size_t accStep = dstAcc.step[0];
                    const size_t wmStep = dstWm.step[0];
                    for (int yy = 0; yy < wH; yy++)
                    {
                        float wy = 1.0f;
                        if (ramp > 0) {
                            if (tj.y0 > 0)
                                wy = std::min(wy, ((covDstY + yy) - (v0y - Ov)) / ramp);
                            if (tj.y0 + tj.h < inHeight)
                                wy = std::min(wy, ((v1y + Ov) - (covDstY + yy)) / ramp);
                            if (wy < 0) wy = 0; else if (wy > 1) wy = 1;
                        }
                        const cv::Vec3b *s = (const cv::Vec3b *)(srcRow + yy * srcStep);
                        cv::Vec3f *a = (cv::Vec3f *)((uchar *)accRow + yy * accStep);
                        float *wm = (float *)((uchar *)wmRow + yy * wmStep);
                        for (int xx = 0; xx < wW; xx++)
                        {
                            const float w = wxCache[xx] * wy;
                            a[xx][0] += (float)s[xx][0] * w;
                            a[xx][1] += (float)s[xx][1] * w;
                            a[xx][2] += (float)s[xx][2] * w;
                            wm[xx] += w;
                        }
                    }
                }
            }
#ifdef MNN_LOAD_PROFILE
            prof_post += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
#endif


            high_resolution_clock::time_point end = high_resolution_clock::now();
            double time_span_print_progress = duration_cast<duration<double>>(
                end - time_print_progress).count();
            // 进度回调（JNI 桥接使用）：每个 tile 完成后上报 (已完成含跳过, 总数, 当前tile有效宽, 当前tile有效高)；
            // 返回 false 表示请求取消，提前退出整个处理
            if (!invokeProgressCallback(static_cast<int>(doneCnt), static_cast<int>(bestRects.size()), tj.w, tj.h))
            {
                fprintf(stderr, "progress callback cancel requested\n");
                // 取消同样按失败处理: 部分像素尚未写入(含 blend 权重不完整), 不能当成功落盘
                runFailed_ = true;
                cancelFlag_ = true;   // worker 感知后丢弃在途任务, PfGuard 负责 join
                pfCv.notify_all();
                return -1;
            }
            if (time_span_print_progress > 0.5 || doneCnt == (uint)bestRects.size()) {
                double progress = (double)doneCnt / ((double)bestRects.size());
                // progress2 用于计算剩余时间，由于跳过的tile不会运行这段函数，因此不会出现分母为0或者分子为0的情况
                double progress2 = (doneCnt - skiped_tile) / (double)(bestRects.size() - skiped_tile);
                double time_span = duration_cast<duration<double>>(end - begin).count();
#ifdef __ANDROID__
                fprintf(stderr, "%5.2f%%\t[%5.2fs /%5.2f ETA]\n", progress * 100, time_span,
                    time_span / progress2 - time_span);
#else
                fprintf(stderr, " %5.2f%%\t[%5.2fs /%5.2f ETA]   \r", progress * 100, time_span,
                    time_span / progress2 - time_span);
                fflush(stderr);
#endif

                time_print_progress = end;
            }

            // 流水线收敛: 等待下一 tile 的预取完成(其 convert 已与本次推理+后处理重叠)
            if (pipeHere) {
                waitPfIdle();
                if (runFailed_.load()) {
                    cancelFlag_ = true;
                    pfCv.notify_all();
                    return -1;
                }
            }
            filled = pipeHere;
            // 仅流水线模式交换双 tensor; -l 0 时 nxt 为 nullptr, 交换会让 cur 变空
            if (usePipe)
                std::swap(cur, nxt);
            doneCnt++;
            sessInf++;
            // 周期性刷新已移除: 探针余量(-A, 默认扣一档)保证 tile 远离临界,
            // 设备实测(256/384/512-tile、x2/x4、最大模型)无刷新全部干净,
            // 周期重建只是纯开销。首 tile 前刷新保留(固定首窗包络, 防偏色)。

        }
        return 0;   // 0=本组全部 tile 成功; 调用方据此 break 并把失败传播到 process() 返回值
    };
    // 任一形状组失败即中止: 之前丢弃 runGroup 返回值, 失败后仍跑完剩余组,
    // 而 process() 末尾无条件 return 0 -> 未初始化像素的半成品被当成功写盘(main.cpp 不会
    // release outimage)。这里显式传播失败并提前返回, 让 main.cpp 走 "invalid result" 跳过写盘。
    bool anyGroupFailed = false;
    if (ascShapeOrder) {
        for (auto &kv : groups)
            if (runGroup(kv) != 0) { anyGroupFailed = true; break; }
    } else {
        for (auto it = groups.rbegin(); it != groups.rend(); ++it)
            if (runGroup(*it) != 0) { anyGroupFailed = true; break; }
    }
    if (anyGroupFailed || runFailed_)
        return -1;

    // 本次处理的显存占用(GPU 后端才有效)。GUI 解析这一行显示"显存峰值", 不再用自身 PSS 差值。
    if (memPeakMB > 0.f)
        fprintf(stderr, "[memory] gpu live %.1fMB peak %.1fMB\n", (double)memLiveMB, (double)memPeakMB);

#ifndef __ANDROID__
    fprintf(stderr, "                                        \r");
#endif // !__ANDROID__

    // 重叠区加权归一化: 各像素加权累积除以总权重, 消除 tile 边界伪影;
    // 权重为 0 的区域(极端兜底硬拼接)保留 outimage 原值。
    // 全程浮点处理: 归一化 → 浮点钳制到 [0,255] → 四舍五入转 uchar。
    // 避免 (uchar)(int) 整数转换的溢出/舍入误差(白像素 B 通道溢出为 0 → 偏黄/噪点)。
    // 注意: Gray2YUV/Gray2YCbCr 分支随后会整体重写 outimage, 不受影响。
    if (doBlend) {
        for (int yy = 0; yy < outHeight; yy++)
        {
            for (int xx = 0; xx < outWidth; xx++)
            {
                float w = weightMap.at<float>(yy, xx);
                // 阈值只用于"有没有覆盖"这一判断: 旧值 0.5 假定互补斜坡总和恒 >0.5,
                // 该不变量在 -P 48..64(CLI 允许, GUI 不产生)时会破(实测最小 0.405),
                // 未覆盖像素会保留 outimage 的未初始化堆内容(彩色噪块)。
                if (w > 1e-6f)
                {
                    cv::Vec3f a = accum.at<cv::Vec3f>(yy, xx);
                    cv::Vec3b& o = outimage.at<cv::Vec3b>(yy, xx);
                    float v0 = std::max(0.0f, std::min(255.0f, a[0] / w));
                    float v1 = std::max(0.0f, std::min(255.0f, a[1] / w));
                    float v2 = std::max(0.0f, std::min(255.0f, a[2] / w));
                    o[0] = static_cast<uchar>(v0 + 0.5f);
                    o[1] = static_cast<uchar>(v1 + 0.5f);
                    o[2] = static_cast<uchar>(v2 + 0.5f);
                }
            }
        }
    }


    if (color == Gray2YUV || color == Gray2YCbCr) {
        // 灰度模型只超分亮度: 保留 outimage 里的模型亮度, 只用**输入图放大**的色度替换
        // 通道 2/3。旧实现把整幅 outimage 换成"输入图三次放大"(模型输出被整体丢弃),
        // 等于白跑一次超分, 且退出码 0、进度正常, 只有和三次放大基线逐像素比对才看得出。
        const int conv = (color == Gray2YUV) ? cv::COLOR_BGR2YUV : cv::COLOR_BGR2YCrCb;
        const int convBack = (color == Gray2YUV) ? cv::COLOR_YUV2BGR : cv::COLOR_YCrCb2BGR;
        // 4 通道(outimage 与输入同带 alpha)时只处理 BGR 三通道再并回 alpha,
        // 否则 cvtColor(BGRA2YCrCb) 直接抛异常。
        cv::Mat bgrPart = outimage, alphaPart;
        if (outimage.channels() == 4) {
            cv::cvtColor(outimage, bgrPart, cv::COLOR_BGRA2BGR);
            cv::extractChannel(outimage, alphaPart, 3);
        }
        cv::Mat chromaIn, chromaUp, outYcc;
        cv::Mat in3 = inimage;
        if (inimage.channels() == 4) cv::cvtColor(inimage, in3, cv::COLOR_BGRA2BGR);
        cv::cvtColor(in3, chromaIn, conv);
        cv::resize(chromaIn, chromaUp, cv::Size(in3.cols * scale, in3.rows * scale),
            0, 0, cv::INTER_CUBIC);
        cv::cvtColor(bgrPart, outYcc, conv);
        // 只搬 Cb/Cr: chromaUp 的 1,2 → outYcc 的 1,2(0 号平面 = 模型亮度, 保持不动)
        int fromTo[] = {1, 1, 2, 2};
        cv::Mat src[] = {chromaUp};
        cv::Mat dst[] = {outYcc};
        cv::mixChannels(src, 1, dst, 1, fromTo, 2);
        cv::cvtColor(outYcc, bgrPart, convBack);
        if (!alphaPart.empty()) {
            cv::Mat merged;
            cv::merge(std::vector<cv::Mat>{bgrPart, alphaPart}, merged);
            outimage = merged;
        } else {
            outimage = bgrPart;
        }
    }


#ifdef MNN_LOAD_PROFILE
    fprintf(stderr, "[profile] load=%.3fs infer=%.3fs gpu=%.3fs post=%.3fs resize=%.3fs (infer tiles=%u, shapes=%u)\n",
            prof_load, prof_infer, prof_gpu, prof_post, prof_resize, totalInfer, shapeCount);
    // 每形状单块墙钟: 代价模型的自变量, 也是"同形状不同耗时"的唯一可见证据。
    // 括号里是代价模型本次实际用的值(缓存里的历史最优); 两者差距 = 设备状态偏离最优的快照。
    for (const auto &kv : shapeCost) {
        const double measuredMs = kv.second.second * 1000.0 / (double)kv.second.first;
        auto mi = rungInferMs_.find(kv.first);
        if (mi != rungInferMs_.end() && mi->second > 0.0)
            fprintf(stderr, "[shapecost] %d: %lld tiles, %.0fms/tile (model %.0fms)\n",
                    kv.first, kv.second.first, measuredMs, mi->second);
        else
            fprintf(stderr, "[shapecost] %d: %lld tiles, %.0fms/tile (no model cost)\n",
                    kv.first, kv.second.first, measuredMs);
    }
#endif

    // 把 GPU 调优结果写回 cache 文件: WIDE 调优在首次 resizeSession/推理时才真正执行,
    // load() 内的 updateCacheFile 调用发生在调优之前, 此时写入不含调优数据;
    // 推理结束后再写一次, 后续运行才能复用调优结果(秒开)。
    if (cachemodel && interpreter && session && !runFailed_) {
        MNN::ErrorCode cacheRet = interpreter->updateCacheFile(session);
        if (cacheRet != MNN::NO_ERROR)
            fprintf(stderr, "[warn] updateCacheFile failed: %s\n", mnn_error_name(cacheRet));
        // 调优状态标记: 本次实际发生过算子调优(tuningReported_)才写 <model>.mnn.tuned。
        // .cache 文件在调优/未调优时都会生成(几何/权重缓存), GUI 无法仅凭 cache 判断
        // 是否已调优; .tuned 标记文件显式区分两种状态(未调优运行/缓存命中二次运行不写)。
        // 门控只能做到"本次运行未检测到失败"。
        // 无法判定"调优是否跑满": MNN 侧只上报已完成 session 数(sessions, 单调累加, 跨 resize
        // 轮次不重置)与运行时累计实测候选数, 不报 session 总数 —— 想先验得知总数只能先跑一遍
        // 不调优的 resize 去数键, 代价与回归风险都不值得(见 1.14.3 之后的调优进度重构)。
        // 故 .tuned 标记只表示"本次运行确实发生过调优且未失败", 不代表调优覆盖了全部形状。
        bool tuningReported;
        {
            std::lock_guard<std::mutex> lock(tuneProgressMutex_);
            tuningReported = tuningReported_;
        }
        if (tuningReported && !modelpath_.empty()) {
            // .tuned 标记与 cache 同样按后端分文件: 调优结果绑定后端,
            // OpenCL 调优完成不代表 Vulkan 可复用(GUI 按当前后端设置查对应标记)。
            std::string tunedPath = modelpath_ + ".tuned" + gpuBackendTag(backend_type);
            FILE* tf = fopen(tunedPath.c_str(), "w");
            if (tf) {
                fprintf(tf, "tuned\n");
                fclose(tf);
            } else {
                fprintf(stderr, "write tuned marker failed: %s\n", tunedPath.c_str());
            }
        }
    }

    // ---- 用真实负载刷新缓存里的每档"单块耗时"(配合缓存的动态切块) ----
    // 形状选择依赖每档单块墙钟, 而它随设备状态(热/GPU 频率)漂移最高 ~1.7 倍, 缓存的旧值可能
    // 已经误导选择。生产运行本身就是一次高质量测量(同一形状、真实负载、块数远多于探测的
    // 单块), 故把它回写缓存: 下次运行的选择自动贴近当前设备状态, 无需重探。
    // 只采纳"单一形状且块数足够"的测量: 块数少时首块 JIT 占比过大, 多形状时无法归因。
    //
    // 更新规则 = **只取最优值(单调取小, 永不上调)**:
    //   单块耗时在设备状态之间跳变(实测同一配置两次运行相差 47%: 26.0s vs 38.1s; 同一 shape
    //   的单块墙钟在 674ms / 1155ms 两态之间跳)。若允许上调, 一次慢状态测量就会抬高代价模型,
    //   把形状选择**下调**到更小的档 —— 实测发生过: 一次坏测量写入 256:1306 后, 后续所有运行
    //   都改选 128, 而且要连续多次快状态运行才爬得回来。取 min 则选择只会向更优档移动, 单次
    //   坏测量只能被忽略(旧的 ±25% 限幅只是把这条中毒路径放慢, 并未消除)。
    //   附带好处: 首跑 JIT 造成的偏大值自然被丢弃, 收敛到暖机稳态代价(探针 infer 含一次性
    //   初始化, 对小形状可高估一倍, 实测小模型 shape128 探针 66ms vs 生产 31ms)。
    // 已知代价: 缓存记录的是"历来最快"而非"当下"。设备若**长期**变慢, 选择会偏向大档
    //   (实测慢状态 1024²: 256=30.4s vs 128=26.0s, 约 17% 损失), 此时删掉 <model>.tile<tag>
    //   重新探测才会刷新。取舍: 宁可少赚, 也不要被一次坏测量锁死在错档。
    // 死区 2%: 改进幅度小于此值不更新(同状态逐档重复性实测 ±0.5%), 避免缓存文件被噪声反复改写。
    if (autoTile && !runFailed_ && !modelpath_.empty() && !shapeCost.empty()) {
        bool refreshed = false;
        for (const auto &kv : shapeCost) {
            const int shape = kv.first;
            const long long tiles = kv.second.first;
            if (tiles < 8) continue;                    // 块数太少: JIT/启动噪声占比过大
            if (shape < 64 || shape % 64 != 0) continue; // 只认 rung 形状
            double perTileMs = kv.second.second * 1000.0 / (double)tiles;
            if (!(perTileMs > 0.0)) continue;
            auto it = rungInferMs_.find(shape);
            const double oldMs = (it != rungInferMs_.end()) ? it->second : -1.0;
            if (oldMs > 0.0 && perTileMs >= oldMs * 0.98) {
                // 未优于已记录的最优值 2% 以上: 保留最优值, 本次测量仅作诊断(慢状态证据)
                if (perTileMs > oldMs * 1.05)
                    fprintf(stderr, "shape cost: %d %.0fms/tile measured, keep %.0fms best (%.2fx, slower)\n",
                            shape, perTileMs, oldMs, perTileMs / oldMs);
                continue;
            }
            rungInferMs_[shape] = perTileMs;
            refreshed = true;
            if (oldMs > 0.0)
                fprintf(stderr, "shape cost: %d %.0fms -> %.0fms/tile (%lld tiles, new best)\n",
                        shape, oldMs, perTileMs, tiles);
            else
                fprintf(stderr, "shape cost: %d %.0fms/tile (%lld tiles, new)\n",
                        shape, perTileMs, tiles);
        }
        if (refreshed)
            writeTileCache(modelpath_);
    }

    processSucceeded = true;
    if (!memoryProfileAttempted_ && memoryProfileEligible_ && !runFailed_ && !modelpath_.empty()) {
        // Consume the one calibration opportunity even if this image did not fill the
        // configured tile: MEMORY_PEAK cannot be reset, so a later image would inherit it.
        memoryProfileAttempted_ = true;
        writeMemoryEstimateProfile(modelpath_, effectiveBackendType_, static_cast<int>(tilesize),
                                   maxObservedTileEdge, sessionMemoryMB_, memPeakMB,
                                   hostTensorBytes, tileOutputBytes);
    }

    return 0;
}

#include "mnnsr.h"
#include "utils.hpp"
#include <thread>

#include "MNN/ErrorCode.hpp"


#include <opencv2/opencv.hpp>
#include <vector>
/**
 * @brief Detects and removes mosaic censorship from an image.
 *
 * @param inimage Input image (BGR or BGRA).
 * @param outimage Output image with mosaic removed (same format as input).
 * @return 0 on success, -1 on failure or if no mosaic was detected.
 */
int MNNSR::decensor(const cv::Mat &inimage, cv::Mat &outimage, const bool det_box) {

    if (decensor_mode > 0) {
        outimage = dcp->decensor(inimage, inimage, false);
        // DCP 是独立的推理通道: 它失败时不会往外抛, 只会返回空 Mat。旧代码无条件 return 0,
        // 于是失败被当成成功, 直到 save 线程才以 "invalid result" 报出来(错误归因错位)。
        if (outimage.empty()) {
            fprintf(stderr, "[err] decensor: DCP produced no output\n");
            return -1;
        }
        return 0;
    }


    if (inimage.empty()) {
        fprintf(stderr, "decensor error: Input image is empty.\n");
        return -1;
    }

    // --- Constants (matching detectMosaicResolution logic) ---
    // Kept original names where possible, added comments based on detectMosaicResolution
    const int GBlur = 5;         // Gaussian blur kernel size (must be odd)
    const int CannyTr1 = 8;      // Canny lower threshold
    const int CannyTr2 = 30;     // Canny upper threshold
    const int LowRange = 2;      // Minimum mosaic block size to check
    const int HighRange = 32;    // Maximum mosaic block size to check
    const float DetectionTr = 0.29f; // Threshold for template matching correlation (kept float)

    // Validate Gaussian blur kernel size (from detectMosaicResolution)
    if (GBlur % 2 == 0 || GBlur <= 0) {
        fprintf(stderr,
                "decensor error: GBlur_kernel_size must be a positive odd number. Got %d.\n",
                GBlur);
        // Can't proceed with invalid blur kernel, but detection might still work somewhat without it.
        // Let's just warn for now, as the Canny step might still provide useful input.
        // If we wanted strict failure on bad constants, we would return -1 here.
    }

    // --- 1. Preprocessing for Detection ---
    cv::Mat img_detection_input; // Will be CV_8U after processing
    int original_channels = inimage.channels();

    // Convert input to BGR (or keep BGR if already) for color space conversions
    cv::Mat img_bgr;
    if (original_channels == 4) {
        cv::cvtColor(inimage, img_bgr, cv::COLOR_BGRA2BGR);
    } else if (original_channels == 3) {
        img_bgr = inimage.clone(); // Assuming BGR input
    } else {
        fprintf(stderr,
                "decensor error: Unsupported number of channels (%d). Input must be 3 (BGR) or 4 (BGRA).\n",
                original_channels);
        return -1;
    }

    // Convert to grayscale
    cv::Mat img_gray;
    cv::cvtColor(img_bgr, img_gray, cv::COLOR_BGR2GRAY);

    // Canny edge detection
    cv::Canny(img_gray, img_detection_input, CannyTr1, CannyTr2);

    // Invert edges: non-edges become bright (255), edges become dark (0)
    img_detection_input = 255 - img_detection_input; // In-place inversion

    // Gaussian Blur (on the inverted edges)
    cv::GaussianBlur(img_detection_input, img_detection_input, cv::Size(GBlur, GBlur), 0);

    // --- 2. Pattern Generation and Matching ---

    // Pattern vector size: HighRange + 2. Indices 0 to HighRange+1.
    // We only generate patterns for masksize from LowRange+2 up to HighRange+2.
    // Index for masksize M is M - 2. Relevant indices are [LowRange, HighRange].
    std::vector<cv::Mat> patterns(HighRange + 2);

    // Loop through potential mask sizes, matching detectMosaicResolution's loop range
    // Note: Loop is reversed compared to original decensor, matching detectMosaicResolution
    fprintf(stderr, "decensor: Generating patterns for mask sizes from %d down to %d...\n",
            HighRange + 2, LowRange + 2);
    for (int masksize = HighRange + 2; masksize >= LowRange + 2; --masksize) {
        int pattern_idx = masksize - 2; // Index in patterns vector [LowRange, HighRange]

        // Pattern size calculation from detectMosaicResolution: 2*masksize + 3
        int pattern_size = 2 * masksize + 3;

        // Check if pattern size is larger than the image. If so, it cannot be matched.
        if (pattern_size > img_detection_input.cols || pattern_size > img_detection_input.rows) {
            fprintf(stderr,
                    "decensor warning: Pattern size %d for masksize %d exceeds image dimensions (%dx%d). Skipping pattern creation and matching.\n",
                    pattern_size, masksize, img_detection_input.cols, img_detection_input.rows);
            // patterns[pattern_idx] will remain empty, which is handled below.
            continue;
        }

        // Create CV_8U pattern (Grayscale), matching the type of img_detection_input
        cv::Mat pattern = cv::Mat(pattern_size, pattern_size, CV_8U,
                                  cv::Scalar(255)); // White background

        // Draw black lines (0) with thickness 1, starting at index 2, stepping by masksize - 1
        // This directly implements the drawing logic from detectMosaicResolution
        for (int i = 2; i < pattern_size; i += masksize - 1) {
            cv::line(pattern, cv::Point(i, 0), cv::Point(i, pattern_size - 1), cv::Scalar(0),
                     1); // Vertical line
        }
        for (int j = 2; j < pattern_size; j += masksize - 1) {
            cv::line(pattern, cv::Point(0, j), cv::Point(pattern_size - 1, j), cv::Scalar(0),
                     1); // Horizontal line
        }
        patterns[pattern_idx] = pattern; // Store the created pattern (CV_8U)
    }
    fprintf(stderr, "decensor: Pattern generation complete.\n");


    // Mask to mark detected mosaic regions (CV_8U, 255 = mosaic, 0 = non-mosaic)
    // This mask will be used later to blend the processed region back.
    cv::Mat card_mask = cv::Mat::zeros(inimage.size(), CV_8U);

    // resolutions vector stores the count of matches for each potential masksize.
    // Size HighRange+3 (indices 0 to HighRange+2) initialized to 0.
    // Count for masksize M is stored at index M - 1. Relevant indices [LowRange+1, HighRange+1].
    // This matches the indexing structure used in detectMosaicResolution's analysis section.
    std::vector<int> resolutions(HighRange + 3, 0);

    fprintf(stderr, "decensor: Starting template matching...\n");

    // Loop through potential mask sizes again (matching pattern loop range)
    for (int masksize = HighRange + 2; masksize >= LowRange + 2; --masksize) {
        int pattern_idx = masksize - 2;      // Index in patterns vector [LowRange, HighRange]
        int resolution_idx =
                masksize - 1;   // Index in resolutions vector [LowRange+1, HighRange+1]

        // Ensure indices are within bounds (defensive check)
        if (pattern_idx < 0 || pattern_idx >= patterns.size() ||
            resolution_idx < 0 || resolution_idx >= resolutions.size()) {
            // Should not happen with correct constants and logic, but check anyway
            fprintf(stderr,
                    "decensor Error: Index calculation out of bounds during matching. pattern_idx=%d, resolution_idx=%d. Skipping masksize %d.\n",
                    pattern_idx, resolution_idx, masksize);
            continue;
        }

        // Skip if pattern was not created (e.g., too large for image)
        if (patterns[pattern_idx].empty()) {
            continue;
        }

        cv::Mat templateImg = patterns[pattern_idx]; // Already CV_8U

        int w = templateImg.cols;
        int h = templateImg.rows;

        // Ensure template is smaller than or equal to the image dimensions (redundant with pattern creation check, but safe)
        if (w > img_detection_input.cols || h > img_detection_input.rows) {
            // Should not happen if patterns[pattern_idx].empty() check works, but safe
            continue;
        }

        cv::Mat img_detection_result; // Result of matchTemplate (CV_32F)
        // Match the processed image (inverted, blurred edges) against the pattern (dark lines on white)
        cv::matchTemplate(img_detection_input, templateImg, img_detection_result,
                          cv::TM_CCOEFF_NORMED);

        // Threshold the result to find locations above the detection threshold
        cv::Mat detection_locations_mask; // CV_8U, 255 for matches, 0 otherwise
        cv::threshold(img_detection_result, detection_locations_mask, DetectionTr, 255,
                      cv::THRESH_BINARY);

        // Find all points that are above the threshold
        std::vector<cv::Point> points;
        cv::findNonZero(detection_locations_mask, points);

        int rects = points.size(); // Count of good matches for this masksize
        resolutions[resolution_idx] = rects; // Store count at index masksize - 1

        // Draw detected rectangles onto the card_mask (for visualization/masking later)
        // Draw white filled rectangles (255) on the CV_8U mask
        for (const auto &pt: points) {
            // Check bounds before drawing rectangle
            if (pt.x >= 0 && pt.y >= 0 && pt.x + w <= card_mask.cols &&
                pt.y + h <= card_mask.rows) {
                cv::rectangle(card_mask, pt, cv::Point(pt.x + w, pt.y + h), cv::Scalar(255),
                              -1); // Draw filled white rectangle
            } else {
                fprintf(stderr,
                        "decensor warning: Drawing rectangle out of bounds at (%d, %d) with size (%d, %d) for masksize %d. Skipping draw.\n",
                        pt.x, pt.y, w, h, masksize);
            }
        }
    }
    fprintf(stderr, "decensor: Template matching complete.\n");


    // --- 3. Calculating Dominant Mosaic Resolution ---

    // Check if any mosaic region was detected based on the populated resolutions vector
    // We check indices [LowRange + 1, HighRange + 1] which are where counts are stored.
    bool mosaic_detected_any_size = false;
    for (int i = LowRange + 1; i <= HighRange + 1; ++i) {
        if (i < resolutions.size() && resolutions[i] > 0) {
            mosaic_detected_any_size = true;
            break;
        }
    }

    if (!mosaic_detected_any_size) {
        // Also check the card_mask just in case findNonZero missed something, though unlikely
        if (cv::countNonZero(card_mask) == 0) {
            fprintf(stderr, "decensor: No mosaic regions detected. Copying input to output.\n");
            inimage.copyTo(outimage);
            // 1 = 「未检测到马赛克」且 outimage 已是输入副本 —— 这是**正常结果**, 必须与
            // 真错误区分: 旧代码这里也返回 -1(与空图/不支持通道同值), 调用方无法判断
            // 该保存还是该丢弃, 只能一律保存。
            return 1;
        }
        // If mask has non-zero but resolutions don't, something unexpected happened.
        // Proceed anyway, maybe a very large pattern matched the whole image?
        fprintf(stderr,
                "decensor warning: card_mask has non-zero pixels, but no matches recorded in resolutions [LowRange+1, HighRange+1]. Proceeding with default resolution.\n");
    }

    fprintf(stderr, "decensor: Calculating resolution...\n");
    // Debugging: Print populated resolutions vector segment
    fprintf(stderr, "decensor: Resolutions counts (indices %d to %d): [", LowRange + 1,
            HighRange + 1);
    for (int i = LowRange + 1; i <= HighRange + 1; ++i) {
        if (i < resolutions.size()) { // Safety check
            fprintf(stderr, "%d%s", resolutions[i], i == HighRange + 1 ? "" : ", ");
        }
    }
    fprintf(stderr, "]\n");


    // Find local minima indices to define groups.
    // Matching detectMosaicResolution: find indices i where resolutions[i] < resolutions[i-1] AND resolutions[i] <= resolutions[i+1]
    // Loop range for finding minima is indices [1, resolutions.size() - 2], which is [1, HighRange + 1].
    // Add LowRange (index 2) and HighRange+2 (index HighRange+2) as boundary extrema.
    std::set<int> extrema_indices_set; // Use set to handle duplicates and keep sorted

    // Add boundary extrema as in detectMosaicResolution's final extrema list
    extrema_indices_set.insert(LowRange); // Index 2
    extrema_indices_set.insert(HighRange + 2); // Index HighRange + 2

    // Find true local minima within indices [1, HighRange + 1]
    for (int i = 1; i <= HighRange + 1; ++i) {
        // Ensure indices i-1, i, i+1 are valid
        if (i > 0 && i < resolutions.size() - 1) {
            // Strict less than left, less than or equal to right (matching detectMosaicResolution)
            if (resolutions[i] < resolutions[i - 1] && resolutions[i] <= resolutions[i + 1]) {
                extrema_indices_set.insert(i);
            }
        }
    }

    // Convert set to vector for easier indexing of groups
    std::vector<int> extrema_indices(extrema_indices_set.begin(), extrema_indices_set.end());

    // Debugging: Print final extrema indices
    fprintf(stderr, "decensor: Final Extrema indices defining groups: [");
    for (size_t i = 0; i < extrema_indices.size(); ++i) {
        fprintf(stderr, "%d%s", extrema_indices[i], i == extrema_indices.size() - 1 ? "" : ", ");
    }
    fprintf(stderr, "]\n");


    // Find the "biggest extrema group"
    int MosaicResolutionOfImage = HighRange + 1; // Default value
    int best_group_sum_score = -1; // Stores sum + int(sum*0.05)
    int best_group_max_val_score = -1; // Stores max_val + int(max_val*0.15)
    int best_original_index_of_max = -1; // The index in `resolutions` where the max count of the best group was found

    if (extrema_indices.size() < 2) {
        fprintf(stderr,
                "decensor: Not enough extrema points (%zu) to form groups. Cannot calculate resolution reliably. Using default HighRange + 1 (%d).\n",
                extrema_indices.size(), HighRange + 1);
        // Keep default resolution HighRange + 1
    } else {
        // Iterate through pairs of extrema indices to define groups [start_res_idx, end_res_idx] inclusive
        for (size_t i = 0; i < extrema_indices.size() - 1; ++i) {
            int group_start_res_index = extrema_indices[i];
            int group_end_res_index = extrema_indices[i + 1]; // Inclusive range [start, end]

            // Check bounds for group indices
            if (group_start_res_index < 0 || group_start_res_index >= (int) resolutions.size() ||
                group_end_res_index < 0 || group_end_res_index >= (int) resolutions.size() ||
                group_start_res_index > group_end_res_index) {
                fprintf(stderr,
                        "decensor ERROR: Invalid extrema group indices [%d, %d] for resolutions size %zu. Skipping group.\n",
                        group_start_res_index, group_end_res_index, resolutions.size());
                continue;
            }

            int current_group_sum = 0;
            int current_max_val_in_group = -1;
            int current_original_index_of_max_in_group = -1; // Index in `resolutions` for max of this group

            // Calculate sum and find max value + its original index within this group range
            for (int res_idx = group_start_res_index; res_idx <= group_end_res_index; ++res_idx) {
                current_group_sum += resolutions[res_idx];
                if (current_max_val_in_group == -1 ||
                    resolutions[res_idx] > current_max_val_in_group) {
                    current_max_val_in_group = resolutions[res_idx];
                    current_original_index_of_max_in_group = res_idx;
                } else if (resolutions[res_idx] == current_max_val_in_group) {
                    // Tie-breaker for max value within the group: prefer smaller index
                    if (current_original_index_of_max_in_group == -1 ||
                        res_idx < current_original_index_of_max_in_group) {
                        current_original_index_of_max_in_group = res_idx;
                    }
                }
            }

            // If the current group has no positive matches, skip it
            if (current_max_val_in_group <= 0) {
                // fprintf(stderr, "decensor: Skipping group [%d, %d] with no matches.\n", group_start_res_index, group_end_res_index);
                continue;
            }

            // Calculate scores based on Python's logic
            int current_sum_score = current_group_sum + static_cast<int>(current_group_sum * 0.05);
            int current_max_val_score =
                    current_max_val_in_group + static_cast<int>(current_max_val_in_group * 0.15);

            // Compare current group against the best found so far
            bool update_best = false;
            if (best_original_index_of_max == -1) { // First valid group
                update_best = true;
            } else {
                if (current_sum_score > best_group_sum_score) {
                    update_best = true;
                } else if (current_sum_score == best_group_sum_score) {
                    if (current_max_val_score > best_group_max_val_score) {
                        update_best = true;
                    } else if (current_max_val_score == best_group_max_val_score) {
                        // Tie-breaker: prefer group whose peak (max value) is at a smaller index
                        if (current_original_index_of_max_in_group < best_original_index_of_max) {
                            update_best = true;
                        }
                    }
                }
            }

            if (update_best) {
                best_group_sum_score = current_sum_score;
                best_group_max_val_score = current_max_val_score;
                best_original_index_of_max = current_original_index_of_max_in_group;
                // Debugging:
                // fprintf(stderr, "decensor: New best group found. Peak at res_idx %d (masksize %d). Sum Score %d, Max Score %d.\n",
                //         best_original_index_of_max, best_original_index_of_max + 1, best_group_sum_score, best_max_val_score);
            }
        } // End loop through extrema groups

        // Determine the final mosaic resolution from the best group's peak index
        if (best_original_index_of_max != -1) {
            // The index in `resolutions` corresponds to masksize = index + 1.
            // The index range for counts is [LowRange+1, HighRange+1].
            // So the masksize range is [LowRange+2, HighRange+2].
            MosaicResolutionOfImage = best_original_index_of_max + 1;

            // Python's final check: if MosaicResolutionOfImage == 0, set to HighRange+1.
            // Given our logic, it should be >= LowRange+2 if best_original_index_of_max != -1.
            // But keep check for safety/matching Python state.
            if (MosaicResolutionOfImage == 0) {
                fprintf(stderr,
                        "decensor: Calculated MosaicResolutionOfImage was unexpectedly 0. Setting to default HighRange + 1 (%d).\n",
                        HighRange + 1);
                MosaicResolutionOfImage = HighRange + 1;
            }

        } else {
            // No valid group found (e.g., no matches above threshold). Use default.
            fprintf(stderr,
                    "decensor: No clear best group found during resolution calculation. Using default HighRange + 1 (%d).\n",
                    HighRange + 1);
            // MosaicResolutionOfImage is already initialized to HighRange + 1
        }
    } // End if extrema_indices.size() >= 2


    {
        // 检测 cv::Mat card_mask 的每个连通的区域。如果区域的长、宽都小于 MosaicResolutionOfImage *1.5,则擦除这个区域。
        // 检测连通区域
        cv::Mat labels, stats, centroids;
        int num_labels = cv::connectedComponentsWithStats(card_mask, labels, stats, centroids, 8);
        int removed = 0;

        // 遍历所有连通区域（跳过背景0）
        for (int i = 1; i < num_labels; i++) {
            int width = stats.at<int>(i, cv::CC_STAT_WIDTH);
            int height = stats.at<int>(i, cv::CC_STAT_HEIGHT);

            // 如果区域尺寸小于阈值则擦除
            if (width < MosaicResolutionOfImage * 1.5 ||
                height < MosaicResolutionOfImage * 1.5) {
                cv::Mat region_mask = (labels == i);
                card_mask.setTo(0, region_mask); // 将该区域置为0
                removed++;
            }
        }

        if (removed > 0)
            fprintf(stderr, "decensor: Removed %d regions, total %d.\n", removed, num_labels);

    }

    // --- 4. ESRGAN Processing ---

    cv::Mat processed_region_esr; // Will hold the ESRGAN output resized to the target area size

    // Calculate downscale factor and number of SR loops
    int loops = std::round(std::log(MosaicResolutionOfImage) / std::log(scale));
    loops = std::max(1, loops); // Ensure at least one SR pass if mosaic is detected
    float total_model_upscale = std::pow(scale, loops);
    float pre_scale = total_model_upscale * 1.1 >= MosaicResolutionOfImage
                      ? 1.0f / MosaicResolutionOfImage
                      : sqrt(MosaicResolutionOfImage / total_model_upscale) /
                        MosaicResolutionOfImage;

    int Sx = static_cast<int>(inimage.cols * pre_scale);
    int Sy = static_cast<int>(inimage.rows * pre_scale);

    // Ensure Sx, Sy are at least 1
    Sx = std::max(1, Sx);
    Sy = std::max(1, Sy);


    fprintf(stderr, "decensor: Mosaic Resolution: %d, pre_scale=%.3f, loops=%d\n",
            MosaicResolutionOfImage, pre_scale, loops);

    cv::Mat shrinkedI;
    // Use INTER_AREA for downsampling, INTER_CUBIC for upsampling (later resize)
    cv::resize(inimage, shrinkedI, cv::Size(Sx, Sy), 0, 0, cv::INTER_AREA);

    cv::Mat esr_output_shrunken_scaled = shrinkedI; // Start the loop with the downscaled image
    cv::Mat out_mask;

    for (int i = 0; i < loops; i++) {
        cv::Mat current_esr_output(esr_output_shrunken_scaled.rows * scale,
                                   esr_output_shrunken_scaled.cols * scale,
                                   CV_8UC3);

        fprintf(stderr, "decensor: processing loop %d/%d, %d*%d -> %d*%d\n",
                i + 1, loops, esr_output_shrunken_scaled.rows, esr_output_shrunken_scaled.cols,
                current_esr_output.rows, current_esr_output.cols
        );
        if (process(esr_output_shrunken_scaled, current_esr_output, card_mask) != 0) {
            fprintf(stderr, "decensor error: MNNSR::process failed during SR loop %d.\n", i + 1);
            inimage.copyTo(outimage); // Fallback
            return -1;
        }

        cv::resize(inimage, esr_output_shrunken_scaled, current_esr_output.size(), 0, 0,
                   cv::INTER_AREA);
        cv::resize(card_mask, out_mask, current_esr_output.size(), 0, 0,
                   cv::INTER_NEAREST);
        current_esr_output.copyTo(esr_output_shrunken_scaled, out_mask);

//        current_esr_output.copyTo(esr_output_shrunken_scaled);
    }

    fprintf(stderr, "decensor: Combining processed image with original...\n");
    cv::resize(esr_output_shrunken_scaled, processed_region_esr, inimage.size(), 0, 0,
               cv::INTER_CUBIC);
    outimage = inimage.clone();
    processed_region_esr.copyTo(outimage, card_mask);

    if (det_box) {
        drawSemiTransparentMask(outimage, card_mask, 0.3f);
    }

    // Handle Alpha channel if original image had one
    if (original_channels == 4) {
        // Split the original BGRA image
        std::vector<cv::Mat> original_channels_split(4);
        cv::split(inimage, original_channels_split);
        cv::Mat alpha_channel = original_channels_split[3]; // The alpha channel

        // Convert the output BGR image to BGRA
        cv::cvtColor(outimage, outimage, cv::COLOR_BGR2BGRA);

        // Copy the original alpha channel to the output BGRA image's alpha channel
        std::vector<cv::Mat> output_channels_split(4);
        cv::split(outimage, output_channels_split);
        alpha_channel.copyTo(output_channels_split[3]);
        cv::merge(output_channels_split, outimage);
    }

    fprintf(stderr, "decensor: Processing complete.\n");
    return 0; // Success
}
