//
// Created by Yazii on 2025/3/16.
//
#include "mnnsr.h"
#include <thread>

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
#include <algorithm>
#include <vector>
#include <cstdio> // For fprintf
#include <dlfcn.h> // For dlopen (Vulkan 驱动可用性检测)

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
    pretreat_->setPadding(0);
}

MNNSR::~MNNSR() {
    if (decensor_mode > 0) {
        dcp->~DCP();
        return;
    }
    MNN::Tensor::destroy(input_tensor);
    MNN::Tensor::destroy(input_tensor2);
    MNN::Tensor::destroy(output_tensor);
    interpreter->releaseSession(session);
    interpreter->releaseModel();
    MNN::Interpreter::destroy(interpreter);
}

void MNNSR::setProgressCallback(std::function<bool(int, int, int, int)> cb) {
    progressCallback_ = std::move(cb);
}

void MNNSR::setInfoCallback(std::function<void(const std::string&)> cb) {
    infoCallback_ = std::move(cb);
}

// GPU 后端的 cache/tuned 文件后缀: MNN 的 cache 内容与后端绑定, OpenCL/Vulkan
// 交替写同一个 .cache 会在另一后端加载时崩溃, 因此按后端分文件。
// CPU/AUTO/其他返回空后缀, 保持历史 ".cache"/".tuned" 文件名兼容。
static std::string gpuBackendTag(MNNForwardType t) {
    if (t == MNN_FORWARD_OPENCL) return ".cl";
    if (t == MNN_FORWARD_VULKAN) return ".vk";
    return "";
}

#if _WIN32
#include <codecvt>
int MNNSR::load(const std::wstring& modelpath, bool cachemodel,const bool nchw)
#else

int MNNSR::load(const std::string &modelpath, bool cachemodel,const bool nchw)
#endif
{

    if (decensor_mode > 0) {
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
        config.numThread = tuneMode
                ? (MNN_GPU_MEMORY_IMAGE | MNN_GPU_TUNING_WIDE)
                : (MNN_GPU_MEMORY_IMAGE | MNN_GPU_TUNING_NONE);
    }

    fprintf(stderr, "set backend: %s, color type: %s, cpu: %d\n", get_backend_name(config.type).c_str(),
            colorTypeToStr(color), num_threads);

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
    // 缓存命中二次运行时无调优则不输出)与 TUNE_PROGRESS: done/total 机器进度行
    // (GUI 复用 PROGRESS 通道显示百分比, 覆盖式不刷屏)。
    MNN::setGpuTuneProgressCallback([this](int done, int total) {
        if (!tuningReported_) {
            tuningReported_ = true;
            fprintf(stderr, "TUNING|模型算子调优中(首次运行较慢, 进度见下)...\n");
        }
        fprintf(stderr, "TUNE_PROGRESS: %d/%d\n", done, total);
        if (progressCallback_) {
            progressCallback_(done, total, 0, 0);
        }
    });

    // 可能对某些硬件取得正确推理结果有帮助
    //interpreter->setSessionHint(Interpreter::GEOMETRY_COMPUTE_MASK, 0);

    session = interpreter->createSession(config);
    if (session == nullptr) {
        fprintf(stderr, "session null (后端创建会话失败)\n");
        return -1;   // 必须返回: 空 session 后续 resizeSession/推理会崩溃
    }

    interpreter_input = interpreter->getSessionInput(session, nullptr);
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
    interpreter_output = interpreter->getSessionOutput(session, nullptr);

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
    float flops = 0.0f;
    interpreter->getSessionInfo(session, MNN::Interpreter::FLOPS, &flops);
    MNNForwardType backendType[2];
    interpreter->getSessionInfo(session, MNN::Interpreter::BACKENDS, backendType);

    if (cachemodel)
        interpreter->updateCacheFile(session);

	auto duration = std::chrono::duration_cast<std::chrono::milliseconds>(
		std::chrono::high_resolution_clock::now() - start);
	fprintf(stderr, "load model %.3f s, session memory %sB, flops %s, "
		, static_cast<double>(duration.count()) / 1000
		, float2str(memoryUsage, 6).c_str()
		, float2str(flops, 6).c_str()
	);


    if (backendType[0] == MNN_FORWARD_CPU)
        fprintf(stderr, "backend: CPU, numThread=%d\n", config.numThread);
    else
        fprintf(stderr, "backend: %s, %s\n", get_backend_name(backendType[0]).c_str(),
                get_backend_name(backendType[1]).c_str());

    return 0;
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
        fprintf(stderr, "setInputSize: session input resized to %d x %d\n", n, n);
        return 0;
    } catch (const std::exception &e) {
        fprintf(stderr, "setInputSize: exception %s\n", e.what());
        return -1;
    }
}

cv::Mat MNNSR::TensorToCvMat(void) {
    interpreter_output->copyToHostTensor(output_tensor);
    int C = output_tensor->channel();
    int H = output_tensor->height();
    int W = output_tensor->width();
    float *data = output_tensor->host<float>();

    cv::Mat result;
    if (C == 1) {
        // 灰度模式直接处理
        cv::Mat gray = cv::Mat(H, W, CV_32FC1, data);
        gray.convertTo(gray, CV_8UC1, 255.0);
        cv::cvtColor(gray, result, cv::COLOR_GRAY2BGR);
        return result;
    } else {
        // 处理彩色图像
        std::vector<cv::Mat> channels;
        for (int i = 0; i < C; i++) {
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

            // 转换为目标颜色空间
            if (color == YCbCr) {
                cv::cvtColor(rgb, result, cv::COLOR_BGR2YCrCb);
            } else if (color == YUV) {
                cv::cvtColor(rgb, result, cv::COLOR_BGR2YUV);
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

    // 变长切块(最少块数):
    // 1) 单 tile 最大有效区 maxValid = tilesize - 2*prepadding;
    // 2) nx = ceil(inWidth/maxValid), ny = ceil(inHeight/maxValid) —— 块数理论下限;
    // 3) 各 tile 有效宽高按 inWidth/nx 均匀分配(±1 吸收余数), 输入 = 有效区 + prepadding 上下文,
    //    图像外侧缺上下文的边用 0 填充(与旧 copyMakeBorder(BORDER_CONSTANT) 语义一致),
    //    无固定 tilesize 的黑边浪费, 也不再需要 prepadding 重分配公式;
    // 4) 输入形状 = (有效宽+2p, 有效高+2p), 均匀分配下宽/高各最多 2 种取值 → 最多 4 种形状,
    //    按形状分桶连续推理, 仅形状切换时 resizeTensor/resizeSession(GPU 后端 resize 有重编译开销)。
    int p = prepadding;
    int maxValidW = tilesize - 2 * p;
    int maxValidH = tilesize - 2 * p;
    if (maxValidW < 32) maxValidW = 32;   // 防御: prepadding 过大时保底有效区
    if (maxValidH < 32) maxValidH = 32;

    uint nx = (uint)((inWidth + maxValidW - 1) / maxValidW);
    uint ny = (uint)((inHeight + maxValidH - 1) / maxValidH);
    if (nx < 1) nx = 1;
    if (ny < 1) ny = 1;

    std::vector<int> colW(nx), rowH(ny);
    for (;;) {   // 均匀分配; 守卫: 单块超 maxValid 则加块重排(理论上不触发)
        bool tooBig = false;
        colW.assign(nx, 0); rowH.assign(ny, 0);
        for (uint i = 0; i < nx; i++)
            colW[i] = inWidth / (int)nx + (i < (uint)(inWidth % (int)nx) ? 1 : 0);
        for (uint j = 0; j < ny; j++)
            rowH[j] = inHeight / (int)ny + (j < (uint)(inHeight % (int)ny) ? 1 : 0);
        if (*std::max_element(colW.begin(), colW.end()) > maxValidW) { nx++; tooBig = true; }
        if (*std::max_element(rowH.begin(), rowH.end()) > maxValidH) { ny++; tooBig = true; }
        if (!tooBig) break;
    }

    std::vector<int> colOffs(nx + 1, 0), rowOffs(ny + 1, 0);
    for (uint i = 0; i < nx; i++) colOffs[i + 1] = colOffs[i] + colW[i];
    for (uint j = 0; j < ny; j++) rowOffs[j + 1] = rowOffs[j] + rowH[j];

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
    for (uint yi = 0; yi < ny; yi++) {
        for (uint xi = 0; xi < nx; xi++) {
            TileJob tj;
            tj.xi = xi; tj.yi = yi;
            tj.x0 = colOffs[xi]; tj.y0 = rowOffs[yi];
            tj.w = colW[xi]; tj.h = rowH[yi];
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
            tj.inW = fixedShape ? (int)tilesize : tj.w + 2 * p;
            tj.inH = fixedShape ? (int)tilesize : tj.h + 2 * p;
            if (reflectPad && !fixedShape) {
                // 扩边图坐标: 图像外侧上下文也真实存在, 张量布局无零填充带
                tj.lpad = 0;
                tj.tpad = 0;
                tj.inX0 = tj.x0 + srcOff - p;
                tj.inY0 = tj.y0 + srcOff - p;
            } else {
                tj.lpad = std::max(0, p - tj.x0);
                tj.tpad = std::max(0, p - tj.y0);
                tj.inX0 = std::max(0, tj.x0 - p);
                tj.inY0 = std::max(0, tj.y0 - p);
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
        "process tiles: %u infer + %u skipped (grid %ux%u), maxTile: %d, prepadding: %d, input shapes: %zu%s\n",
        totalInfer, skiped_tile, nx, ny, tilesize, p, groups.size(),
        fixedShape ? " [fixed-shape]" : "");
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
        int roiW = std::min(S.cols, tj.x0 + srcOff + tj.w + p) - tj.inX0;
        int roiH = std::min(S.rows, tj.y0 + srcOff + tj.h + p) - tj.inY0;
        int rpad = tj.inW - tj.lpad - roiW;
        int bpad = tj.inH - tj.tpad - roiH;
        cv::Mat roi = S(cv::Rect(tj.inX0, tj.inY0, roiW, roiH));
        if (tj.lpad || tj.tpad || rpad || bpad) {
            // 图像外侧缺上下文时补零(未开启 -R 的旧行为);
            // 开启 -R 后此处不会触发(扩边图已提供全部上下文)
            cv::Mat padded;
            cv::copyMakeBorder(roi, padded, tj.tpad, bpad, tj.lpad, rpad,
                cv::BORDER_CONSTANT, cv::Scalar(0));
            ip->convert(padded.data, padded.cols, padded.rows, (int)padded.step[0], dst);
        } else {
            ip->convert(roi.data, roi.cols, roi.rows, (int)roi.step[0], dst);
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
        // 提前返回会导致主线程复用 worker 正在写的 tensor(竞态)
        pfDoneCv.wait(lk, [&] { return !pfBusy && !pfHasJob; });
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
    int curW = 0, curH = 0;
#ifdef MNN_LOAD_PROFILE
    double prof_resize = 0;
#endif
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
#ifdef MNN_LOAD_PROFILE
        prof_resize += duration_cast<duration<double>>(high_resolution_clock::now() - tp_resize).count();
#endif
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
        std::unique_lock<std::mutex> lk(pfMtx);
        pfDoneCv.wait(lk, [&] { return !pfBusy && !pfHasJob; });   // 上一任务必须已结束并被取走
        pfJob = tj;
        pfDst = dst;
        pfHasJob = true;
        lk.unlock();
        pfCv.notify_all();
    };

    uint doneCnt = skiped_tile;   // 已完成 tile 数(含 mask 跳过)
    for (auto &kv : groups) {
        const int gw = kv.first.first, gh = kv.first.second;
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
            if (!filled)
                convertTile(tj, cur);        // 首 tile/非流水线路径: 同步加载

#ifdef MNN_LOAD_PROFILE
            prof_load += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
            tp_stage = high_resolution_clock::now();
#endif

            interpreter_input->copyFromHostTensor(cur);

            interpreter->runSession(session);
#ifdef MNN_LOAD_PROFILE
            prof_infer += duration_cast<duration<double>>(high_resolution_clock::now() - tp_stage).count();
            tp_stage = high_resolution_clock::now();
#endif
            cv::Mat outputTile = TensorToCvMat();


            if (!scale_checked) {
                if(scale< 1e-5){
                    fprintf(stderr, "[err] Invalid scale value: %d\n", scale);
                    return -1;
				}

                // 变长切块: 期望输出尺寸随 tile 输入尺寸 (inW/inH) 变化
                if (outputTile.cols != tj.inW * scale || outputTile.rows != tj.inH * scale) {
                    float actual_model_scale = static_cast<float>(outputTile.cols) / static_cast<float>(tj.inW);
                    if (actual_model_scale > 1e-5) { // Avoid division by zero or invalid scale
                        this->interp_scale = static_cast<float>(scale) / actual_model_scale;
                        fprintf(stderr,
                            "\n[warn] Model scale: x%.2f, Target scale: x%d, Apply interp scale x%.2f\n",
                            actual_model_scale, scale, this->interp_scale);
                    }
                }
                scale_checked = true; // Mark as checked to avoid re-calculating
            }

            // Apply interpolation if a scale mismatch was found
            if (std::abs(this->interp_scale - 1.0f) > 1e-5) {
                cv::Mat tempTile;
                // Resize the model's output to match the target scale
                cv::resize(outputTile, tempTile, cv::Size(), this->interp_scale, this->interp_scale, cv::INTER_CUBIC);
                outputTile = tempTile;
            }

            // After potential resizing, the outputTile should have dimensions corresponding to the target 'scale'.
            // Now, we double-check if the final tile size is as expected before cropping.
            if (outputTile.cols != tj.inW * scale || outputTile.rows != tj.inH * scale) {
                fprintf(stderr,
                    "[err] Post-interpolation tile size is still incorrect. Expected %dx%d, but got %dx%d. Aborting.\n",
                    tj.inW * scale, tj.inH * scale, outputTile.cols, outputTile.rows);
                return -1; // Critical error if even after correction the size is wrong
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
                int dstX = out_x0 - ((tj.xi > 0) ? Ov : 0);
                int dstY = out_y0 - ((tj.yi > 0) ? Ov : 0);
                int dstX2 = out_x0 + out_tile_w + ((tj.xi + 1 < nx) ? Ov : 0);
                int dstY2 = out_y0 + out_tile_h + ((tj.yi + 1 < ny) ? Ov : 0);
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
                            if (tj.xi > 0)
                                wx = std::min(wx, ((covDstX + xx) - (v0x - Ov)) / ramp);
                            if (tj.xi + 1 < nx)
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
                            if (tj.yi > 0)
                                wy = std::min(wy, ((covDstY + yy) - (v0y - Ov)) / ramp);
                            if (tj.yi + 1 < ny)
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
            if (progressCallback_ && !progressCallback_(static_cast<int>(doneCnt), static_cast<int>(nx * ny), tj.w, tj.h))
            {
                fprintf(stderr, "progress callback cancel requested\n");
                cancelFlag_ = true;   // worker 感知后丢弃在途任务, PfGuard 负责 join
                return -1;
            }
            if (time_span_print_progress > 0.5 || doneCnt == (uint)nx * ny) {
                double progress = (double)doneCnt / ((double)nx * ny);
                // progress2 用于计算剩余时间，由于跳过的tile不会运行这段函数，因此不会出现分母为0或者分子为0的情况
                double progress2 = (doneCnt - skiped_tile) / (double)(nx * ny - skiped_tile);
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
            if (pipeHere)
                waitPfIdle();
            filled = pipeHere;
            // 仅流水线模式交换双 tensor; -l 0 时 nxt 为 nullptr, 交换会让 cur 变空
            if (usePipe)
                std::swap(cur, nxt);
            doneCnt++;

        }
    }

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
                if (w > 0.5f)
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


    if (color == Gray2YUV) {
        // 把inimage转为YCbCr格式，放大scale倍，把通道2通道3复制给outimage的通道2通道3
        cv::Mat yuv;
        cv::cvtColor(inimage, yuv, cv::COLOR_BGR2YUV);
        cv::Mat yuv2;
        yuv2.create(inimage.rows * scale, inimage.cols * scale, CV_8UC3);
        cv::resize(yuv, yuv2, cv::Size(inimage.cols * scale, inimage.rows * scale), 0, 0,
            cv::INTER_CUBIC);
        cv::cvtColor(yuv2, outimage, cv::COLOR_YUV2BGR);
    }
    else if (color == Gray2YCbCr) {
        // 把inimage转为YCbCr格式，放大scale倍，把通道2通道3复制给outimage的通道2通道3
        cv::Mat ycc;
        cv::cvtColor(inimage, ycc, cv::COLOR_BGR2YCrCb);
        cv::Mat ycc2;
        ycc2.create(inimage.rows * scale, inimage.cols * scale, CV_8UC3);
        cv::resize(ycc, ycc2, cv::Size(inimage.cols * scale, inimage.rows * scale), 0, 0,
            cv::INTER_CUBIC);
        cv::cvtColor(ycc2, outimage, cv::COLOR_YCrCb2BGR);
    }


#ifdef MNN_LOAD_PROFILE
    fprintf(stderr, "[profile] load=%.3fs infer=%.3fs post=%.3fs resize=%.3fs (infer tiles=%u, shapes=%zu)\n",
            prof_load, prof_infer, prof_post, prof_resize, totalInfer, shapeCount);
#endif

    // 把 GPU 调优结果写回 cache 文件: WIDE 调优在首次 resizeSession/推理时才真正执行,
    // load() 内的 updateCacheFile 调用发生在调优之前, 此时写入不含调优数据;
    // 推理结束后再写一次, 后续运行才能复用调优结果(秒开)。
    if (cachemodel && interpreter && session) {
        interpreter->updateCacheFile(session);
        // 调优状态标记: 本次实际发生过算子调优(tuningReported_)才写 <model>.mnn.tuned。
        // .cache 文件在调优/未调优时都会生成(几何/权重缓存), GUI 无法仅凭 cache 判断
        // 是否已调优; .tuned 标记文件显式区分两种状态(未调优运行/缓存命中二次运行不写)。
        if (tuningReported_ && !modelpath_.empty()) {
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
            return -1; // Indicate no mosaic found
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
