package com.lanremote.host;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import com.lanremote.protocol.Protocol;

/**
 * 前台 Service：持有 TCP Server，START_STICKY 保活。
 *
 *  - Android 8.0+ 必须 startForegroundService + 5 秒内 startForeground；
 *  - Android 8.0+ 需要 NotificationChannel；
 *  - Android 13+ 通知需要 POST_NOTIFICATIONS（未授权也能启动，只是通知不可见）；
 *  - 进程被杀后系统以 null Intent 重建，这里会从 SharedPreferences 恢复端口。
 */
public class RemoteServerService extends Service {
    public static final String ACTION_START = "com.lanremote.host.action.START";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_ALLOW_SU = "allow_su";

    private static final String CHANNEL_ID = "lan_remote_server";
    private static final int NOTIFICATION_ID = 8899;

    private ServerEngine engine;
    private Prefs prefs;

    public static void start(Context context, int port, boolean allowSu) {
        Intent intent = new Intent(context, RemoteServerService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_PORT, port);
        intent.putExtra(EXTRA_ALLOW_SU, allowSu);
        // 记录“用户期望服务运行”，看门狗据此决定要不要自动拉起
        new Prefs(context).setServiceRunning(true);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        // 先清标记：用户主动停止后，看门狗不再自动拉起
        new Prefs(context).setServiceRunning(false);
        context.stopService(new Intent(context, RemoteServerService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int port = prefs.getPort();
        boolean allowSu = prefs.isAllowSu();
        if (intent != null) {
            port = intent.getIntExtra(EXTRA_PORT, port);
            allowSu = intent.getBooleanExtra(EXTRA_ALLOW_SU, allowSu);
            prefs.setPort(port);
            prefs.setAllowSu(allowSu);
        }
        if (port < 1024 || port > 65535) {
            port = Protocol.DEFAULT_PORT;
            prefs.setPort(port);
        }
        startForeground(NOTIFICATION_ID, buildNotification(port));

        if (engine == null || !engine.isRunning() || engine.getPort() != port) {
            if (engine != null) {
                engine.stop();
                engine = null;
            }
            ServerEngine newEngine = new ServerEngine(this, port, allowSu);
            if (!newEngine.start()) {
                StatusBus.log("服务启动失败：端口 " + port + " 不可用");
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            engine = newEngine;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (engine != null) {
            // 正常停止：由 engine.stop() 广播“已停止”状态
            engine.stop();
            engine = null;
        }
        // 启动失败（engine == null）时保留 StatusBus 里的错误文案，不在这里覆盖
        StatusBus.log("前台服务已销毁");
        // 被系统/用户停掉后，交给看门狗在 5 秒后自动重启（用户主动停止时标记为 false，不会重启）
        if (prefs != null && prefs.isServiceRunning() && prefs.isAutoRestart()) {
            WatchdogService.notifyMainServiceStopped(this);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "被控端服务", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("局域网被控端 TCP Server 运行状态");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification(int port) {
        Intent openIntent = new Intent(this, HostActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent, pendingFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setSmallIcon(R.drawable.ic_stat_server)
                .setContentTitle("局域网被控端运行中")
                .setContentText("监听端口 " + port + "，等待控制端连接")
                .setOngoing(true)
                .setContentIntent(contentIntent);
        if (Build.VERSION.SDK_INT >= 16) {
            builder.setPriority(Notification.PRIORITY_LOW);
            return builder.build();
        }
        return builder.getNotification();
    }
}
