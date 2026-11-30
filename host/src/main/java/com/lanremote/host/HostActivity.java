package com.lanremote.host;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.lanremote.protocol.Protocol;

/** 被控端界面：显示 IP:端口、启停服务、日志。 */
public class HostActivity extends Activity implements StatusBus.Listener {

    private static final int REQ_POST_NOTIFICATIONS = 1001;
    private static final int COLOR_OK = 0xFF127C3C;
    private static final int COLOR_WARN = 0xFFB25E00;
    private static final int COLOR_ERROR = 0xFFB3261E;
    private static final int COLOR_MUTED = 0xFF5B7186;

    private EditText etPort;
    private TextView tvIp;
    private TextView tvHint;
    private TextView tvStatus;
    private TextView tvClient;
    private TextView tvLog;
    private Button btnStart;
    private Button btnStop;
    private Button btnOverlay;
    private Button btnAccessibility;
    private CheckBox cbSu;
    private CheckBox cbAuto;
    private CheckBox cbWatchdog;

    private Prefs prefs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable refreshIpTask = new Runnable() {
        @Override
        public void run() {
            refreshIp();
            uiHandler.postDelayed(this, 5000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_host);
        prefs = new Prefs(this);

        etPort = (EditText) findViewById(R.id.etPort);
        tvIp = (TextView) findViewById(R.id.tvIp);
        tvHint = (TextView) findViewById(R.id.tvHint);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvClient = (TextView) findViewById(R.id.tvClient);
        tvLog = (TextView) findViewById(R.id.tvLog);
        btnStart = (Button) findViewById(R.id.btnStart);
        btnStop = (Button) findViewById(R.id.btnStop);
        btnOverlay = (Button) findViewById(R.id.btnOverlay);
        btnAccessibility = (Button) findViewById(R.id.btnAccessibility);
        cbSu = (CheckBox) findViewById(R.id.cbSu);
        cbAuto = (CheckBox) findViewById(R.id.cbAuto);
        cbWatchdog = (CheckBox) findViewById(R.id.cbWatchdog);
        cbWatchdog.setChecked(prefs.isAutoRestart());

        etPort.setText(String.valueOf(prefs.getPort()));
        cbSu.setChecked(prefs.isAllowSu());
        cbAuto.setChecked(prefs.isAutoStart());

        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startServer();
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                StatusBus.log("用户点击停止服务");
                RemoteServerService.stop(HostActivity.this);
            }
        });
        cbSu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setAllowSu(cbSu.isChecked());
                toast("修改后请停止并重新启动服务");
            }
        });
        cbAuto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setAutoStart(cbAuto.isChecked());
            }
        });
        cbWatchdog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean enabled = cbWatchdog.isChecked();
                prefs.setAutoRestart(enabled);
                if (enabled) {
                    WatchdogService.start(HostActivity.this);
                    toast("已开启自动重启，被关闭后 5 秒内自动拉起");
                } else {
                    WatchdogService.stop(HostActivity.this);
                    toast("已关闭自动重启");
                }
            }
        });
        btnOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySettings();
            }
        });
        btnAccessibility.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });

        requestNotificationPermissionIfNeeded();
        refreshIp();
    }

    @Override
    protected void onResume() {
        super.onResume();
        StatusBus.addListener(this);
        tvLog.setText(StatusBus.dumpLogs());
        updateOverlayButton();
        updateAccessibilityButton();
        uiHandler.postDelayed(refreshIpTask, 1000L);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(refreshIpTask);
        StatusBus.removeListener(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void startServer() {
        String text = etPort.getText() == null ? "" : etPort.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            toast("端口必须是数字");
            return;
        }
        if (port < 1024 || port > 65535) {
            toast("端口范围建议 1024-65535");
            return;
        }
        prefs.setPort(port);
        prefs.setAllowSu(cbSu.isChecked());
        RemoteServerService.start(this, port, cbSu.isChecked());
        if (prefs.isAutoRestart()) {
            WatchdogService.start(this);
        }
        tvStatus.setText("正在启动服务…");
        tvStatus.setTextColor(COLOR_WARN);
    }

    private void refreshIp() {
        String ip = DeviceInfo.getLocalIp(this);
        String portText;
        if (StatusBus.isRunning()) {
            portText = String.valueOf(StatusBus.getPort());
        } else {
            String typed = etPort.getText() == null ? "" : etPort.getText().toString().trim();
            portText = typed.length() == 0 ? String.valueOf(Protocol.DEFAULT_PORT) : typed;
        }
        tvIp.setText(ip);
        tvHint.setText("请控制端连接 " + ip + ":" + portText);
    }

    private void updateOverlayButton() {
        if (Build.VERSION.SDK_INT < 23) {
            btnOverlay.setVisibility(View.GONE);
            return;
        }
        btnOverlay.setVisibility(View.VISIBLE);
        boolean granted = Settings.canDrawOverlays(this);
        btnOverlay.setText(granted
                ? "悬浮窗权限：已授予（利于 Android 10+ 后台启动应用）"
                : "授予悬浮窗权限（Android 10+ 后台启动应用需要）");
    }

    private void updateAccessibilityButton() {
        if (Build.VERSION.SDK_INT < 16) {
            btnAccessibility.setVisibility(View.GONE);
            return;
        }
        btnAccessibility.setVisibility(View.VISIBLE);
        btnAccessibility.setText(KeyAccessibilityService.isReady()
                ? "无障碍按键：已开启（返回/主页/最近任务/锁屏）"
                : "开启无障碍按键服务（无 root 时按键需要）");
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            toast("请手动到 系统设置 → 无障碍 中开启本应用");
        }
    }

    private void openOverlaySettings() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        if (Settings.canDrawOverlays(this)) {
            toast("悬浮窗权限已授予");
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            toast("请到系统设置里手动授予悬浮窗权限");
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},
                    REQ_POST_NOTIFICATIONS);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------------
    // StatusBus.Listener（回调都在主线程）
    // ---------------------------------------------------------------------

    @Override
    public void onState(boolean running, int port, String client, String error) {
        if (running) {
            tvStatus.setText("服务运行中 · 监听端口 " + port);
            tvStatus.setTextColor(COLOR_OK);
        } else if (error != null && error.length() > 0) {
            tvStatus.setText("服务未运行：" + error);
            tvStatus.setTextColor(COLOR_ERROR);
        } else {
            tvStatus.setText("服务未启动");
            tvStatus.setTextColor(COLOR_MUTED);
        }
        tvClient.setText(client != null && client.length() > 0
                ? "已连接控制端：" + client
                : "当前无控制端连接");
        btnStart.setEnabled(!running);
        btnStop.setEnabled(running);
        etPort.setEnabled(!running);
        refreshIp();
    }

    @Override
    public void onLog(String line) {
        tvLog.setText(StatusBus.dumpLogs());
    }
}
