# 批次 3 修复记录(2026-10-19)

对应 REVIEW 的 P2-1(后端 -P)、P2-2/P2-6(缓存)、P2-3(-a 与 -t)、P2-7(探测超时)、
P2-4/GUI 交互类,以及 P3 工程化项。全部已提交并安装到真机(release versionCode=55)。

## 一、后端(MNN-SR)

| 项 | 改动 | 验证 |
|---|---|---|
| `-P` 越界 | 0..64 校验 + tile 几何防御(装不下时对称收缩上下文) | `-P -5`/`-P 250` rc 134→255;`-P 64 -t 64` 旧崩新过 |
| 缓存读 | `ifstream+getline`(取代 `char[1024]`),行长/内容诊断 | 1038B rung 表旧重探 14.5s、新 0 探测 |
| 缓存写 | `.tmp.<pid>` + fsync + rename;空 rung 表不写 | 无 `.tmp` 残留,文件完整 |
| `-a` 上限 | `min(-aN, 用户 -t)`,缓存与探测两路都遵守 | `cached tile 1024 limited to 128 by cap 128` |
| 探测超时 | `waitpid(WNOHANG)` 轮询,60s/180s,超时 SIGKILL | CPU `-a` 卡死场景真触发:timeout 日志 + 回落 |

成功路径无回归:`in.jpg -b 0 -s 4 -P 10 -t 128` md5 仍为 `6013dd278d253bf76e461e69fe9bfebf`。

## 二、GUI

- `runCommand`:`ProcessBuilder.directory(dir)` + 统一 `cd $dir` + 返回 `exitCode==0`。
- 服务未绑定时回滚 `busy`(不再永久"处理中")。
- `onError` 写入 `ProgressLogHelper`(不再被 `onCompleted` 覆盖);helper 方法 `synchronized`;
  日志 UI 限流 100ms + 只渲染尾部 16000 字符。
- 基准测试:置 `busy`(可停止)、输出到 `img/bench1.png`(不覆盖用户输入)。
- 新增 `onNewIntent`(前台再次分享生效,真机已验)。
- "保持屏幕常亮"生效(dumpsys `fl=KEEP_SCREEN_ON`)。
- HEIF/多图导出等提示对齐真实文件。
- proguard 删除指向不存在类 `MnnsrProcessor` 的死规则。

## 三、工程化

- CI 加 libc++ ABI 断言(命名空间锚定,0 符号也 fail);仓库资产 120/0、assets.zip 130/0 均 PASS。
- `filesystem_utils.h` 补 `<cstring>`、修 `dir.v2/out` 的假扩展名。
- `.gitignore` 增加 `/.atomcode/`。
- versionCode 54 → 55(assets 覆盖规则要求)。

## 四、真机安装验证(64a4bad0)

- `assembleRelease` → `adb install -r`(versionCode=55),启动即后台刷新 **65 个 assets 文件**、无 ANR。
- 分享 orientation=6 的 JPEG → `exif: orientation 6, 480x640 -> 640x480`、输出 1280×960、exit 0。
- 20 例单测全绿;`verifyBundledAssets` 通过;R8 mapping 中 `MnnsrProcessor` 0 次。

## 五、遗留

1. CPU(`-b 0`)下 `-a` 的 fork 子进程会卡死(既有问题):现在 60s 超时回落,建议改进程内探测或缩短 CPU 超时。
2. `Resize-CLI/app/src/main/jni/filesystem_utils.h` 是同一头的旧副本,已与 common 分叉。
3. GUI 未做:全屏对比层缩放不重绘(P2-10)、未使用 `inline` 的其它 P3 项。
