package com.tumuyan.ncnn.realsr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.app.NotificationCompat;

public class ProcessingService extends Service {
    private static final String TAG = "ProcessingService";
    private static final String CHANNEL_ID_PROGRESS = "channel_progress";
    private static final String CHANNEL_ID_ALIVE = "channel_service_alive";
    private static final int NOTIFICATION_ID = 1;
    public static final String ACTION_STOP_TASK = "com.tumuyan.ncnn.realsr.ACTION_STOP_TASK";

    private final IBinder binder = new LocalBinder();
    private ImageProcessor imageProcessor;
    private NotificationManager notificationManager;
    private int notifySetting = 2; // 0: Silent, 1: Result Only, 2: Detailed
    private static final long NOTIFICATION_UPDATE_INTERVAL_MS = 500;
    private long lastNotificationUpdateTime = 0;
    /** 最后一条进度行, 供 Activity 重建后恢复标题栏文案。 */
    private volatile String lastProgressLine = "";
    private volatile String lastTaskCommand = "";
    private volatile long currentTaskId;

    /**
     * 通知栏"停止"按钮被点后的界面回调。
     *
     * 通知栏那条路径没有经过 Activity 的 stopCommand(): ImageProcessor.cancelCurrentTask() 会让
     * 令牌失效, 在跑任务的后续回调全被丢弃, 于是 Activity 永远停在"处理中"(而通知已经消失)。
     * 绑定时由 Activity 注册, 解绑时清空(持有的是 Activity, 不能留活引用)。
     */
    private volatile Runnable stopListener;

    /** 当前绑定 Activity 的任务完成通知; 配置变更后由新 Activity 重新注册。 */
    public interface TaskFinishedListener {
        void onTaskFinished(long taskId, String result, String error, boolean success, long elapsedMs);
    }
    public interface TaskProgressListener {
        void onTaskProgress(long taskId, String line);
    }
    private volatile TaskFinishedListener taskFinishedListener;
    private volatile TaskProgressListener taskProgressListener;
    private volatile boolean taskFinished = true;
    private volatile boolean lastTaskSuccess;
    private volatile boolean lastTaskResultConsumed;
    private volatile String lastTaskResult = "";
    private volatile String lastTaskError = "";
    private volatile long taskStartElapsedRealtime;
    private volatile long lastTaskElapsedMs;

    public void setStopListener(Runnable listener) {
        this.stopListener = listener;
    }

    public void setTaskFinishedListener(TaskFinishedListener listener) {
        this.taskFinishedListener = listener;
        if (listener != null) deliverFinishedTask(listener);
    }

    public void setTaskProgressListener(TaskProgressListener listener) {
        this.taskProgressListener = listener;
    }

    /** Replays a retained terminal result to the currently bound Activity, if one exists. */
    public void replayFinishedTask() {
        TaskFinishedListener listener = taskFinishedListener;
        if (listener != null) deliverFinishedTask(listener);
    }

    private void deliverFinishedTask(TaskFinishedListener listener) {
        long taskId = currentTaskId;
        if (taskId == 0 || !taskFinished) return;
        listener.onTaskFinished(taskId, lastTaskResult, lastTaskError, lastTaskSuccess, lastTaskElapsedMs);
    }

    /** Only one Activity instance may claim the side effects for a finished task. */
    public synchronized boolean consumeTaskResult(long taskId) {
        if (taskId == 0 || taskId != currentTaskId || !taskFinished || lastTaskResultConsumed) {
            return false;
        }
        lastTaskResultConsumed = true;
        return true;
    }

    /** 任务是否仍在跑。界面重建后靠它恢复 busy/停止按钮(服务比 Activity 活得久)。 */
    public boolean isTaskRunning() {
        return imageProcessor != null && imageProcessor.isRunning();
    }

    /** 恢复用的进度文案(调优进度需要 Context 取本地化模板)。 */
    public String getLastProgressText() {
        String line = lastProgressLine;
        return line.isEmpty() ? "" : ProgressLogHelper.getProgressTextFor(this, line);
    }

    public String getLastTaskCommand() {
        return lastTaskCommand;
    }

    public long getCurrentTaskId() {
        return currentTaskId;
    }

    public class LocalBinder extends Binder {
        public ProcessingService getService() {
            return ProcessingService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        imageProcessor = new ImageProcessor();
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        createNotificationChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_TASK.equals(intent.getAction())) {
            Log.i(TAG, "Received stop action");
            cancelTask();
            stopForeground(true);
            stopSelf();
            // onStartCommand 就在主线程, 可直接回到 Activity 复位 busy/进度文案
            Runnable listener = stopListener;
            if (listener != null) listener.run();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (imageProcessor != null) {
            imageProcessor.shutdown();
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Channel for detailed progress updates (notify=2)
            NotificationChannel progressChannel = new NotificationChannel(
                    CHANNEL_ID_PROGRESS,
                    getString(R.string.notification_channel_progress),
                    NotificationManager.IMPORTANCE_LOW); // Low to avoid sound on every update
            progressChannel.setDescription("Shows detailed progress of image processing tasks");

            // Channel for alive status (notify=0 or 1)
            NotificationChannel aliveChannel = new NotificationChannel(
                    CHANNEL_ID_ALIVE,
                    getString(R.string.notification_channel_alive),
                    NotificationManager.IMPORTANCE_LOW); // Low for silent running
            aliveChannel.setDescription("Keeps the service alive in background");

            notificationManager.createNotificationChannel(progressChannel);
            notificationManager.createNotificationChannel(aliveChannel);
        }
    }

    public synchronized long startTask(String command, String workingDir, int notifySetting,
            ImageProcessor.ProcessCallback callback) {
        return startTask(command, workingDir, notifySetting, callback, null);
    }

    public synchronized long startTask(String command, String workingDir, int notifySetting,
            ImageProcessor.ProcessCallback callback, Runnable beforeProcess) {
        final long taskId = currentTaskId + 1;
        currentTaskId = taskId;
        this.notifySetting = notifySetting;
        this.lastNotificationUpdateTime = 0;
        this.taskFinished = false;
        this.lastTaskResultConsumed = false;
        this.lastTaskResult = "";
        this.lastTaskError = "";
        this.taskStartElapsedRealtime = SystemClock.elapsedRealtime();
        this.lastTaskElapsedMs = 0;
        this.lastTaskCommand = command == null ? "" : command;
        // Initial notification
        lastProgressLine = "";
        startForeground(NOTIFICATION_ID,
                createNotification(getString(R.string.notification_processing), true));

        StringBuilder taskOutput = new StringBuilder();
        imageProcessor.executeCommand(command, workingDir, new ImageProcessor.ProcessCallback() {
            @Override
            public void onProgress(String line) {
                synchronized (taskOutput) {
                    taskOutput.append(line).append('\n');
                }
                if (ProgressLogHelper.isProgressLine(line)) lastProgressLine = line;
                updateNotification(line);
                TaskProgressListener listener = taskProgressListener;
                if (listener != null) listener.onTaskProgress(taskId, line);
                if (callback != null) {
                    callback.onProgress(line);
                }
            }

            @Override
            public void onCompleted(String result, boolean success) {
                String capturedOutput;
                synchronized (taskOutput) {
                    capturedOutput = taskOutput.toString();
                }
                finishTask(taskId, result == null || result.isEmpty() ? capturedOutput : result, "", success);
                forceUpdateNotification(success ?
                        getString(R.string.done) :
                        getString(R.string.notification_fail));
                boolean removeNotification = (notifySetting == 0 || notifySetting == 3);
                stopForeground(removeNotification);

                if (callback != null) {
                    callback.onCompleted(result, success);
                }
            }

            @Override
            public void onError(String error) {
                String capturedOutput;
                synchronized (taskOutput) {
                    capturedOutput = taskOutput.toString();
                }
                finishTask(taskId, capturedOutput, error, false);
                forceUpdateNotification(getString(R.string.notification_fail));
                boolean removeNotification = (notifySetting == 0 || notifySetting == 3);
                stopForeground(removeNotification);

                if (callback != null) {
                    callback.onError(error);
                }
            }
        }, beforeProcess);
        return taskId;
    }

    private void finishTask(long taskId, String result, String error, boolean success) {
        TaskFinishedListener listener;
        synchronized (this) {
            // ImageProcessor reports onError and then onCompleted from finally for process failures.
            // Keep the first terminal event so one failed command cannot be handled twice.
            if (taskId != currentTaskId || taskFinished) return;
            lastTaskResult = result == null ? "" : result;
            lastTaskError = error == null ? "" : error;
            lastTaskSuccess = success;
            lastTaskResultConsumed = false;
            lastTaskElapsedMs = Math.max(0, SystemClock.elapsedRealtime() - taskStartElapsedRealtime);
            taskFinished = true;
            listener = taskFinishedListener;
        }
        if (listener != null) {
            listener.onTaskFinished(taskId, lastTaskResult, lastTaskError, success, lastTaskElapsedMs);
        }
    }

    public void cancelTask() {
        if (imageProcessor != null) {
            imageProcessor.cancelCurrentTask();
        }
        long taskId = currentTaskId;
        if (taskId != 0 && !taskFinished) finishTask(taskId, "", "Task cancelled", false);
    }

    private void updateNotification(String text) {
        if (notifySetting != 2 && notifySetting != 3) return;
        if (!ProgressLogHelper.isProgressLine(text)) return;

        long now = System.currentTimeMillis();
        if (now - lastNotificationUpdateTime < NOTIFICATION_UPDATE_INTERVAL_MS) return;
        lastNotificationUpdateTime = now;

        // PROGRESS:3/10 → "30%"；TUNE_PROGRESS:.. → "调优中 N 个算子 · Xs"(无百分比)
        String display = ProgressLogHelper.getProgressTextFor(this, text);
        if (display.isEmpty()) display = text;
        notificationManager.notify(NOTIFICATION_ID, createNotification(display, true));
    }

    private void forceUpdateNotification(String text) {
        if (notifySetting == 0) return;
        lastNotificationUpdateTime = System.currentTimeMillis();
        // 终态通知: 不再 setOngoing, 否则通知栏里这条永远滑不掉(实测只能等进程结束)
        notificationManager.notify(NOTIFICATION_ID, createNotification(text, false));
    }

    private Notification createNotification(String text, boolean ongoing) {
        // Use PROGRESS channel for Detailed modes (2, 3), ALIVE for others (0, 1)
        String channelId = (notifySetting == 2 || notifySetting == 3) ? CHANNEL_ID_PROGRESS : CHANNEL_ID_ALIVE;
        String title = getString(R.string.app_name);

        // Intent to open MainActivity
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0));

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, channelId)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pendingIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing);

        if (ongoing) {
            // 通知栏里的"停止": 此前 ACTION_STOP_TASK 只有处理方没有发送方(全仓库 0 处 send),
            // 长任务在后台除了回应用没有别的入口停下。
            Intent stopIntent = new Intent(this, ProcessingService.class).setAction(ACTION_STOP_TASK);
            PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                            ? PendingIntent.FLAG_IMMUTABLE : 0));
            builder.addAction(0, getString(R.string.notification_stop), stopPending);
        }

        return builder.build();
    }
}
