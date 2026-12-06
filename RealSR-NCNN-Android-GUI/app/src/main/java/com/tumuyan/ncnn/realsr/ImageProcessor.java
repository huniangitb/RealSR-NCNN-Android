package com.tumuyan.ncnn.realsr;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InterruptedIOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 图像处理器类，负责管理后台任务和进程执行。
 * 使用 ExecutorService 替代原始线程，提供更好的并发控制。
 */
public class ImageProcessor {
    private static final String TAG = "ImageProcessor";
    private final ExecutorService executorService;
    private Process currentProcess;
    private Future<?> currentTask;
    /**
     * 任务令牌: 每次启动/取消都自增, 回调前比对。旧实现用单个 `taskCancelled` 布尔,
     * "停止"后立刻重跑时新任务会把它清零, 旧任务随后的 onCompleted 会把 busy 改回 false、
     * 日志覆盖成失败 —— 而新任务正跑着。
     */
    private final AtomicInteger taskSeq = new AtomicInteger(0);
    private volatile int currentTaskId = 0;
    /** 当前任务 sh 的 pid(由 shell 自己写 pidfile 得到), 用于杀整棵进程树 */
    private volatile int currentPid = -1;

    public interface ProcessCallback {
        void onProgress(String line);
        void onCompleted(String result, boolean success);
        void onError(String error);
    }

    /**
     * 是否有任务在跑。Activity 重建(转屏/小窗/改字号)后必须靠它恢复 busy ——
     * 服务比界面活得久, 而 busy 只是界面状态, 重建后归 false 会让用户看到"空闲"
     * 却又停不掉正在跑的任务, 再点运行还会先把上一轮 SIGKILL 掉。
     */
    public boolean isRunning() {
        Future<?> task = currentTask;
        return task != null && !task.isDone();
    }

    public ImageProcessor() {
        // 使用单线程执行器，确保任务按顺序执行（如果需要并发可以改为 newFixedThreadPool）
        this.executorService = Executors.newSingleThreadExecutor();
    }

    public void executeCommand(String command, String workingDir, ProcessCallback callback) {
        executeCommand(command, workingDir, callback, null);
    }

    public void executeCommand(String command, String workingDir, ProcessCallback callback,
            Runnable beforeProcess) {
        cancelCurrentTask();
        final int myId = taskSeq.incrementAndGet();
        currentTaskId = myId;
        // 所有回调都经过令牌过滤: 被取消/被新任务取代的旧任务不再影响 UI 状态
        final ProcessCallback guarded = guard(myId, callback);

        currentTask = executorService.submit(() -> {
            if (beforeProcess != null) {
                try {
                    beforeProcess.run();
                } catch (Exception e) {
                    if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                    guarded.onError("Cannot finish memory planning: " + e.getMessage());
                    return;
                }
            }
            if (myId != currentTaskId || Thread.currentThread().isInterrupted()) return;
            // 内存峰值不再用 GUI 自身的 PSS 前后差: CLI 是独立子进程, 它的显存/内存占用
            // 不计入本进程 PSS, 旧实现恒显示 0~3MB(与真实占用无关)。现在读子进程打印的
            // "[memory] gpu live X MB peak Y MB"(见 runProcess 的解析), CPU 后端不打印则不显示。
            runProcess(command, workingDir, guarded);
        });
    }

    /** 包一层令牌过滤: 令牌过期(被取消/被新任务取代)后所有回调静默丢弃。 */
    private ProcessCallback guard(final int taskId, final ProcessCallback target) {
        return new ProcessCallback() {
            @Override
            public void onProgress(String line) {
                if (taskId == currentTaskId) target.onProgress(line);
            }

            @Override
            public void onCompleted(String result, boolean success) {
                if (taskId == currentTaskId) target.onCompleted(result, success);
            }

            @Override
            public void onError(String error) {
                if (taskId == currentTaskId) target.onError(error);
            }
        };
    }

    /**
     * 解析 Anime4k 命令并通过 JNI 调用 libanime4k.so 处理。
     * 命令格式：./Anime4k -i <input> -o <output> -m <model> -p <processor> -f <factor>
     * JNI 在 app 进程内执行，工作目录不是运行目录，因此相对路径
     * （input.png/output.png）需解析为运行目录的绝对路径。
     * JNI 返回格式：成功 "OK|<backend>|<gpuName>"，失败 "ERR|<error message>"。
     * @return 成功返回设备信息描述，失败返回 "ERR|..." 前缀的错误信息
     */
    private String runAnime4kJni(String command, String workingDir) {
        try {
            String input = null, output = null, model = null, processor = "auto";
            double factor = 2.0;
            String[] tokens = command.trim().split("\\s+");
            for (int i = 0; i < tokens.length; i++) {
                String t = tokens[i];
                String next = (i + 1 < tokens.length) ? tokens[i + 1] : null;
                if (next == null) continue;
                switch (t) {
                    case "-i": case "--input": input = next; i++; break;
                    case "-o": case "--output": output = next; i++; break;
                    case "-m": case "--model": model = next; i++; break;
                    case "-p": case "--processor": processor = next; i++; break;
                    case "-f": case "--factor":
                        try { factor = Double.parseDouble(next); } catch (NumberFormatException ignored) {}
                        i++; break;
                    default: break;
                }
            }
            if (input == null || output == null || model == null) {
                return "ERR|Anime4k: missing -i/-o/-m argument";
            }
            // 相对路径 → 运行目录绝对路径（JNI 进程 cwd 非运行目录）
            if (workingDir != null) {
                if (!input.startsWith("/")) input = workingDir + "/" + input;
                if (!output.startsWith("/")) output = workingDir + "/" + output;
            }
            Log.d(TAG, "Anime4k JNI: input=" + input + " output=" + output +
                    " model=" + model + " processor=" + processor + " factor=" + factor);
            return Anime4kProcessor.process(input, output, model, processor, -1, factor);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "libanime4k.so not loaded", e);
            return "ERR|libanime4k.so not loaded: " + e.getMessage();
        } catch (Exception e) {
            Log.e(TAG, "Anime4k JNI exception", e);
            return "ERR|" + e.getMessage();
        }
    }

    /**
     * mnnsr / realcugan 命令改写：经 nsrun 包装执行。
     * nsrun + libnspatch.so(来自 nsbypass 工程)以 LD_PRELOAD 方式给子进程创建不受限
     * linker namespace 并接管 dlopen, 使 CLI 能加载 vendor 的 libOpenCL.so / libvulkan.so
     * 及其驱动链(否则 app 派生的子进程受 namespace 白名单限制, GPU 后端直接不可用)。
     * 同时把 mnnsr 历史命令中的 "-p <数字>"(prepadding)改写为 CLI 的 "-P <数字>"——
     * mnnsr CLI 的 -p 是输出命名模板, 语义不同; 不改写会导致切块边界填充丢失。
     * 注意: 命令中可能含 shell 转义路径(ShellUtils.escapeShellArgument 的引号/反斜杠),
     * 因此只做字符串级改写(-p→-P 与加前缀), 不做按空白切分, 避免破坏转义。
     */
    private String wrapCliWithNsrun(String command) {
        String cmd = command;
        if (cmd.trim().startsWith("./mnnsr-ncnn")) {
            // "-p <数字>" → "-P <数字>"; 其余原样保留
            cmd = cmd.replaceAll("(^|\\s)-p\\s+(\\d+)(?=\\s|$)", "$1-P $2");
        }
        return "./nsrun -l . " + cmd.trim();
    }

    private void runProcess(String command, String workingDir, ProcessCallback callback) {
        StringBuilder resultBuilder = new StringBuilder();
        boolean success = false;

        // Anime4KCPP v3.2.0 改为 JNI 调用（app 进程内加载，继承 classloader
        // namespace，<uses-native-library> 声明生效，可绕过 linker namespace 隔离）。
        // 不再通过独立可执行文件（exec 子进程）运行 ./Anime4k。
        // JNI 返回格式："OK|<backend>|<gpuName>" 或 "ERR|<error message>"
        if (command != null && command.trim().startsWith("./Anime4k")) {
            // 新任务开始前清除取消标志（executeCommand 的 cancelCurrentTask 会无条件置位）
            Anime4kProcessor.reset();
            // 处理开始前最先显示推理后端 / GPU 型号（JNI 内 process 前回调）
            Anime4kProcessor.setOnInfoListener(info -> callback.onProgress(info));
            // 注册进度回调：JNI 内 2x 放大阶段进度 → GUI 进度显示
            Anime4kProcessor.setOnProgressListener((current, total) ->
                    callback.onProgress("PROGRESS:" + current + "/" + total));
            String result = runAnime4kJni(command, workingDir);
            Anime4kProcessor.setOnProgressListener(null);
            Anime4kProcessor.setOnInfoListener(null);
            if (result != null && result.startsWith("OK|")) {
                success = true;
                String[] parts = result.split("\\|", 3);
                String backend = parts.length > 1 ? parts[1] : "Unknown";
                String gpu = parts.length > 2 ? parts[2] : "";
                StringBuilder info = new StringBuilder("Anime4KCPP: 推理后端 " + backend);
                if (backend.equals("OpenCL") && !gpu.isEmpty()) {
                    info.append("，GPU ").append(gpu);
                }
                Log.d(TAG, info.toString());
                callback.onProgress(info.toString());
                callback.onCompleted(resultBuilder.toString(), true);
            } else {
                String error = (result != null && result.startsWith("ERR|"))
                        ? result.substring(4) : "Anime4k JNI failed";
                Log.e(TAG, "Anime4k JNI error: " + error);
                callback.onError(error);
            }
            return;
        }

        try {
            Log.d(TAG, "Executing command: " + command);
            ProcessBuilder processBuilder = new ProcessBuilder("sh");
            // 统一把工作目录交给子进程(此前只有 ./magick 前缀才 cd, 相对路径命令会落在 "/")
            processBuilder.directory(new File(workingDir));
            processBuilder.redirectErrorStream(true);
            
            // 让 sh 把自己的 pid 写进工作目录下的临时文件: Android 的 java.lang.Process 没有
            // pid()(Java 9 API 未实现), 而杀整棵进程树需要这个根 pid。$$ 即 sh 自身。
            File pidFile = new File(workingDir, PID_FILE_NAME);
            //noinspection ResultOfMethodCallIgnored
            pidFile.delete();
            synchronized (this) {
                currentProcess = processBuilder.start();
            }

            OutputStream os = currentProcess.getOutputStream();
            // workingDir 来自应用缓存目录（getCacheDir），参数来源可信
            String setupCmd = "echo $$ > " + pidFile.getAbsolutePath()
                    + "; cd " + workingDir + "; chmod +x *ncnn nsrun 2>/dev/null; export LD_LIBRARY_PATH=" + workingDir + ";\n";
            // mnnsr/realcugan 经 nsrun 包装执行(绕开 linker namespace 限制加载 vendor OpenCL/Vulkan 库)
            String execCmd = command.trim();
            if (execCmd.startsWith("./mnnsr-ncnn") || execCmd.startsWith("./realcugan-ncnn")) {
                execCmd = wrapCliWithNsrun(execCmd);
            }
            os.write(setupCmd.getBytes());
            os.write((execCmd + "\n").getBytes());
            os.write("exit\n".getBytes());
            os.flush();
            os.close();
            currentPid = readPidFile(pidFile);

            BufferedReader reader = new BufferedReader(new InputStreamReader(currentProcess.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Task interrupted");
                }
                // 过滤无用日志
                if (line.contains("unused DT entry")) continue;
                if (line.startsWith("CPU Group:")) continue;
                if (line.startsWith("(last_midr")) continue;
                if (line.startsWith("Error tunning info")) continue;
                // MNN 算子调优进度 "TUNE_PROGRESS: sessions=.. total=.. cand=.. elapsed=..s" 原样转发:
                // 上游只报"已完成调优的算子数", 不给总数, 所以这里不换算百分比(旧的 done/total
                // 映射从第二个形状起恒 100%, 是假进度)。ProgressLogHelper 负责渲染文案。
                // "TUNING|..." 为调优状态标识行, 同样原样转发。
                // MNN 侧显存占用(仅 GPU 后端打印): "[memory] gpu live 12.3MB peak 928.7MB"
                // 换成用户可读的一行, 顶替原先那个不含子进程的 PSS 差值。
                if (line.startsWith("[memory] gpu live ")) {
                    String peak = parseMemoryPeak(line);
                    Log.d(TAG, line);
                    if (peak != null) {
                        callback.onProgress("内存峰值: 约 " + peak + " MB");
                        resultBuilder.append(line).append("\n");
                        continue;
                    }
                }
                Log.d(TAG, line);
                callback.onProgress(line);
                resultBuilder.append(line).append("\n");
            }
            
            int exitCode = currentProcess.waitFor();
            success = (exitCode == 0);
            Log.d(TAG, "Process finished with exit code: " + exitCode);

        } catch (InterruptedException e) {
            Log.w(TAG, "Process interrupted");
            callback.onError("Process interrupted");
        } catch (InterruptedIOException e) {
            Log.w(TAG, "Process stream closed by cancel, treating as normal cancellation");
            callback.onError("Task cancelled");
        } catch (Exception e) {
            Log.e(TAG, "Error executing process", e);
            callback.onError(e.getMessage());
        } finally {
            // 结束/取消都要把整棵进程树清掉: 命令是写进 sh 的 stdin 执行的, CLI 是 sh 的子进程,
            // 只 destroy() sh 会让 nsrun/mnnsr-ncnn 被 init 收养后继续占 GPU、继续写输出。
            destroyProcessTree();
            //noinspection ResultOfMethodCallIgnored
            new File(workingDir, PID_FILE_NAME).delete();
            // 被取消/被新任务取代时 guard 会丢弃这次回调, 不会把新任务的 busy 改回 false
            callback.onCompleted(resultBuilder.toString(), success);
        }
    }

    /**
     * 取消当前任务。令牌先自增, 使在跑任务的后续回调全部失效(见 {@link #guard}),
     * 再杀整棵进程树。
     */
    public void cancelCurrentTask() {
        currentTaskId = taskSeq.incrementAndGet();
        // JNI 推理无法用线程中断强行停止：置位 native 取消标志，tile 循环检查后提前退出
        // (Anime4k JNI; mnnsr 已改为 CLI 子进程, 直接 destroy 进程树即可)
        try { Anime4kProcessor.cancel(); } catch (Throwable ignored) {}
        if (currentTask != null && !currentTask.isDone()) {
            currentTask.cancel(true);
        }
        destroyProcessTree();
    }

    /**
     * 杀掉 currentProcess 及其所有后代进程(整棵进程树)。
     *
     * 只对 sh 调 destroy() 时, 命令里实际干活的 ./nsrun -> ./mnnsr-ncnn 会被 init 收养并继续
     * 运行(实测: destroy 后 sh 退出、子进程存活), 停止按钮因此"停不掉"推理, 还会与下一次
     * 运行抢显存、互相覆盖 output.png。这里先按 /proc 收集后代, 从叶子往上 SIGKILL,
     * 再杀 shell 本身。不需要 root, 只能杀同一 uid 的进程(本来就是我们的)。
     */
    private void destroyProcessTree() {
        final Process p;
        synchronized (this) {
            p = currentProcess;
            currentProcess = null;
        }
        if (p == null) return;
        int pid = currentPid > 0 ? currentPid : pidOf(p);
        currentPid = -1;
        if (pid > 0) {
            List<Integer> kids = collectDescendants(pid);
            for (int i = kids.size() - 1; i >= 0; i--) killQuietly(kids.get(i));
            killQuietly(pid);
        }
        try { p.destroy(); } catch (Throwable ignored) {}
    }

    private static final String PID_FILE_NAME = ".task-shell.pid";

    /**
     * 等 shell 把 `echo $$ > pidfile` 落盘后读出根 pid。
     * 常规路径(<5ms)即可读到; 最多等 ~300ms, 取不到返回 -1(退化为只 destroy 外壳进程)。
     */
    private static int readPidFile(File pidFile) {
        for (int i = 0; i < 30; i++) {
            try (BufferedReader reader = new BufferedReader(new FileReader(pidFile))) {
                String line = reader.readLine();
                if (line != null) {
                    int pid = Integer.parseInt(line.trim());
                    if (pid > 0) return pid;
                }
            } catch (Exception ignored) {
                // 文件还没创建/内容未写完: 短暂重试
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        return -1;
    }

    /**
     * 兜底取 pid: Android 的 java.lang.Process 没有 pid()/toHandle()(API 26 的
     * ProcessHandle 在 libcore 上也不可用), 只能反射 `java.lang.UNIXProcess#pid`。
     * 取不到返回 -1(此时只能 destroy 外壳进程)。
     */
    private static int pidOf(Process p) {
        try {
            java.lang.reflect.Field field = p.getClass().getDeclaredField("pid");
            field.setAccessible(true);
            return field.getInt(p);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 按 /proc 的 ppid 关系收集 rootPid 的全部后代(不含自身)。 */
    private static List<Integer> collectDescendants(int rootPid) {
        List<Integer> result = new ArrayList<>();
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return result;
        Map<Integer, List<Integer>> children = new HashMap<>();
        for (File e : entries) {
            String name = e.getName();
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            int pid;
            try {
                pid = Integer.parseInt(name);
            } catch (NumberFormatException ex) {
                continue;
            }
            int ppid = readParentPid(pid);
            if (ppid <= 0) continue;
            List<Integer> list = children.get(ppid);
            if (list == null) {
                list = new ArrayList<>();
                children.put(ppid, list);
            }
            list.add(pid);
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(rootPid);
        while (!queue.isEmpty()) {
            List<Integer> list = children.get(queue.poll());
            if (list == null) continue;
            for (int child : list) {
                result.add(child);
                queue.add(child);
            }
        }
        return result;
    }

    /**
     * 从 CLI 的 "[memory] gpu live 12.3MB peak 928.7MB" 里取出峰值(单位 MB)。
     * 解析失败返回 null(调用方退回原样转发)。
     */
    private static String parseMemoryPeak(String line) {
        try {
            int i = line.indexOf("peak ");
            if (i < 0) return null;
            int j = line.indexOf("MB", i);
            if (j < 0) return null;
            return line.substring(i + 5, j).trim();
        } catch (Exception e) {
            return null;
        }
    }

    /** 读 /proc/<pid>/stat 的 ppid 字段(第 2 个 `)` 之后的第 2 列)。 */
    private static int readParentPid(int pid) {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/" + pid + "/stat"))) {
            String line = reader.readLine();
            if (line == null) return -1;
            int close = line.lastIndexOf(')');
            if (close < 0 || close + 2 >= line.length()) return -1;
            String[] rest = line.substring(close + 2).split(" ");
            if (rest.length < 2) return -1;
            return Integer.parseInt(rest[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    private static void killQuietly(int pid) {
        try {
            android.os.Process.sendSignal(pid, android.os.Process.SIGNAL_KILL);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Runtime.getRuntime().exec(new String[]{"kill", "-9", String.valueOf(pid)}).waitFor();
        } catch (Throwable ignored) {
        }
    }

    public void shutdown() {
        executorService.shutdownNow();
    }
}
