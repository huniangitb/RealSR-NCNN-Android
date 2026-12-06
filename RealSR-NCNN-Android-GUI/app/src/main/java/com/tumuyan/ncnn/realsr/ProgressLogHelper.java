package com.tumuyan.ncnn.realsr;

public class ProgressLogHelper {

    private static final java.util.regex.Pattern PROGRESS_PATTERN =
            java.util.regex.Pattern.compile("PROGRESS[:：]?\\s*(\\d+)\\s*/\\s*(\\d+)(?:\\|(\\d+)x(\\d+))?");

    /**
     * MNN GPU 调优进度: sessions 是已完成的 session 数, cand 是运行时累计实测的候选数。
     * total 为 -1 时不显示百分比, 因为 MNN 无法提前知道 session 总数。
     */
    private static final java.util.regex.Pattern TUNE_PATTERN =
            java.util.regex.Pattern.compile(
                    "TUNE_PROGRESS:\\s*sessions=(\\d+)\\s+total=(-?\\d+)\\s+cand=(\\d+)\\s+elapsed=([0-9.]+)s");

    private final StringBuilder logBuilder = new StringBuilder();
    private String lastProgressLine = "";
    private long startTime;

    public synchronized void reset() {
        logBuilder.setLength(0);
        lastProgressLine = "";
        startTime = System.currentTimeMillis();
    }

    public static boolean isProgressLine(String line) {
        if (line == null) return false;
        // 兼容两种进度格式:
        // 1) CLI 原生百分比: "35%" / " 35.5%  [1.2s/3.0s ETA]"
        // 2) JNI 统一机器格式: "PROGRESS:3/10" (前端按关键字匹配更新标题栏百分比)
        if (line.matches("\\s*\\d([0-9.]*)%(\\s.+)?")) return true;
        // 3) MNN 算子调优进度(机器格式, 由 CLI 直出)
        if (line.startsWith("TUNE_PROGRESS:")) return true;
        return line.startsWith("PROGRESS:");
    }

    /**
     * 从单行进度文本提取用于显示的进度字符串（静态工具，供通知栏等复用）。
     * PROGRESS:3/10 → "30%"；其他格式原样返回；空行返回空串。
     */
    public static String getProgressTextFor(String line) {
        return getProgressTextFor(null, line);
    }

    /**
     * 同 {@link #getProgressTextFor(String)}, 但调优进度需要 Context 取本地化文案
     * (调优进度没有百分比可显示, 只有"已调优 N 个算子 · Xs")。
     */
    public static String getProgressTextFor(android.content.Context context, String line) {
        if (line == null || line.isEmpty()) return "";
        if (line.startsWith("TUNE_PROGRESS:")) {
            java.util.regex.Matcher m = TUNE_PATTERN.matcher(line);
            if (!m.find()) return line;
            int sessions = Integer.parseInt(m.group(1));
            int total = Integer.parseInt(m.group(2));
            int candidates = Integer.parseInt(m.group(3));
            long seconds = Math.round(Double.parseDouble(m.group(4)));
            if (context != null) {
                if (total > 0 && sessions <= total) {
                    return context.getResources().getQuantityString(
                            R.plurals.tune_progress_ratio,
                            sessions,
                            sessions,
                            total,
                            sessions * 100 / total,
                            candidates,
                            seconds);
                }
                return context.getResources().getQuantityString(
                        R.plurals.tune_progress_count, sessions, sessions, candidates, seconds);
            }
            return total > 0 && sessions <= total
                    ? sessions + "/" + total + " · " + candidates + " candidates"
                    : sessions + " sessions · " + candidates + " candidates";
        }
        if (line.startsWith("PROGRESS:")) {
            java.util.regex.Matcher m = PROGRESS_PATTERN.matcher(line);
            if (m.find()) {
                int cur = Integer.parseInt(m.group(1));
                int total = Integer.parseInt(m.group(2));
                if (total > 0 && cur >= 0 && cur <= total) {
                    return (cur * 100 / total) + "%";
                }
            }
            return line;
        }
        return line.trim().split("\\s")[0];
    }

    public synchronized void appendLine(String line) {
        if (line == null || line.isEmpty()) return;

        if (isProgressLine(line)) {
            lastProgressLine = line;
        } else {
            logBuilder.append(line).append("\n");
            lastProgressLine = "";
        }
    }

    public synchronized String getDisplayText() {
        if (lastProgressLine.isEmpty()) {
            return logBuilder.toString();
        } else {
            return logBuilder.toString() + lastProgressLine;
        }
    }

    public synchronized String getFullLog() {
        return logBuilder.toString();
    }

    public synchronized String getProgressText() {
        return getProgressText(null);
    }

    public synchronized String getProgressText(android.content.Context context) {
        if (lastProgressLine.isEmpty()) return "";
        // MNN 调优进度会带候选计数; 总 session 数未知时不显示百分比。
        if (lastProgressLine.startsWith("TUNE_PROGRESS:")) {
            return getProgressTextFor(context, lastProgressLine);
        }
        // JNI 机器格式 "PROGRESS:3/10" → 百分比 "30%"
        if (lastProgressLine.startsWith("PROGRESS:")) {
            java.util.regex.Matcher m = PROGRESS_PATTERN.matcher(lastProgressLine);
            if (m.find()) {
                int cur = Integer.parseInt(m.group(1));
                int total = Integer.parseInt(m.group(2));
                if (total > 0 && cur >= 0 && cur <= total) {
                    return (cur * 100 / total) + "%";
                }
            }
            return lastProgressLine;
        }
        return lastProgressLine.trim().split("\\s")[0];
    }

    public synchronized boolean hasProgress() {
        return !lastProgressLine.isEmpty();
    }

    public synchronized float getElapsedTimeSeconds() {
        return (System.currentTimeMillis() - startTime) / 1000f;
    }

    public synchronized String getCompletionSummary(boolean success, String modelName, boolean isNcnnCommand) {
        return getCompletionSummary(success, modelName, isNcnnCommand, getElapsedTimeSeconds());
    }

    public synchronized String getCompletionSummary(
            boolean success, String modelName, boolean isNcnnCommand, float elapsedSeconds) {
        StringBuilder summary = new StringBuilder();

        if (!success) {
            summary.append("\nfail, use ").append(elapsedSeconds).append(" second");
        } else {
            summary.append("\nfinish, use ").append(elapsedSeconds).append(" second");
        }

        if (isNcnnCommand && modelName != null && !modelName.isEmpty()) {
            summary.append(", ").append(modelName);
        }

        summary.append("\n");
        return summary.toString();
    }
}
