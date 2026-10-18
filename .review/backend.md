# MNNSR / MNN-SR 后端只读审查报告

审查对象：`RealSR-NCNN-Android-CLI/MNN-SR/src/main/jni/`（mnnsr.cpp / main.cpp / dcp.cpp / mnnsr.h / mnn_utils.hpp / dcp.h / CMakeLists.txt）
及依赖 `RealSR-NCNN-Android-CLI/common/{image_processor.h,filesystem_utils.h}`。基线 `f1dd46b`+`4fd8195`（jni 源码无未提交改动）。
已读 CLAUDE.md 全文；其中明确记录为「已验收/已知边界」的设计（CL 错误不传播、fork 隔离探测、只取最优值缓存、`-A` 语义、
`-l 1` 收益上限）不重复报为缺陷。

## 结论摘要

| P0 | P1 | P2 | P3 |
|---|---|---|---|
| 1 | 6 | 9 | 7 |

**最重要的一条**：`runGroup` 的 `return -1` 只退出 lambda，两个调用点（mnnsr.cpp:2122/2125）丢弃返回值，`process()`
末尾也没有 `if (runFailed_) return -1`。于是 CLAUDE 记载的「健壮性补丁：失败中止」在 process 内部**整体失效**：GPU 失败后
继续跑完剩余形状组、最终返回 0，未初始化像素的半成品被当成功写盘；`-l 1` 下预取 worker 已退出而主线程继续投递任务，
`waitPfIdle()` 会永久阻塞。其余重点：`load()` 返回值被丢弃 + MNNSR 成员未初始化（坏模型即空指针崩溃）、`sprintf` 写 256
字节栈缓冲（长 `-m` 栈溢出）、`create_directory_recursive` 用 `system()`（命令注入）、写盘/解码失败不计入退出码、
DCP 分支（`-d N`）空指针检查缺失且 `backend_type` 从未赋值、`IMREAD_UNCHANGED` 丢弃 EXIF 方向。

## P0

### P0-1 `runGroup` 失败返回值被丢弃：失败后继续推理、最终返回 0（半成品写盘），`-l 1` 下可永久阻塞

位置：mnnsr.cpp:2118-2126、失败返回点 1866-1873 / 1878-1885 / 1954-1961 / 2081-2086、mnnsr.cpp:2104-2106

```cpp
// mnnsr.cpp:2118
        return 0;   // 返回值仅用于提前中止的语义(调用方忽略); 显式给全路径返回值, 避免 -Wreturn-type
    };
    if (ascShapeOrder) { for (auto &kv : groups) runGroup(kv); }        // 2122 返回值丢弃
    else { for (auto it = groups.rbegin(); it != groups.rend(); ++it) runGroup(*it); }  // 2125 丢弃
```
```cpp
// mnnsr.cpp:1954  同型失败点共 5 处（copyFromHostTensor / runSession / 全零 tile / 进度回调取消 / 尺寸不符）
            if (cv::countNonZero(outputTile.reshape(1)) == 0) {
                fprintf(stderr, "\n[err] corrupt zero tile ...\n");
                runFailed_ = true;
                cancelFlag_ = true;   // PfGuard 负责 join 预取线程
                return -1;            // ← 只退出 lambda
            }
```

问题：① 失败后 for 循环继续处理下一形状组，剩余 tile 继续推理；`outimage` 由 main.cpp:322 `cv::Mat(rows, cols, CV_8UC3)`
分配（未清零），未被写到的区域保持未初始化内存。process() 末尾（mnnsr.cpp:2279）无条件 `return 0`，main.cpp:377 的
`process(...) != 0` 不触发 → `save()` 落盘并打印 `[done]`、退出码 0，与 CLAUDE 的「失败不写 cache / outimage.release()」
完全相反。`-B 1`（默认）下只有 `weightMap>0.5` 的像素被归一化写入，其余是随机像素。
② `-l 1`：`cancelFlag_=true` 后 worker 在下一次唤醒时 `break` 退出；主线程仍在下一组 `postJob()`（mnnsr.cpp:1799-1807）
把 `pfHasJob` 置 true 并 notify，但已无消费者 → mnnsr.cpp:2106 `waitPfIdle()` 的谓词 `!pfBusy && !pfHasJob` 永不成立 →
CLI 永久挂起（GUI 卡在进度条）；同一路径还会用未预取的旧 tensor 推理（`filled` 仍为 true），产生错块。

建议：mnnsr.cpp:2120-2126 改 `for (...) if (runGroup(*it) != 0) break;`，并在组循环之后、blend 归一化之前加
`if (runFailed_) return -1;`（让 1905-1909 的 `scale_checked` 早退也置 `runFailed_`）；置 `cancelFlag_=true` 处补
`pfCv.notify_all()`（1871/1883/1958/2084），`waitPfIdle` 谓词改 `(!pfBusy && !pfHasJob) || pfQuit || cancelFlag_`。

## P1

### P1-1 `mnnsr.load()` 返回值被丢弃 + MNNSR 成员未初始化 → 坏模型/坏 session 空指针崩溃

位置：main.cpp:977；mnnsr.cpp:59-79、81-92、223-226、323-333；mnnsr.h:183-188

```cpp
// main.cpp:977
        mnnsr.load(modelfullpath, true);       // 返回值未检查
// mnnsr.cpp:59-64  构造只设 color/decensor/dcp，interpreter/session/input_tensor 均未初始化
MNNSR::MNNSR(int color_type, int decensor_mode) {
    this->decensor_mode = decensor_mode;
    if (decensor_mode > 0) { dcp = new DCP(); return; }
    color = static_cast<ColorType>(color_type);
// mnnsr.cpp:86-89  析构无条件使用
    MNN::Tensor::destroy(input_tensor);
    interpreter->releaseSession(session);
```

问题：`load()` 在 interpreter 为空（223-226）、session 为空（323-326）、输入非 4 维（330-333）三种情况返回 -1，
此时 `input_tensor/output_tensor/session/interpreter` 都是**未初始化成员**。main 忽略返回值继续 `process()` →
`TensorToCvMat()` 解引用野指针；即使不崩，`~MNNSR` 也会 `Tensor::destroy(野指针)`。换错模型或资产缺失即可触发。
建议：mnnsr.h 给全部裸指针 `= nullptr`；`~MNNSR` 判空；main.cpp:977 改
`if (mnnsr.load(...) != 0) { fprintf(stderr, "[err] load model failed\n"); return -1; }`。

### P1-2 `sprintf` 写入 256 字节栈缓冲：长 `-m` 路径栈溢出

位置：main.cpp:841-845（循环内 860 同）

```cpp
    char modelpath[256];
    if (model.ends_with(".mnn"))
        sprintf(modelpath, "%s", model.c_str());
    else
        sprintf(modelpath, "%s/x%d.mnn", model.c_str(), scale);
```

问题：`model` 来自 `-m` 且长度无上限，`sprintf` 无界写栈；绝对路径超过 251 字节即栈溢出（未开 stack-protector 时是
静默内存破坏）。Windows 分支用的是有界 `swprintf(modelpath, 256, ...)`，只有 POSIX 分支有洞。
建议：`std::string modelpath = model.ends_with(".mnn") ? model : model + "/x" + std::to_string(scale) + ".mnn";`，
循环内 855/860 同样处理（`sanitize_filepath` 接 `path_t`，无需改签名）。

### P1-3 `create_directory_recursive` 用 `system()` 拼命令：命令注入 + 含引号路径失败

位置：image_processor.h:238-243（调用点 258、293）

```cpp
static int create_directory_recursive(const path_t& dirpath)
{
    std::string cmd = "mkdir -p \"" + dirpath + "\"";
    return system(cmd.c_str());
}
```

问题：`dirpath` 来自 `-o` 或由 `-p` 命名模板派生的输出目录，未转义。`-o '/tmp/a";id>/tmp/pwned;"'` 执行任意命令；
更常见的是路径含 `"`、`$`、反引号时 mkdir 失败或建错目录。这是所有 CLI 后端共用的头文件。
建议：非 Windows 分支改 `std::filesystem::create_directories(dirpath)`（C++20，main.cpp:9 已在用 `<filesystem>`）。

### P1-4 写盘失败 / 解码失败不计入 `g_failed_results`：退出码 0 但文件缺失

位置：main.cpp:49-52（契约注释）、417（唯一自增点）、475-481、266-274、312-320

```cpp
// main.cpp:49  注释声明的契约
// 失败结果计数(proc 推理失败/outimage 置空/save 写盘失败): 终局决定进程退出码。
// main.cpp:475  实际只有 outimage 为空时计数（417），imwrite 失败只打印
        } else {
            fprintf(stderr, "save result failed: %s\n", v.outpath.c_str());
        }
```

问题：`imwrite` 返回 false（磁盘满、只读目录、`.gif` 等不支持的扩展）不计数；`load()` 里 `imread` 失败（266-274）
与不支持通道数（312-320）也是 `continue` 不计数 → main.cpp:1035 的 `return 1` 不触发，GUI/脚本判定成功而输出缺失。
建议：475-481 else 分支、266-274 与 312-320 的 `continue` 前均 `g_failed_results++;`。

### P1-5 DCP 分支（`-d N`, N>0）空指针未返回 + `backend_type` 从未赋值（UB）

位置：dcp.cpp:66-88、dcp.cpp:55、dcp.h:76、mnnsr.cpp:61-64

```cpp
// dcp.cpp:66-88
    interpreter = MNN::Interpreter::createFromFile((modelpath).c_str());
    if (interpreter == nullptr) { fprintf(stderr, "interpreter null\n"); }   // 只打印，不 return
    ...
    session = interpreter->createSession(config);      // 85 空指针解引用
// dcp.cpp:55   dcp.h:76 的成员，全仓库无任何赋值（grep 确认）
    config.type = backend_type;
```

问题：模型损坏时 interpreter 为空仍继续 `setCacheFile`/`createSession`；session 为空仍继续 `getSessionInputAll(session)`。
另外 `MNNSR::MNNSR` 在 `decensor_mode>0` 时直接 return（mnnsr.cpp:61-64），main.cpp:965 只写 `mnnsr.backend_type`，
**DCP::backend_type 永远是未初始化值** → `config.type` 随机，可能落到不存在的后端。
建议：dcp.cpp 两处 null 后 `return -1`；mnnsr.cpp:62 创建 DCP 时传后端（或 `MNNSR::load` 转发前 `dcp->backend_type = backend_type;`），
dcp.h:76 给默认值 `MNN_FORWARD_OPENCL`。

### P1-6 `IMREAD_UNCHANGED` 丢弃 EXIF 方向：手机竖拍照片输出被旋转

位置：main.cpp:264（Windows 262 同）

```cpp
        #else
           image = imread(imagepath, IMREAD_UNCHANGED);
        #endif
```

问题：OpenCV 文档明确 `IMREAD_UNCHANGED` 忽略 EXIF orientation（`3rdparty/OpenCV-android-sdk/sdk/native/jni/include/opencv2/imgcodecs.hpp:69`
「Ignore EXIF orientation」、261-263「except if ... IMREAD_UNCHANGED are passed」）。GUI 侧 JPEG 是原字节复制
（MainActivityFiles.kt:389-404「非 HEIF/AVIF: 直接复制」），EXIF 保留在 input.png 中 → 竖拍（Orientation=6/8）照片被横向处理。
建议：读入后按 EXIF tag 0x0112 旋转（`cv::rotate`）；最小实现：`imread(path, IMREAD_UNCHANGED)` 后再用
`cv::imdecode(bytes, IMREAD_COLOR)` 取一次行列数，若与前者互换则 `cv::rotate(raw, raw, ROTATE_90_CLOCKWISE)`。

## P2

### P2-1 `-P` 未校验：负值或大于 tile/2 时 `cv::Rect` 断言崩溃

位置：main.cpp:681-684、mnnsr.cpp:1348、1556-1559、1969-1977

```cpp
// main.cpp:681
            case 'P': prepadding = atoi(optarg);   // 无范围检查
// mnnsr.cpp:1969
            int out_tile_x0 = (tj.lpad + tj.x0 + srcOff - tj.inX0) * scale;
            cv::Rect cropRect(out_tile_x0, out_tile_y0, out_tile_w, out_tile_h);
            cv::Mat croppedTile = outputTile(cropRect);   // 1977 越界即 CV_Assert 抛异常
```

问题：`-P -5` → `cl=-5`、`inX0=x0+5` → `out_tile_x0=-5*scale`（负）→ 断言失败 → 未捕获 `cv::Exception` → proc 线程
`std::terminate`。`-P 250 -t 256` → `capOf()` 钳到 32，内容 32+2×250 远超 `shapeTile=256`（1556-1559 把 inW 钳到 256），
`out_tile_x0+out_tile_w=282*scale > outputTile.cols` → 同样断言。
建议：解析后 `if (prepadding < 0 || prepadding > 64) return -1;`；mnnsr.cpp:1548-1559 加
`if (tj.w + cl + cr > shapeTile) cl = cr = std::max(0, (shapeTile - tj.w) / 2);`。

### P2-2 切块缓存读缓冲 1024 字节：大 rung 表被截断 → 每次运行都重探

位置：mnnsr.cpp:402-406、455-456

```cpp
    char line[1024];
    if (!fgets(line, sizeof(line), fp)) {
```

问题：`-a 8192` 时 rung 最多 128 项，v5 每项 `8128:-1`（7~9B）→ 整行 >1024B，`fgets` 截断后 `rungs.back() != maxSafe`
恒成立 → `return 0` → 每次启动重探（CLAUDE 记录探测 7~10s，纯损失）。建议：`char line[4096];`（或 ifstream+getline），
并在 455 行对截断情形打印一次诊断。

### P2-3 `-a` 完全忽略用户 `-t`；缓存命中时忽略 `-aN` 上限（与 mnnsr.h 契约矛盾）

位置：mnnsr.cpp:276-281、288、905-907；mnnsr.h:126-128

```cpp
// mnnsr.h:126-128 契约：生效值取 min(用户 -t, cap) 范围内最大安全 rung
// mnnsr.cpp:277-281 实现：cached 直接覆盖 tilesize
        int cached = readTileCache(modelpath_);
        if (cached > 0) { tilesize = (uint)cached; }
```

问题：`-t 256 -a`（或用 `-a256` 而缓存由 `-a1024` 留下）→ 实际用缓存里的 1024，突破用户显式给的内存上限。
建议：`tilesize = (uint)std::min({cached, userT, autoTileCap/64*64})`，并把同一 lim 传给 `readTileCache` 的 rung 裁剪。

### P2-4 blend 全图浮点缓冲：默认开启时 15 字节/输出像素（大图 OOM）

位置：mnnsr.cpp:1608-1616

```cpp
    if (doBlend) {
        accum.create(outHeight, outWidth, CV_32FC3);
        weightMap.create(outHeight, outWidth, CV_32FC1);
```

问题：`doBlend` 默认 true（main.cpp:532）。CLAUDE 的验收用例 2048²×4 = 8192² 输出 → 805MB + 268MB ≈ **1.07GB**
宿主内存（另有 outimage 200MB 与模型）。`bad_alloc` 未捕获 → 整批终止。
建议：按输出行块（如 256 行）分条带累积、写完即归一化落盘；或 `accum` 改 `CV_16UC3`（8B/px）；或超大图自动降级 `-B 0`。

### P2-5 blend 归一化逐像素 `at<>`（全图 O(n) + 边界检查）

位置：mnnsr.cpp:2137-2156

```cpp
        for (int yy = 0; yy < outHeight; yy++)
            for (int xx = 0; xx < outWidth; xx++) {
                float w = weightMap.at<float>(yy, xx);
                if (w > 0.5f) { cv::Vec3f a = accum.at<cv::Vec3f>(yy, xx); ... }
```

问题：8192² = 6710 万像素 × 2 次 `at<>`（含 step 乘加与调试断言）+ 3 次除法，纯 CPU 串行。
建议：行指针遍历（`weightMap.ptr<float>(yy)` / `accum.ptr<cv::Vec3f>(yy)`），除法改乘 `1.f/w`；与 P2-4 一起改。

### P2-6 `writeTileCache` 非原子；`probedRungs_` 为空时写出 `v5 0 -1` 垃圾缓存

位置：mnnsr.cpp:482-502、2248-2276、298-301

```cpp
    FILE *fp = fopen(f.c_str(), "w");          // 先截断再逐段写，崩溃/被杀即半截文件
    fprintf(fp, "v5 %d %d ", probedMaxRung_, adaptiveMargin_);
```

问题：① 写盘中途被杀（GUI 停止/低内存）留下半截文件；读取端大多能靠 `rungs.back()!=maxSafe` 拒绝，但 `maxSafe=64`
时 `"v5 64 0 64:6"`（`64:62` 被截）仍通过校验并记入错误代价，影响形状选择；② 探测失败（298-301 只打印 keep tile）时
`autoTile` 仍为 true、`probedMaxRung_=0`、`probedRungs_` 为空 → process 末尾写出 `v5 0 -1`。
建议：写临时文件 + `rename()` 原子替换；写前 `if (probedRungs_.empty() || probedMaxRung_ < 64) return;`。

### P2-7 探测子进程无超时：驱动卡死时 CLI 永久挂起

位置：mnnsr.cpp:871-902

```cpp
        int st = 0;
        if (waitpid(pid, &st, 0) < 0)      // 阻塞等待，无超时
            return 1;
```

问题：CLAUDE 已记录 OpenCL 失败会崩在驱动内部；同样可能**卡死**（驱动自旋/等 fence），父进程永远阻塞在 waitpid，
GUI 显示"探测中"永不结束。（僵尸不是问题：每条路径都 waitpid 了。）建议：`waitpid(pid,&st,WNOHANG)` 轮询 + 单调时钟
超时（`r<=512 ? 60s : 180s`），超时 `kill(pid,SIGKILL)` 后再 waitpid，按 fail 处理该 rung。

### P2-8 `DCP::process` 忽略 `copyFromHostTensor` 返回值，且不按输入尺寸 resize session

位置：dcp.cpp:193-213

```cpp
    pretreat_->convert(paddedTile.data, paddedTile.cols, paddedTile.rows,
                       paddedTile.cols * paddedTile.channels(), input_tensor);
    bool r = interpreter_input->copyFromHostTensor(input_tensor);   // 201 结果未使用
```

问题：`r` 只赋值不使用；输入尺寸由 `predict_region` 固定 resize 到 256，与 `DCP::tilesize=256` 恰好相等才不出错 ——
任一侧改变即让 `convert` 按源尺寸向不同尺寸的目标 tensor 写入/越界采样。建议：`process()` 开头按
`inimage.rows/cols` `resizeTensor` + 重建 host tensor；`if (!copyFromHostTensor(...)) return -1;`。

### P2-9 Windows 分支 getopt 串缺 9 个选项：整个 CLI 直接失败（而非忽略）

位置：main.cpp:542（Windows）vs main.cpp:606（POSIX）

```cpp
    while ((opt = getopt(argc, argv, L"b:i:o:s:c:d:t:m:g:j:f:vxhk:e:p:")) != (wchar_t)-1)   // 缺 a A T P l B R r I u
```

问题：CLAUDE 记为"遗留"但严重度被低估：缺项时 getopt 返回 `L'?'` → `default: print_usage(); return -1;`，Windows 用户
只要命令串含 `-P/-B/-l/-R/-I/-T/-a/-A/-u` 任一就整体失败，而 GUI 生成的命令串必带 `-P`。
建议：补齐 Windows 串（`a::` 可选参数需在自实现 getopt 里处理：可先只加 `a`，case 内读 `optarg` 判空，或改 `-a N` 必选）。

## P3

### P3-1 `mnnsr.backend_type` 在 `-b` 越界时保持未初始化（UB）
位置：mnnsr.h:178、main.cpp:964-965。`-b 15` 时 `if (backend_type >= 0 && backend_type <= 14)` 不成立，成员保持未初始化，
随后 mnnsr.cpp:178 `config.type`、`gpuBackendTag()` 都读它。建议 mnnsr.h:178 改
`MNNForwardType backend_type = MNN_FORWARD_OPENCL;`，else 分支打印 `invalid -b, keep OPENCL`。

### P3-2 `runRung` 早退路径泄漏 session 与 `tlog` 句柄
位置：mnnsr.cpp:737-739、760/767/771/774/779/790/792/802/808/817、857（唯一 releaseSession）。fork 子进程里无所谓
（马上 `_exit`），但 Windows 与 `fork` 失败的回退路径（867-869、876-877）是进程内执行，每个失败 rung 泄漏一个 session + 一个 fd。
建议：`std::unique_ptr<FILE, decltype(&fclose)>` + RAII session guard，或统一走 `fail:` 标签。

### P3-3 `decensor` 里 `log(scale)` 除零 → `(int)inf` UB
位置：mnnsr.cpp:2698-2699。`-s 1 -d 0` 时 `log(scale)==0` → 除零得 inf → `(int)inf` 是 UB（实测被 `max(1,·)` 掩盖但不可依赖）。
建议：`int loops = (scale > 1) ? std::max(1, (int)std::lround(std::log((double)MosaicResolutionOfImage)/std::log((double)scale))) : 1;`

### P3-4 DCP 用显式析构、从不释放；`prepadding` 成员未初始化
位置：mnnsr.cpp:83（`dcp->~DCP();`）、dcp.h:71（`int prepadding;` 无人读写）。显式析构但不 `delete` → DCP 对象（含两个
shared_ptr）内存泄漏。建议 `delete dcp; dcp = nullptr;`，并删除 dcp.h:71。

### P3-5 帮助文本与实际行为不符 / 死代码
位置：main.cpp:139-140（`-t` 写「32..1024: legacy fixed edge length」）vs main.cpp:956-957（`<64` 被钳到 64）；
main.cpp:606 与 629-632（`-j` 在串里但 case 被注释 → 静默吞参数）；main.cpp:928（`modelsize` 无人使用）；
mnnsr.cpp:1735/2112（`sessInf` 只自增不读）。建议：改帮助文本、`-j` 要么删出 optstring 要么补解析、删死变量。

### P3-6 `cmake_minimum_required(VERSION 3.5)` 低于 NDK 30 工具链门槛
位置：CMakeLists.txt:1。NDK 30 的 `build/cmake/android.toolchain.cmake:35` 是 `cmake_minimum_required(VERSION 3.10.0)`，
本机 SDK 自带 CMake 4.1.2 对 3.5 打印「Compatibility with CMake < 3.10 will be removed」（已实测配置仍成功）。
建议改 `VERSION 3.22`（与 SDK 内 3.22.1 对齐），避免未来 CMake 硬失败。

### P3-7 `filesystem_utils.h` 路径工具对异常输入静默降级
位置：filesystem_utils.h:108-115、182-188。`get_file_extension` 用整串 `rfind('.')`，`dir.v2/out` 这类路径返回
`"v2/out"` 当扩展名（main.cpp:744 的格式推断随之错判）；`sanitize_filepath` 在不可读时静默拼上可执行目录，模型路径
打错时报错信息指向另一处。建议：仅当点位于最后一个路径分隔符之后才算扩展名；`sanitize_filepath` 拼接前打印 warn。

## 待确认

1. **调优回调的线程归属**：mnnsr.cpp:257-268 写 `tuningReported_/tuneDone_/tuneTotal_`（普通 int/bool）并调用
   `progressCallback_`；若 MNN 调优在 worker 线程触发，则与主线程 2216 的读取、proc 线程 2081 的调用构成数据竞争。
   MNN 侧回调线程不在本仓库，未验证。
2. **`-l 1` 下两个线程共用 `pretreat_`**：convertTile 按 `dst == input_tensor2` 选 ImageProcess（1623-1624），但
   `std::swap(cur, nxt)` 后 worker 拿到 `input_tensor` → 用主线程的 `pretreat_`。当前靠时序（主线程此时不 convert）
   成立，是隐式契约；改动 `filled` 逻辑即成真实竞态。建议按 tensor 指针固定绑定 ImageProcess。
3. **`MNN_SR_FIXED_SHAPE=1` 与探针的一致性**：fixedShape 让输入恒为 `tilesize²`，与探针验证的 rung 集合不同源，
   1503 注释自述"可能越界读扩边图"，未验证。
4. **`readTileCache` 的数值容错**：`strtod` 接受 `1e999`（inf）并写入代价表，当前只影响形状选择（inf 档不会被选），
   是否要显式 `!std::isfinite(ms)` 拒绝待定。

## 建议的修复顺序（前 5）

1. **P0-1** mnnsr.cpp:2120-2126 + 2279：检查 `runGroup` 返回值并 `break`，组循环后 `if (runFailed_) return -1;`；
   置 `cancelFlag_` 处 `pfCv.notify_all()`、放宽 `waitPfIdle` 谓词。唯一会让"错误输出被当成功保存"的项。
2. **P1-1** mnnsr.h 指针 `= nullptr` + `~MNNSR` 判空 + main.cpp:977 检查 `load()`（3 行，消除换模型即崩）。
3. **P1-3** image_processor.h:240 改 `std::filesystem::create_directories`（1 行，消除命令注入并修好含引号路径）。
4. **P1-2** main.cpp:841-845 用 `std::string` 替换 `sprintf` 到栈缓冲（消除栈溢出）。
5. **P1-4** main.cpp:475-481 / 266-274 补 `g_failed_results++`（让写盘/解码失败真正反映到退出码）。

紧随其后：P1-5（DCP 空指针 + backend_type）、P1-6（EXIF）、P2-1（`-P` 校验，1 行）。
