# 迁移计划：把 MNN 库侧的全部存量工作适配到最新主线

> **对象只有 MNN 库**（`~/MNN-master` = `alibaba/MNN` 的 clone）；项目仓 `feat/mnn-backend`（74 提交，相对上游 0 落后）只在 Track C 里作为验证载体，**不在迁移范围内**。
> **交给谁**：下一个专项工作区（全新会话/独立 agent）。
> **怎么用**：先完整读本文件 + `CLAUDE.md`（工作区指令）+ `RealSR-NCNN-Android-CLI/MNN-SR/mnn/README.md`，再按 Track A → B → C 顺序执行；每一步都有验收命令，未通过不得进入下一步。
> **本文件不包含结论，只包含"怎么做 + 怎么验"**；数字是基线参照，不是必须逐字节复现的目标（除标注"逐字节"的项）。

---

## 0. 一句话目标

把 MNN 侧的两份存量工作**全部适配到当时最新的** `alibaba/MNN` **master**：

1. **运行时补丁**（4 类，随 APK 发布）—— `mnnsr-mainline.patch`，必须保证 `mnnsr-ncnn` 不改代码就能编过、跑对；
2. **Hexagon 实验分支**（13 提交，**不随 APK 发布**）—— `hexagon-wip-20261022`，同样要能跟上主线、意图不丢。

适配完成后在 NDK 30 下重建运行时、做真机 A/B、留下可复现记录。

**注意：当前基线 `85c9ba3` 就是最新 master，所以今天执行 Track A/B 是 0 落后的空操作；本计划的价值是「上游一动就能照做」+ 把判定步骤写死。**

---

## 1. 现状清单（2026-10-22 基线，执行时请重新测量）

### 1.1 项目仓（**不在迁移范围**，仅作验证载体）
- `feat/mnn-backend`：相对 fork 的 origin/master **领先 74 个提交、落后 0**；上游 `tumuyan/RealSR-NCNN-Android` master `0eb1676` 正是分叉点 → 项目侧没有落后，本计划只把它当作运行时改动的验证载体（Track C 的构建 + 真机 A/B）。
- 项目侧自己的 74 个提交若将来也要跟上上游，属于**另一个专项**（涉及 338 个文件、GUI/CLI 契约），不在本计划内。

### 1.2 MNN 运行时补丁 `RealSR-NCNN-Android-CLI/MNN-SR/mnn/mnnsr-mainline.patch`
- 819 行 / **49 hunks / 21 文件**；格式 `diff -ruN mnn-pristine/ mnn-master-src/`；用 `patch -p1` 应用。
- 四类补丁（缺一不可）：
  1. **算子调优进度** `setGpuTuneProgressCallback/Total` + `fireGpuTuneProgress`（OpenCL + Vulkan 都接，**唯一编译期依赖**：`mnnsr.cpp` 直接调用）
  2. **进程级显存** `SessionInfoCode::MEMORY_LIVE=6 / PEAK=7`（`source/core/ProcessMemory.*` + OpenCL 三个池注册）
  3. **GeometryCrop 负 pad** 不得走 `makeFullRef`
  4. 桌面 Linux 构建去掉 `-D__STRICT_ANSI__`
- 涉及文件（冲突热点按风险排序）：
  `source/backend/opencl/core/runtime/OpenCLRuntime.{hpp,cpp}`、`OpenCLBackend.{hpp,cpp}`、`OpenCLRunningUtils.cpp`、`BufferPool.hpp`、`ImagePool.hpp`、`MmapPool.hpp`、`source/backend/vulkan/{buffer,image}/backend/VulkanBackend.*`、`vulkan/runtime/VulkanRuntime.*`、`include/MNN/Interpreter.hpp`、`source/core/{Interpreter.cpp,Session.cpp,ProcessMemory.*}`、`source/geometry/GeometryCrop.cpp`、`CMakeLists.txt`。

### 1.3 MNN Hexagon 实验分支 `~/MNN-master`
| 项 | 值 |
|---|---|
| 分支 | `hexagon-wip-20261022` @ `700dfd6`，基于 MNN master `85c9ba3` |
| 提交 | **13 个**，52 文件，`+3004/−790` |
| 安全网 | `backup/pre-wip-202610221657`(→85c9ba3)、`refs/backup/stash-hexagon-wip-20261022`(原始 WIP stash commit，可 `git stash apply`) |
| 构成 | 39 文件 `source/backend/hexagon/`；5 `transformers/llm/engine`；2 `transformers/llm/export`；零散 `source/core/{Session,Pipeline}.cpp`、`source/geometry/GeometryComputerUtils.cpp`、`include/MNN/expr`、`express/module/Module.cpp`、`CMakeLists.txt`；新增 `htp-ops-lib/include/dsp/hmxint_core.h` |

13 个提交（旧→新）：`3ee2cad` Infra:Chore → `f93028f` Express:Feature → `2f44c0d`/`8464e4e`/`4595e42` LLM → `d5f6fa7` Hexagon:Bugfix(helpers) → `a97d215` Hexagon:Feature(integer-HMX 头) → `839205d` Hexagon:Bugfix(worker pool) → `8dc98f8` Hexagon:Bugfix(内核路由,21 文件) → `72c2b38` Hexagon:Bugfix(q4 dequant) → `031ef5b` Hexagon:Chore(HVX arch) → `ea992e2` Hexagon:Chore(探针) → `700dfd6` Core:Chore(诊断)。

### 1.4 工具链与产物基线
- NDK：`30.0.16248370`（clang 自报 **21.0.0 r574158c**；`.comment` 里的 `22.0.1` 来自预编译第三方 .o，**不是** NDK 版本）
- 随包：`mnnsr-ncnn` 6,538,240B；`libMNN.so` 2,493,696B / `libMNN_CL.so` 2,323,128B / `libMNN_Vulkan.so` 785,320B / `libc++_shared.so` 1,423,696B
- APK：`RealSR-NCNN-Android-GUI-armv8a-1.14.0.apk` 257,665,418B，versionCode **58**
- 设备：adb `64a4bad0`（OPD2404 / 骁龙 8 Gen3 / 3000×2120）

---

## 2. 完成定义（DoD）

全部满足才算完成：

1. `mnnsr-mainline.patch` 对**执行时的** MNN master `patch -p1 --dry-run` 通过；上游已吸收的补丁项被**明确移除**并在 `README.md` 记录「何时被吸收、吸收到哪个提交」。
2. MNN 三件套 + `libc++_shared.so` 用 NDK 30 重建并装入 `3rdparty/mnn_android/arm64-v8a/`，`include/MNN` 刷新；`nm` 校验 6 个补丁 API 全部导出。
3. `hexagon-wip-20261022` rebase 到同一 master 基线，冲突按 §6 策略解决，13 个提交的意图不丢；临时诊断代码要么保留在独立提交、要么按 §6.3 明确丢弃并记录。
4. CLI（`mnnsr-ncnn` / `realcugan-ncnn` / `resize-ncnn`）用 NDK 30 重建并同步进 GUI assets；`libc++` 与 `libncnn` 的 `__ndk1` 未定义符号对随包 libc++ 缺口 = **0**。
5. 项目侧：`./gradlew :app:testDebugUnitTest` 全绿（当前 20 例）、`:app:assembleRelease` 通过、`verifyBundledAssets` 通过。
6. 真机 A/B 通过（见 §7 矩阵），**GPU/CPU 输出 md5 与基线一致或 PSNR ≥ 50dB**，耗时偏离 ≤ 10%。
7. versionCode 递增（assets 里任何二进制变了就必须递增；只删资产不递增，见 `CLAUDE.md`）。
8. `CLAUDE.md` 与 `MNN-SR/mnn/README.md` 更新：新基线 SHA、新增/移除的补丁项、验证数字。

---

## 3. 前置条件与安全网（**执行前必做**）

```bash
# 3.1 备份三个仓库的关键 ref
cd /home/bdy/RealSR-NCNN-Android && git branch backup/pre-port-$(date +%Y%m%d%H%M) HEAD
cd ~/MNN-master && git branch backup/pre-port-$(date +%Y%m%d%H%M) hexagon-wip-20261022

# 3.2 记录当前产物指纹（用于事后比对）
cd /home/bdy/RealSR-NCNN-Android/RealSR-NCNN-Android-GUI/app/src/main/assets/realsr
md5sum mnnsr-ncnn realcugan-ncnn resize-ncnn libMNN*.so libc++_shared.so libncnn.so > /tmp/assets-before.md5
md5sum RealSR-NCNN-Android-GUI/app/build/outputs/apk/release/*.apk
```

**禁止项**：`git push`（任何仓库）；`git reset --hard` 到会丢内容的状态；`git clean -fdx`；改写已推送历史；在 `~/MNN-master` 里提交**别人的**未跟踪依赖目录（`3rd_party/libyuv/`、`opencv-android-sdk/`，已在 `.git/info/exclude`）。
**并发约束**：同一时间只跑一个 gradle；cmake 构建之间避免同时跑（CPU 争用会让耗时对比失真）。

---

## 4. Track A：MNN 运行时补丁适配（预计 1–2 h）

### A1. 取最新主线并记录基线
```bash
cd ~/MNN-master
git fetch origin && git log --oneline -1 origin/master        # 记为 $MNN_NEW
git rev-list --count hexagon-wip-20261022..origin/master      # 落后多少
git -C /home/bdy/RealSR-NCNN-Android/RealSR-NCNN-Android-CLI/MNN-SR/mnn \
    git --no-pager log --oneline -1 || true                    # 补丁无 git 元数据，忽略
```
导出干净快照（**不要**直接用脏树，`3rd_party/` 等未跟踪目录会被 rsync 进去）：
```bash
rm -rf /tmp/mnn-new && mkdir -p /tmp/mnn-new && git archive origin/master | tar -x -C /tmp/mnn-new
```

### A2. 干跑补丁，按失败类型分流
```bash
cd /tmp/mnn-new
patch -p1 --dry-run -i /home/bdy/RealSR-NCNN-Android/RealSR-NCNN-Android-CLI/MNN-SR/mnn/mnnsr-mainline.patch
```
| 现象 | 含义 | 处理 |
|---|---|---|
| 全部 hunk 成功（可能有 offset/fuzz） | 上游未动这些行 | 直接进 A4；offset 记录在案 |
| `Reversed (or previously applied) patch detected` | 上游**已吸收**该 hunk | 定位是哪个提交吸收的，从补丁里删掉该 hunk（见 A3） |
| `Hunk #N FAILED` | 真冲突 | 手工把该 hunk 的**意图**重新实现到新代码上，再生成新补丁 |
| 文件不存在 | 上游重命名/删除 | 找到新位置，改补丁路径 |

### A3. 逐项判定「上游是否已吸收」
用 grep 直接判定，不要靠猜：
```bash
cd /tmp/mnn-new
# ① 调优进度（若上游已加，则补丁 ① 整块可删，且 mnnsr.cpp 不用改）
grep -rn "TuneProgress" include/MNN source/backend/opencl source/backend/vulkan | head
# ② 进程级显存
grep -rn "MNNProcessLiveSize\|MNNRegisterPool\|MEMORY_LIVE" include/MNN source | head
# ③ GeometryCrop 负 pad
sed -n '/GeometryCrop::onExecute/,/^}/p' source/geometry/GeometryCrop.cpp | grep -n "pad\|makeFullRef" | head
# ④ 桌面 -D__STRICT_ANSI__
grep -n "STRICT_ANSI" CMakeLists.txt
```
判定标准：① 只要 `include/MNN/Interpreter.hpp` 里出现 `setGpuTuneProgressCallback`，且 `OpenCLRuntime` 在调优点有回调调用，就视为**已吸收**（注意上游可能换了名字，如 `TuneProgressCallback`/`setTuningCallback` —— 必须以「`mnnsr.cpp` 能否不改代码编过」为准）；② 同上；③ 用**正负对照**验证（见 §7）；④ 只要 Android/桌面构建都不再报 `__int128` 重定义即视为已吸收。

### A4. 重新生成补丁
```bash
# 在新主线快照上应用（手工修好后），与 pristine 对比生成补丁
cd /tmp && rm -rf patchgen && mkdir patchgen && cd patchgen
cp -a /tmp/mnn-new pristine && cp -a /tmp/mnn-new patched
# 在 patched 上手工/脚本应用四类改动 → 然后：
diff -ruN --exclude='*.orig' --exclude='*.rej' pristine patched > mnnsr-mainline.patch
# 让补丁可直接 patch -p1：把路径前缀改成 a/ b/ 或保持 pristine/ patched/ 并在脚本里用 -p1
```
**注意**：现有补丁的路径前缀是 `mnn-pristine/` → `mnn-master-src/`，`patch -p1` 会剥掉第一段，所以两棵树目录名任意，只要保持一致。生成后必须 `patch -p1 --dry-run` 复验。

### A5. 符号与主机侧验证（**不跑真机**就能挡住大部分问题）
```bash
NDK=/home/bdy/Android/Sdk/ndk/30.0.16248370
NM=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm
# 6 个补丁 API 必须全部导出
$NM -D --defined-only 3rdparty/mnn_android/arm64-v8a/libMNN.so | grep -cE 'TuneProgress|ProcessLiveSize|ProcessPeakSize|MNNRegisterPool'   # 期望 6
# CL/Vulkan 依赖的 libc++ 符号必须被随包 libc++ 满足（缺口 0）
$NM -D -u 3rdparty/mnn_android/arm64-v8a/libMNN_CL.so | awk '{print $2}' | grep '^_ZNSt6__ndk1' | sort -u > /tmp/need.txt
$NM -D --defined-only 3rdparty/mnn_android/arm64-v8a/libc++_shared.so | awk '{print $3}' | sort -u > /tmp/have.txt
comm -23 /tmp/need.txt /tmp/have.txt | wc -l                                            # 期望 0
```
主机侧（可选但推荐）：桌面构建 + `PAD_TEST`（GeometryCrop 正负对照）+ CPU 推理校验和。

---

## 5. Track B：Hexagon 分支适配（预计 1–3 h，取决于上游动了多少 Hexagon/LLM）

```bash
cd ~/MNN-master
git fetch origin
git checkout -b hexagon-wip-rebase-$(date +%Y%m%d) origin/master
git rebase --onto origin/master 85c9ba3 hexagon-wip-20261022    # 或交互式 git rebase -i
```

### B1. 冲突热点（按概率排序）
1. `source/backend/hexagon/htp-ops-lib/src/dsp/ops/matmul_q4block_fp16_mle32.c`（+798 行，上游若动 q4 kernel 必冲突）
2. `htp-ops-lib/include/dsp/hvx_math.h`、`hvx_convert.h`、`src/dsp/{attention_common.hpp,layer_norm_ops.cc,rope_ops.cc,softmax_ops.cc,unary_ops.cc}`（大量行替换，含缩进/宏改写）
3. `source/backend/hexagon/execution/HexagonAttention.cpp`（`ATTN_NS()` 宏包裹大量 `return NOT_SUPPORT`）
4. `transformers/llm/engine/src/llm.cpp`、`include/llm/llm.hpp`（上游 LLM 重构频繁 —— 这次 12 个提交里就有 MoE/attention mask 重构，`mnn_converter.py` 已因此冲突过一次）
5. `CMakeLists.txt`（`-mhvx=<arch>`、`gnu++11`、`-D__STRICT_ANSI__`）

### B2. 解决原则（**顺序不能反**）
1. **先接受上游结构**：以上游重构后的代码为骨架；
2. **再重放本地意图**：把本地改动提炼成 helper/宏/参数，挂在**新结构**的对应位置（参考上次 `mnn_converter.py` 的解法：上游把"单权重"变"多投影"，本地"折 FP8 scale"是逐权重操作 → 提成 `dequant_weight()` helper，两处调用点都走它）；
3. **不做机械合并**：`git checkout --ours/--theirs` 整文件取一边只允许用于**纯诊断**文件，且必须在报告里列明；
4. **语义不确定就停**：把两边 diff 贴进报告，交回人工，不要猜。

### B3. 临时诊断代码的处置（重要）
该分支里混着大量显式临时探针：`[LAYERTRACE]`（`MNN_HEXAGON_LAYER_TRACE=1` 才开）、`[SESS-DBG]/[PIPE-DBG]/[ALLOC-DBG]/[GEO-DBG]`（**无条件**打错误路径）、`ATTN_NS()` 行号宏、`execute_command.cc` 的 200 行片上自测、`matmul_q4block_ops.cc` 的 `#if 1 // TEMP DIAG`（**这是行为切换**，不是日志）。
建议做法（执行时二选一并在报告里说明）：
- **A 保留**：单独保留 `[Core:Chore]`/`[Hexagon:Chore]` 两个提交，rebase 时原样搬，便于上游合并前整块 revert；
- **B 剥离**：把诊断 hunk 摘到一个 `diagnostics/` 分支或 `*.patch` 附件，主线分支只留功能改动。**不要静默删除**。

### B4. 验证
- `git rebase --continue` 后：`git diff --check`（空白）、`python3 -m py_compile` 改过的 .py；
- 逐提交 `git show --stat` 自查文件数是否符合预期（13 提交 / 52 文件 / `+3004−790` 附近）；
- 不做完整编译（Hexagon 需要 QNN/HTP SDK，本机没有）——在报告里写明"仅静态检查"。

---

## 6. Track C：运行时重建 + 下游验证（预计 1–1.5 h + 真机 30 min）

```bash
cd /home/bdy/RealSR-NCNN-Android
# C1 MNN（NDK 30，--install 会自动 strip 并刷新 include/MNN；--out 必须是绝对路径或会被脚本转绝对）
NDK=/home/bdy/Android/Sdk/ndk/30.0.16248370 \
  bash RealSR-NCNN-Android-CLI/MNN-SR/mnn/build-mnn-android.sh \
  --src /tmp/mnn-new --out /home/bdy/RealSR-NCNN-Android/.dl-tmp/mnn-build-port --clean --install
# C2 libc++（NDK 30 的 libc++_shared.so，strip 后覆盖 3rdparty/mnn_android/arm64-v8a/）
$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded \
  -o /tmp/libcxx.so $NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so
cp -f 3rdparty/mnn_android/arm64-v8a/libc++_shared.so 3rdparty/mnn_android/arm64-v8a/libc++_shared.so.bak-$(date +%Y%m%d%H%M)
cp -f /tmp/libcxx.so 3rdparty/mnn_android/arm64-v8a/libc++_shared.so
# C3 CLI（POST_BUILD 会自动同步 assets；三个模块都要重编，否则工具链混用）
for m in MNN-SR RealCUGAN Resize; do
  cmake -G "Unix Makefiles" -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DCMAKE_BUILD_TYPE=Release \
    -S RealSR-NCNN-Android-CLI/$m/src/main/jni -B .dl-tmp/$m-port
  make -C .dl-tmp/$m-port -j8
done
# C4 versionCode（assets 里二进制变了 → 必须 +1；只删资产不升）
#     改 RealSR-NCNN-Android-GUI/app/build.gradle 的 versionCode 并写清理由
# C5 构建 + 安装
cd RealSR-NCNN-Android-GUI && ./gradlew :app:testDebugUnitTest :app:assembleRelease
adb -s 64a4bad0 install -r app/build/outputs/apk/release/*.apk
adb -s 64a4bad0 shell md5sum /data/app/*/com.tumuyan.ncnn.realsr*/base.apk   # 与本地 md5 逐字节一致
```

---

## 7. 验证矩阵（每条都要跑，结果写进报告）

### 7.1 构建期
| 检查 | 命令 | 期望 |
|---|---|---|
| 补丁干净 | `patch -p1 --dry-run` | 无 FAILED |
| 补丁 API | `nm -D --defined-only libMNN.so \| grep -c 'TuneProgress\|ProcessLiveSize\|ProcessPeakSize\|MNNRegisterPool'` | **6** |
| libc++ 缺口 | 见 A5 | **0**（对 `libMNN_CL.so`/`libMNN_Vulkan.so` 与 `mnnsr/realcugan/resize/magick` 双向各查一遍） |
| assets 齐全 | `:app:assembleRelease` 里的 `verifyBundledAssets` | 通过（mnnsr-ncnn / libMNN×3 / libc++ / realcugan / resize / magick） |
| 单测 | `./gradlew :app:testDebugUnitTest` | 全绿（基线 20 例） |
| assets 一致性 | 解压 APK 后 `md5sum assets/realsr/*` 与本地对比 | 7 个二进制逐一一致 |

### 7.2 真机（`64a4bad0`，测试环境 `/data/local/tmp/ndk30/` + `/data/local/tmp/mnnsr_test/`）
| 用例 | 命令 | 期望 |
|---|---|---|
| GPU 基准 | `./mnnsr-ncnn -i /data/local/tmp/mnnsr_test/in.jpg -o out.png -m /data/local/tmp/mnnsr_test/models-Real-ESRGAN/x4.mnn -b 3 -s 4 -P 10 -t 256 -T -u 1` | 冷跑出现 `TUNE_PROGRESS`；`session memory` 有值；输出 md5 **`6d48b81775e18878a806f9140d99f426`**（若 MNN kernel 变了则要求与旧输出 PSNR ≥ 50dB 且无 8×8 全黑块） |
| CPU 基准 | 同上把 `-b 3` 换 `-b 0 -t 128` | 输出 md5 **`6013dd278d253bf76e461e69fe9bfebf`** |
| 耗时 | 热跑（缓存已暖） | 与基线 20.9s（GPU）/ 39.7s（CPU）偏离 ≤ 10% |
| realcugan | `./realcugan-ncnn -i in.jpg -o rc.png -m models-se -s 2 -n 0 -g -1` | RC=0 且出图 |
| resize | `./resize-ncnn -i in.jpg -o rs.png -m bicubic -s 2` | RC=0，1280×960 |
| GUI | 覆盖安装 → 导入图 → 点「运行」 | 日志 `finish, use … second`、标题「完成」、无崩溃 |
| 停止按钮 | 运行中点停止 | 1s 内无 CLI 残留进程 |

**注意**：`-T` 会调优，第一次跑会写 `<model>.cache.cl`，A/B 时要么都冷跑、要么都热跑，否则耗时不可比。

---

## 8. 失败处理与回滚

| 场景 | 动作 |
|---|---|
| 补丁某个 hunk 无法适配 | 停；把两边 diff 存到 `.review/port-conflict-<file>.diff`；在报告里列出，等人工裁决 |
| 真机 md5 变了且 PSNR < 50dB | 视为回归：先回滚 `3rdparty` + assets（用 `/tmp/assets-before.md5` 对应的 `.bak-*` 文件），再定位是哪个上游提交引起的（`git bisect` 在 MNN 仓内做） |
| 构建失败在第三方（OpenCV/ncnn） | 记录错误；不要为此改 `3rdparty` 预编译库；改用「只换 MNN + libc++」的最小改动集 |
| 时间超预算 | 先交付 Track A（运行时补丁）+ 验证；Track B（Hexagon）单独排期 |

回滚命令：
```bash
# 项目侧
git -C /home/bdy/RealSR-NCNN-Android checkout -- . && git -C ... clean -fd -- <只删本次新增的临时目录>
# MNN 侧
git -C ~/MNN-master checkout backup/pre-port-<ts>
# 产物
cp 3rdparty/mnn_android/arm64-v8a/libMNN.so.bak-<ts> 3rdparty/mnn_android/arm64-v8a/libMNN.so   # 三个 .so 同理
```

---

## 9. 交付物

1. **代码/产物**：新补丁（若四类有增减）、`3rdparty` 三个 .so + libc++、assets、versionCode 递增、APK。
2. **提交**（项目仓，一个逻辑一个提交）：`build: port MNN runtime to <new-sha>`、`docs: record the port` 等；**不要**把二进制塞进提交（assets/3rdparty 都 gitignore）。
3. **文档**：`CLAUDE.md`（「NDK 30 迁移」节更新为新 SHA 与新数字）、`MNN-SR/mnn/README.md`（补丁项增减、上游吸收记录）、本文件的"执行记录"小节（追加在文末）。
4. **报告**（`send_message` 给 lead）：每条验证命令的实际输出摘要、失败的项与原因、未做的事（如 Hexagon 未编译）。

---

## 10. 明确不做

- 不 push、不改写已推送历史；
- 不动 `Resize-CLI/`（已删除）、`Waifu2x`/`RealSR`/`SRMD` 模块（已删除，见 `CLAUDE.md` 死代码清理）；
- 不为了"编译过"去改上游 MNN 的公共头语义；
- 不把 `3rd_party/libyuv/`、`opencv-android-sdk/` 提交进 `~/MNN-master`；
- 不在未做真机 A/B 的情况下递增 versionCode 发版。
---

## 11. 执行记录:把私有改动规范成主线上的提交(2026-10-22)

> 本节是本次专项的执行结果。目标从"补丁重新适配"改成"私有改动以 git 分支形式长在主线上,
> 主线一动只做 rebase"。

### 11.1 结论
- 运行时补丁不再手工维护:`feature/mnnsr-runtime`(4 提交,基于 master `85c9ba3`,21 文件)是事实来源,
  `mnnsr-mainline.patch` 由 `git diff master..feature/mnnsr-runtime` 生成,逐字节可复现。
- Hexagon 分支规范化为 `feature/hexagon-v75`(15 提交,51 文件,+3021/−882):可 bisect、
  CI `check-format` 通过、无 AGENTS.md 全局对象违规、功能提交里不再有"会执行"的探针。
  旧的 `hexagon-wip-20261022` 原样保留作对照。
- 上游 master 今天 == `85c9ba3`,两条分支 rebase 都是 0 落后的空操作;收益是**下次上游移动时
  动作从"改补丁"变成 `git rebase`**(补丁随分支重新生成)。

### 11.2 Track A:运行时补丁 → 4 个提交
| 提交 | 内容 |
|---|---|
| `ecf14a8` `[Infra:Chore]` | 桌面 Linux 去掉 `-D__STRICT_ANSI__` |
| `31b1a4c` `[Core:Bugfix]` | `Pad` 负 pad(裁剪)不走 `makeFullRef` |
| `fd0a4e9` `[Core:Feature]` | 进程级显存 `MEMORY_LIVE/MEMORY_PEAK` + `ProcessMemory.*` + 三个 OpenCL 池注册 |
| `520fb3a` `[Core:Feature]` | GPU 调优进度回调 `setGpuTuneProgressCallback/Total`(OpenCL + Vulkan) |

规范化时做的小改动(全部无行为变化):两个新文件补标准 MNN 文件头;新增行跑 clang-format(CI 同款);
删掉 OpenCLRuntime 里从未被调用的实例级 `setTuneProgressCallback`(死代码);Vulkan 里的前置声明并进
已有 `namespace MNN` 块。

验证(NDK 30.0.16248370 / arm64-v8a Release,由独立验证员执行):
- 分支构建成功;strip 后 `libMNN.so` 与基线**逐字节相同**(仅 build-id 的 20 字节 SHA1 不同)。
- `libMNN.so` 导出 6 个补丁 API;CL/Vulkan 的 `_ZNSt6__ndk1*` 未定义符号缺口 = 0。
- 动态符号集合 delta:0 增 0 删。
- 补丁打到 `origin/master` 的 `git archive` 上 → 与分支工作树 `diff -r` 为空(8555 文件逐字节一致)。

### 11.3 Track B:Hexagon 13 提交 → `feature/hexagon-v75`(拆分后 15 提交)
先做只读审计(报告:`/home/bdy/mnn-audit/hexagon-audit.md`),再按审计结论重放 13 个提交。修的:
1. **可 bisect**:`8dc98f8` 里 4 段探针写 `g_mmq4_dbg_mle32`(定义在 2 个提交之后的 `72c2b38`)已删除 ——
   该文件因此与 master 相同,符号不再悬空。
2. **`72c2b38`**:去掉 `#if 1 // TEMP DIAG` 路由开关(保留生效分支)、删掉无条件的输出 1.0 预填、
   删掉 `M1_DIAG_ENABLED` 门与其标量扫描/goto。
3. `839205d` 的 `[DBGPROBE]` 日志、`2f44c0d` 的 `// DIAG(...)` 注释、`ea992e2` 的命名空间级
   `std::map`(改函数内 static accessor)、`8464e4e` 的 torch<2.1 `float8` 属性崩溃。
4. **会执行的探针**:`mmq4_probe_init` / `htp_ops_mmq4_probe_init` 两个自测函数(在 decode 首次调用时
   真的跑一遍 HVX 反量化并比对 256 个期望值)与其调用点、以及 `mle32` 里的 VTCM 缓存一致性检查块已删除;
   只写 `g_mmq4_dbg` 数组的一次性快照探针保留。两处把"这是修复"写成 `TEMP DIAG` 的注释已改写,
   "rewritten to…/The previous version fed…" 这类修改史注释已删(AGENTS.md 禁止)。
5. **拆分**:原先 `72c2b38` 一个提交里混了三件事(反量化修复 / 新 kernel 与路由 / 约 180 行诊断),
   按审计的 rebase 风险建议拆成三个 —— `e310856` 反量化 + v75 decode GEMV、`4f4783a` m1-rows 预填路由、
   `579c092` 探针数组与快照。拆分只搬代码位置,不改语义:三个提交的并集与拆分前逐 token 相同
   (除下面第 6 条的三处注释改写),最终树除注释外与拆分前一致。
6. 全部提交按 clang-format 17(CI 同款)只格式化**改动行**,并对 `origin/master` 迭代到 CI 检查为空。
   TEMP 标记从 83 行降到 **40 行**,且**全部落在四个诊断提交里**(1cb108f 1 / 579c092 5 / 5922615 20 / 6da13c3 14),
   功能提交为 0 —— 即"临时诊断"可以按提交整块 revert。

明确**没动**的(需要作者拍板,不猜):`c05ea16` 无调用者的 `Module::clone` 重载、`556fb8c` 无 includer 的
`hmxint_core.h`、`fbc4784` 里"输出已知不正确"的 decode 后端那半、`17e448c` 的 `[Hexagon:Bugfix]` 类型标签
(实际新增了一组 helper,更像 `Refact`)。

### 11.4 安全网与回滚
- 分支:`backup/pre-normalize-202610221725`(= 旧 hexagon tip)、`backup/pre-normalize-master-202610221725`(= 85c9ba3)、
  旧补丁副本 `/tmp/mnnsr-mainline.patch.orig`(md5 `200a39d7…`,33115B)。
- 下游三个文件(`mnnsr-mainline.patch`、`README.md`、`build-mnn-android.sh`)是 git 跟踪的,直接 `git checkout --` 回滚。
- 工作树:`/home/bdy/mnn-port-runtime`(feature/mnnsr-runtime)、`/home/bdy/mnn-hexagon-norm`(feature/hexagon-v75)。

### 11.5 未做
- 没有重建/安装 `3rdparty` 与 assets,没有 bump versionCode、没有出新 APK —— 原因见 11.6(无功能变化)。
  下次有真实功能变化时,出包流程仍按第 6 节走。
### 11.6 Track C:运行时等价性验证(真机,2026-10-22)
不做"重建→装 3rdparty→递增 versionCode→出新 APK"的完整出包,因为**本轮没有任何功能变化**;
改为证明"分支重建的运行时 = 当前随包运行时",避免让已装用户为一个删除死函数的改动重写 ~300MB。

二进制比对(strip 后,去掉 `.note.gnu.build-id`):
| 库 | 分支重建 | 随包 | 结论 |
|---|---|---|---|
| `libMNN.so` | 2,493,696B | 2,493,696B | 代码完全相同 |
| `libMNN_Vulkan.so` | 785,320B | 785,320B | 代码完全相同 |
| `libMNN_CL.so` | 2,322,312B | 2,323,128B | 仅少 816B = 删掉的死实例回调 |

真机 A/B(设备 `64a4bad0`;`/data/local/tmp/ab_old` 与 `ab_new` 各自自带 `mnnsr-ncnn`、`libncnn.so`、
`libc++_shared.so`、一套 `libMNN*.so` 与**各自的模型副本**;每次运行前删 `*.cache.cl`/`*.tuned.cl` 保证冷跑;
`LD_DEBUG=lookup` 确认各自加载本地库):
| 用例 | 旧库输出 md5 | 新库输出 md5 | 一致 | 旧耗时 | 新耗时 |
|---|---|---|---|---|---|
| GPU `-b 3 -s 4 -P 10 -t 256 -T -u 1` | `6d48b81775e18878a806f9140d99f426` | 同左 | 是 | 36.84s | 36.34s |
| CPU `-b 0 -s 4 -P 10 -t 128` | `6013dd278d253bf76e461e69fe9bfebf` | 同左 | 是 | 40.31s | 40.44s |

附带一致性:两边 `TUNE_PROGRESS` 均 49 行(1/1026..49/1026)、CPU 均 0 行;显存 GPU 928.66MB / CPU 192.73MB 两边相同;
日志逐行只差耗时与 ETA;负向对照(把 `libMNN.so` 换成 0 字节)rc=1 且报 `CANNOT LINK EXECUTABLE`。

结论:**本轮不递增 versionCode、不出新 APK、不动 `3rdparty`/assets**。等下次有真正的功能/性能变化再出包。

- Hexagon 侧仍无法本地编译(需要 QNN/HTP SDK),因此 Track B 只做了静态与格式验证。
- 未 push 任何仓库。
- 真机只验了 CLI 侧输出等价(见 11.6),没有重装 GUI 走一遍"导入图 → 运行"的端到端流程(assets 未变,风险为零)。

