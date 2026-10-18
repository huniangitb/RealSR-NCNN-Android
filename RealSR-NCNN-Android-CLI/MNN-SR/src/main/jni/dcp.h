//
// Created by Yazii on 2025/5/1.
// DCP model implementation converted from https://github.com/nanoskript/deepcreampy-onnx-docker
// it couldn't works yet
//

#ifndef REALSR_NCNN_ANDROID_CLI_DCP_H
#define REALSR_NCNN_ANDROID_CLI_DCP_H


#include <string>

#include <opencv2/opencv.hpp>
#include <chrono>
#include "MNN/Tensor.hpp"
#include "MNN/Interpreter.hpp"
#include "MNN/ImageProcess.hpp"
#include "utils.hpp"
#include "mnn_utils.hpp"

#include <vector>
#include <tuple>
#include <utility>
#include <opencv2/opencv.hpp>
#include <vector>
#include <iostream>

using namespace std::chrono;

class DCP {

public:
    DCP();

    ~DCP();

#if _WIN32
    int load(const std::wstring& modelpath, bool cachemodel, bool nchw = true);
#else

    int load(const std::string &modelpath, bool cachemodel, bool nchw = true);

#endif

    int process(const cv::Mat &inimage, cv::Mat &outimage, const cv::Mat &mask = cv::Mat());

    int decensor(const cv::Mat &inimage, cv::Mat &outimage);

    cv::Mat TensorToCvMat(void);


    // DCP
    cv::Mat predict(const cv::Mat &crop_img_array, const cv::Mat &mask_array, bool is_mosaic);

    cv::Mat find_mask(const cv::Mat &colored, const cv::Scalar &mask_color);

    std::vector<std::vector<cv::Point>>
    find_regions(const cv::Mat &image, const cv::Scalar &mask_color);

    cv::Rect
    expand_bounding(const cv::Mat &ori, const std::vector<cv::Point> &region, double expand_factor);

    std::pair<cv::Mat, cv::Rect>
    predict_region(const cv::Mat &ori, const std::vector<cv::Point> &region, const cv::Mat &mask,
                   bool is_mosaic);

    cv::Mat decensor(const cv::Mat &ori, const cv::Mat &colored, bool is_mosaic);

public:
    int tilesize=256;
    int prepadding;

    float *input_buffer2 = nullptr;
    float *input_buffer = nullptr;
    float *output_buffer = nullptr;
    /**
     * 推理后端。load() 里的 ScheduleConfig::type 直接取它, 因此必须有确定初值:
     * 旧实现是不带初始化的裸成员, 而 DCP 只在 MNNSR 构造时 new 出来、调用方(CLI/JNI)
     * 只写 MNNSR::backend_type, 从不写这里 -> config.type 取到未初始化值(UB), 后端随机。
     * 默认 OPENCL 与 MNNSR 的默认后端一致; 调用方须在 load() 之前用 setBackend() 传入真实后端。
     */
    MNNForwardType backend_type = MNN_FORWARD_OPENCL;

    /** 设置推理后端(须在 load() 之前调用; 由 MNNSR::load 转发 mnnsr.backend_type)。 */
    void setBackend(MNNForwardType t) { backend_type = t; }
    MNNForwardType getBackend() const { return backend_type; }

private:

    int inputs_num = 1;
    int model_channel = 3;
    int model_channel2 = 3;
    // 全部给 nullptr 初值: load() 失败会提前返回, 此时 ~DCP 仍会被调用,
    // 裸指针不初始化就会对野指针 releaseSession/Tensor::destroy。
    MNN::Interpreter *interpreter = nullptr;
    MNN::Session *session = nullptr;
    MNN::Tensor *interpreter_input2 = nullptr;
    MNN::Tensor *interpreter_input = nullptr;
    MNN::Tensor *interpreter_output = nullptr;
    MNN::Tensor *input_tensor2 = nullptr;
    MNN::Tensor *input_tensor = nullptr;
    MNN::Tensor *output_tensor = nullptr;
    std::shared_ptr<MNN::CV::ImageProcess> pretreat_ = nullptr;
    std::shared_ptr<MNN::CV::ImageProcess> pretreat_1ch_ = nullptr;
    const float meanVals_[3] = {0, 0, 0};
    const float normVals_[3] = {1.0 / 255, 1.0 / 255, 1.0 / 255};
    bool cachemodel = false;   // load() 早退时 process() 仍会读它, 必须有确定初值
};

#endif //REALSR_NCNN_ANDROID_CLI_DCP_H
