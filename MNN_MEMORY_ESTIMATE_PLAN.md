# MNN first-use memory estimation closeout

## Current goal

Estimate model/backend/tile allocation without a prior image run or calibration. Keep the UI responsive, prevent planning from overlapping inference, preserve tile selection and stitching, then build Release and install on the connected device with app data preserved. No commit or push is part of this closeout.

Status: automated closeout COMPLETE on 2026-12-06. Full JVM tests, Release lint/assembly, independent source review, native device matrix, APK verification, preserving installation, launch and extracted-asset hashes all passed. Version64 / 1.14.5 is installed on device64a4bad0. Manual UI acceptance remains with the user.

## Acceptance plan

1. Native `-q` loads the selected model, forces tuning NONE, defers initial resize and plans the effective tile. It loads no image, runs no model inference or tile probes, and writes no cache/calibration files. Check the versioned report and clean model directories on device.
2. Include runtime direct OpenCL resources and transfer storage once. Vulkan must prepare its actual driver-aligned transfer storage without submitting commands or reading uninitialized output. Compare first-use planning with allocation after a normal image inference across CPU/OpenCL/Vulkan and model families.
3. Add application buffers using load/inference/chroma/save phase maxima, actual output tensor shape/color, blending, reflection, prefetch and alpha. Check parsers, malformed/overflow inputs, grayscale/alpha/chroma and conversion/resampling cases with JVM tests.
4. Cancel obsolete plans and reap their processes before service processing starts. The service owns the accepted task and exit barrier across Activity destruction. Check cancellation and service handoff tests plus independent review.
5. Resolve substantive review findings, run the full JVM suite and Release lint/assembly, compare packaged native hashes, then `adb install -r`, launch and verify version 64 / 1.14.5.

Plan critique: this estimates logical backend and application allocations, not exact process RSS or driver object overhead. Runtime resize planning cannot prove arbitrary execution-only dynamic allocations or execution safety. Uncached automatic tiling displays the configured upper bound because the actual selected shape requires a probe. Planning itself allocates memory, so it runs in an isolated cancellable subprocess. Historical `.memest` profiles are retained as diagnostics but do not supply the GUI estimate.

## Implementation

- GUI uses `MnnMemoryPlanner` and `MnnMemoryEstimator.estimatePlan`; the old multiplier/profile helpers do not supply first-use estimates.
- Protocol: `MNN_MEMORY_PLAN v2 backend tile sessionMiB inputHostBytes outputHostBytes stagingBytes outputWidth outputHeight outputChannels color` (12 fields).
- Parser checks backend, finite positive allocation, shape, supported color and exact float output byte count.
- Planner uses structured arguments, 60 s timeout, stderr draining, generation invalidation and an eight-entry in-memory model/backend/tile/color cache. Every process remains registered until destruction and reaping.
- `ImageProcessor` executes the planner-exit barrier in its service-owned worker before inference. Rotation cannot discard an accepted Activity coroutine; stop interrupts pending barriers and suppresses obsolete callbacks.
- OpenCL runtime tracks direct allocations weakly with handle deduplication, includes retained copy/mapping storage, and exposes `MEMORY_STAGING=8` as bytes already included in MEMORY. Planner reserves only missing copy staging.
- Runtime source: `/home/bdy/mnn-port-runtime`, base `73d5297b`; generated patch is tracked in this repo. Do not use the Hexagon experimental `/home/bdy/MNN-master` checkout.
- Release version is 64 / 1.14.5 so upgraded installations refresh native assets.

## Earlier evidence, superseded by final closeout below

- OpenCL runtime Release rebuilt and installed. Independent runtime source review passed. A two-lifecycle device smoke test returned live allocations to zero after each teardown; copy staging was counted once and replaced at the correct larger size.
- Nine fresh OpenCL model/tile pairs (SRVGG, compact, RRDB; 64/128/256) matched post-inference allocation within 0.000487 MiB (v3 profile prints only three decimals). All planning directories stayed free of new sidecars. `-q -a -T` caused no tuning or probes.
- CPU tile128 matched at the same reporting precision after normalizing CPU Extension13 to logical CPU0.
- Vulkan nominal transfer reserve matched one tile128 sample but omitted driver alignment/converter costs; the final allocation-only preparation replaced it.
- `./gradlew :app:testDebugUnitTest`: passed, 80 tests across eight suites, zero failures/errors/skips. Log `/tmp/mnn-first-use-final-tests.log`.
- An earlier v64 Release attempt was interrupted: daemon log explicitly records client disconnection/cancellation, followed by R8 InterruptedException. That attempt left the old v63 APK. The successful final v64 assembly and installation below supersede it.

## Review ledger

- R1 output conversion/resampling temporary peaks: fixed; use actual native output dimensions and phase maxima.
- R2 planner exit before inference: fixed; process registry retains entries through reaping and service-owned barrier waits for every tracked process.
- R3 alpha decode/reconstruction: fixed; sample a small bitmap for alpha capability, recycle it, and conservatively bound on failure.
- R4 Gray2YCbCr/Gray2YUV reconstruction: fixed; account retained chroma merge temporaries while blend/reflection remain live.
- R5 Activity launch lost on rotation: fixed; accept task synchronously in the service and run its barrier in the processing worker. Independent closeout GUI review confirms resolution.
- R6 non-alpha grayscale decode lifetime: fixed. Reserve one additional byte/input pixel beyond separate BGR input/output, including overlap with processing; the 4000² x1 regression expects274 MB. RGB input is conservative by at most one extra byte/input pixel before MB rounding. Independent source review APPROVE; focused estimator suite passed43 tests with zero failures/errors/skips.
- R7 Vulkan transfer preparation must not submit readback of a model output before model execution: fixed with Tensor::prepareHostCopy and an appended Backend virtual. Allocate real host/converter storage, reuse it lazily in ordinary copies, invalidate with the existing cache, and perform no layout transitions, command submission or output reads. Independent source review APPROVE. Android runtime and authoritative CLI builds passed; clean device matrix passed (23 cases).

## Completed ownership and remaining manual acceptance

- `/root/closeout_native_review` completed R7, regenerated/verified the patch and rebuilt runtime plus CLI; report `/tmp/mnn-closeout-native-fix-report.md`.
- `/root/closeout_gui_review` completed/tested R6 and the full JVM/Release build; report `/tmp/mnn-closeout-gray-fix-report.md`.
- `/root/closeout_build_audit` completed independent source review, device matrix and final evidence audit. Root completed APK verification, preserving installation, launch and extracted-asset verification.
- User manual UI testing remains separate from automated/native verification.

## Prior delivered baseline

Version63 / 1.14.4 was built, hash-checked and installed with data preserved in the earlier calibration-based phase. Its verification does not cover this first-use implementation; the final current version must independently pass step5.

## Final native closeout evidence

- Allocation-only runtime Android arm64 Release build: passed, including the final Tensor.cpp CPU endpoint delta. Logs `/tmp/mnn-allocator-runtime-make.log` and `/tmp/mnn-allocator-runtime-final-check.log`.
- Final CLI: `cmake --build /tmp/mnnsr-memory-build --parallel 2` passed; Release, API24, NDK30.0.16248370, explicit c++_shared. Log `/tmp/mnn-allocator-cli-final-build.log`.
- All final CLI/runtime GUI assets match their build/bundle sources byte-for-byte. CLI6,554,488 bytes, SHA-256 `2ab860b37efbc82112d340e381e1141388c93fd37c2be66a2386ee558c1d5de0`. Asset manifest `/tmp/mnn-allocator-final-assets.json`. Runtime exports and CLI imports `Tensor::prepareHostCopy`, verifying the allocation-only implementation is packaged.
- Generated patch SHA-256 `f05239c0ce7f25eb2266cdbb4659fb600618122251043e1f4a52de8bb81cfc7b`; pristine apply/dry-run passed against `73d5297bc3cfa9ad274488aec25e6cb1acc7d474`. All42 patched files match both build snapshots.
- Fresh independent review `/tmp/mnn-closeout-independent-review.md`: R6, R7 and CPU endpoint no-op APPROVE. No substantive open source-review finding. Final tests, device matrix, APK verification and installation passed as recorded below.

## Final device evidence

- Device OnePlus OPD2404 (`64a4bad0`), fresh per-case directories; staged binaries match final GUI assets. Run `/tmp/mnn-first-use-device/20261206T034950Z`.
- All23 cases passed:22 normal-image allocation comparisons plus an auto/tune-request planning-only case. Three model families (SRVGG, compact, RRDB), OpenCL64/128/256, CPU64/128, Vulkan64/128, plus SRVGG Vulkan256. Every effective backend and exercised tile matched the request.
- All22 first-use `plan + missing staging` figures agree with post-inference allocation at the profile reporting precision0.001 MiB; maximum raw discrepancy0.000487 MiB, within the half-rounding unit. This is logical backend allocation agreement, not process RSS accuracy.
- All23 planning phases wrote no model sidecars and emitted no tuning/probe markers. All22 inference outputs decoded successfully with expected x4 dimensions and nonuniform image data.
- Eleven overlapping output comparisons against the prior baseline are pixel- and file-byte-identical; model/input fixture hashes match.
- Ordinary Vulkan inference retains its pre-existing tuning-mode fallback behavior; planning uses legal plain NONE and is verified free of tuning. No inference tuning behavior was changed as part of this closeout.
- Harness initially applied an extra no-tuning assertion to ordinary Vulkan inference; this /tmp-only assertion was corrected, and already-produced profiles/PNGs/logs were recovered and analyzed without extra inference. The strict no-tuning assertion remains on planning.
- Full report `/tmp/mnn-closeout-device-report.md`; matrix summary `/tmp/mnn-first-use-device/20261206T034950Z/summary.md`.

## Final JVM/Release evidence

- Focused43 estimator tests passed, zero failures/errors/skips: `./gradlew --console=plain --max-workers=2 :app:testDebugUnitTest --tests com.tumuyan.ncnn.realsr.MnnMemoryEstimatorTest`, `BUILD SUCCESSFUL in29m49s`; log `/tmp/mnn-closeout-gray-estimator-tests.log`. Host IO pressure caused substantial startup delay.
- Stable full command `./gradlew --console=plain --max-workers=2 :app:testDebugUnitTest :app:assembleRelease` passed with exit0, `BUILD SUCCESSFUL in 12m 1s`, 81 actionable tasks (20 executed, 61 up-to-date). Native assets were finalized before it started. Log `/tmp/mnn-closeout-release.log`.
- Full current-source XML results:81 tests across eight suites; zero failures, errors or skips. Includes43 estimator,5 planner and2 service-handoff tests.
- Normal Release lint remained enabled and reported no errors or warnings. Existing Kotlin/Java API and Gradle deprecation notices remain; they did not fail assembly.
- Source diff whitespace check passed for GUI, native planner and runtime README. The generated nested patch payload was preserved unchanged.

## Final APK and installation evidence

- APK: `RealSR-NCNN-Android-GUI/app/build/outputs/apk/release/RealSR-NCNN-Android-GUI-armv8a-1.14.5.apk`; 263,827,250 bytes, version64 / 1.14.5, arm64-v8a only.
- APK SHA-256: `4396a3f32d68a0d66f65a29edba937ccf295881e9c7fac39030b84ab585bcddb`.
- `python3 /tmp/mnn-closeout-verify-apk.py` passed: all eight native assets match source assets, CLI matches the authoritative native build, three runtime libraries match the installed bundle, protocol/API markers are present, APK signature and aapt version metadata verify. Report `/tmp/mnn-closeout-apk-verification.json`.
- `python3 /tmp/mnn-closeout-install.py` passed: `adb -s 64a4bad0 install -r` returned Success, installed version64 / 1.14.5, and installed base.apk hash matches the verified local APK. Report `/tmp/mnn-closeout-installation.json`.
- Application UID10359, firstInstallTime `2026-09-06 15:20:27`, and both credential/device-encrypted data-directory inodes remained unchanged. Existing app data was preserved. Before/after package dumps are saved under `/tmp/mnn-closeout-device-package-before.txt` and `/tmp/mnn-closeout-device-package.txt`.
- Install preflight initially stopped before any installation because Android16 dumpsys exposes `appId` instead of `userId`. Corrected the temporary verification script to support both; no application source changed.
- MainActivity launched with `Status: ok`; package process17611 remained alive. The inspected post-install log contained no application fatal exception, native fatal signal, ANR or asset-copy failure. Startup refreshed the assets successfully; all eight extracted native asset hashes match the verified APK. Evidence `/tmp/mnn-closeout-launch-log.txt` and `/tmp/mnn-closeout-extracted-assets.json`.
- No commit/push was performed. Remaining acceptance is the user's manual UI/real-image testing; automated checks have no open blocker.
