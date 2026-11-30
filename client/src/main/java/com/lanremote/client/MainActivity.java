package com.lanremote.client;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lanremote.protocol.AppMeta;
import com.lanremote.protocol.HelloInfo;
import com.lanremote.protocol.Protocol;
import com.lanremote.protocol.ResultPayload;

import java.util.ArrayList;
import java.util.List;

/** 控制端界面。 */
public class MainActivity extends Activity implements RemoteClient.Listener {

    private static final int COLOR_OK = 0xFF127C3C;
    private static final int COLOR_WARN = 0xFFB25E00;
    private static final int COLOR_ERROR = 0xFFB3261E;
    private static final int REQ_NOTIFICATIONS = 2001;

    private EditText etIp;
    private EditText etPort;
    private Button btnConnect;
    private Button btnVolDown;
    private Button btnVolUp;
    private Button btnKeyBack;
    private Button btnKeyHome;
    private Button btnKeyMenu;
    private Button btnKeyPower;
    private Button btnReload;
    private TextView tvStatus;
    private TextView tvDevice;
    private TextView tvMessage;
    private TextView tvAppsHint;
    private ProgressBar progressBar;
    private RecyclerView recyclerApps;

    private RemoteClient client;
    private AppAdapter adapter;
    private Prefs prefs;
    private boolean connecting;
    private int expectedApps;
    private int receivedIcons;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        client = RemoteClient.get();
        prefs = new Prefs(this);

        etIp = (EditText) findViewById(R.id.etIp);
        etPort = (EditText) findViewById(R.id.etPort);
        btnConnect = (Button) findViewById(R.id.btnConnect);
        btnVolDown = (Button) findViewById(R.id.btnVolDown);
        btnVolUp = (Button) findViewById(R.id.btnVolUp);
        btnKeyBack = (Button) findViewById(R.id.btnKeyBack);
        btnKeyHome = (Button) findViewById(R.id.btnKeyHome);
        btnKeyMenu = (Button) findViewById(R.id.btnKeyMenu);
        btnKeyPower = (Button) findViewById(R.id.btnKeyPower);
        btnReload = (Button) findViewById(R.id.btnReload);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvDevice = (TextView) findViewById(R.id.tvDevice);
        tvMessage = (TextView) findViewById(R.id.tvMessage);
        tvAppsHint = (TextView) findViewById(R.id.tvAppsHint);
        progressBar = (ProgressBar) findViewById(R.id.progressBar);
        recyclerApps = (RecyclerView) findViewById(R.id.recyclerApps);

        adapter = new AppAdapter(new AppAdapter.OnAppClickListener() {
            @Override
            public void onAppClick(AppMeta app) {
                if (!client.isConnected()) {
                    toast("请先连接被控端");
                    return;
                }
                client.sendCommand(Protocol.CMD_LAUNCH_PREFIX + app.pkg);
                tvMessage.setText("已发送启动指令：" + app.name);
            }
        });
        recyclerApps.setLayoutManager(new LinearLayoutManager(this));
        recyclerApps.setAdapter(adapter);
        recyclerApps.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        etIp.setText(prefs.getIp());
        etPort.setText(String.valueOf(prefs.getPort()));

        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleConnection();
            }
        });
        btnVolDown.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_VOL_DOWN);
            }
        });
        btnVolUp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_VOL_UP);
            }
        });
        btnKeyBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_KEY_PREFIX + "BACK");
            }
        });
        btnKeyHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_KEY_PREFIX + "HOME");
            }
        });
        btnKeyMenu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_KEY_PREFIX + "MENU");
            }
        });
        btnKeyPower.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(Protocol.CMD_KEY_PREFIX + "POWER");
            }
        });
        btnReload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!client.isConnected()) {
                    toast("请先连接被控端");
                    return;
                }
                expectedApps = 0;
                receivedIcons = 0;
                progressBar.setVisibility(View.VISIBLE);
                tvAppsHint.setText("正在请求应用列表…");
                client.requestAppList();
            }
        });

        setControlsEnabled(false);
        renderCurrentState();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onStart() {
        super.onStart();
        client.addListener(this);
        renderCurrentState();
        if (client.isConnected() && adapter.getItemCount() == 0) {
            client.requestAppList();
        }
    }

    @Override
    protected void onStop() {
        client.removeListener(this);
        super.onStop();
    }

    private void renderCurrentState() {
        if (client.isConnected()) {
            showConnectedUi();
            String name = client.getDeviceName();
            if (!TextUtils.isEmpty(name)) {
                tvDevice.setText("被控端：" + name);
                tvDevice.setVisibility(View.VISIBLE);
            }
        } else if (client.isConnecting() || connecting) {
            showConnectingUi(client.getHost(), client.getPort());
        }
    }

    // ------------------------------------------------------------------
    // 用户操作
    // ------------------------------------------------------------------

    private void toggleConnection() {
        if (client.isConnected() || client.isConnecting() || connecting) {
            connecting = false;
            client.disconnect();
            showDisconnectedUi("已断开连接", COLOR_WARN);
            return;
        }
        String ip = etIp.getText().toString().trim();
        if (!isValidIpv4(ip)) {
            tvStatus.setText("IP 格式不正确，例如 192.168.1.20");
            tvStatus.setTextColor(COLOR_ERROR);
            return;
        }
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
        } catch (NumberFormatException e) {
            tvStatus.setText("端口必须是数字");
            tvStatus.setTextColor(COLOR_ERROR);
            return;
        }
        if (port < 1 || port > 65535) {
            tvStatus.setText("端口范围 1-65535，建议与被控端一致（默认 8899）");
            tvStatus.setTextColor(COLOR_ERROR);
            return;
        }
        prefs.save(ip, port);
        connecting = true;
        showConnectingUi(ip, port);
        client.connect(ip, port);
    }

    private void send(String command) {
        if (!client.isConnected()) {
            toast("请先连接被控端");
            return;
        }
        try {
            // sendCommand 只把指令放入 lan-writer 队列，真正的 Socket 写在后台线程
            client.sendCommand(command);
        } catch (RuntimeException e) {
            tvMessage.setText("发送失败：" + e);
        }
    }

    // ------------------------------------------------------------------
    // UI 状态
    // ------------------------------------------------------------------

    private void showConnectingUi(String ip, int port) {
        tvStatus.setText("正在连接 " + ip + ":" + port + " …");
        tvStatus.setTextColor(COLOR_WARN);
        btnConnect.setText("取消");
        etIp.setEnabled(false);
        etPort.setEnabled(false);
        setControlsEnabled(false);
    }

    private void showConnectedUi() {
        connecting = false;
        tvStatus.setText("已连接 " + client.getHost() + ":" + client.getPort());
        tvStatus.setTextColor(COLOR_OK);
        btnConnect.setText("断开");
        etIp.setEnabled(false);
        etPort.setEnabled(false);
        setControlsEnabled(true);
    }

    private void showDisconnectedUi(String message, int color) {
        connecting = false;
        tvStatus.setText(TextUtils.isEmpty(message) ? "未连接" : message);
        tvStatus.setTextColor(color);
        btnConnect.setText("连接");
        etIp.setEnabled(true);
        etPort.setEnabled(true);
        setControlsEnabled(false);
        tvDevice.setVisibility(View.GONE);
        progressBar.setVisibility(View.GONE);
        tvAppsHint.setText("");
        expectedApps = 0;
        receivedIcons = 0;
        adapter.setApps(new ArrayList<AppMeta>());
    }

    private void setControlsEnabled(boolean enabled) {
        btnVolDown.setEnabled(enabled);
        btnVolUp.setEnabled(enabled);
        btnKeyBack.setEnabled(enabled);
        btnKeyHome.setEnabled(enabled);
        btnKeyMenu.setEnabled(enabled);
        btnKeyPower.setEnabled(enabled);
        btnReload.setEnabled(enabled);
    }

    private void updateAppsHint() {
        if (expectedApps <= 0) {
            return;
        }
        tvAppsHint.setText("应用 " + expectedApps + " 个 · 已加载图标 " + receivedIcons + " 个");
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},
                    REQ_NOTIFICATIONS);
        }
    }

    /** 后台/息屏保活：请求加入电池优化白名单（系统会弹一次确认框）。 */
    private void requestIgnoreBatteryOptimizationsIfNeeded() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        try {
            PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
            if (powerManager == null
                    || powerManager.isIgnoringBatteryOptimizations(getPackageName())) {
                return;
            }
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable ignored) {
            // 部分 ROM 没有该设置页，用户可手动到电池设置里放开
        }
    }

    private static boolean isValidIpv4(String value) {
        if (value == null) {
            return false;
        }
        String[] parts = value.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.length() == 0 || part.length() > 3) {
                return false;
            }
            for (int j = 0; j < part.length(); j++) {
                if (!Character.isDigit(part.charAt(j))) {
                    return false;
                }
            }
            try {
                if (Integer.parseInt(part) > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // RemoteClient.Listener（全部在主线程回调）
    // ------------------------------------------------------------------

    @Override
    public void onConnected(String host, int port, HelloInfo hello) {
        showConnectedUi();
        // 前台服务 + 锁：让连接在后台/息屏时不被冻结
        ConnectionKeepAliveService.start(this, host, port);
        requestIgnoreBatteryOptimizationsIfNeeded();
        if (hello != null) {
            tvDevice.setText("被控端：" + hello.device + "  " + hello.ip + ":" + hello.port
                    + "  (协议 v" + hello.version + ")");
            tvDevice.setVisibility(View.VISIBLE);
        }
        tvMessage.setText("连接成功，正在加载应用列表…");
        expectedApps = 0;
        receivedIcons = 0;
        adapter.setApps(new ArrayList<AppMeta>());
        progressBar.setVisibility(View.VISIBLE);
        tvAppsHint.setText("正在请求应用列表…");
        client.requestAppList();
    }

    @Override
    public void onDisconnected(String reason) {
        ConnectionKeepAliveService.stop(this);
        showDisconnectedUi(TextUtils.isEmpty(reason) ? "未连接" : reason, COLOR_WARN);
    }

    @Override
    public void onError(String message) {
        ConnectionKeepAliveService.stop(this);
        showDisconnectedUi("连接失败：" + (message == null ? "" : message), COLOR_ERROR);
        toast(message);
    }

    @Override
    public void onLog(String line) {
        // 详细日志已输出到 Logcat（tag = LanRemoteClient），界面不逐条刷屏
    }

    @Override
    public void onAppList(List<AppMeta> apps, String device) {
        if (apps == null) {
            apps = new ArrayList<AppMeta>();
        }
        expectedApps = apps.size();
        receivedIcons = 0;
        adapter.setApps(apps);
        progressBar.setVisibility(View.VISIBLE);
        tvAppsHint.setText("应用 " + expectedApps + " 个，正在接收图标…");
        if (expectedApps == 0) {
            progressBar.setVisibility(View.GONE);
            tvAppsHint.setText("未获取到应用：请检查被控端的 QUERY_ALL_PACKAGES 权限");
        }
    }

    @Override
    public void onIcon(String pkg, byte[] png) {
        if (png == null || png.length == 0) {
            return;
        }
        Bitmap bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (bitmap == null) {
            return;
        }
        adapter.putIcon(pkg, bitmap);
        receivedIcons++;
        updateAppsHint();
    }

    @Override
    public void onAppsDone(int count) {
        progressBar.setVisibility(View.GONE);
        tvAppsHint.setText("应用 " + count + " 个 · 图标 " + receivedIcons + " 个");
    }

    @Override
    public void onResult(ResultPayload result) {
        if (result == null) {
            return;
        }
        if (!result.ok) {
            tvMessage.setText("执行失败：" + result.msg);
            tvMessage.setTextColor(COLOR_ERROR);
            return;
        }
        tvMessage.setTextColor(COLOR_OK);
        tvMessage.setText(result.msg);
    }
}
