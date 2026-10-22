# RealSR-NCNN-Android

[English](https://github.com/tumuyan/RealSR-NCNN-Android/blob/master/README.md)

超分辨率是指将低质量压缩图片恢复成高分辨率图片的过程，用更常见的讲法就是放大图片并降噪。  
随着移动互联网的快速发展，智能设备逐渐普及到生活的每个角落。随之而来的是大量的图像数据。有的图片本身分辨率就比较低，难以看清楚细节；有的在存储和传输的过程中被反复压缩和劣化，最终不再清晰。  
为了获得更加高质量的视觉体验，或者出于更为基本的目的看清楚图片，图像恢复/超分辨率算法应运而生。而手机作为目前我们生活中最常使用的智能设备，显然有使用这一技术的迫切需求。  

这个仓库正是为安卓设备构建的一个图像超分辨率的应用。具有如下特点：
  ✅ 内置超分算法和模型多。最初基于[RealSR-NCNN](https://github.com/nihui/realsr-ncnn-vulkan)、[SRMD-NCNN](https://github.com/nihui/srmd-ncnn-vulkan)和[waifu2x-ncnn](https://github.com/nihui/waifu2x-ncnn-vulkan)的成果，后来添加了[RealCUGAN-NCNN](https://github.com/nihui/realcugan-ncnn-vulkan)、[Anime4KCPP](https://github.com/TianZerL/Anime4KCPP)和[Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN)的模型；现在神经网络超分统一由 [MNN](https://github.com/alibaba/MNN) 后端承载。  
  ✅ 兼顾传统插值算法。包括常见的nearest、bilinear、bicubic算法，以及imagemagick的二十多种filter。  
  ✅ 内置缩小算法。除使用用户指定倍率和算法的缩小方式外，resize-ncnn设计了一种自动缩小的算法de-nearest。参见[笔记](https://note.youdao.com/s/6XlIFbWt)  
  ✅ 支持图形界面和命令行两种操作方式使用。  
  ✅ 转换结果先预览，满意再导出，不浪费存储空间。  
  ✅ 导出文件自动按照模型和时间命名，方便管理。  
  ✅ 自定义优先选用的超分算法和模型。    
  ✅ 自定义预设命令。  
  ✅ 图片处理过程完全在本地运行，无需担心隐私泄漏、服务器排队、服务收费；处理耗时取于决选择的模型、图片大小以及设备的性能。  

### 下载地址

[Github Release](https://github.com/tumuyan/RealSR-NCNN-Android/releases)  

### 仓库结构

1. RealSR-NCNN-Android-CLI 包含MNN-SR、RealCUGAN、Resize和Anime4k共4个模块，可以分别编译出对应的命令行程序，编译结果可以在安卓设备的Termux等虚拟终端中使用。其中:
   - MNN-SR 可以使用 mnn 格式的模型（包括转换成 mnn 的 Real-ESRGAN / ESRGAN 模型）。
   - RealCUGAN 可以使用ncnn格式的RealCUGAN模型。
   - Resize 可以使用了`nearest/最邻近`、`bilinear/两次线性`、`bicubic/两次立方`三种经典放大（interpolation/插值）算法，以及Lanczos插值算法相似的`avir/lancir`。特别的，nearest和bilinear可以通过`-n`参数，不使用ncnn进行运算，得到点对点放大的结果;当不使用`-n`。参数时，`-s`参数可以使用小数。
2. RealSR-NCNN-Android-GUI 可以编译出APK文件，这样用户可以在图形环境下操作。（不过他的本质就是在给上述命令行程序套壳，而不是通过JNI调用库文件）
（2026-10 已移除 Waifu2x、RealSR、SRMD 三个模块及其 `waifu2x-ncnn` / `realsr-ncnn` / `srmd-ncnn` 二进制，以及旧的 Resize-CLI 演示工程：GUI 从未接入 waifu2x（没有预设命令、没有隐藏开关），assets 里也没有 RealSR/SRMD 的模型目录，而自定义模型目录现在只扫描 `.mnn` 并只生成 MNN-SR 命令，因此这两个二进制在应用里不可达；waifu2x 与 Real-ESRGAN 模型仍可通过 MNN-SR 以 `.mnn` 形式使用；Resize-CLI 长期无法构建，功能已由 RealSR-NCNN-Android-CLI/Resize 覆盖。如仍需要这些程序，请查阅 git 历史。）

## 如何使用 RealSR-NCNN-Android-GUI

支持两种选择文件的方式：

1. 从其他应用（比如图库）分享一个或多个图片到本应用
2. 在本应用中，点击`选图`选择图片

支持两种操作方式:

1. 点击`放大`（视图片大小和设备性能需要等待不同时间——毕竟原项目是使用电脑显卡运行的）- 查看放大效果是否满意，如果满意点击`导出`保存到相册。也可以在运行前切换使用的模型。切换模型后无需重新选择图片。运行过程中点击右上角进度可以终止运行；运行过程中切换模型并点击运行，或者直接输入命令并回车，可以终止上次任务并开始执行新的任务。
2. 直接在输入框内输入命令完成调用(可以输入help查看更多信息)

应用依赖于vulkan API，所以对设备有如下要求（几年前游戏《光遇》上架时，很多人已经对vulkan有所了解了吧？）：

1. 使用了比较新的SOC。经过实际测试，骁龙853（GPU Adreno510）可以处理较小的图片
2. 系统支持vulkan。（Google在Android7.0中增加了vulkan的集成，但是您的设备厂商不一定提供了这项支持）

![](ScreenshotCHS.jpg)

## 为 RealSR-NCNN-Android-GUI 增加更多mnn模型

✨ ver 1.11 或者更高版本支持  [mnn](https://github.com/alibaba/MNN)  模型。 ver 1.12 可以通过`-c`参数或者模型文件名来指定模型的色彩空间（支持单通道模型、支持使用单通道模型输出真·彩色图片，原理见 [LLSR](https://github.com/tumuyan/LLSR?tab=readme-ov-file#%E5%AE%9E%E9%AA%8C)）。
转换模型的方法可以参考 https://mnn-docs.readthedocs.io/en/latest/tools/convert.html 模型转换工具能够将其他格式的模型（如：ONNX, TFLITE, TorchScript, Tensorflow等）转换为MNN模型

1. （首先确认你已经安装了Python环境）`pip install mnn`
2. （举例转换onnx模型到mnn格式）直接输入命令 `MNNConvert -f ONNX  --modelFile "{onnx_path}" --MNNModel "{mnn_path}"  --bizCode biz --fp16  --info  --detectSparseSpeedUp`
3. 修改mnn模型文件名，使包含缩放倍率信息，如：`4xabcdefg.mnn`或者`abc-x4-def.mnn`或者者`abc_4x_def.mnn`，并复制mnn模型到设置的自定义模型目录中。如果文件名包含关键字`Grayscale` `Gray2YCbCr` `Gray2YUV` `YCbCr` `YUV`则应用相应的色彩空间。

## 在线/脚本快速转换 mnn 模型
1. 你可以通过如下网址在线转换mnn模型。输入pth/onnx模型文件，点击按钮并等待即可得到mnn文件。下载转换好的mnn模型并复制到自定义模型目录中即可。  
https://huggingface.co/spaces/tumuyan2/model2mnn
2. 这个仓库同时也提供了Windows版本的bat，这需要一些Python的使用经验。简单讲打包下载仓库文件，在python环境中安装必要的依赖，然后打开`pth2onnx.bat`并拖入pth文件即可转换pth到onnx，同理可以用`onnx2mnn.bat`转换onnx到mnn。

## 如何编译 RealSR-NCNN-Android-GUI

从 github release 页面下载 `assets.zip` , 其中包含了模型和CLI程序, 解压并放置到如下路径, 然后使用 Android Studio 进行编译。
当前版本的下载连接为 https://github.com/tumuyan/RealSR-NCNN-Android/releases/download/1.11.1/assets.zip

```
RealSR-NCNN-Android-GUI\app\src\main\assets\
└─realsr
    │  Anime4k
    │  colors.xml
    │  delegates.xml
    │  libc++_shared.so
    │  libMNN.so
    │  libMNN_CL.so
    │  libMNN_Vulkan.so
    │  libncnn.so
    │  libnspatch.so
    │  libomp.so
    │  magick
    │  mnnsr-ncnn
    │  nsrun
    │  realcugan-ncnn
    │  resize-ncnn
    │  
    ├─models-MNN
    │      ESRGAN-MoeSR-jp_Illustration-x4.mnn
    │      
    ├─models-nose
    │      up2x-no-denoise.bin
    │      up2x-no-denoise.param
    │      
    ├─models-pro
    │      up2x-conservative.bin
    │      up2x-conservative.param
    │      up2x-denoise3x.bin
    │      up2x-denoise3x.param
    │      up2x-no-denoise.bin
    │      up2x-no-denoise.param
    │      up3x-conservative.bin
    │      up3x-conservative.param
    │      up3x-denoise3x.bin
    │      up3x-denoise3x.param
    │      up3x-no-denoise.bin
    │      up3x-no-denoise.param
    │      
    ├─models-Real-ESRGAN
    │      x2.mnn
    │      x4.mnn
    │      
    ├─models-Real-ESRGAN-anime
    │      x4.mnn
    │      
    ├─models-Real-ESRGAN-SourceBook
    │      x2.mnn
    │      
    ├─models-Real-ESRGANv2-anime
    │      x2.mnn
    │      x4.mnn
    │      
    ├─models-Real-ESRGANv3-anime
    │      x4.mnn
    │      
    ├─models-ESRGAN-Nomos8kSC
    │      x4.mnn
    │      
    ├─models-RealeSR-general-v3
    │      x4.mnn
    |
    └─models-se
           up2x-conservative.bin
           up2x-conservative.param
           up2x-denoise1x.bin
           up2x-denoise1x.param
           up2x-denoise2x.bin
           up2x-denoise2x.param
           up2x-denoise3x.bin
           up2x-denoise3x.param
           up2x-no-denoise.bin
           up2x-no-denoise.param
           up3x-conservative.bin
           up3x-conservative.param
           up3x-denoise3x.bin
           up3x-denoise3x.param
           up3x-no-denoise.bin
           up3x-no-denoise.param
           up4x-conservative.bin
           up4x-conservative.param
           up4x-denoise3x.bin
           up4x-denoise3x.param
           up4x-no-denoise.bin
           up4x-no-denoise.param
```

## 局限

这是一个非常简易的工具，在灵活和强大的同时，存在如下缺陷（并且没有计划去完善）：

### 关于批量处理

1. 可以通过打开相册-选择多个图片-分享-realsr来加载多个图片，不能在应用内选多个图片
2. 加载多个图片后，只能预览1个图片，不会显示图片列表，也无法切换显示不同图片
3. 处理结束后不会预览处理结果，会直接保存到相册
4. Magick（包含右上方快捷菜单）不支持多图处理

### 关于gif动图

1. 仅当打开1张动图时，才能以动图的方式进行处理；否则只能处理1帧
2. 无法预览动图
3. 处理结束后不会预览处理结果，会直接保存到相册
4. Magick（包含右上方快捷菜单）不支持动图处理

## 感谢

### 原始超分辨率项目

- https://github.com/xinntao/Real-ESRGAN
- https://github.com/jixiaozhong/RealSR
- https://github.com/cszn/SRMD
- https://github.com/bilibili/ailab/tree/main/Real-CUGAN
- https://github.com/bloc97/Anime4K

### ncnn项目以及模型

大部分C代码都来自nihui。由于Android直接编译比较困难，必须对项目目录做调整，因此破坏了原有Git。  

- https://github.com/nihui/realsr-ncnn-vulkan 
- https://github.com/nihui/srmd-ncnn-vulkan
- https://github.com/nihui/waifu2x-ncnn-vulkan
- https://github.com/nihui/realcugan-ncnn-vulkan
- https://github.com/TianZerL/Anime4KCPP

## 使用的其他开源项目

- [https://github.com/Tencent/ncnn](https://github.com/Tencent/ncnn)  for fast neural network inference on ALL PLATFORMS
- [https://github.com/alibaba/MNN](https://github.com/alibaba/MNN) A lightweight deep learning framework, battle-tested by business-critical use cases in Alibaba.  
- [https://github.com/nothings/stb](https://github.com/nothings/stb)  for decoding and encoding image on Linux / MacOS
- [https://github.com/tronkko/dirent](https://github.com/tronkko/dirent)  for listing files in directory on Windows
- [https://github.com/webmproject/libwebp](https://github.com/webmproject/libwebp) for encoding and decoding Webp images on ALL PLATFORMS
- [https://github.com/avaneev/avir](https://github.com/avaneev/avir) AVIR image resizing algorithm designed by Aleksey Vaneev
- [https://github.com/ImageMagick/ImageMagick6](https://github.com/ImageMagick/ImageMagick6) Use ImageMagick® to resize/convert images.
- [https://github.com/MolotovCherry/Android-ImageMagick7](https://github.com/MolotovCherry/Android-ImageMagick7) I also have use this fork [https://github.com/Miseryset/Android-ImageMagick7](https://github.com/Miseryset/Android-ImageMagick7)

## 使用的其他模型

- Real-ESRGAN 模型 [Nomos8kSC](https://github.com/Phhofm/models/tree/main/4xNomos8kSC), 由 Phhofm 训练的一个适合处理相片的模型.
- Real-ESRGAN 模型 [MoeSR](https://github.com/TeamMoeAI/MoeSR/releases/download/v1.0.0/MoeSR.models.RealESRGAN.7z) , 由luoyily训练的一个适合处理动漫图片的模型.