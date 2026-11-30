package com.lanremote.host;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;

import java.util.List;

/**
 * 服务被系统/用户杀掉后自动拉起（可在界面关闭）。
 *
 * 1. 主服务 onDestroy（被用户或系统停掉）→ 本服务收到 ACTION_MAIN_SERVICE_DIED，
 *    5 秒后重新拉起主服务；
 * 2. 进程被直接杀掉（连 onDestroy 都没走）→ AlarmManager 每 60 秒兜底检查一次，
 *    发现主服务不在就拉起（开机时也会触发一次）；
 * 3. 用户在白板界面点「停止服务」会写 running=false 标记，所有自动拉起都会跳过，
 *    直到下次点「启动服务」。
 *
 * 注意：本服务本身是前台服务（API 26+ 后台启动服务有限制，而 Alarm 触发时 App 在后台），
 * 通知使用 IMPORTANCE_MIN 渠道，尽量不打扰。
 */
public final class WatchdogService extends Service {
    public static final String ACTION_START = "com.lanremote.host.action.WATCHDOG_START";
    static final String ACTION_MAIN_SERVICE_DIED = "com.lanremote.host.action.SERVICE_DIED";
    static final String ACTION_WATCHDOG_TICK = "com.lanremote.host.action.WATCHDOG_TICK";

    private static final long RESTART_DELAY_MS = 5000L;
    private static final long TICK_INTERVAL_MS = 60000L;
    private static final int REQ_RESTART = 1001;
    private static final int REQ_TICK = 1002;
    private static final int NOTIFICATION_ID = 8898;
    private static final String CHANNEL_ID = "lan_remote_watchdog";

    private BroadcastReceiver receiver;
    private Prefs prefs;

    public static void start(Context context) {
        Intent intent = new Intent(context, WatchdogService.class);
        intent.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable t) {
            StatusBus.log("看门狗启动失败：" + t);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, WatchdogService.class));
    }

    /** 主服务 onDestroy 时调用：5 秒后自动重启。 */
    public static void notifyMainServiceStopped(Context context) {
        try {
            Intent intent = new Intent(ACTION_MAIN_SERVICE_DIED);
            intent.setPackage(context.getPackageName());
            context.sendBroadcast(intent);
        } catch (Throwable t) {
            StatusBus.log("发送重启请求失败：" + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        createChannel();
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? "" : intent.getAction();
                if (ACTION_MAIN_SERVICE_DIED.equals(action)) {
                    StatusBus.log("主服务已停止，5 秒后自动重启");
                    scheduleRestartAlarm(RESTART_DELAY_MS);
                } else if (ACTION_WATCHDOG_TICK.equals(action)) {
                    onTick();
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_MAIN_SERVICE_DIED);
        filter.addAction(ACTION_WATCHDOG_TICK);
        registerReceiver(receiver, filter);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        scheduleInexactAlarm();
        StatusBus.log("看门狗已启动（每分钟检查一次，被停止后 5 秒重启）");
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (receiver != null) {
            try {
                unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
            receiver = null;
        }
        cancelAlarm();
        StatusBus.log("看门狗已停止");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void onTick() {
        if (!prefs.isServiceRunning()) {
            StatusBus.log("看门狗检查：主服务不在运行，正在拉起");
            startMainService();
        }
        scheduleInexactAlarm();
    }

    private void scheduleRestartAlarm(long delayMs) {
        if (!prefs.isServiceRunning()) {
            StatusBus.log("自动重启已跳过（用户主动停止或未启动）");
            return;
        }
        try {
            AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                startMainService();
                return;
            }
            alarmManager.set(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + delayMs, restartPendingIntent());
        } catch (Throwable t) {
            StatusBus.log("设置自动重启 Alarm 失败：" + t);
            startMainService();
        }
    }

    private void scheduleInexactAlarm() {
        if (Build.VERSION.SDK_INT < 19) {
            return;
        }
        try {
            AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                return;
            }
            PendingIntent pendingIntent = tickPendingIntent();
            // setInexactRepeating 在 API 19+ 不需要精确闹钟权限（精确闹钟需要 SCHEDULE_EXACT_ALARM）
            alarmManager.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + TICK_INTERVAL_MS,
                    TICK_INTERVAL_MS, pendingIntent);
        } catch (Throwable t) {
            StatusBus.log("设置定时检查 Alarm 失败：" + t);
        }
    }

    private void cancelAlarm() {
        try {
            AlarmManager alarmManager = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (alarmManager != null) {
                alarmManager.cancel(tickPendingIntent());
                alarmManager.cancel(restartPendingIntent());
            }
        } catch (Throwable ignored) {
        }
    }

    private PendingIntent restartPendingIntent() {
        Intent intent = new Intent(this, WatchdogService.class);
        intent.setAction(ACTION_WATCHDOG_TICK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, REQ_RESTART, intent, flags);
    }

    private PendingIntent tickPendingIntent() {
        Intent intent = new Intent(this, WatchdogService.class);
        intent.setAction(ACTION_WATCHDOG_TICK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, REQ_TICK, intent, flags);
    }

    private void startMainService() {
        if (!prefs.isServiceRunning()) {
            return;
        }
        if (isMainServiceRunning()) {
            return;
        }
        try {
            RemoteServerService.start(this, prefs.getPort(), prefs.isAllowSu());
        } catch (Throwable t) {
            StatusBus.log("自动拉起主服务失败：" + t);
        }
    }

    private boolean isMainServiceRunning() {
        try {
            ActivityManager manager =
                    (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) {
                return false;
            }
            String name = RemoteServerService.class.getName();
            List<ActivityManager.RunningServiceInfo> services =
                    manager.getRunningServices(Integer.MAX_VALUE);
            if (services == null) {
                return false;
            }
            for (int i = 0; i < services.size(); i++) {
                ActivityManager.RunningServiceInfo info = services.get(i);
                if (info != null && name.equals(info.service.getClassName())
                        && info.pid == android.os.Process.myPid()) {
                    return true;
                }
            }
        } catch (Throwable t) {
            // 部分 ROM 限制 getRunningServices，退化为“按标记判断”
        }
        return false;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        try {
            android.app.NotificationChannel channel = new android.app.NotificationChannel(
                    CHANNEL_ID, "被控端看门狗", android.app.NotificationManager.IMPORTANCE_MIN);
            channel.setDescription("服务被停止后自动拉起");
            channel.setShowBadge(false);
            ((android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                    .createNotificationChannel(channel);
        } catch (Throwable ignored) {
        }
    }

    private android.app.Notification buildNotification() {
        android.app.Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new android.app.Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new android.app.Notification.Builder(this);
        }
        Intent openIntent = new Intent(this, HostActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        builder.setSmallIcon(R.drawable.ic_stat_server)
                .setContentTitle("被控端自动重启守护中")
                .setContentText("服务被停止后会自动拉起")
                .setOngoing(true)
                .setPriority(android.app.Notification.PRIORITY_MIN)
                .setContentIntent(PendingIntent.getActivity(this, 0, openIntent, flags));
        if (Build.VERSION.SDK_INT >= 16) {
            return builder.build();
        }
        return builder.getNotification();
    }
}
