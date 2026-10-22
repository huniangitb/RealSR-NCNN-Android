# RealSR-NCNN-Android

[中文说明](https://github.com/tumuyan/RealSR-NCNN-Android/blob/master/README_CHS.md)  

RealSR-NCNN-Android is a simple Android application for super resolution. It started from the achievements of [Waifu2x-NCNN](https://github.com/nihui/waifu2x-ncnn-vulkan), [SRMD-NCNN](https://github.com/nihui/srmd-ncnn-vulkan), [RealCUGAN-NCNN](https://github.com/nihui/realcugan-ncnn-vulkan), [RealSR-NCNN](https://github.com/nihui/realsr-ncnn-vulkan), [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN) and [Anime4KCPP](https://github.com/TianZerL/Anime4KCPP); the neural-network super resolution is now carried by the [MNN](https://github.com/alibaba/MNN) backend.  
The application does not collect any private information from your device.  
Download: Github [Release](https://github.com/tumuyan/RealSR-NCNN-Android/releases) 

This repository contains 2 projects:  

1. RealSR-NCNN-Android-CLI can build programs that can be used by the console (for example, Termux) for Android. It contains 4 modules (Anime4k, MNN-SR, RealCUGAN and Resize)   
   - The MNN-SR program could use mnn format models (including Real-ESRGAN / ESRGAN models converted to mnn).  
   - The RealCUGAN program could use realcugan models with ncnn format.
   - The Resize program contains classical interpolation mode `nearest` `bilinear` `bicubic` and `avir` `lancir`.
2. RealSR-NCNN-Android-GUI can build a APK (has a GUI and easy to use). Actually it is a shell for the programs build from RealSR-NCNN-Android-CLI.
(The Waifu2x, RealSR and SRMD modules, their `waifu2x-ncnn` / `realsr-ncnn` / `srmd-ncnn` binaries and the old Resize-CLI demo project were removed in 2026-10: the GUI never
wired waifu2x up (no preset command, no hide toggle), it had no RealSR/SRMD models and custom model
directories now only produce `.mnn` (MNN-SR) commands, so those two binaries were unreachable;
waifu2x and Real-ESRGAN models can still be used through MNN-SR in .mnn form; Resize-CLI had been
unbuildable for a long time and RealSR-NCNN-Android-CLI/Resize covers the same functionality.
Use git history if you still need any of them.)

### How to use RealSR-NCNN-Android-GUI

Two ways of selecting files:

1. Share one or more images from other apps (e.g. Gallery) to this app
2. In this app, click `Select Image` to select an image

Two ways of running:

1. chose a model, click the `Run` button and wait some time. The photo view will show the result when the program finish its work. If you like the result, you could click the `Save` button.  
2. input shell command and enter. (You can input `help` and get more info)

input & output
![](Screenshot.jpg)

### Add more models to RealSR-NCNN-Android-GUI

RealSR-NCNN-Android-GUI could load extra models from sdcard automatily in ver 1.7.6. You could download more models from https://huggingface.co/tumuyan2/realsr-models .

1. Make a directory in sdcard.
2. Input the directory path to `Path for custom models (RealSR/ESRGAN/Waifu2x)` and save.
3. Download and copy models to the directory you make.
4. Return the main activity, then you could select the new models.

![](Screenshot_models.jpg)

### Convert models to mnn format

✨ ver 1.11 support [mnn](https://github.com/alibaba/MNN) models. MNN could support more models than ncnn. ver 1.12 could use `-c` param or model file name to config the color space.
refer to https://mnn-docs.readthedocs.io/en/latest/tools/convert.html , you could convert ONNX, TFLITE, TorchScript, Tensorflow models to mnn format.

1. `pip install mnn`
2. (for example, convert onnx to mnn) `MNNConvert -f ONNX  --modelFile "{onnx_path}" --MNNModel "{mnn_path}"  --bizCode biz --fp16  --info  --detectSparseSpeedUp`
3. modify mnn model filename, contains scale info just like`4xabcdefg.mnn` `abc-x4-def.mnn` or `abc_4x_def.mnn`, copy to your custom model folder. If the filename contains `Grayscale` `Gray2YCbCr` `Gray2YUV` `YCbCr` `YUV`, the App will apply these color space.

## How to build RealSR-NCNN-Android-GUI

Build `RealSR-NCNN-Android-CLI` by yourself or download `assets.zip` from github release page, the zip file contains models & ELF files. Unzip and put them to this folder, then build it with Android Studio. 
The direct download link for current version: https://github.com/tumuyan/RealSR-NCNN-Android/releases/download/1.11.1/assets.zip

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

## Limitations

This is a very simple tool, flexible and powerful, has the following shortcomings (and there are no plans for improvement):

### About Batch Processing

1. You can load multiple images by opening the album, selecting multiple pictures, sharing, and choosing realsr, but you cannot select multiple images within the app.
2. After loading multiple images, only one image can be previewed; there is no image list.
3. After processing, the results will not be previewed and will be saved directly to the album.
4. Magick (including the quick menu in the top right corner) does not support batch processing.

### About GIF Animation

1. Processing can only be done in GIF animation mode when one GIF is opened; otherwise, only one frame can be processed.
2. GIFs cannot be previewed.
3. After processing is complete, the results will not be previewed and will be saved directly to the album.
4. Magick (including the quick menu in the top right corner) does not support GIF processing.

## Acknowledgement

### original super-resolution projects

- https://github.com/xinntao/Real-ESRGAN
- https://github.com/jixiaozhong/RealSR
- https://github.com/cszn/SRMD
- https://github.com/bilibili/ailab/tree/main/Real-CUGAN
- https://github.com/bloc97/Anime4K

### ncnn projects and models

Most of the C code is copied from Nihui, cause of the directory structure had to be adjusted, the original git was broken  

- https://github.com/nihui/realsr-ncnn-vulkan
- https://github.com/nihui/srmd-ncnn-vulkan
- https://github.com/nihui/waifu2x-ncnn-vulkan
- https://github.com/nihui/realcugan-ncnn-vulkan
- https://github.com/TianZerL/Anime4KCPP

## Others Open-Source Code Used

- [https://github.com/Tencent/ncnn](https://github.com/Tencent/ncnn)  for fast neural network inference on ALL PLATFORMS
- [https://github.com/alibaba/MNN](https://github.com/alibaba/MNN) A lightweight deep learning framework, battle-tested by business-critical use cases in Alibaba.  
- [https://github.com/nothings/stb](https://github.com/nothings/stb)  for decoding and encoding image on Linux / MacOS
- [https://github.com/tronkko/dirent](https://github.com/tronkko/dirent)  for listing files in directory on Windows
- [https://github.com/webmproject/libwebp](https://github.com/webmproject/libwebp) for encoding and decoding Webp images on ALL PLATFORMS
- [https://github.com/avaneev/avir](https://github.com/avaneev/avir) AVIR image resizing algorithm designed by Aleksey Vaneev
- [https://github.com/ImageMagick/ImageMagick6](https://github.com/ImageMagick/ImageMagick6) Use ImageMagick® to resize/convert images.
- [https://github.com/MolotovCherry/Android-ImageMagick7](https://github.com/MolotovCherry/Android-ImageMagick7)  I also have use this fork [https://github.com/Miseryset/Android-ImageMagick7](https://github.com/Miseryset/Android-ImageMagick7)

## Others packaged models

- Real-ESRGAN model [Nomos8kSC](https://github.com/Phhofm/models/tree/main/4xNomos8kSC) trained by Phhofm.  
- Real-ESRGAN model [MoeSR](https://github.com/TeamMoeAI/MoeSR/releases/download/v1.0.0/MoeSR.models.RealESRGAN.7z) trained by luoyily.