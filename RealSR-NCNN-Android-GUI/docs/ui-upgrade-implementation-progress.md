# UI 与依赖升级实施记录

目标：实施 2026-12-06 调研中的 Miuix rc05 迁移、实际执行一致性、耗时文件操作、预览与布局改进，并删除已无用途的主程序依赖。保留工作区已有原生后端与内存规划改动。

1. 迁移构建依赖：Miuix rc05 / icons-symbol，Kotlin 2.5，AGP 9.4.1，SDK 37.2；替换窗口主题后删除 Material/AppCompat，修正测试依赖作用域。验收：解析出的依赖图、debug 与启用 R8 的 release 构建通过。
2. 修复命令与配置一致性：只展示有执行命令的模型/倍率组合，保存设置后统一刷新执行字段。验收：倍率映射回归测试和同 Activity 保存生效检查。
3. 文件操作移到后台：导入/转码/保存显示状态，操作互斥并可取消；导入失败保留原输入。验收：单元测试、真机选图/保存和取消检查。
4. 预览与页面改进：按内容版本刷新，异步全屏比较；宽屏参数/预览双栏、折叠诊断日志；设置常用优先与标签草稿保护。验收：窄/宽屏、深/浅色截图与交互检查。
5. 汇总验证与独立复核：单测、lint、debug/release、设备启动和主流程；修复复核中的实际问题。验收：保存命令结果、剩余限制和最终依赖清单。

计划复核：采用已有 Activity/Service/Pager 所有权，不引入新的导航库或 Glass；targetSdk 与原生 CLI 工具链升级另行处理。文件导入需先暂存，避免异步取消毁掉旧输入；依赖删除必须先去掉 XML 主题引用。基线副本在 `/tmp/realsr-ui-implementation-baseline`，用于区分本轮修改和原有未提交工作。

## 最终审查结果（2026-12-07）

实施与复核已完成。本轮唯一确认的回归是 URI 恢复逻辑会把任意 provider 的数字路径末段误当成 MediaStore 图片 ID；现已限制为 `content://media` 下可识别的 Photo Picker / `images/media/<id>` 路径，并在恢复时保留 MediaStore 卷名。新增 `ImageUriRecoveryTest` 覆盖普通 provider、无效路径、错误 scheme、Photo Picker、external 和可移动卷；修复后的用例通过，独立复核确认卷名与旧版 API 分支行为正确。

其他复核结果：UI 独立审查及浅色/深色设置页、首页截图检查没有发现新的可复现回归；设置未修改时保存悬浮按钮隐藏；展开日志容器已降低明暗对比，浅色正文对比度约 6:1。MNN 补丁通过文档基线的 `git apply --check`，独立审查未发现 OpenCL/Vulkan 内存核算问题。命令和文件名规范化也统一使用 `Locale.ROOT`。

相对调研报告中的改版前评分，已检查页面的复评分如下；分数仅覆盖当前平板截图及实际检查过的处理状态：

| 方面 | 改版前 → 复评 | 可见证据 |
|---|---:|---|
| 层级 | 3 → 4 | 首页直接从“输入图片”和方案操作开始，没有会挤压内容的页面大标题；预览与诊断区次于主要操作。 |
| 字体 | 3 → 3 | 页面标题、分组标题、正文层次稳定；设置输入框填入值后仍显示字段标签。 |
| 颜色 | 3 → 4 | 展开日志使用独立的低亮度容器，浅色正文测得约 6:1；浅色/深色页面均已查看。 |
| 间距 | 2 → 3 | 参数、预览与设置项分组明确；平板行距一致，未发现控件挤压或标题换行错位。 |
| 状态 | 2 → 4 | 处理时输入预览保持可见并提供单一进度/取消状态；保存按钮仅在存在待保存修改时出现。 |
| 可访问性 | 2 → 3 | 已检查到的正文对比度达标，输入框标签持续可见；TalkBack、键盘和大字号尚未覆盖。 |
| 文案 | 3 → 3 | 主要操作和状态用语清楚；专家参数及模型描述仍保留技术用语。 |

复评分没有发现需要继续修补的 2 分或更低项。可访问性分数只代表已查看的视觉项目，不代表 TalkBack/键盘审计通过。

验证通过：

- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`
- 使用本地 USB 设备 `64a4bad0` 安装并运行 instrumentation tests：8/8 通过；未使用网络 ADB 设备。
- `git diff --check -- RealSR-NCNN-Android-GUI`

截图：`/tmp/realsr-audit-home.png`、`/tmp/realsr-audit-settings.png`、`/tmp/realsr-audit-settings-dark.png`。设备复核覆盖当前连接的平板和本次检查到的浅/深色页面；尚未覆盖其他厂商设备、TalkBack/键盘、大字号和所有错误状态。构建输出只有既有 Android API 弃用警告。工作区中的其他未提交 UI、CLI、MNN 改动均保留，未清理、回滚或提交。

## 全屏预览与处理中状态收尾（2026-12-13）

根据主屏复验补充了设备回归检查：当前主页所选倍率只出现一次；全屏比较的视口覆盖窗口至少 95%，并通过实屏四角像素确认图片铺到边缘。全屏入口使用预热的输入/输出比较位图，首次打开等待标签可见小于 1 秒，关闭后再次打开也可用。移除了全屏预览的外层圆角裁切；打开时先以 `CENTER_CROP` 比例铺满视口，同时将最小缩放保留为 `CENTER_INSIDE`，用户可缩小查看整张原图。处理前的 Canvas 预览和实时图层使用相同的居中裁切方式，避免加载切换时拉伸图片。比较拖柄和“原图 / 处理结果”浮标仍覆盖在图像上方。

处理中设备检查确认输入图片仍保持可见、遮罩只覆盖图片像素且亮度在脉动，任务结束后遮罩清除。主页不再额外显示输入文件摘要；图片下方的分辨率/完成提示保持单份显示，应用名标题保留。

2026-12-13 使用本地 USB 设备 `64a4bad0` 的主显示屏 display 0 完成 `:app:connectedDebugAndroidTest`，12/12 项通过，包含以上处理状态、重复内容与全屏边缘检查。之后的设备检查确认 `settings get global overlay_display_devices` 为 `null`，唯一活动显示器为 display 0，应用焦点回到主 Activity；第三方悬浮窗 `com.omarea.vtools` 的 `SYSTEM_ALERT_WINDOW` app-op 为 `ignore`。最终主屏空闲截图为 `/tmp/realsr-closeout-main-final.png`。

收尾构建通过 `:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest` 与 `:app:assembleRelease`；随后重新运行主屏 `:app:connectedDebugAndroidTest`，12/12 通过，包括打开时裁切铺满、缩小到完整图像和四角无黑边检查。默认全屏视图仍会按屏幕比例裁掉不匹配的照片边缘，以满足铺满屏幕的要求；用户可以缩小查看完整画幅。边缘设备用例使用纯色图片验证显示范围，尚未人工评估真实照片初始裁切对构图的影响。主屏当前停留在应用主页，未启用虚拟显示屏。

最后复核发现 `setMinimumDpi(40)` 也限制最大缩放；低分辨率照片原先可能无法达到铺满屏幕所需倍率。全屏预览现在会按需提高最大倍率，保留缩小查看原图的最小倍率。将全屏回归图片降为 256×128 后，主屏设备检查通过最大倍率、初始铺满、四角图像像素和缩小查看完整图像的断言。之后重新运行以上单元测试、lint、debug/release 构建和 `:app:connectedDebugAndroidTest`，12/12 通过。
