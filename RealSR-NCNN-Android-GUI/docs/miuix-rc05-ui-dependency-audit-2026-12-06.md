# Miuix rc05、前端 UI 与构建依赖调研

日期：2026-12-06。对象：当前工作区 RealSR-NCNN-Android GUI，包含调研开始前已有的未提交修改。

**结论：Miuix 0.9.3 → 0.9.5-rc05 有组件稳定性和交互细节收益，但当前更大的用户收益来自执行参数一致性、设置生效、异步导入导出和宽屏布局。建议把工具链维护、业务 UI 修复、rc05 迁移拆成独立可验证的变更。**

本次只新增调研文档，没有改动应用、构建配置或依赖。版本资料来自官方 release、源码和发布 AAR/POM；页面证据来自源码与已安装 1.14.5 的 OPPO Pad 真机截图。没有进行升级后的编译、渲染和性能对比。一次离线 dependencyInsight 未产生有效解析结果，因此下文严格区分声明版本、传递依赖证据和待确认的最终依赖图。

## 1. 当前基线与证据范围

| 项目 | 当前状态 | 证据 |
|---|---|---|
| Miuix | 版本目录声明 0.9.3；ui / preference / icons | [libs.versions.toml](../gradle/libs.versions.toml) |
| GUI 工具链 | AGP 9.3.1；Compose 编译插件 2.4.10；Gradle 9.6.1；运行 JDK 21；Java/Kotlin 字节码目标 17 | [根 build.gradle](../build.gradle)、[app/build.gradle](../app/build.gradle)、[wrapper](../gradle/wrapper/gradle-wrapper.properties) |
| Android API | compileSdk 37；minSdk 24；targetSdk 28 | app/build.gradle |
| 主要 UI | Compose + Miuix；Home / Settings / About 三页；宽屏 NavigationRail，窄屏 NavigationBar；大图预览保留 Android View | [MainActivityUi.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivityUi.kt) |
| 主题 | AppTheme 实现普通深浅色和 Monet，但入口默认 colorMode=0，只启用普通 System 深浅主题 | [Theme.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/ui/Theme.kt)、MainActivity.kt:254 |
| 实际渲染 | OPPO Pad / Android 16，安装包 1.14.5，versionCode 64；横屏截图 3000×2120，密度 420，约 1143×808dp | adb package 信息、screencap |

截图是已安装版本的实际页面，不保证安装包逐字对应当前所有未提交源码。当前手机安装的是较旧的 1.14.0，未用它为当前 UI 作结论。没有修改设备分辨率、主题或应用设置来模拟手机。

截图副产物保留于当前会话：

- [首页与已完成结果](/tmp/realsr-ui-audit/tablet-current.png)
- [设置首屏](/tmp/realsr-ui-audit/tablet-settings-v2.png)
- [更多菜单](/tmp/realsr-ui-audit/tablet-menu.png)

未验证：当前版本的窄屏、深色、TalkBack、键盘、大字号、错误和处理中完整状态；未测量帧率、首次绘制耗时或峰值内存。以下视觉评分仅对应上述平板浅色页面。

## 2. Miuix rc05 的收益与迁移成本

官方 `v0.9.5-rc05` 指向 `a5e9370f2d553ff5c5c2c559df088a4312b0eced`，发布于 2026-12-06 10:06:22 UTC，即澳门时间 18:06:22，是调研当日刚发布的候选版本。

本项目的起点是 **0.9.3**，因此收益包括 0.9.4 和 0.9.5 各个预发布版本，不能全部归因于 rc05 本身。

| 变化 | 与当前项目的关系 | 收益判断 |
|---|---|---|
| 0.9.4 修 NavigationRail 紧凑选中背景、TopAppBar pinned 标题/滚动状态、overscroll 残留 | 已使用这些组件 | 直接相关，主要是行为可靠性 |
| beta02 重写 ScrollBar，使用 Modifier.Node / ScrollIndicatorState，并支持顶栏同步 | 多页都有 VerticalScrollBar | 直接相关；顶栏同步需要主动接入。不能据此承诺本应用帧率提升 |
| rc02 改进菜单/Tooltip 安全区和矮窗口处理，下拉增加滚动指示 | 首页、设置大量使用下拉；更多菜单内容超过可见区域 | 直接相关，长模型列表和横屏尤其值得验证 |
| rc04 分别调整深浅主题按压/悬停/焦点反馈 | 现有普通控件使用这些反馈 | 有细节收益 |
| rc05 增加 surfaceContainerHigh 表面层级，NavigationRail 选中背景使用新角色 | 现有宽屏导航轨命中 | 有轻微外观变化；不是整页布局更新 |
| rc05 统一 Monet 的系统取色/种子色映射 | 当前入口没有启用 Monet | 只有新增主题设置后才成为用户收益 |
| rc05 底部弹层配色、GlassBottomSheet 标题模糊、宽屏 GlassDialog 动效修复 | 当前没有引入 Glass、BottomSheet | 目前不能计作实际收益 |
| rc05 禁用 Slider 关键点颜色修复 | 当前 SliderPreference 没有对应 disabled 场景 | 目前收益小 |

**升级的硬条件和需要验证的边界：**

1. 旧 `miuix-icons` 在 rc03 已删除。现有依赖和 `MiuixIcons.Home/Settings/Info/Close/Share/More/Image/ExpandMore/ExpandLess/Back` 等需要迁移到 `miuix-icons-symbol` 和 `MiuixIcons.Symbol.*`。图标名并非逐一对应，导航栏需要的 ImageVector 还涉及 `.toImageVector()`。
2. 已下载 Maven Central 的 rc05 UI AAR，解包确认 `minCompileSdk=37`、`minCompileMinorSdk=2`。当前 compileSdk 37 不满足，需要准备 **API 37 minor 2** 平台并配置编译 SDK。提高 compileSdk 不要求同时提高 targetSdk。
3. 核心 UI AAR manifest 的 minSdk 仍为 24，覆盖当前用户范围。可选 blur AAR 的 minSdk 是 33；以后引入 Glass 时再处理低版本回退和官方 manifest 集成要求，不能把这说成基础 UI 必须放弃 Android 7。
4. 发布 POM 直接依赖 `org.jetbrains.compose.foundation:foundation-android:1.13.0` 和 `org.jetbrains.kotlin:kotlin-stdlib:2.5.0`。本项目没有显式控制完整 Compose 运行库版本，迁移会影响传递依赖图；要检查 Runtime/UI/Foundation 的最终选择，不能把 Compose compiler 2.x 和 Compose UI 1.x 混为一谈，也不应强压回旧 Foundation。
5. 上游使用 Kotlin 2.5.0、AGP 9.5.3、Gradle 9.9.3、JDK 21 构建，但 producer 版本不等于宿主最低要求。AAR 的 minAGP 字段是 1.0.0，不能用这个缺乏实质约束的字段证明旧 AGP 兼容，也不能反过来认定宿主必须复制整套上游版本。
6. UI AAR 中 class 文件 major=65，即 JVM 21；当前宿主 jvmTarget=17。需在真实消费编译中验证 Kotlin inline、D8/R8 和 Android 字节码转换。这是待验证项，不是已经证明的编译失败。
7. TextField 的 String/value 和 TextFieldValue 旧重载在 rc05 仍存在，只是 deprecated；现阶段不是必须全部改写。当前 NavigationRail 的命名参数 state 仍可匹配，也没有证据要求重建导航架构。

**决策：值得建立 rc05 迁移分支做验证；若只是希望页面明显更好看，单改版本号的收益不足以替代布局与交互改进。** Glass、浮动导航和新的路由库应有明确场景后再采用。

## 3. 当前 UI 最值得修的功能问题

这些问题均不依赖 Miuix 升级。优先级 P1 表示可能得到错误行为或明显阻塞，P2 表示高收益体验改进，P3 表示整理和细节。

| 优先级 | 问题与源码证据 | 用户影响 | 建议与验收点 |
|---|---|---|---|
| P1 | 倍率来源与可执行命令不一致。Home:224 合并资产扫描结果；models-se 含 up3x 文件，而默认内置 real-cugan 的 models-se/nose 预设仅 x2/x4（CommandListManager.java:55）；real-cugan-pro 的 x3 是另一组有效预设。Home:308 找不到索引后，309 仍更新显示，311 跳过 applySelectCommand | 默认 real-cugan 下拉可显示 x3，实际仍跑此前 x2/x4 | 从能生成有效命令的能力数据派生选项；每个可见组合都必须映射唯一执行方案；执行前显示和命令一致。此项由源码及资产链路确认，未在设备上提交任务复现 |
| P1 | 配置草稿、SharedPreferences 和 Activity 运行字段分离。Settings:726 保存后直接返回；MainActivity:326/345/352 仅在 onResume 重读部分参数 | 保存成功后同 Activity 切回主页仍可能沿用旧 tile、导出目录/格式、附加命令；切后台或打开系统选择器后才突然生效 | 一个可观察 Config owner 供页面和执行器共同消费。短期也要保存后统一 apply/rebuild；同页修改→主页执行应立即采用新值 |
| P1 | 同步导入/导出。MainActivity:744 从 Activity result 直接调用 Files:257，后续循环复制、解码、PNG 压缩/GIF 拆帧。Home:379 的保存同步调用 saveOutput；runCommand 在 MainActivity:843 读输出，846 waitFor | 大图、多图、GIF、HEIF 转换会阻塞主线程 | I/O 放后台或现有服务；导入、转码、保存有独立阶段和取消；长操作开始前先能绘制状态，不能只在结束时 Snackbar |
| P1/P2 | Home:407 的 AndroidView.update 无条件 setImage。实际 3.10.0 AAR 反汇编显示 setImage 进入 reset(true)，没有相同 URI 短路；Home:399 的注释与实现不一致 | update 再执行会重置瓦片/缩放；path + basename 的 key 不能区分同名图片的内容版本 | 用图片内容版本控制刷新；日志更新不重置缩放，同名图片导入及同路径新输出能刷新；保留分块解码能力 |
| P2 | FullscreenPreviewOverlay 在 Ui:262 的 remember 中同步执行 decodeScaledCompareBitmap；该函数读取文件并创建缩放位图 | 点击对比后首次进入可能停顿，放大图更明显 | 后台准备比较图并显示加载状态；管理位图生命周期，避免缓存失效和已释放图片引用。尚未测量实际卡顿时长 |
| P2 | 标签编辑 edits 仅 remember（LabelEditor:117），返回直接 finish（125），清空全部无撤销（220），保存后马上 finish（234） | 配置重建或误返回可能丢草稿；成功 Snackbar 可能来不及显示 | 可恢复草稿、脏状态返回处理、清空撤销；保存结果回传上一页显示反馈 |

对应源码：

- [MainActivityHome.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivityHome.kt)
- [MainActivitySettings.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivitySettings.kt)
- [MainActivityFiles.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivityFiles.kt)
- [MainActivity.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivity.kt)
- [MainActivityUi.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/MainActivityUi.kt)
- [LabelEditorActivity.kt](../app/src/main/java/com/tumuyan/ncnn/realsr/LabelEditorActivity.kt)

## 4. 布局、信息层级和可访问性

**首页需要围绕输入、处理方案和结果组织。** 真机首页有明确的蓝色运行按钮，但完成状态只在顶栏，结果下方紧接大段技术日志。建议保留输入缩略图、数量、尺寸；方案区显示模型用途、倍率和当前后端；状态卡区分准备资源、导入、调优、推理、保存和失败；结果区显示输出尺寸、耗时、保存位置及对比入口。日志默认折叠，完整内容可展开/复制。进度可确定时才显示百分比；调优候选数和未知耗时阶段保留真实语义。

**宽屏应改变内容组织。** 当前 1143dp 宽页面只是换了侧栏，Home 的模型行、三按钮和设置行横跨主体，预览高度仍固定 320dp。建议宽屏为“左侧受限宽度的输入与参数面板 + 右侧占剩余空间的预览/对比”，预览按窗口和图像比例分配高度；结果摘要靠近预览。窄屏保持单列渐进流程。设置正文限制最大宽度，极宽时可加入分类索引；不能把超宽开关行当作完成平板适配。

**设置页应先显示常用配置。** 当前首屏先是默认命令和原始 shell 文本，然后才是通用项。建议分为“处理与性能 / 输出与文件 / 模型与备注 / 高级命令与诊断”，将自定义 shell、后端调优和底层参数放在明确的高级入口。模型说明应解释照片/动漫/像素画等用途及原生倍率，保留专家模型名供识别，不应仅靠解析标签字符串推断能力。

**统一保存语义。** 现在多数开关和下拉即时写入，文本框等待最底部“保存”。普通设置可以即时应用；复杂命令、目录、标签进入有明确保存/取消的编辑流程。若保留整页草稿，则应有稳定可见的应用入口和未保存提示，不能混用而不给说明。数值非法时应明确报错，避免 toIntOrNull 后静默写回 0。

**标签编辑应只有一个明确主操作。** 当前底部固定堆叠复制、粘贴、清空、保存四个全宽按钮，保存也没有主色层级。将保存设为主操作，复制/导入/清空移入菜单，释放小屏和键盘窗口高度；增加搜索和已修改数量。未渲染该页，所以此处关于短窗口压缩是布局风险，需要实测。

**更多菜单应按任务分组。** 当前 15 项把图像算法、输出转输入、查看文件、基准和清缓存混合。真机菜单首屏只见部分条目且缺乏明显剩余内容提示。建议按图像工具、任务与文件、诊断分组；只有满足输入/输出和任务状态前提时才可执行。rc02 后的下拉滚动指示可帮助发现更多内容，但不能替代信息分组。

**依赖条件应可见。** Vulkan 下只把调优标题改成“不可用”而未禁用下拉（Settings:349），缩小插值始终可选。保留值，禁用不适用控件并说明条件。切换后端和模型时，摘要应能说明哪些设置实际进入本次命令。

**浅灰文字确有对比度问题。** 首页日志区域实际采样有 47,704 个 `#999999` 像素，背景主色 `#FFFFFF`，对比度约 **2.85:1**，低于普通文本 4.5:1，也低于大文字 3:1。源码 Home:458 将可阅读日志设置成 onSurfaceVariantActions；建议采用适于正文的语义色，诊断长文使用正文/等宽文字角色，避免让内容看起来像禁用项。深色主题未采样。

**编辑字段的标识应持续可见。** 真机设置“通用”第一项只看到 `0`；Settings:233 的 tileSize TextField 使用 useLabelAsPlaceholder，填入值后没有独立标题说明。应让参数名、单位、合法范围和当前值同时可见，尤其在大字号和读屏下。

**导航应协调快速点击和实际页。** 当前 MainScreen 使用 targetPage 高亮，多个点击分别启动 animateScrollToPage。建议一个选择协调器同步意图、实际 currentPage 和动画作业；三页点击可直接切换或采用统一策略，连续手势保留 Pager。没有实测到选错页，因此这是可取消动画和状态一致性的加固项，不是已确认运行错误。当前宽屏尺寸判断使用真实测量约束、共享一个 pager，应保留。

**本地化与读屏。** 多处 tooltip、全屏返回和设置文字仍为中文硬编码；进度缺少 liveRegion/progress 语义。应资源化文案并以适当频率播报状态；输入/输出预览提供文字说明，装饰图标避免重复朗读。比较滑杆目前是 pointerInput 的 40dp 拖动带（Ui:307），需要可访问的范围调整和足够触控宽度；不能只靠左右拖动表达比较位置。

对已观察页面的局部评分（1 最差，5 最好）：

| 方面 | 评分 | 证据与范围 |
|---|---:|---|
| 层级 | 3/5 | 运行主按钮清楚；结果与技术日志混在首页，设置先展示高级命令 |
| 字体 | 3/5 | 标题/正文大体一致；日志与操作文字角色混用，标签编辑另有手写 12sp（后者仅源码） |
| 颜色 | 3/5 | 主色明确，多数使用主题 token；可读日志的灰色对比不足 |
| 间距与宽屏布局 | 2/5 | 卡片基本对齐，但表单横跨平板主体，预览固定 320dp，缺少内容最大宽度/双栏 |
| 状态 | 2/5 | 有禁用运行、完成提示和日志；缺少独立导入/保存/错误恢复 UI。完整状态矩阵未渲染 |
| 可访问性 | 2/5 | 实测日志对比 2.85:1，设置非空数值缺少持续标识；TalkBack/键盘未检查 |
| 文案 | 3/5 | 功能具体，但模型名、参数和命令过于技术化，部分文案未本地化 |

这些评分不代表对整款应用或所有尺寸、主题的总评分，也没有进行改版后的前后对比。

已有成果应保留：Miuix 组件体系、主操作 primary 色、LazyColumn 稳定 key、Snackbar、运行前置条件、可选择复制的日志、日志尾部裁剪、AndroidView 释放，以及宽窄屏共用状态。当前没有必要为了引入新组件库重写整套前端。

## 5. 其他依赖是否值得升级

以下“可用版本”是调研当日官方元数据和发布页的结果，不是建议全部同时升级。

| 项目 | 当前声明/配置 | 查到的稳定版本 | 建议 |
|---|---|---|---|
| GUI AGP | 9.3.1 | 同线 9.3.3；最新 9.5.3 | **优先评估 9.3.3**。官方修复 D8 debug dex 性能回退及多项 R8 VerifyError/启动崩溃；本项目 release 开启 minify/shrink，有维护价值。不能由上游修复描述推算本项目能快多少 |
| GUI Gradle | 9.6.1 | 9.9.3 | 保留。满足 AGP 9.3 的最低 9.5，也满足 AGP 9.5 的最低 9.6，没有必要单独追新 |
| Kotlin / Compose compiler plugin | 2.4.10 | 同线 2.4.21；最新 2.5.0 | 不迁移 rc05 时，优先验证 2.4.21。2.4.10 的完全支持上限是 Gradle 9.5 / AGP 9.1；2.4.20–21 覆盖至 Gradle 9.7 / AGP 9.3.1。AGP 9.3.3 略超矩阵字面补丁版本，仍需构建检查 |
| Activity Compose | 1.13.0 | 1.13.0 | 保持。1.14 仍为 alpha，不是当前 UI 优化前提 |
| AppCompat | 声明 1.3.0 | 1.8.0 | 先确认真实解析和清理需求。Material 1.13 POM 已传递要求 1.7.0，不能把声明的 1.3.0 当作最终版本 |
| Material Components Views | 1.13.0 | 1.14.0 | 低优先级。main 没有 MDC 控件使用，主要用途是 XML 窗口主题；不会给 Miuix 页面带来新版 Material 外观 |
| AndroidX Test Monitor | 1.8.0 | 1.8.0 | 版本保持，**优先修 scope**。现在通过 implementation 打入 main，而源码用途在 androidTest；同时核对 runner/ext-junit 配置 |
| SubsamplingScaleImageView | 3.10.0 | 相同 Maven 坐标仍为 3.10.0 | 无同坐标新版本可升。先修调用方式和生命周期；替换库需要证明大图分块、手势、内存和对比能力 |
| JUnit 4 | 4.13.2 | 4.13.2 | 保持，JUnit 5 迁移与本次 UI 收益无直接关系 |
| CLI AGP / Gradle | 8.13.1 / 8.13 | 同线 AGP 8.13.2 | CLI 为独立原生工程，不随 GUI 强制升级 AGP 9。8.13.2 的 Kotlin/R8 收益在当前 CLI 较小 |
| JDK / NDK | JDK 21，字节码 17；NDK 30 | 当前满足现有构建 | 现状维护无需变动；rc05 JVM21 产物的消费兼容另行验证。NDK 与 MNN/libc++ 配套，不因 UI 升级更换 |

Material/AppCompat 的清理比追新更有针对性，但不能直接删：`values/themes.xml` 和 `values-night/themes.xml` 仍继承 `Theme.MaterialComponents.DayNight.DarkActionBar`。需要先替换合适的窗口主题，再检查启动背景、系统栏、夜间模式和所有 Activity，之后才可移除不再需要的依赖。

AGP 维护还有一处版本源：GUI 根 build.gradle:4 硬编码 `com.android.library` 9.3.1。升级时需统一或删除无用声明，避免只改 catalog。若直接跳到 AGP 9.5，还需检查 AndroidX 内置 lint 与 lifecycle 的兼容；Activity 官方 notes 对 AGP 9.5 后的 lint 提示了 lifecycle-runtime 2.10.0 协调要求。

AGP 的内建 Kotlin 默认版本不是本项目实际 KGP 的充分证据。官方文档说明顶层声明 Kotlin compose 等插件会对齐 KGP，Compose 插件 2.4.10 的 POM 也依赖 KGP 2.4.10；要以 buildEnvironment 和最终依赖图确认，不能机械认定是 Kotlin 2.2.10 与插件错配。

## 6. 推荐实施顺序与验收

1. **先修行为一致性。** 所有可选模型/倍率/变体均能生成命令；设置即时或确认保存语义统一；保存后主页执行消费新快照；导出格式/目录同样即时正确。为错误倍率和配置应用写有意义的回归检查。
2. **处理主线程工作与预览生命周期。** 大图、多图、GIF、转码不阻塞页面；导入/保存有真实阶段；相同内容重组不重置缩放，同路径新内容能更新；保留图像分块能力。
3. **工具链维护可独立做。** 在暂留 Miuix 时，以 AGP 9.3.3 + Kotlin/Compose compiler 2.4.21 + Gradle 9.6.1 为候选组合，修 test monitor scope 和重复 AGP 声明。验证 debug 与启用 R8 的 release、单测、lint。
4. **调整页面结构。** 平板双栏、设置常用优先、日志折叠、结果摘要；标签编辑草稿和唯一主操作；修对比度、持续标签与本地化。按相同尺寸和状态前后截图。
5. **单独验证 rc05。** 准备 compileSdk 37.2，迁移符号图标，审查完整 Compose/Kotlin 依赖图；优先用和库配套的 Kotlin/Compose compiler 2.5.0 作为候选验证，不能只升级标准库。是否需要改变 AGP 或 jvmTarget 由消费编译结果决定。若已确定立即做 rc05，可直接评估这组，避免先升级 2.4.21 再马上升级 2.5.0。
6. **验收后才考虑可选效果。** 长菜单和矮窗口、滚动条与顶栏联动、快速切页/手势取消、浅深色、API24基础 UI、API33+、大字号/IME、分屏/小窗 resize、全屏比较、后台任务重连都要覆盖。Glass 和动态色只在明确产品目标下加入。

compileSdk 37.2 的变更与 targetSdk 28 的迁移分开。后者涉及现有存储、原生二进制执行、通知/服务行为，不能当作组件升级的一行附带改动。

## 7. 权威来源

- [Miuix rc05 release](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc05)
- [Miuix 0.9.4 release](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.4)
- [Miuix beta02：滚动条](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-beta02)
- [Miuix rc02：菜单与安全区](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc02)
- [Miuix rc03：旧图标模块移除](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc03)
- [Miuix rc04：交互反馈](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc04)
- [rc05 getting started](https://github.com/compose-miuix-ui/miuix/blob/v0.9.5-rc05/docs/guide/getting-started.md)
- [rc05 UI AAR](https://repo.maven.apache.org/maven2/top/yukonga/miuix/kmp/miuix-ui-android/0.9.5-rc05/miuix-ui-android-0.9.5-rc05.aar)
- [rc05 UI POM](https://repo.maven.apache.org/maven2/top/yukonga/miuix/kmp/miuix-ui-android/0.9.5-rc05/miuix-ui-android-0.9.5-rc05.pom)
- [rc05 Glass 集成](https://github.com/compose-miuix-ui/miuix/blob/v0.9.5-rc05/docs/guide/glass.md)
- [AGP 9.3 与 9.3.3 修复](https://developer.android.com/build/releases/agp-9-3-0-release-notes)
- [AGP 9.5 兼容条件](https://developer.android.com/build/releases/agp-9-5-0-release-notes)
- [AGP 8.13 系列](https://developer.android.com/build/releases/agp-8-13-0-release-notes)
- [Kotlin / Gradle / AGP 完全支持矩阵](https://kotlinlang.org/docs/gradle-configure-project.html)
- [内建 Kotlin 版本选择](https://developer.android.com/build/migrate-to-built-in-kotlin#choose-a-kotlin-gradle-plugin-version)
- [Kotlin 2.5](https://kotlinlang.org/docs/whatsnew25.html)
- [Activity releases](https://developer.android.com/jetpack/androidx/releases/activity)
- [AppCompat releases](https://developer.android.com/jetpack/androidx/releases/appcompat)
- [Material 1.14 release](https://github.com/material-components/material-components-android/releases/tag/1.14.0)
- [Material 1.13 POM](https://dl.google.com/dl/android/maven2/com/google/android/material/material/1.13.0/material-1.13.0.pom)
- [Gradle current](https://services.gradle.org/versions/current)
- [Subsampling Maven metadata](https://repo.maven.apache.org/maven2/com/davemorrissey/labs/subsampling-scale-image-view-androidx/maven-metadata.xml)

检索原始材料位于 `/tmp/miuix-rc05-research/` 和 `/tmp/dependency-audit/`；临时目录中的截图和下载材料不是仓库发布资产。
