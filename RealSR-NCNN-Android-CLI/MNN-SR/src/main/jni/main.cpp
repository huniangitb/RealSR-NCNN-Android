
#include <stdio.h>

#include <queue>
#include <vector>
#include <clocale>
#include <thread>
#include <atomic>
#include <filesystem>
#include <regex>
#include <mutex>
#include <condition_variable>
#include <cmath>

//#undef min
//#undef max

#include "MNN/Tensor.hpp"
#include "MNN/MNNForwardType.h"
#include "MNN/Interpreter.hpp"

#define _DEMO_PATH  false
#define _VERBOSE_LOG  true

#if _WIN32
// image decoder and encoder with wic
//#include "wic_image.h"
#else // _WIN32
// image decoder and encoder with stb
#define STB_IMAGE_IMPLEMENTATION
#define STBI_NO_PSD
#define STBI_NO_TGA
#define STBI_NO_GIF
#define STBI_NO_HDR
#define STBI_NO_PIC
#define STBI_NO_STDIO


#define STB_IMAGE_WRITE_IMPLEMENTATION


#endif // _WIN32

#include <chrono>

using namespace std::chrono;
namespace fs = std::filesystem;

// 失败结果计数(proc 推理失败/outimage 置空/save 写盘失败): 终局决定进程退出码。
// CL ERROR 静默坏块经 process() 全零检查拦截后走"invalid result"跳过写盘,
// 必须非零退出, 否则调用方(GUI/脚本)误判成功。
static std::atomic<int> g_failed_results{0};

#if _WIN32
#include <wchar.h>
static wchar_t* optarg = NULL;
static int optind = 1;
static wchar_t getopt(int argc, wchar_t* const argv[], const wchar_t* optstring)
{
    if (optind >= argc || argv[optind][0] != L'-')
        return -1;

    wchar_t opt = argv[optind][1];
    const wchar_t* p = wcschr(optstring, opt);
    if (p == NULL)
        return L'?';

    optarg = NULL;

    if (p[1] == L':')
    {
        optind++;
        if (optind >= argc)
            return L'?';

        optarg = argv[optind];
    }

    optind++;

    return opt;
}

static std::vector<int> parse_optarg_int_array(const wchar_t* optarg)
{
    std::vector<int> array;
    array.push_back(_wtoi(optarg));

    const wchar_t* p = wcschr(optarg, L',');
    while (p)
    {
        p++;
        array.push_back(_wtoi(p));
        p = wcschr(p, L',');
    }

    return array;
}
#else // _WIN32

#include <unistd.h> // getopt()


#include <cstring> 

static std::vector<int> parse_optarg_int_array(const char *optarg) {
    std::vector<int> array;
    array.push_back(atoi(optarg));

    const char *p = strchr(optarg, ',');
    while (p) {
        p++;
        array.push_back(atoi(p));
        p = strchr(p, ',');
    }

    return array;
}

#endif // _WIN32


#include "mnnsr.h"
#include "filesystem_utils.h"
#include "image_processor.h"
#include <opencv2/opencv.hpp>
#include <opencv2/core/hal/interface.h>

using namespace cv;

// ---------------- EXIF 方向(0x0112)读取与摆正 ----------------
// 背景: 下面的 load() 用 IMREAD_UNCHANGED 读图, 而 OpenCV 文档明确 "IMREAD_UNCHANGED ... Ignore
// EXIF orientation"(opencv2/imgcodecs.hpp 的 ImreadModes 注释), GUI 预览却按 EXIF 显示 ——
// 手机竖拍(orientation=6/8)的 JPEG 会被横向推理, 输出比预览转 90°。
// 这里手写最小解析, 不引入 libexif / 不改 OpenCV 读取路径:
//   * **只处理 JPEG**(APP1 "Exif\0\0" 里的 IFD0 tag 0x0112); 读不到/值非法/结构异常一律
//     返回 1(= 不处理), 因此**无 EXIF 的图片像素与改动前逐字节一致**;
//   * 只做 90° 倍数旋转与镜像(cv::rotate/transpose/flip), 不做重采样。
// 为什么只处理 JPEG(真机实测, 勿扩大范围):
//   * JPEG: IMREAD_UNCHANGED 下 OpenCV 确实不应用方向(640x480 原图带 orientation=6 时
//     解出的是 480x640), 必须由本函数转正;
//   * TIFF: 本 OpenCV 版本**即使传 IMREAD_UNCHANGED 也已经自行应用了方向** —— 实测把
//     orientation=6/5 的 TIFF 交给未改动的旧二进制, 输出的宽高与像素都已是转正结果
//     (md5 与无 EXIF 参照逐字节相同)。若这里再转一次就是"转两次"(实测确实会把 640x480
//     又转成 480x640), 故 TIFF 必须交给 OpenCV, 本函数不碰。
//   * PNG 的 eXIf / WebP 的 EXIF 同样不在本解析范围(相机直出链路上罕见; GUI 对 HEIF 已用
//     ImageDecoder 解出正向像素)。如需扩展, 请先按上面同样的方法做 A/B 实测确认 OpenCV
//     是否已经应用, 避免重复旋转。
static unsigned exif_u16(const unsigned char *p, bool le) {
    return le ? ((unsigned)p[0] | ((unsigned)p[1] << 8))
              : (((unsigned)p[0] << 8) | (unsigned)p[1]);
}

static unsigned exif_u32(const unsigned char *p, bool le) {
    return le ? ((unsigned)p[0] | ((unsigned)p[1] << 8) | ((unsigned)p[2] << 16) |
                 ((unsigned)p[3] << 24))
              : (((unsigned)p[0] << 24) | ((unsigned)p[1] << 16) | ((unsigned)p[2] << 8) |
                 (unsigned)p[3]);
}

// 解析 EXIF APP1 负载(内部是 TIFF 结构)的 IFD0, 返回 orientation 1..8; 失败返回 1。
// 所有读取都做上界检查(n 为缓冲区实际长度), 畸形文件只会返回 1, 不会越界读。
static int parse_tiff_orientation(const unsigned char *t, size_t n) {
    if (n < 8)
        return 1;
    bool le;
    if (t[0] == 'I' && t[1] == 'I')
        le = true;
    else if (t[0] == 'M' && t[1] == 'M')
        le = false;
    else
        return 1;
    if (exif_u16(t + 2, le) != 42)   // TIFF magic
        return 1;
    const size_t ifd = (size_t)exif_u32(t + 4, le);
    if (ifd > n || n - ifd < 2)
        return 1;
    const unsigned cnt = exif_u16(t + ifd, le);
    for (unsigned i = 0; i < cnt; i++) {
        const size_t e = ifd + 2 + (size_t)i * 12;
        if (e > n || n - e < 12)
            return 1;
        if (exif_u16(t + e, le) != 0x0112)   // Orientation
            continue;
        if (exif_u16(t + e + 2, le) != 3)    // type 3 = SHORT
            return 1;
        if (exif_u32(t + e + 4, le) < 1)     // count
            return 1;
        const unsigned v = exif_u16(t + e + 8, le);   // 值在 4 字节 value 字段的前 2 字节
        return (v >= 1 && v <= 8) ? (int)v : 1;
    }
    return 1;
}

// 读取文件的 EXIF orientation(1..8); 非 JPEG/TIFF、无 EXIF、解析失败一律返回 1。
static int read_exif_orientation(const path_t &path) {
#if _WIN32
    FILE *fp = _wfopen(path.c_str(), L"rb");
#else
    FILE *fp = fopen(path.c_str(), "rb");
#endif
    if (!fp)
        return 1;
    // APP1 段最长 64KB, 加上前面的 SOI/APPn 头, 256KB 足以覆盖任何真实 EXIF;
    // 不够时按"读不到"处理(返回 1), 绝不影响像素。
    std::vector<unsigned char> buf(256 * 1024);
    const size_t n = fread(buf.data(), 1, buf.size(), fp);
    fclose(fp);
    const unsigned char *b = buf.data();
    if (n >= 2 && b[0] == 0xFF && b[1] == 0xD8) {   // JPEG: 逐段找 APP1
        size_t pos = 2;
        while (pos + 4 <= n) {
            if (b[pos] != 0xFF)
                break;                              // 结构异常, 放弃
            const unsigned m = b[pos + 1];
            if (m == 0xFF) {                        // 填充字节
                pos++;
                continue;
            }
            if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) {
                pos += 2;                           // 无长度字段的标记
                continue;
            }
            if (m == 0xDA)                          // SOS: 之后是扫描数据, 元数据结束
                break;
            const unsigned seg = ((unsigned)b[pos + 2] << 8) | b[pos + 3];
            if (seg < 2)
                break;
            if (m == 0xE1 && seg >= 8 && pos + 10 <= n &&
                b[pos + 4] == 'E' && b[pos + 5] == 'x' && b[pos + 6] == 'i' &&
                b[pos + 7] == 'f' && b[pos + 8] == 0 && b[pos + 9] == 0) {
                const size_t off = pos + 10;        // 跳过长度字段 + "Exif\0\0"
                size_t len = (size_t)seg - 8;
                if (off >= n)
                    break;
                if (len > n - off)
                    len = n - off;                  // 段被截断时只用读到的部分
                return parse_tiff_orientation(b + off, len);
            }
            pos += 2 + (size_t)seg;
        }
        return 1;
    }
    // 裸 TIFF 不在这里解析: OpenCV 的 TIFF 解码器已自行应用 EXIF 方向(见上方说明),
    // 再转一次会变成"转两次"。PNG/WebP/BMP 同理交给 OpenCV(它们本就不应用方向, 无影响)。
    return 1;
}

// 按 EXIF 方向摆正: 1=原样(什么都不做), 2=水平镜像, 3=旋转180, 4=垂直镜像,
// 5=主对角线转置, 6=顺时针90, 7=反对角线转置, 8=逆时针90。
// 与 PIL ImageOps.exif_transpose / libexif 的语义一致(已用 PIL 逐方向比对)。
static void applyExifOrientation(cv::Mat &image, const path_t &path) {
    if (image.empty())
        return;
    const int o = read_exif_orientation(path);
    if (o <= 1 || o > 8)
        return;
    cv::Mat out;
    switch (o) {
        case 2: cv::flip(image, out, 1); break;
        case 3: cv::rotate(image, out, cv::ROTATE_180); break;
        case 4: cv::flip(image, out, 0); break;
        case 5: cv::transpose(image, out); break;
        case 6: cv::rotate(image, out, cv::ROTATE_90_CLOCKWISE); break;
        case 7: {
            cv::Mat t;
            cv::transpose(image, t);
            cv::flip(t, out, -1);
            break;
        }
        case 8: cv::rotate(image, out, cv::ROTATE_90_COUNTERCLOCKWISE); break;
        default: return;
    }
    if (out.empty())
        return;
    const int w0 = image.cols, h0 = image.rows;
    image = out;
#if _WIN32
    fprintf(stderr, "exif: orientation %d, %dx%d -> %dx%d (%ws)\n", o, w0, h0, image.cols,
            image.rows, path.c_str());
#else
    fprintf(stderr, "exif: orientation %d, %dx%d -> %dx%d (%s)\n", o, w0, h0, image.cols,
            image.rows, path.c_str());
#endif
}

#include <cctype>   // std::tolower(编码格式名比较)

// 编码格式名比较: 大小写不敏感, jpg/jpeg、tif/tiff 视为同一格式(编码器相同)。
// 用于判断 -f 指定的格式与输出文件名里的扩展名是否真的冲突。
static bool same_encode_format(const path_t& a, const path_t& b) {
    path_t x = a, y = b;
    for (size_t i = 0; i < x.size(); i++) x[i] = (path_t::value_type)std::tolower((int)x[i]);
    for (size_t i = 0; i < y.size(); i++) y[i] = (path_t::value_type)std::tolower((int)y[i]);
    if (x == PATHSTR("jpeg")) x = PATHSTR("jpg");
    if (y == PATHSTR("jpeg")) y = PATHSTR("jpg");
    if (x == PATHSTR("tif")) x = PATHSTR("tiff");
    if (y == PATHSTR("tif")) y = PATHSTR("tiff");
    return x == y;
}

static void print_usage() {
    fprintf(stderr, "Usage: mnnsr -i infile -o outfile [options]...\n\n");
    fprintf(stderr, "  -h                   show this help\n");
    fprintf(stderr, "  -q                   report backend allocation plan without images, inference, tuning or cache writes\n");
    fprintf(stderr, "  -v                   verbose output\n");
    fprintf(stderr, "  -i input-path        input image path (jpg/png/webp/bmp/tiff) or directory (recursive)\n");
    fprintf(stderr, "  -o output-path       output image path (jpg/png/webp/bmp/tiff) or directory\n");
    fprintf(stderr, "  -s scale             target upscale ratio (model mismatch bridged by resample, default=4)\n");
    fprintf(stderr,
            "  -t tile-size         max tile size in pixels (>=2048: pixel budget, tile edge = floor(sqrt(N)/64)*64;\n"
            "                       32..1024: legacy fixed edge length; 0=auto(65536), default=0)\n");
    fprintf(stderr, "  -m model-path        realsr model path (default=models-DF2K_JPEG)\n");
    //fprintf(stderr,
    //        "  -g gpu-id            gpu device to use (-1=cpu, default=auto) can be 0,1,2 for multi-gpu\n");
    //fprintf(stderr,
    //        "  -j load:proc:save    thread count for load/proc/save (default=1:2:2) can be 1:2,2,2:2 for multi-gpu\n");
//    fprintf(stderr, "  -x                   enable tta mode\n");
    fprintf(stderr, "  -f format            force output format (ignore alpha channel detection)\n");
    fprintf(stderr, "  -e format            suggested output format (auto-convert to png if alpha detected)\n");
    fprintf(stderr, "  -k skip-size         skip if output file exists and size >= threshold bytes (0=disable)\n");
    fprintf(stderr, "  -p pattern           output name pattern for batch mode, placeholders: {name} {prog} {index} {timestamp} {datetime} {date} {time}\n");

#ifdef __ANDROID__
    fprintf(stderr, "  -b backend           forward backend type(CPU=0,AUTO=4,OPENCL=3,OPENGL=6,VULKAN=7,NN=5,USER_0=8,USER_1=9,default=3)\n");
#else
    fprintf(stderr, "  -b backend           forward backend type(CPU=0,CUDA=2,OPENCL=3,VULKAN=7,TensorRT=9,AUTO=4,default=3)\n");
#endif // __ANDROID__

    fprintf(stderr,
            "  -c color-type        model & output color space type (RGB=1, YCbCr=5, YUV=6, GRAY=10, GRAY model & YCbCr output=11, GRAY model & YUV output=12, default=1; BGR=2 is not accepted)\n");
    fprintf(stderr,
            "  -d decensor-mode     remove censor mode (Not=-1, Mosaic=0, default=-1)\n");
    fprintf(stderr, "  -T                   enable GPU operator tuning (first run slower, result cached; default=off)\n");
    fprintf(stderr, "  -u level             tuning level for -T (0=WIDE, 1=NORMAL, 2=FAST; default=0). "
                      "FAST tunes only the hot kernels: ~5x cheaper first run, steady state within a few %% of NORMAL\n");
    fprintf(stderr, "  -P prepadding        tile boundary padding pixels (Real-ESRGAN=10, CUGAN 2x=18/3x=14/4x=19, default=12 for .mnn)\n");
    fprintf(stderr, "  -l load-opt          tile load pipeline (0=sync load+infer, 1=prefetch next tile during inference, default=0)\n");
    fprintf(stderr, "  -B blend             cross-tile stitching (0=hard crop paste, 1=cross-dissolve at seams, default=1)\n");
    fprintf(stderr, "  -R / -r              reflect pre-padding of whole image, ON by default (-r disables: fall back to zero-padding edge tiles)\n");
    fprintf(stderr, "  -I downscale-interp  resample kernel when model scale > target scale (0=AREA default, 1=LANCZOS4 sharper, 2=CUBIC old behaviour)\n");
}

class Task {
public:
    int id;
    int webp;

    int scale;
//    bool check;

    path_t inpath;
    path_t outpath;

    cv::Mat inimage;
    cv::Mat outimage;
    cv::Mat inalpha;
};

class TaskQueue {
public:
    TaskQueue() {
    }

    void put(const Task &v) {
        std::unique_lock<std::mutex> lk(lock);

        while (tasks.size() >= 8) // FIXME hardcode queue length
        {
            condition.wait(lk);
        }

        tasks.push(v);

        lk.unlock();

        condition.notify_one();
    }

    void get(Task &v) {
        std::unique_lock<std::mutex> lk(lock);

        while (tasks.size() == 0) {
            condition.wait(lk);
        }

        v = tasks.front();
        tasks.pop();

        lk.unlock();

        condition.notify_one();
    }

private:
    std::mutex lock;
    std::condition_variable condition;
    std::queue<Task> tasks;
};

TaskQueue toproc;
TaskQueue tosave;
high_resolution_clock::time_point batch_start = high_resolution_clock::now();

class LoadThreadParams {
public:
    int scale;
    path_t output_format;
    int jobs_load;

    // session data
    std::vector<path_t> input_files;
    std::vector<path_t> output_files;
};

void *load(void *args) {

    const LoadThreadParams *ltp = (const LoadThreadParams *) args;
    const int count = ltp->input_files.size();
    const int scale = ltp->scale;

#pragma omp parallel for schedule(static, 1) num_threads(ltp->jobs_load)
    for (int i = 0; i < count; i++) {
        const path_t &imagepath = ltp->input_files[i];

        if (count == 1) {
#if _WIN32
            fprintf(stderr, "load %ws \n", imagepath.c_str());
#else
            fprintf(stderr, "load %s \n", imagepath.c_str());
#endif
        }
        // 读取图像
        Mat image;
        #if _WIN32
            image = imread_unicode(imagepath, IMREAD_UNCHANGED);
        #else
           image = imread(imagepath, IMREAD_UNCHANGED);
        #endif
        // IMREAD_UNCHANGED 不应用 EXIF 方向(见 applyExifOrientation 的注释): 手机竖拍 JPEG
        // 会被横向推理, 输出比 GUI 预览转 90°。这里按 EXIF Orientation 摆正; 无 EXIF 或
        // orientation=1 时该函数直接返回, 像素与改动前逐字节一致。必须在 alpha 分离之前做,
        // 这样 4 通道图(含 alpha)与 3 通道图走同一条路径。
        if (!image.empty())
            applyExifOrientation(image, imagepath);
        if (image.empty()) {
#if _WIN32
            fwprintf(stderr, L"decode image %ls failed\n", imagepath.c_str());
#else // _WIN32

            fprintf(stderr, "decode image %s failed\n", imagepath.c_str());
#endif // _WIN32
            // 解码失败 = 该图无输出: 必须计入失败数, 否则批处理仍以 0 退出(GUI/脚本误判成功)
            g_failed_results++;
            continue;
        }


        Task v;
        v.id = i;
        v.inpath = imagepath;
        v.outpath = ltp->output_files[i];
        v.scale = scale;

        cv::Mat inimage;
        int c = image.channels();

        if (c == 1) {
            // 如果图像有1个通道，转换为3个通道
            cvtColor(image, inimage, COLOR_GRAY2BGR);
            c = 3;
            v.inimage = inimage;
        } else if (image.channels() == 4) {
            // 如果图像有4个通道，分离通道
            std::vector<cv::Mat> channels;
            split(image, channels);
            Mat alphaChannel = channels[3];

            // 判断 alpha 通道是否为单一颜色
            if (countNonZero(alphaChannel != alphaChannel.at<uchar>(0, 0)) == 0) {
                #if _WIN32  
                           fwprintf(stderr, L"ignore alpha channel, %ls\n", imagepath.c_str());  
                #else  
                           fprintf(stderr, "ignore alpha channel, %s\n", imagepath.c_str());  
                #endif
                c = 3;
            } else {
                v.inalpha = alphaChannel;
            }
            merge(channels.data(), 3, inimage);
            v.inimage = inimage;
        } else if (c == 3) {
            v.inimage = image;
        } else {
#if _WIN32  
            fwprintf(stderr, L"[err] channel=%d, %ls\n", image.channels(), imagepath.c_str());
#else  
            fprintf(stderr, "[err] channel=%d, %s\n", image.channels(), imagepath.c_str());
#endif
            g_failed_results++;   // 不支持通道数 = 该图无输出, 同解码失败
            continue;
        }

        // 显式清零: 输出由各 tile 加权累加后归一化写入, 未被任何 tile 覆盖的像素(仅
        // -P 48..64 这类极端 prepadding 才可能出现)否则会读到未初始化堆内容。
        // 分配失败(超大输出)以前会抛 cv::Exception 穿出 load 线程 → SIGABRT, 没有任何
        // 可读信息; 这里就地转成"该图失败 + 明示尺寸", 后面的图继续处理。
        try {
            v.outimage = cv::Mat(v.inimage.rows * scale, v.inimage.cols * scale, CV_8UC3,
                cv::Scalar(0, 0, 0));
        } catch (const std::exception &e) {
            fprintf(stderr, "[err] cannot allocate output %dx%d for %s: %s\n",
                    v.inimage.cols * scale, v.inimage.rows * scale, imagepath.c_str(), e.what());
            fprintf(stderr, "      use a smaller -s / smaller input, or -B 0 to skip blend buffers\n");
            g_failed_results++;
            continue;
        }

        if (ltp->input_files.size() == 1) {
            fprintf(stderr, "scale=%d, w/h/c %d/%d/%d -> %d/%d/%d (%d)\n", scale,
                v.inimage.cols, v.inimage.rows, v.inimage.channels(),
                v.outimage.cols, v.outimage.rows, v.outimage.channels(), c
            );
        }

        path_t ext = get_file_extension(v.outpath);
        if (c == 4 && ltp->output_format.empty() &&
            (ext == PATHSTR("jpg") || ext == PATHSTR("JPG") || ext == PATHSTR("jpeg") ||
             ext == PATHSTR("JPEG"))) {
            path_t output_filename2 = ltp->output_files[i] + PATHSTR(".png");
            v.outpath = output_filename2;
#if _WIN32
            fwprintf(stderr, L"image %ls has alpha channel ! %ls will output %ls\n"
                , imagepath.c_str(), imagepath.c_str(), output_filename2.c_str());
#else // _WIN32
            fprintf(stderr, "image %s has alpha channel ! %s will output %s\n"
                , imagepath.c_str(), imagepath.c_str(), output_filename2.c_str());
#endif // _WIN32
        }

        toproc.put(v);

    }


    return 0;
}

class ProcThreadParams {
public:
    MNNSR *mnnsr;
    int decensor_mode = -1;
};

void *proc(void *args) {
    const ProcThreadParams *ptp = (const ProcThreadParams *) args;
    MNNSR *mnnsr = ptp->mnnsr;
    fprintf(stderr, "proc thread start, decensor_mode=%d\n", ptp->decensor_mode);

    for (;;) {
        Task v;

        toproc.get(v);

        if (v.id == -233)
            break;

        // 任何异常都必须在这里落地: proc 是独立线程、外层没有任何 try/catch, 一个
        // cv::Exception(大图分配失败、Rect 越界)就会穿出线程 → std::terminate → SIGABRT
        // (rc=134), 用户只看到进程消失, 没有 [err]、没有文件名。这里把异常转成
        // "该图失败" + 一行可读原因, 其余图继续处理。
        try {
            if (ptp->decensor_mode == -1) {
                // 返回值必须检查: 推理失败(GPU CL ERROR / 取消)时 outimage 是半成品或未初始化,
                // 直接 put 会把坏图保存到磁盘且提示 [done]。置空后复用 save 线程既有的
                // "invalid result" 路径: 打印文件名并跳过写盘(不影响 -233 哨兵终止)。
                if (mnnsr->process(v.inimage, v.outimage) != 0)
                    v.outimage.release();
            } else {
                // decensor: 1 = 未检测到马赛克(outimage 已是原图副本, 正常保存);
                // <0 = 真失败(空图/通道不支持), 与 -233 哨兵无关, 走下面同一套丢弃逻辑。
                if (mnnsr->decensor(v.inimage, v.outimage) < 0)
                    v.outimage.release();
            }
        } catch (const cv::Exception &e) {
            // 不再自行累加 g_failed_results: 置空后 save 线程会走 "[err] invalid result"
            // 并计数, 这里再加一次会让 "N failed" 的统计翻倍。
            fprintf(stderr, "[err] OpenCV exception on %s: %s\n", v.inpath.c_str(), e.what());
            v.outimage.release();
        } catch (const std::bad_alloc &) {
            fprintf(stderr, "[err] out of memory on %s\n", v.inpath.c_str());
            v.outimage.release();
        } catch (const std::exception &e) {
            fprintf(stderr, "[err] exception on %s: %s\n", v.inpath.c_str(), e.what());
            v.outimage.release();
        }

        tosave.put(v);
    }

    return 0;
}

class SaveThreadParams {
public:
    int verbose;
    int input_files_size;
};

 

void *save(void *args) {
    const SaveThreadParams *stp = (const SaveThreadParams *) args;
//    const int verbose = stp->verbose;

    for (int saved_count = 1;;saved_count++) {
        Task v;

        tosave.get(v);

        if (v.id == -233)
            break;

        if (v.outimage.empty()) {
#if _WIN32
            fwprintf(stderr, L"[err] invalid result %ls\n", v.inpath.c_str());
#else
            fprintf(stderr, "[err] invalid result %s\n", v.inpath.c_str());
#endif
            g_failed_results++;
            continue;
        }

        high_resolution_clock::time_point begin = high_resolution_clock::now();

        int success = 0;

        path_t ext = get_file_extension(v.outpath);

        if (ext == PATHSTR("jpg") || ext == PATHSTR("JPG") || ext == PATHSTR("jpeg") ||
            ext == PATHSTR("JPEG")) {
#if _WIN32
            success = (imwrite_unicode(v.outpath, v.outimage, { cv::IMWRITE_JPEG_QUALITY, 90 }));
#else
            success = (cv::imwrite(v.outpath.c_str(), v.outimage, { cv::IMWRITE_JPEG_QUALITY, 90 }));
#endif
        } else {
            if (!v.inalpha.empty()) {
                cv::Mat scaledAlphaChannel;
                cv::resize(v.inalpha, scaledAlphaChannel, cv::Size(), v.scale, v.scale,
                           cv::INTER_LANCZOS4);
                std::vector<cv::Mat> outChannels;
                cv::split(v.outimage, outChannels);
                std::vector<cv::Mat> channelsToMerge;
                channelsToMerge.push_back(outChannels[0]);
                channelsToMerge.push_back(outChannels[1]);
                channelsToMerge.push_back(outChannels[2]);
                channelsToMerge.push_back(scaledAlphaChannel);     // Alpha
                cv::merge(channelsToMerge, v.outimage);
//                fprintf(stderr, "merge alpha channel, %d/%d/%d/%d\n",v.outimage.rows, v.outimage.cols, v.outimage.channels());
            }

#if _WIN32
            success = (imwrite_unicode(v.outpath, v.outimage ));
#else
            success = (cv::imwrite(v.outpath.c_str(), v.outimage));
#endif
        }
        if (success) {
            high_resolution_clock::time_point end = high_resolution_clock::now();
            duration<double> time_span = duration_cast<duration<double>>(end - begin);
            if (stp->input_files_size==1)
                fprintf(stderr, "save result use time: %.3lf\n", time_span.count());
            else {

                duration<double> batch_time_span = duration_cast<duration<double>>(end - batch_start);
#if _WIN32
                fwprintf(stdout, L"[done] %d/%d %ls -> %ls, %hs/%hs\n", saved_count, stp->input_files_size, v.inpath.c_str(), v.outpath.c_str()
                    , format_time_s(batch_time_span.count()).c_str(), format_time_s(batch_time_span.count() * (stp->input_files_size - saved_count) / saved_count).c_str()
                );
#else
                fprintf(stdout, "[done] %d/%d %s -> %s, %s/%s\n", saved_count, stp->input_files_size, v.inpath.c_str(), v.outpath.c_str()
                    , format_time_s(batch_time_span.count()).c_str(), format_time_s(batch_time_span.count() * (stp->input_files_size - saved_count) / saved_count).c_str()
                );
#endif
            }

        } else {
#if _WIN32
            fwprintf(stderr, L"save result failed: %ls\n", v.outpath.c_str());
#else
            fprintf(stderr, "save result failed: %s\n", v.outpath.c_str());
#endif
            // 写盘失败 = 该图没有产出: 计入失败数, 终局以非零退出(与文件头 49-52 行的契约一致)
            g_failed_results++;
        }
    }

    return 0;
}

#if _WIN32
const std::wstring& optarg_in (L"");
const std::wstring& optarg_out(L"");
const std::wstring& optarg_mo (L"models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn");
#else
const char *optarg_in = "input.png";
const char *optarg_out = "output.png";
const char *optarg_mo = "models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn";
#endif

#if _WIN32
int wmain(int argc, wchar_t** argv)
#else

int main(int argc, char **argv)
#endif
{

    high_resolution_clock::time_point prg_start = high_resolution_clock::now();
    int backend_type = MNN_FORWARD_OPENCL;
    int tuneMode = 0;   // -T: 开启 GPU WIDE 调优(默认关闭首跑快; GUI 对勾选模型附加 -T)
    int tuneLevel = 0;  // -u: 调优档 0=WIDE(默认)/1=NORMAL(有界搜索, 调优快)/2=FAST(只调热算子)
    int autoTile = 0;      // -a[N]: 自动探测最大可用 tile, N 为探测上限(默认 1024)
    int autoTileCap = 1024;
    int autoTileMargin = -1;  // -A: 余量档数, N>=0 固定扣 N 档; 默认 -1=自适应(水位贴近单次分配上限 10% 内才扣 1 档)
    path_t inputpath;
    path_t outputpath;
    int scale = 4;
    int tilesize = 0;
    bool tilesize_set = false;   // 是否显式传 -t(区分"用户要求 ≤N"与"-t 缺省时的默认 256")
    int color_type = UnSet;
    int decensor_mode = -1;
    path_t model = optarg_mo;
    std::vector<int> gpuid;
    int jobs_load = 1;
    std::vector<int> jobs_proc;
    int jobs_save = 1;
    int verbose = 0;
    bool planningOnly = false;
    path_t output_format;
    path_t suggested_format;
    long long skip_size = 0;
    path_t name_pattern = PATHSTR("{name}");
    // 与 CLI 选项对齐的参数: 切块边界填充 / 切块加载优化
    int prepadding = 0;          // -P: 切块边界填充(Real-ESRGAN=10, Real-CUGAN 2x=18/3x=14/4x=19)
    bool prepadding_set = false; // 是否显式传 -P(区分 "-P 0" 与未设置, 未设置才套默认值)
    int loadOpt = 0;             // -l: 切块加载优化(0=同步, 1=预取流水线)
    int blendMode = 1;           // -B: 拼接方式(0=硬拼, 1=交叉溶解, 默认1)
                                 // 注: halo+core(-B 2/-H)经真机 PSNR/SSIM 实测质量性能均劣于交叉溶解, 已移除
    bool reflectPad = true;      // -R 镜像预扩边(默认开启, -r 关闭回退零填充旧语义)
    // -I: 缩小插值(仅 model 输出倍率 > 目标倍率时生效)。0=AREA(面积平均, 默认, 无振铃),
    // 1=LANCZOS4(更锐, 高对比边缘可能振铃), 2=CUBIC(保留旧行为)。放大恒用 CUBIC。
    int downscaleFilter = cv::INTER_AREA;

#if _WIN32
    setlocale(LC_ALL, "");
    wchar_t opt;
    while ((opt = getopt(argc, argv, L"b:i:o:s:c:d:t:m:g:j:f:vxhk:e:p:q")) != (wchar_t)-1)
    {
        switch (opt)
        {
        case L'i':
            inputpath = optarg;
            break;
        case L'o':
            outputpath = optarg;
            break;
        case L's':
            scale = _wtoi(optarg);
            break;
        case L't':
            tilesize = _wtoi(optarg);
            tilesize_set = true;   // 与 POSIX 分支一致: 显式 -t 也是 -a 的生效上限
            break;
        case L'm':
            model = optarg;
            break;
        case L'g':
            gpuid = parse_optarg_int_array(optarg);
            if(gpuid.size()>0 && gpuid[0]==-1){
                backend_type = MNN_FORWARD_CPU;
            }
            break;
        //case L'j':
        //    swscanf(optarg, L"%d:%*[^:]:%d", &jobs_load, &jobs_save);
        //    jobs_proc = parse_optarg_int_array(wcschr(optarg, L':') + 1);
        //    break;
        case L'f':
            output_format = optarg;
            break;
        case L'e':
            suggested_format = optarg;
            break;
        case L'v':
            verbose = 1;
            break;
        case L'q':
            planningOnly = true;
            break;
        case L'x':
            break;
        case L'k':
            skip_size = _wtoi64(optarg);
            break;
        case L'p':
            name_pattern = optarg;
            break;
        case L'd':
            decensor_mode = _wtoi(optarg);
            break;
        case L'c':
            color_type = _wtoi(optarg);
            break;
        case L'b':
            if(backend_type != MNN_FORWARD_CPU)
                backend_type =_wtoi(optarg);
            break;
        case L'h':
        default:
            print_usage();
            return -1;
        }
    }
#else // _WIN32
    int opt;
    while ((opt = getopt(argc, argv, "b:i:o:s:c:d:t:m:g:j:f:vxhk:e:p:TP:l:B:RrI:a::A:u:q")) != -1) {
        switch (opt) {
            case 'i':
                inputpath = optarg;
                break;
            case 'o':
                outputpath = optarg;
                break;
            case 's':
                scale = atoi(optarg);
                break;
            case 't':
                tilesize = atoi(optarg);
                tilesize_set = true;   // 显式 -t: 同时作为 -a 的生效上限(见 mnnsr.h userTileCap)
                break;
            case 'm':
                model = optarg;
                break;
            case 'g':
                gpuid = parse_optarg_int_array(optarg);
                if (gpuid.size() > 0 && gpuid[0] == -1) {
                    backend_type = MNN_FORWARD_CPU;
                }
                break;
            //case 'j':
            //    sscanf(optarg, "%d:%*[^:]:%d", &jobs_load, &jobs_save);
            //    jobs_proc = parse_optarg_int_array(strchr(optarg, ':') + 1);
            //    break;
            case 'f':
                output_format = optarg;
                break;
            case 'e':
                suggested_format = optarg;
                break;
            case 'v':
                verbose = 1;
                break;
            case 'q':
                planningOnly = true;
                break;
            case 'x':
                break;
            case 'k':
                skip_size = atoll(optarg);
                break;
            case 'p':
                name_pattern = optarg;
                break;
            case 'd':
                decensor_mode = atoi(optarg);
                break;
            case 'c':
                color_type = atoi(optarg);
                break;
            case 'b': {
                // 非法后端号旧实现被静默忽略(仍按默认 OPENCL 跑), 用户以为换了后端。
                int bv = atoi(optarg);
                if (bv < 0 || bv > 14) {
                    fprintf(stderr, "[err] invalid -b %d (backend type 0..14)\n", bv);
                    return -1;
                }
                if (backend_type != MNN_FORWARD_CPU)
                    backend_type = bv;
                break;
            }
            case 'T':
                tuneMode = 1;   // 开启 GPU WIDE 调优(与 GUI 语义一致: -T=开启, 默认关闭)
                break;
            case 'u': {
                // 仅 -T 开启时生效: 0=WIDE / 1=NORMAL / 2=FAST。
                // 越界旧实现静默退回 WIDE(最贵的一档), 首跑时间凭空翻 5 倍, 改为报错。
                int lv = atoi(optarg);
                if (lv < 0 || lv > 2) {
                    fprintf(stderr, "[err] invalid -u %d (0=WIDE, 1=NORMAL, 2=FAST)\n", lv);
                    return -1;
                }
                tuneLevel = lv;
                break;
            }
            case 'A': {
                // 余量按 64px 一档扣除。上界 16 覆盖 rung 表全长的极端档; 超出通常是把
                // -A 当像素数写错(如 -A 64), 旧实现只钳下界, 这种值会把 rung 表扣空 ->
                // 自动切块静默关闭, 且因探测失败不写缓存 -> 每次运行白跑一遍探测。
                autoTileMargin = atoi(optarg);
                if (autoTileMargin < -1 || autoTileMargin > 16) {
                    fprintf(stderr, "[err] invalid -A %d (-1=adaptive, 0..16 rungs of 64px)\n", autoTileMargin);
                    return -1;
                }
                break;
            }
            case 'a':
                // -a 自动探测最大 tile; -a768 指定探测上限。结果写 <model>.tile<backend>
                autoTile = 1;
                if (optarg && optarg[0]) {
                    int v = atoi(optarg);
                    if (v >= 64 && v <= 8192)
                        autoTileCap = v;
                }
                break;
            case 'P':
                prepadding = atoi(optarg);   // 切块边界填充
                // 范围校验: 负数会让 tile 的输入 ROI/输出裁剪算出负坐标(实测 cv::Rect 断言
                // -> uncaught cv::Exception -> SIGABRT / rc=134); 过大(>=tile/2)则"有效区+
                // 上下文"装不进推理形状, 同样越界。上限 64 覆盖 Real-ESRGAN(10)/Real-CUGAN
                // (18/19) 等全部已知模型并留余量。
                if (prepadding < 0 || prepadding > 64) {
                    fprintf(stderr, "[err] invalid -P %d (allowed 0..64)\n", prepadding);
                    return -1;
                }
                prepadding_set = true;
                break;
            case 'l':
                loadOpt = atoi(optarg);      // 切块加载优化(与 JNI -l 对齐)
                break;
            case 'B':
                blendMode = atoi(optarg);    // 拼接方式(0=硬拼, 1=交叉溶解)
                if (blendMode != 0 && blendMode != 1) {
                    fprintf(stderr, "[err] invalid -B %d (0=hard paste, 1=cross-dissolve)\n", blendMode);
                    return -1;
                }
                break;
            case 'I': {
                // 缩小插值: 0=AREA(默认) 1=LANCZOS4 2=CUBIC
                int iv = atoi(optarg);
                if (iv < 0 || iv > 2) {
                    fprintf(stderr, "[err] invalid -I %d (0=AREA, 1=LANCZOS4, 2=CUBIC)\n", iv);
                    return -1;
                }
                downscaleFilter = (iv == 1) ? cv::INTER_LANCZOS4
                                : (iv == 2) ? cv::INTER_CUBIC
                                            : cv::INTER_AREA;
                break;
            }
            case 'R':
                reflectPad = true;           // 镜像预扩边(默认已开, 显式传入兼容旧脚本)
                break;
            case 'r':
                reflectPad = false;          // 关闭镜像预扩边, 回退零填充旧语义
                break;
            case 'h':
            default:
                print_usage();
                return -1;
        }
    }
#endif // _WIN32


    std::vector<path_t> input_files;
    std::vector<path_t> output_files;
    if (!planningOnly && inputpath.empty()) {
        print_usage();
#if _DEMO_PATH
        fprintf(stderr, "demo input argument\n");
        inputpath = optarg_in;
#else
        return -1;
#endif
    }


    if (!planningOnly && outputpath.empty()) {
        print_usage();
#if _DEMO_PATH
        fprintf(stderr, "demo output argument\n");
        outputpath = optarg_ou;
#else
        return -1;
#endif
    }


    if (jobs_load < 1 || jobs_save < 1) {
        fprintf(stderr, "invalid thread count argument\n");
        return -1;
    }



    // -e(建议格式)同样必须校验: 旧实现只校验 -f, 于是 "-e jpg2" 逐张 save failed、
    // 整批零产出、退出码 1, 但没有任何一行说明是格式名写错了。
    if (!suggested_format.empty() && !is_supported_encode_format(suggested_format))
    {
        fprintf(stderr, "[err] invalid -e format: %s\n", suggested_format.c_str());
        return -1;
    }
    if (!output_format.empty() && !is_supported_encode_format(output_format))
    {
#if _WIN32
        fwprintf(stderr, L"[err] invalid -f format: %ls\n", output_format.c_str());
#else
        fprintf(stderr, "[err] invalid -f format: %s\n", output_format.c_str());
#endif
        return -1;
    }

    if (!planningOnly && !path_is_directory(outputpath))
    {
        path_t ext = get_file_extension(outputpath);
        if (!ext.empty() && output_format.empty())
        {
            if (ext == PATHSTR("png") || ext == PATHSTR("PNG"))
                output_format = PATHSTR("png");
            else if (ext == PATHSTR("webp") || ext == PATHSTR("WEBP"))
                output_format = PATHSTR("webp");
            else if (ext == PATHSTR("jpg") || ext == PATHSTR("JPG") || ext == PATHSTR("jpeg") || ext == PATHSTR("JPEG"))
                output_format = PATHSTR("jpg");
            else if (ext == PATHSTR("bmp") || ext == PATHSTR("BMP"))
                output_format = PATHSTR("bmp");
            else if (ext == PATHSTR("tif") || ext == PATHSTR("TIF") || ext == PATHSTR("tiff") || ext == PATHSTR("TIFF"))
                output_format = PATHSTR("tiff");
        }
    }

    if (!planningOnly) {
        path_t effective_format = output_format.empty() ? suggested_format : output_format;

        path_t prog_name = path_t(argv[0]);
        {
            size_t last_sep = prog_name.find_last_of(PATHSTR("/\\"));
            if (last_sep != path_t::npos)
                prog_name = prog_name.substr(last_sep + 1);
            size_t dot = prog_name.rfind(PATHSTR('.'));
            if (dot != path_t::npos)
                prog_name = prog_name.substr(0, dot);
            const path_t ncnn_suffix = PATHSTR("-ncnn");
            if (prog_name.size() > ncnn_suffix.size() &&
                prog_name.compare(prog_name.size() - ncnn_suffix.size(), ncnn_suffix.size(), ncnn_suffix) == 0)
                prog_name = prog_name.substr(0, prog_name.size() - ncnn_suffix.size());
        }

        int ret = collect_input_output_files(inputpath, outputpath, effective_format, name_pattern,
                                             prog_name, input_files, output_files, false);
        if (ret != 0)
            return -1;

        // -f 覆盖输出扩展名(见下): 只有 -f 显式给出时才动文件名。
        if (!output_format.empty())
        {
            for (size_t i = 0; i < output_files.size(); i++)
            {
                path_t cur_ext = get_file_extension(output_files[i]);
                if (cur_ext.empty() || same_encode_format(cur_ext, output_format))
                    continue;
                size_t sep = output_files[i].find_last_of(PATHSTR("/\\"));
                size_t dot = output_files[i].rfind(PATHSTR('.'));
                // 扩展名必须是文件名里的点(目录名里的点不算), 否则保持原样
                if (dot != path_t::npos && (sep == path_t::npos || dot > sep))
                {
                    path_t old_path = output_files[i];
                    output_files[i] = output_files[i].substr(0, dot + 1) + output_format;
#if _WIN32
                    fwprintf(stderr, L"output format forced by -f: %ls -> %ls\n",
                             old_path.c_str(), output_files[i].c_str());
#else
                    fprintf(stderr, "output format forced by -f: %s -> %s\n",
                            old_path.c_str(), output_files[i].c_str());
#endif
                }
            }
        }

        // 显式 -f 可能刚刚把输出扩展名改成输入文件本身(例如
        // -i image.png -o image.jpg -f png), 因此必须在最终路径改写后做别名检查。
        if (validate_no_input_overwrite(input_files, output_files) != 0)
            return -1;

        ret = filter_files_by_size_threshold(input_files, output_files, skip_size, verbose);
        if (ret != 0)
            return -1;
    }

    // 默认 prepadding(声明于 main 开头): 由模型类型决定
    //if (model.find(PATHSTR("models-")) != path_t::npos || model.ends_with(".mnn")) {
#if _WIN32
    if (model.find(PATHSTR("models-")) != path_t::npos || model.rfind(L".mnn") == (model.size() - 4)) {
#else
    if (model.find(PATHSTR("models-")) != path_t::npos || model.ends_with(".mnn")) {
#endif
        if (!prepadding_set) {   // 仅在未显式 -P(含 -P 0)时设默认 12
            prepadding = 12;     // 真机扫描实测: 12 接近 P=16 的接缝质量峰值(接缝 SSIM 0.796 vs 0.801)且无额外耗时
        }
    }
    else {
        fprintf(stderr, "unknown model dir type\n");
        return -1;
    }

    if (!planningOnly)
        std::cout << "build time: " << __DATE__ << " " << __TIME__ << std::endl;

    if (color_type == UnSet) {
        if (model.find(PATHSTR("Grayscale")) != path_t::npos)
            color_type = GRAY;
        else if (model.find(PATHSTR("Gray2YCbCr")) != path_t::npos)
            color_type = Gray2YCbCr;
        else if (model.find(PATHSTR("Gray2YUV")) != path_t::npos)
            color_type = Gray2YUV;
        else if (model.find(PATHSTR("YCbCr")) != path_t::npos)
            color_type = YCbCr;
        else if (model.find(PATHSTR("YUV")) != path_t::npos)
            color_type = YUV;
        else
            color_type = RGB;
    }

    int scales[] = {4, 2, 1, 8};
    int sp = 0;

    // modelpath 用 path_t 拼接, 不再写死 char[256]/wchar_t[256]:
    // 旧实现用 sprintf 往 256 字节栈缓冲写用户给的 -m 路径, 绝对路径超过 251 字节即栈溢出。
#if _WIN32
    path_t modelpath;
    //if(model.ends_with(".mnn")){
    if (model.rfind(L".mnn") == (model.size() - 4)) {
        modelpath = model;
    }else{
        modelpath = model + L"/x" + std::to_wstring(scale) + L".mnn";
    }
    fprintf(stderr, "search model: %ws\n", modelpath.c_str());

    path_t modelfullpath = sanitize_filepath(modelpath);
    FILE* mp = _wfopen(modelfullpath.c_str(), L"rb");
#else
    path_t modelpath;
    if (model.ends_with(".mnn"))
        modelpath = model;
    else
        modelpath = model + "/x" + std::to_string(scale) + ".mnn";
    fprintf(stderr, "search model: %s\n", modelpath.c_str());

    path_t modelfullpath = sanitize_filepath(modelpath);
    FILE *mp = fopen(modelfullpath.c_str(), "rb");
#endif

    while (!mp && sp < 4) {
        int s = scales[sp];
#if _WIN32
        modelpath = model + L"/x" + std::to_wstring(s) + L".mnn";

        modelfullpath = sanitize_filepath(modelpath);
        mp = _wfopen(modelfullpath.c_str(), L"rb");
#else
        modelpath = model + "/x" + std::to_string(s) + ".mnn";

        modelfullpath = sanitize_filepath(modelpath);
        mp = fopen(modelfullpath.c_str(), "rb");
#endif
        if (mp) {
            // 目录形式缺目标倍率文件: 用找到的模型推理, 输出仍按用户 -s 目标尺寸
            // (推理后插值桥接, 见 mnnsr.cpp interp_scale; 缩小走降采样标识)
            fprintf(stderr, "Model scale x%d, target scale x%d (bridged by resample)\n", s, scale);
            break;
        } else {
            fprintf(stderr, "Fix scale fail -> %d\n", s);
            sp++;
        }
    };

    if (!mp) {
#if _WIN32
        fprintf(stderr, "Unknow scale for the model (%ws)\n", modelfullpath.c_str());
#else
        fprintf(stderr, "Unknow scale for the model (%s)\n", modelfullpath.c_str());
#endif
        return -1;
    }

    if (scale == 0) {
#if _WIN32
        using string_t = std::wstring;
        using regex_t = std::wregex;
        using smatch_t = std::wsmatch;
#define STR(x) L##x
#else
        using string_t = std::string;
        using regex_t = std::regex;
        using smatch_t = std::smatch;
//#define STR(x) x
#endif
        // 获取文件名
        string_t filename = std::filesystem::path(model).filename().native();

        //regex_t re1(STR("(.+-|^)[xX]([0-9]+(\\.[0-9]+)?).*"));
        //regex_t re2(STR("(.+-|^)([0-9]+(\\.[0-9]+)?)[xX].*"));
        regex_t re1(STR("(.+-|^)[xX]([0-9]+).*"));
        regex_t re2(STR("(.+-|^)([0-9]+)[xX].*"));

        smatch_t match;
        if (std::regex_search(filename, match, re1) && match.size() > 1) {
            //scale = std::stod(match[2]);
            scale = std::stoi(match[2]);
        }
        else if (std::regex_search(filename, match, re2) && match.size() > 1) {
            //scale = std::stod(match[2]);
            scale = std::stoi(match[2]);
        }
    }

    // 倍率校验: 0/负数会让 outimage 变 0 行或负尺寸 Mat(负尺寸在 load 线程里抛
    // cv::Exception 且无人捕获 → std::terminate/SIGABRT), 过大则等于必 OOM。
    // 这里一并兜住"文件名推不出倍率(仍为 0)"的情况 —— 报错比输出 0×0 有用。
    if (scale < 1 || scale > 16) {
        fprintf(stderr, "invalid scale %d (supported 1..16)\n", scale);
        return -1;
    }


#include <cstdio>

#if _WIN32
#define FTELL _ftelli64
#define FSEEK _fseeki64
#else
#define FTELL ftello
#define FSEEK fseeko
#endif

    FSEEK(mp, 0, SEEK_END);
    long modelsize = FTELL(mp) / 1000000;
    fclose(mp);

    int cpu_count = 4;
    jobs_load = std::min(jobs_load, cpu_count);
    jobs_save = 1;

    fprintf(stderr, "busy...\n");
    {

        MNNSR mnnsr = MNNSR(color_type,decensor_mode);
        if (tilesize == 0) {
            // 自动切块: 统一 256(与 JNI 时代 GUI 默认 maxTileSize 一致, 真机验证输出正常)。
            // 修复: 旧逻辑大模型(>=24MB)给 64、小模型(<8MB)给 128, 而 64/128 时 tile 有效区
            // (tilesize-2*prepadding)过小, 边缘 tile 大量 copyMakeBorder 黑边, 拼接输出错乱;
            // 且设备端 MNN 对部分模型在 128x128 输入有推理 bug(64/256 正常), 统一 256 规避。
            tilesize = 256;
        } else if (tilesize < 0 || (tilesize > 1024 && tilesize < 2048)) {
            // 1025..2047 落在两个语义之间(既不是边长, 也不到像素预算阈值): 旧实现把它
            // 当边长, floorRung 后实际形状与用户输入无关, 且在设备上必然撞 image2d 上限
            // 回退 CPU(比纯 CPU 还慢)。负数同理, 报错比钳到 64 更有用。
            fprintf(stderr, "[err] invalid -t %d (edge 64..1024, or >=2048 as pixel budget)\n", tilesize);
            return -1;
        } else if (tilesize >= 2048) {
            // 像素量语义: -t N(>=2048) = 单 tile 最大输入像素预算,
            // 边长取 <=sqrt(N) 的最大 64 倍数(与 GUI 滑条 64 步进对齐), 钳位 [64,1024]。
            // 例: 262144 -> 512, 65536 -> 256。变长切块下实际块数仍为 ceil(W/T)*ceil(H/T) 最少值。
            long long edge = (long long)std::llround(std::sqrt((double)tilesize));
            edge = edge / 64 * 64;
            if (edge < 64) edge = 64;
            if (edge > 1024) edge = 1024;
            fprintf(stderr, "tile pixel budget %d -> tile edge %lld\n", tilesize, edge);
            tilesize = (int)edge;
        }
        if (tilesize < 64) {
            // 帮助文本旧写 32..1024, 但有效区 = tile - 2*prepadding, 32 时只剩 8px,
            // 等于全图黑边; 抬到 64 并明确告知(不是静默改值)。
            fprintf(stderr, "[warn] -t %d too small, using 64 (edge must be >= 64)\n", tilesize);
            tilesize = 64;
        }
        mnnsr.tilesize = tilesize;
        mnnsr.prepadding = prepadding;
        mnnsr.load_opt = loadOpt;   // -l 切块加载优化(0=同步, 1=预取流水线)
        mnnsr.doBlend = (blendMode == 1);       // -B 1 交叉溶解, -B 0 硬拼
        mnnsr.reflectPad = reflectPad;          // -R 镜像预扩边
        mnnsr.downscaleFilter = downscaleFilter; // -I 缩小插值核(0=AREA 1=LANCZOS4 2=CUBIC)
        if (backend_type >= 0 && backend_type <= 14)
            mnnsr.backend_type = static_cast<MNNForwardType>(backend_type);
        mnnsr.tuneMode = tuneMode;   // -T 开启 GPU 调优
        mnnsr.tuneLevel = tuneLevel; // -u 1: NORMAL 档(仅 -T 时生效)
        mnnsr.autoTile = (autoTile != 0);   // -a 自动探测最大 tile
        mnnsr.autoTileCap = autoTileCap;
        // -a 的生效上限 = min(-aN, 用户显式 -t): 只传"用户真的给了 -t"的值,
        // 否则缺省 256 会被误当成用户要求的上限, 让 -a 单独使用时探测不到更大档。
        mnnsr.userTileCap = tilesize_set ? tilesize : 0;
        mnnsr.autoTileMargin = autoTileMargin;

        //fprintf(stderr, "model loaded, %d MB, %s\n", modelsize, modelsize > 10 ? "cache" : "not cache");
        mnnsr.scale = scale;
        // 始终启用 cache(原为 modelsize>10 才缓存): 小模型同样受益于几何/算子调优缓存,
        // 且 GUI 调优管理页以 <model>.mnn.cache 存在与否显示"已调优"状态, 门槛应一致;
        // 缓存目录不可写时 MNN 仅打印警告照常运行(不致命)。
        // 返回值必须检查: load 失败(模型损坏/会话创建失败/输入形状非法)时 MNNSR 内部的
        // interpreter/session/host tensor 尚未就绪, 继续 process() 会解引用空指针(崩溃),
        // 且旧实现只在 load 内部打印一行后照常返回, 调用方误以为成功。
        if (mnnsr.load(modelfullpath, !planningOnly, true, planningOnly) != 0) {
#if _WIN32
            fprintf(stderr, "[err] load model failed: %ls\n", modelfullpath.c_str());
#else
            fprintf(stderr, "[err] load model failed: %s\n", modelfullpath.c_str());
#endif
            return -1;
        }
        if (planningOnly)
            return mnnsr.printMemoryPlan();

        // main routine
        {
            // load image
            LoadThreadParams ltp;
            if (decensor_mode == -1)
            {
                ltp.scale = scale;
                ltp.output_format = output_format;
            }
            else
                ltp.scale = 1;
            ltp.jobs_load = jobs_load;
            ltp.input_files = input_files;
            ltp.output_files = output_files;

            std::thread load_thread(load, (void *) &ltp);

            ProcThreadParams ptp;
            ptp.mnnsr = &mnnsr;
            ptp.decensor_mode = decensor_mode;

            std::thread *proc_thread;
            proc_thread = new std::thread(proc, (void *) &ptp);

            // save image
            SaveThreadParams stp;
            stp.verbose = verbose;
            stp.input_files_size = input_files.size();

            std::thread *save_thread;
            save_thread = new std::thread(save, (void *) &stp);

            // end
            load_thread.join();
            batch_start = high_resolution_clock::now();

            Task end;
            end.id = -233;

            toproc.put(end);

            proc_thread->join();
            delete proc_thread;

            tosave.put(end);

            save_thread->join();
            delete save_thread;
        }
    }


    high_resolution_clock::time_point prg_end = high_resolution_clock::now();
    duration<double> time_span = duration_cast<duration<double>>(prg_end - prg_start);
    fprintf(stderr, "Total use time: %.3lf\n", time_span.count());

    if (g_failed_results > 0) {
        fprintf(stderr, "[err] %d result(s) failed, no/bad output written for them\n",
                (int)g_failed_results);
        return 1;
    }
    return 0;
}
