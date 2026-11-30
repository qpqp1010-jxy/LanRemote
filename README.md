# LanRemote · 局域网远程控制（被控端 + 控制端，API 14+）

一个**不依赖任何第三方网络库**的 Android 局域网远程控制项目：

| 模块 | 角色 | 安装位置 | 说明 |
| --- | --- | --- | --- |
| `host` | 被控端 | 鸿合白板 / 任意 Android 4.0+ 设备 | 前台 Service 里跑 `ServerSocket`，执行音量、按键、启动应用等指令 |
| `client` | 控制端 | 普通手机 | 手动输入 IP/端口，主动 `Socket` 连接，发指令、收应用列表和图标 |
| `protocol` | 共享协议 | 编译期依赖 | 长度前缀分帧、JSON 编解码、图标编解码、按键码表 |

没有广播/自动发现：被控端只在界面上显示 `IP:端口`，控制端手动填写。

---

## 1. 实现方案概览

```
┌──────────────────────────── 手机（控制端 client） ────────────────────────────┐
│ MainActivity                                                                  │
│   └─ RemoteClient（进程内单例，旋转屏幕不断线）                                │
│        ├─ lan-connect  线程：Socket.connect(ip, port, 6s)                     │
│        ├─ lan-reader   线程：FrameCodec.read → 按 type 分发                     │
│        ├─ lan-writer   线程：所有指令写 Socket（按钮点击只入队）                │
│        ├─ lan-heartbeat 线程：每 10s 发 PING，5 分钟无数据判定掉线              │
│        └─ Handler(main)：所有 Listener 回调回主线程 → 更新 UI / RecyclerView    │
└───────────────────────────────────┬──────────────────────────────────────────┘
                                    │ TCP，长度前缀分帧（支持多控制端并发）
┌───────────────────────────────────┴──────────────────────────────────────────┐
│ 白板（被控端 host）                                                            │
│ HostActivity（显示 IP:端口、启停服务、运行日志）                                 │
│   └─ RemoteServerService（前台 Service，START_STICKY 保活，通知栏常驻）          │
│        └─ ServerEngine                                                        │
│             ├─ lan-accept 线程：ServerSocket.accept()，最多 8 个并发会话        │
│             ├─ ClientSession × N：每个会话一个读线程，读帧、回 PONG              │
│             ├─ 每个会话独立单线程队列：同会话保序、跨会话并行                    │
│             ├─ ShellExecutor：Runtime.exec + 可选 su -c + 超时/输出上限          │
│             ├─ AudioController：media volume → input keyevent → AudioManager   │
│             ├─ AppRepository：应用列表/图标共享缓存（多客户端复用）              │
│             └─ AppLauncher：getLaunchIntentForPackage → am start → monkey       │
└──────────────────────────────────────────────────────────────────────────────┘
```

设计要点：

1. **通信**：原生 `ServerSocket` / `Socket`；不使用 OkHttp、Netty、EventBus、Gson 等任何第三方库（控制端仅用 Google 官方 `androidx.recyclerview`）。
2. **线程**：网络读写、指令执行全部在工作线程；被控端指令串行执行，控制端回调统一切回主线程。
3. **协议**：`type(1B) + length(4B 大端) + payload`，天然解决粘包/半包；文本、JSON 元数据、PNG 图标用不同 `type` 区分，互不混淆。
4. **兼容**：`minSdkVersion 14`（Android 4.0）。代码里所有 API 18/23/26/33 的调用都有 `Build.VERSION.SDK_INT` 判断或使用编译期内联常量。

---

## 2. 通信协议设计

### 2.1 分帧格式

```
+--------+--------------------------+---------------------------+
| type   | payload length           | payload                   |
| 1 byte | 4 bytes, big-endian      | length 个字节             |
+--------+--------------------------+---------------------------+
```

* 读：先读 1 字节 `type`，再 `readFully` 4 字节长度，再 `readFully` 整个载荷 —— 任何 TCP 分片都能正确拼回。
* 写：一次 `write(header)` + `write(payload)` + `flush()`；`FrameWriter` 用 `synchronized` 保证多线程写不会交错。
* 最大载荷 8 MB（`FrameCodec.MAX_PAYLOAD`），超过直接断开，防止异常数据打爆内存。
* 读到流结束（返回 `-1`）时 `read()` 返回 `null`，表示对端正常关闭，不算错误。

例：`VOL_SET:50` 的实际字节

```
01 00 00 00 0A 56 4F 4C 5F 53 45 54 3A 35 30
│  └────┬───┘ └──────────── "VOL_SET:50" ─────┘
│     长度=10
type=1 (TEXT)
```

### 2.2 帧类型

| type | 名称 | 方向 | 载荷 | 用途 |
| --- | --- | --- | --- | --- |
| 1 | `TEXT` | 双向 | UTF-8 文本 | 指令与文本应答，如 `VOL_UP`、`LIST_APPS`、`LAUNCH:com.xxx` |
| 2 | `APP_LIST` | 被控→控制 | UTF-8 JSON | 应用元数据数组（名称、包名、数量、设备名） |
| 3 | `ICON` | 被控→控制 | `2B 包名长度 + 包名 + PNG` | 单个应用图标，**按包名单独传输** |
| 4 | `RESULT` | 被控→控制 | UTF-8 JSON | 指令结果 / HELLO 握手信息 |
| 5 | `PING` | 控制→被控 | 空 | 心跳请求 |
| 6 | `PONG` | 被控→控制 | 空 | 心跳应答（读线程立即回） |

**为什么图标单独按包名传？**

* 图标是二进制，塞进 JSON 需要 Base64（体积 +33%，还要额外解析）；
* JSON 元数据先到，控制端可以立刻把列表画出来（名称/包名），图标逐个到达再 `notifyItemChanged`，界面不卡；
* 每个 `ICON` 帧自带包名，控制端按包名入缓存，即使某帧丢失/解析失败也只是少一个图标，不会破坏列表结构。

### 2.3 文本指令

| 指令 | 示例 | 说明 |
| --- | --- | --- |
| `HELLO` | `HELLO` | 重新取握手包（连接建立时服务端会主动发一次） |
| `PING` | `PING` | 心跳，服务端回 `PONG` 帧 |
| `VOL_UP` | `VOL_UP` | 音量 +1 |
| `VOL_DOWN` | `VOL_DOWN` | 音量 -1 |
| `VOL_SET:<0-100>` | `VOL_SET:50` | 按百分比设置媒体音量 |
| `VOL_GET` | `VOL_GET` | 查询当前媒体音量百分比 |
| `LIST_APPS` | `LIST_APPS` | 请求应用列表：先回 `APP_LIST`，再逐个 `ICON`，最后 `RESULT(msg=APPS_DONE)` |
| `LAUNCH:<包名>` | `LAUNCH:com.android.settings` | 启动应用 |
| `KEY:<keycode 或别名>` | `KEY:4`、`KEY:BACK`、`KEY:POWER` | 注入按键 |

指令大小写不敏感（包名部分保持原样），接受 `\r\n`/空格前后缀（服务端会 `trim`）。

支持的数字 keycode 与别名见 `protocol/.../KeyCodes.java`：`HOME(3) BACK(4) MENU(82) POWER(26) DPAD_UP(19) ... VOLUME_UP(24) VOLUME_DOWN(25) MUTE(164)` 等。

### 2.4 JSON 结构

握手（`RESULT` 帧，`cmd=HELLO`）：

```json
{"cmd":"HELLO","ok":true,"device":"HiteVision HVE-75XX","ip":"192.168.1.20","port":8899,"ver":1}
```

指令结果（`RESULT` 帧）：

```json
{"ok":true,"cmd":"VOL_SET","msg":"音量已设置为 50%","value":50}
{"ok":false,"cmd":"LAUNCH","msg":"未找到可启动入口：com.foo（getLaunchIntentForPackage 返回 null）"}
```

应用列表（`APP_LIST` 帧）：

```json
{"device":"HiteVision HVE-75XX","count":2,
 "apps":[{"name":"设置","pkg":"com.android.settings"},{"name":"日历","pkg":"com.android.calendar"}]}
```

`LIST_APPS` 的结束标记：`RESULT` 帧，`cmd=LIST_APPS`、`msg=APPS_DONE`、`value=应用总数`。

### 2.5 时序

**连接与握手**

```
控制端                                   被控端
  │ TCP connect ─────────────────────────▶ │ accept
  │ ◀──────────────── RESULT{c..HELLO...}  │ 服务端主动发 HELLO（8s 内没收到则控制端判握手超时）
  │ TEXT PING ───────────────────────────▶ │
  │ ◀───────────────────────────── PONG    │
```

**LIST_APPS（一次请求，多帧回复）**

```
控制端 ── TEXT "LIST_APPS" ──▶ 被控端
控制端 ◀── APP_LIST (JSON: 全部应用元数据) ──┐
控制端 ◀── ICON (pkg=A, PNG) ───────────────┤ 逐个包名传输
控制端 ◀── ICON (pkg=B, PNG) ───────────────┤（读线程同时照常回 PONG）
控制端 ◀── ……                               ┘
控制端 ◀── RESULT {cmd:LIST_APPS, msg:APPS_DONE, value:N}
```

控制端在收到 `APP_LIST` 时先渲染列表，之后每收到一个 `ICON` 就 `notifyItemChanged(该包名对应位置)`，并用 `LruCache` 按包名缓存 `Bitmap`。

**断线检测**

* 控制端：每 10s 发 `PING`；5 分钟没收到任何帧 → 关闭 socket 并提示“心跳超时”，支持重新连接。
* 被控端：`socket.setSoTimeout(15min)`；15 分钟没读到任何帧（正常情况下每 10s 有 PING）→ 关闭会话，等待下一个控制端。
* 多客户端：每个 `accept` 建立独立会话（默认上限 8 个），一个控制端掉线不影响其他控制端；超过上限时服务端返回 `RESULT{ok:false,cmd:"HELLO"}` 后关闭连接，控制端会显示“被控端连接数已满”。

---

## 3. 工程结构

```
LanRemote/
├── settings.gradle / build.gradle / gradle.properties
├── gradlew / gradlew.bat                        # 自举启动器（无官方 wrapper jar，首次下载 Gradle）
├── gradle/wrapper/gradle-wrapper.properties
├── .github/workflows/build.yml                  # GitHub Actions：自动编译两个 APK
├── .gitattributes                               # 换行/二进制规则
├── keystore/lanremote-debug.jks                 # 固定调试签名（CI 产物可覆盖安装）
├── protocol/                                    # 共享协议（Android Library）
│   └── src/main/java/com/lanremote/protocol/
│       ├── FrameType.java        # 帧类型常量
│       ├── Frame.java            # 一帧
│       ├── FrameCodec.java       # 长度前缀分帧读写（含 8MB 上限）
│       ├── FrameWriter.java      # 线程安全写帧
│       ├── Protocol.java         # 指令/端口/心跳常量 + UTF-8 工具
│       ├── JsonCodec.java        # HELLO / RESULT / APP_LIST 的 JSON 编解码
│       ├── AppMeta.java          # 应用元数据
│       ├── ResultPayload.java    # 结果对象
│       ├── HelloInfo.java        # 握手信息
│       ├── IconCodec.java        # ICON 帧载荷编解码
│       └── KeyCodes.java         # 按键别名 → keycode
├── host/                                        # 被控端 App（com.lanremote.host）
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/lanremote/host/
│       │   ├── HostActivity.java         # IP:端口展示、启停、权限引导、日志
│       │   ├── RemoteServerService.java  # 前台 Service、通知、START_STICKY
│       │   ├── ServerEngine.java         # ServerSocket / accept / 多客户端会话管理
│       │   ├── ClientSession.java        # 单条连接：读帧、回 PONG、发结果/图标
│       │   ├── CommandProcessor.java     # 指令分发（单线程执行）
│       │   ├── ShellExecutor.java        # Runtime.exec + su -c + 超时
│       │   ├── AudioController.java      # 音量：shell → keyevent → AudioManager
│       │   ├── AppRepository.java        # 应用列表 + 96x96 PNG 图标（LRU 缓存）
│       │   ├── AppLauncher.java          # 启动应用（三级回退）
│       │   ├── DeviceInfo.java           # 局域网 IP（网卡枚举 + WifiManager 兜底）
│       │   ├── StatusBus.java            # Service → Activity 的极简事件总线
│       │   ├── KeyAccessibilityService.java # 无 root 按键兜底（返回/主页/锁屏等）
│       │   ├── WatchdogService.java       # 被停止/被杀后自动重启主服务
│       │   ├── Prefs.java                # 端口/su/自启/自动重启/应运行标记
│       │   └── BootReceiver.java         # 开机自启
│       └── res/  layout/values/values-v21/mipmap-*/drawable-*/xml/
├── client/                                      # 控制端 App（com.lanremote.client）
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/lanremote/client/
│       │   ├── MainActivity.java   # 输入 IP/端口、连接、音量/按键、应用列表
│       │   ├── RemoteClient.java   # 单例 Socket 客户端 + 心跳 + lan-writer 写队列
│       │   ├── ConnectionKeepAliveService.java # 连接期间前台保活 + Wi-Fi/CPU 锁
│       │   ├── AppAdapter.java     # RecyclerView 适配器 + 图标 LruCache
│       │   └── Prefs.java          # 记住上次 IP/端口
│       └── res/ layout/values/values-v21/mipmap-*
└── tools/
    ├── lan_probe.py          # PC 端协议联调脚本（无需手机即可验证被控端）
    ├── multi_client_test.py  # 多控制端并发验证（N 个客户端同时连，检查不互踢）
    └── make_icons.py         # 生成启动图标/通知小图标
```

---

## 4. 关键实现说明

### 4.1 被控端保活

* `RemoteServerService` 是**前台 Service**：`startForeground()` + 常驻通知（API 26+ 先建 NotificationChannel）。
* `onStartCommand` 返回 `START_STICKY`；进程被杀后系统以 `null Intent` 重建，此时从 `SharedPreferences` 恢复端口。
* `onStartCommand` 里如果端口变了会先 `engine.stop()` 再重建 `ServerEngine`。
* 可选 `BootReceiver` 开机自启（`BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / `QUICKBOOT_POWERON`，界面上有开关，默认开启）。
* **看门狗 `WatchdogService`（v1.4 新增，默认开启）**——服务被关闭/被杀后自动重启：
  * 主服务 `onDestroy`（被用户或系统停掉）→ 广播 → `AlarmManager` 5 秒后重启主服务；
  * 进程被直接杀掉 → 每 60 秒的 `setInexactRepeating` 兜底检查（`getRunningServices` 判断主服务是否在跑）；
  * 用户在界面点「停止服务」会写 `service_should_run=false`，看门狗不再拉起（再点启动即可恢复）；
  * 界面新增开关「被关闭/被杀后自动重启服务（看门狗）」，可随时关闭。
* 建议在白板系统设置里：允许自启动、关闭电池优化、保持后台运行（部分 ROM 的“清理后台”会把看门狗一起清掉）。

### 4.2 音量的三条路径（每条都回读验证）

`AudioController` 的判定不是“命令退出码为 0 就算成功”，而是执行后 sleep 一段时间再 `getStreamVolume()` 回读：

1. `Runtime.exec`：`media volume --stream 3 --set <index>`（以及 `--stream 5`、位置参数、`cmd media_session volume ...` 等变体）；
2. `Runtime.exec`：`input keyevent 24/25`（先尝试，再回读）；
3. `AudioManager.setStreamVolume()` / `adjustStreamVolume()` 兜底（普通 App 通常可用）。

普通 App 的 uid 不是 shell(2000)，`media`/`input` 往往直接 `Permission denied`；此时要么用 `AudioManager` 兜底，要么在白板上勾选 `su`（已 root 时，`ShellExecutor` 会自动 `su -c` 重试）。

### 4.3 应用列表与图标

* `PackageManager.getInstalledApplications(0)` 遍历，`getLaunchIntentForPackage()==null` 的**过滤掉**（没有启动入口的插件/服务类应用不显示）。
* 名称：`getApplicationLabel()`；为空时退回包名。
* 排序：`Collator.getInstance(Locale.CHINA)`，中文按拼音顺序。
* 图标：`getApplicationIcon()` → `Drawable` 画到 96×96 `ARGB_8888` → `Bitmap.compress(PNG,100)`；服务端按包名放 `LruCache`，同一应用只会编码一次。
* Android 11+（API 30）必须在 Manifest 声明 `QUERY_ALL_PACKAGES`，否则列表里只有寥寥几个应用。

### 4.4 启动应用与 Android 10+ 的限制

`AppLauncher` 顺序：

1. `getLaunchIntentForPackage()` + `FLAG_ACTIVITY_NEW_TASK`（用户要求的主路径）；
2. `am start -n <包名>/<Activity>`（`Runtime.exec`，可选 su）；
3. `monkey -p <包名> -c android.intent.category.LAUNCHER 1`。

> **重要**：Android 10+ 对“后台启动 Activity”有系统级限制。前台服务**不一定**能豁免，被拦截时 `startActivity` 不抛异常（只是没反应）。
> 最有效的处理：给被控端授予**悬浮窗权限**（`SYSTEM_ALERT_WINDOW`，应用界面里有一键跳转），这属于系统豁免项；或者让白板 root 后用 `su -c am start`；或者在白板 ROM 的“后台弹出界面/自启动”白名单里放开本应用。

### 4.5 控制端的连接与重连

* 连接/断开全部异步：`connect()` 立即返回，`lan-connect` 线程完成 `connect(timeout=6s)`。
* **所有 Socket 写都在 `lan-writer` 单线程**：音量/按键/刷新/自动拉列表等按钮点击只是把指令入队，绝不在主线程写 Socket。Android 从 API 11 起在主线程做 `SocketOutputStream.write()` 会抛 `NetworkOnMainThreadException`，表现为“点按钮 App 直接闪退、指令没发出去”（1.1 及以前版本的问题，1.2 修复）。
* 握手：服务端连接后立即发 `RESULT{cmd:HELLO}`；控制端在收到首帧前 `setSoTimeout(8s)`，超时提示“握手超时”；收到后改为无限等待。
* 心跳：`ScheduledExecutorService` 每 10s 发 `PING`，5 分钟无数据判死并回调 `onDisconnected`。
* 后台保活：连接成功后启动前台服务 `ConnectionKeepAliveService`（常驻通知），持 `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF`，避免后台/息屏时进程被冻结、心跳停发；断开时自动停止。建议再把控制端加入“电池 → 不限制/允许后台”。
* `generation` 计数器丢弃旧连接的迟到回调，避免“上一次连接的报错覆盖新连接状态”。
* `RemoteClient` 是进程单例，Activity 在 `onStart` 注册监听、`onStop` 注销；旋转屏幕（`configChanges`）不重连。
* 失败提示按异常类型区分：`ConnectException`（端口没监听/服务没开）、`SocketTimeoutException`（超时/AP 隔离）、`NoRouteToHostException`（网络不可达）、`UnknownHostException`（IP 写错）。
* `SharedPreferences` 记住上次 IP/端口，下次打开自动填好。

### 4.6 API 14 兼容清单

| 能力 | 处理 |
| --- | --- |
| `startForegroundService` | API 26+ 才调用，低于则 `startService` |
| `NotificationChannel` | API 26+ 才创建 |
| `Notification.Builder.build()` | API 16+；14/15 用 `getNotification()` |
| `PendingIntent.FLAG_IMMUTABLE` | API 23+ 才加（常量编译期内联，旧系统无影响） |
| 运行时权限 | `POST_NOTIFICATIONS` 仅 API 33+ 申请 |
| 主题 | `values/` 用 `Theme.Holo.Light.NoActionBar`（API 11+）；`values-v21/` 用 `Theme.Material.Light.NoActionBar` |
| 布局 | 全部用 `layout_marginLeft/Right`，不用 `marginStart`，避免 API 17 属性 |
| RecyclerView | `androidx.recyclerview:recyclerview:1.2.1`（minSdk 14） |

### 4.7 多控制端并发（一个白板接多部手机）

服务端不再“踢掉旧连接”，而是同时维护多个 `ClientSession`（默认上限 8 个）：

| 维度 | 做法 |
| --- | --- |
| 会话隔离 | 每个 `ClientSession` 有自己的读线程 + 单线程指令队列；一个客户端的 `LIST_APPS` 不会阻塞另一个客户端的音量/按键 |
| 共享资源 | 所有会话共用同一个 `CommandProcessor` / `AudioController` / `AppLauncher`；音量操作本身 `synchronized`，不会并发冲突 |
| 应用列表 | `AppRepository` 缓存列表 5 秒：多客户端同时拉取只扫描一次 `getInstalledApplications`，之后各自发送（协议不变） |
| 图标 | 96×96 PNG 按包名进 LRU，多个控制端复用同一份编码结果，不再重复压缩 |
| 上限 | `MAX_CLIENTS = 8`；满了会回 `RESULT{ok:false,cmd:"HELLO"}`，控制端提示“被控端连接数已满” |
| 状态显示 | 被控端界面显示“已连接控制端：N 个（ip:port, …）” |

控制端协议完全没变，仍是“连上 → HELLO → 发指令”；两个控制端同时发指令时，按各自队列顺序执行，结果只回给发起者。

验证脚本（3 个客户端同时连、各发一条 `VOL_GET`，旧版会在第二个连接进来时踢掉第一个并 FAIL）：

```bash
python tools/multi_client_test.py --host 192.168.1.51 --port 8899 --clients 3
```

> 说明：目前控制端 App 仍是“一次连一个被控端”。如果你需要**一个控制端同时管理多台白板**
> （每台独立的应用列表/图标、可切换），那是控制端 UI 层的下一项改造，可以在此基础上继续做。

### 4.8 按键注入与后台保活（v1.3）

**按键**：`input keyevent` 需要 `INJECT_EVENTS`（shell/系统签名），普通 App 执行会得到：

```
SecurityException: Injecting input events requires the caller ... to have the INJECT_EVENTS permission
```

所以旧版只有音量键能用（音量的兜底是 `AudioManager`）。v1.3 的 `KEY:` 处理顺序：

| 顺序 | 方式 | 支持按键 | 条件 |
| --- | --- | --- | --- |
| 1 | `input keyevent` / `su -c input keyevent` | 全部 | root 或系统签名；或勾选「允许 su」且设备已 root |
| 2 | 无障碍全局动作 | BACK、HOME、RECENTS、锁屏/电源菜单 | 系统设置 → 无障碍 → 开启「局域网被控端按键服务」 |
| 3 | `CATEGORY_HOME` Intent | HOME | 允许后台启动 Activity（悬浮窗权限有帮助） |

无 root 且未开无障碍时，**MENU 键无法注入**；POWER 只能锁屏或弹电源菜单
（真正的关机/开机需要 root 或系统签名）。被控端界面新增「开启无障碍按键服务」按钮，点一下跳到系统设置。

**后台保活**：控制端连接成功后启动 `ConnectionKeepAliveService` 前台服务，持
`PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF`；心跳超时放宽到 5 分钟、服务端读超时 15 分钟。
建议在手机设置里把控制端设为「不限制电池/允许后台」，否则部分厂商 ROM 的 Doze/省电策略仍可能断网。

---

## 5. 构建

### 5.1 使用 GitHub Actions 自动构建（推荐，本地无需 Android SDK）

仓库自带 `.github/workflows/build.yml`：push 到 `main`/`master`、提 PR、打 `v*` 标签或手动 Run workflow，
都会在 Ubuntu runner 上装好 JDK 17 + Android SDK 33 + Gradle 7.6.4，编译两个 APK 并上传 artifact。

> SDK 直接使用 GitHub 托管 runner 预装的 Android SDK（`$ANDROID_HOME`），不再依赖
> `android-actions/setup-android` —— 该 action 默认安装的 `tools` 包已从 SDK 仓库下架，
> 会报 `Failed to find package 'tools'` 并让 job 失败。

**① 推到 GitHub**

本目录已经初始化为 git 仓库并完成首次提交（分支 `main`），只需要：

```bash
cd LanRemote
git remote add origin https://github.com/<你的账号>/<仓库名>.git
git push -u origin main
```

从零开始也可以：

```bash
cd LanRemote
git init -b main
git add .
git commit -m "LanRemote: Android LAN remote control"
git remote add origin https://github.com/<你的账号>/<仓库名>.git
git push -u origin main
```

> 创建 GitHub 仓库时选**空仓库**（不要勾 README / .gitignore / License），否则 push 会被拒绝；
> 如果仓库已经初始化过，先 `git pull --rebase origin main` 再 push。
> 用网页拖拽上传也行，但一定要确认 `.github/workflows/build.yml` 出现在仓库里
> （隐藏目录容易被漏掉，推荐用 git 推送）。

**② 下载 APK**

仓库页 → **Actions** → 左侧 `Build Android APKs` → 最新一次运行（绿勾）→ 页面底部 **Artifacts**
→ 下载 `LanRemote-apks-<run号>.zip`。解压得到：

- `LanRemote-host-debug.apk` —— 被控端（装白板）
- `LanRemote-client-debug.apk` —— 控制端（装手机）
- `SHA256SUMS.txt`、`lan_probe.py`

安装：`adb install -r LanRemote-host-debug.apk`、`adb install -r LanRemote-client-debug.apk`。

**③ 发版（可选）**

```bash
git tag v1.0.0
git push origin v1.0.0
```

`v*` 标签会触发 workflow 自动创建 GitHub Release，并把两个 APK 与校验文件直接作为附件挂上，
不用解压 artifact。

> 私有仓库会消耗 Actions 分钟数（公开仓库免费）；`Settings → Actions → General` 里确保 Workflow 权限开启。

### 5.2 签名与覆盖安装

`keystore/lanremote-debug.jks` 是提交进仓库的**固定调试签名**（alias `lanremote`，口令 `android`），
两个模块的 `build.gradle` 检测到它时会覆盖默认 debug 签名：

* GitHub Actions 每次 runner 都是全新环境，默认 debug keystore 每次不同，覆盖安装会报
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`；固定签名保证任意一次 CI 产物都能 `adb install -r` 升级；
* 这是公开的调试密钥，**只适合内部/自用分发，不能用于 Google Play 或正式对外发布**；
* 换正式签名：替换 `keystore/lanremote-debug.jks` 并修改 `build.gradle` 的签名配置
  （密钥放 GitHub Secrets，workflow 里 base64 解码）；换签名后必须先卸载旧版本。

### 5.3 本地构建（可选）

环境：JDK 11/17 + Android SDK Platform 33 + Android Studio Flamingo/Giraffe 或本地 Gradle 7.6.4。

```bash
# Android Studio：直接 Open 本目录（LanRemote），Sync 后运行 host / client 两个配置
# 命令行（仓库自带自举 gradlew，首次会自动下载 Gradle 7.6.4，见 §5.4）：
./gradlew :host:assembleDebug :client:assembleDebug      # Windows: gradlew.bat ...
```

产物：

```
host/build/outputs/apk/debug/host-debug.apk       # 被控端
client/build/outputs/apk/debug/client-debug.apk   # 控制端
```

> 仓库没有官方 `gradle-wrapper.jar`，`gradlew`/`gradlew.bat` 是自举脚本（首次下载并缓存 Gradle 7.6.4）。
> 想换成官方 wrapper：本机装 Gradle 7.6.4 后执行 `gradle wrapper --gradle-version 7.6.4`，会覆盖这两个脚本。
> 首次构建需要联网下载 AGP 与 `androidx.recyclerview`。

**构建环境排错**

| 报错 | 处理 |
| --- | --- |
| `Unsupported class file major version` / JDK 版本错误 | AGP 7.4 / Gradle 7.6 用 JDK 11 或 17，不要用 JDK 8 |
| 提示 `minSdkVersion 14` 过低（极少数新版 AGP） | 保持本仓库的 AGP 7.4.2；或把 `minSdk` 提到 16（Android 4.1），代码无需改动 |
| `Namespace not specified` | 确认用的是 AGP 7.3+；`build.gradle` 里已有 `namespace`，Manifest 里不要再写 `package=` |
| 下载依赖失败 | 配置国内镜像（阿里云 Maven）或代理，`androidx.recyclerview` 必须能拉到 |
| CI 里 `SDK location not found` | 看 workflow 的 `Set up Android SDK` 日志，确认 `ANDROID_HOME` 已写入 `$GITHUB_ENV` |
| CI 里 `Failed to find package 'tools'` | `android-actions/setup-android@v3` 默认安装已下架的 `tools` 包；本仓库已改为直接用 runner 预装 SDK。若你保留该 action，给它传 `packages: 'platform-tools'` |
| CI 里 `Resource not found: platforms;android-33` | sdkmanager 许可证没接受成功，重跑 workflow（脚本里已 `yes \| sdkmanager --licenses`） |

### 5.4 兼容 GitHub 默认 Android CI 模板

GitHub 建仓时给的默认模板是：

```yaml
    - name: Grant execute permission for gradlew
      run: chmod +x gradlew
    - name: Build with Gradle
      run: ./gradlew build
```

它在本仓库原先**直接失败**：仓库没有 `gradlew`（也没有 `gradle-wrapper.jar`）。现在补了
**自举版 `gradlew` / `gradlew.bat`**：

* 首次执行从 `services.gradle.org` 下载 Gradle 7.6.4（尽力做 SHA-256 校验），
  解压到 `~/.gradle/wrapper/lanremote`，会被 `actions/setup-java` 的 `cache: gradle` 缓存；
* 参数原样转发，`./gradlew build`、`./gradlew :host:assembleDebug` 等用法与官方一致；
* 默认模板用 JDK 11 也能编译（AGP 7.4.2 最低 JDK 11，推荐 17）。

但默认模板还有两个问题：

1. **拿不到 APK**：它只执行 `./gradlew build`，没有 `actions/upload-artifact`，跑完 runner 就回收了；
2. `build` 包含 lint 和 release 变体，比只打 debug 慢；lint 告警可能中断构建
   （已在 `build.gradle` 里设置 `lint { abortOnError false }`）。

因此推荐直接用 `.github/workflows/build.yml`。如果你就想保留默认模板，把最后两步换成：

```yaml
    - name: Build debug APKs
      run: chmod +x gradlew && ./gradlew :host:assembleDebug :client:assembleDebug

    - name: Upload APKs
      uses: actions/upload-artifact@v4
      with:
        name: LanRemote-apks
        path: |
          host/build/outputs/apk/debug/host-debug.apk
          client/build/outputs/apk/debug/client-debug.apk
```

> 两个 workflow 同时存在会重复构建，保留一个即可。
> 如果 runner 没有 `platforms;android-33` 且自动下载失败（看日志里的 `Failed to install`），
> 在 build 前加一步：`sdkmanager --install "platforms;android-33" "build-tools;33.0.2"`。

---

## 6. 部署步骤

### 6.1 白板（被控端）

1. 安装：`adb install -r host-debug.apk`（或 U 盘拷 APK 到白板，文件管理器点击安装；需允许“未知来源”）。
2. 打开「局域网被控端」，确认顶部显示 `IP:端口`（如 `192.168.1.20:8899`）。有线/无线都可以，IP 取自 `wlan0`/`eth0`。
3. 端口默认 `8899`（要求 ≥1024）。若被占用，改成别的端口再启动。
4. 点「启动服务」，状态变绿色「服务运行中」，通知栏出现常驻通知。
5. 建议同时做：
   * 点「授予悬浮窗权限」并允许（Android 10+ 启动应用的成功率大幅提升）；
   * 点「开启无障碍按键服务」，在系统设置 → 无障碍里开启本应用（无 root 时 BACK/HOME/锁屏需要）；
   * 系统设置 → 电池 → 本应用 → 不限制/允许后台；
   * 系统设置 → 自启动/后台弹出界面 → 允许本应用；
   * 若白板已 root，勾选「允许 su 提权执行 shell」后**重启服务**（音量、按键、启动应用都会更可靠）。
6. 记录 IP 和端口，告诉控制端。

### 6.2 手机（控制端）

1. 安装 `client-debug.apk`（需要允许未知来源）。
2. 手机与白板接入**同一个局域网/同一个路由器**（不能一个连 4G、一个连内网）。
3. 打开「局域网控制端」，填写白板显示的 IP 和端口 → 点「连接」。
4. 连接成功后自动拉取应用列表；点应用条目即发送 `LAUNCH:<包名>`。
5. 音量 `+/-`、返回/主页/菜单/电源按钮直接发指令。
6. 断开后 IP/端口仍会记住，下次直接点连接。

### 6.3 网络注意事项

* 路由器若开了 **AP 隔离 / 客户端隔离**，手机连不上白板，需要关闭。
* 白板若有第三方防火墙/安全软件，放行 TCP 8899（或你改的端口）。
* 手机切到移动数据时无法访问内网，注意别让系统自动切网。
* PC 可先用 `ping <白板IP>`、`telnet <白板IP> 8899`（Windows 可 `Test-NetConnection 192.168.1.20 -Port 8899`）确认链路。

---

## 7. 测试顺序

按这个顺序排查，出问题能快速定位到“网络 / 协议 / 权限 / ROM 限制”哪一层：

| # | 步骤 | 预期 |
| --- | --- | --- |
| 1 | 白板启动服务 | 状态绿色，通知栏常驻；日志出现 `TCP Server 已启动 0.0.0.0:8899` |
| 2 | PC：`python tools/lan_probe.py --host <IP> --port 8899 hello` | 打印 `[HELLO] 设备=... IP=... 端口=...` |
| 3 | PC：`python tools/lan_probe.py --host <IP> --port 8899 list --dir ./icons` | 打印应用数量；`./icons` 下每个包名一个 PNG |
| 4 | PC：`... vol-up` / `... vol 50` | `[RESULT] {"ok":true,"cmd":"VOL_UP",...}`，白板音量实际变化 |
| 5 | PC：`... key BACK` | 返回键生效（部分白板受系统权限限制，见 §8） |
| 6 | PC：`... launch com.android.settings` | 设置页被拉起（Android 10+ 可能需要悬浮窗/root） |
| 7 | 手机连接 | 状态“已连接”，显示被控端设备名，应用列表带图标 |
| 8 | 手机点音量/按键/应用 | 白板响应；手机底部显示执行结果（失败为红字） |
| 9 | 手机杀进程重开 | 能自动记住 IP/端口；重新连接时被控端日志出现“新控制端接入” |
| 10 | 手机开飞行模式再恢复 | 控制端 5 分钟内提示心跳超时；恢复后重连成功 |
| 11 | 多控制端并发 | `python tools/multi_client_test.py --host <白板IP> --port 8899 --clients 3` 输出 `PASS`；被控端显示“3 个（…）” |
| 12 | 白板杀掉 App 再打开 | 服务可重新启动；若开了自启，重启白板后服务自动运行 |
| 13 | 看门狗：`adb shell am force-stop com.lanremote.host`（或从最近任务划掉） | 5 秒内（最多 60 秒）服务自动恢复，`lan_probe.py hello` 重新可连 |

调试命令：

```bash
adb logcat -s LanRemoteHost LanRemoteClient          # 被控端/控制端日志
adb shell "dumpsys window | grep mCurrentFocus"      # 确认白板当前前台应用
```

---

## 8. `media volume` 失败时的备选方案

普通 App 直接 `Runtime.exec("media volume ...")` 失败通常长这样：

```
java.lang.SecurityException: Permission Denial: ...
# 或
media: Permission denied
```

原因是 `media`/`input` 需要 shell（uid 2000）或系统签名权限。按优先级：

| 方案 | 命令 | 适用条件 | 说明 |
| --- | --- | --- | --- |
| A. AudioManager 兜底 | `setStreamVolume(STREAM_MUSIC, index, 0)` | 绝大多数设备 | 代码已内置：shell 不生效时自动走这里；媒体音量一般不需要特殊权限 |
| B. `input keyevent` | `input keyevent 24` / `25` | App 有 INJECT_EVENTS 或被授权 | 代码已内置并回读验证；注意它调的是“当前活动流”，可能不是媒体流 |
| C. `cmd media_session volume` | `cmd media_session volume --stream 3 --set 5` | Android 11+，且 App 有权限 | 代码已内置尝试 |
| D. `su` 提权 | `su -c "media volume --stream 3 --set 5"` | 白板已 root 且授权 | 界面勾选「允许 su」，`ShellExecutor` 自动重试；成功率高 |
| E. adb over TCP `127.0.0.1:5555` | 走 ADB 协议执行 `shell:media volume ...` | 白板开了 `adb tcpip 5555` 且 adbd 不校验密钥 | 见下方说明，实现成本最高 |
| F. 系统签名/预置 | 把 App 放到 `/system/priv-app` 并加 `INJECT_EVENTS`、`MODIFY_AUDIO_ROUTING` 等 | 有 ROM 打包能力 | 一劳永逸，但要能改系统镜像 |

### 方案 E（本机 ADB 5555）要点

如果白板 ROM 允许本机 adb（`ro.adb.secure=0`，很多教学一体机出厂就是这样），App 可以连 `127.0.0.1:5555`，说 ADB 的二进制协议：

1. 连接后发 `CNXN`：
   `struct adb_msg { command, arg0, arg1, data_length, data_crc32, magic }`（24 字节小端），
   `command=0x4E584E43 ("CNXN")`，`arg0=0x01000000`（版本），`arg1=4096`，
   `data="host::features=shell_v2,cmd"`。
2. 设备回 `CNXN`（此时若要求认证会回 `AUTH`，需要 RSA 签名；`ro.adb.secure=1` 时普通 App 基本无法完成，除非你有已授权的私钥）。
3. 发 `OPEN`（`command=0x4E45504F "OPEN"`，`arg0=local-id`，`arg1=0`，`data="shell:media volume --stream 3 --set 5\0"`）。
4. 收 `OKAY`→`WRTE`（数据）→`CLSE`，期间回 `OKAY` 做流控。
5. 结果从 `WRTE` 里拼出来。

**结论**：如果只是调音量，方案 A（AudioManager）已经足够可靠；方案 E 适合“必须执行 shell 且设备 adbd 免认证”的场景，若目标白板 `ro.adb.secure=1`，直接改用方案 D（root + su）更省事。

### 按键的额外限制

* `BACK`/`HOME`/`MENU`/`DPAD_*` 在多数定制 ROM 上可由 `input keyevent` 注入（需要 shell 权限，普通 App 可试 su）。
* `POWER(26)`、`WAKEUP(224)`、`SLEEP(223)` 属于受保护按键，**普通 App 即使 su 也可能被系统拒绝**（Android 9+ 限制 `INJECT_EVENTS` 注入电源键）；如确实要开关屏，优先用 `su -c "input keyevent 26"` 或系统签名。

---

## 9. 常见问题

| 现象 | 排查 |
| --- | --- |
| 手机提示“连接被拒绝” | 被控端服务没启动 / 端口填错 / 白板防火墙拦截 |
| 连接超时 | 不在同一网段 / 路由器 AP 隔离 / IP 变了（DHCP 重新分配） |
| 两个控制端互相顶掉 | v1.1 起被控端支持最多 8 个并发控制端；互相顶掉说明装的还是旧 host APK，重装最新版即可 |
| 提示“被控端连接数已满” | 已有 8 个控制端在线，等一个断开再连 |
| 连上但应用列表为空 | 没声明 `QUERY_ALL_PACKAGES`，或 Android 11+ 安装的是旧包，重装即可 |
| 图标显示默认图标 | 该应用图标解析失败（极少见）；控制端会继续用默认图标，不影响点击启动 |
| 点应用没反应 | Android 10+ 后台启动限制 → 授予悬浮窗/root；看被控端日志与 `RESULT` 的 `msg` |
| 被关闭后没有自动重启 | 确认界面「被关闭/被杀后自动重启服务」已勾选；`am force-stop` 属于系统强制停止，部分 ROM 会连看门狗一起杀掉，最多 60 秒闹钟兜底；把本应用加入电池/自启动白名单 |
| 我主动停了服务又被拉起 | 点「停止服务」会写 `service_should_run=false`，看门狗不会再拉起；若仍被拉起说明是开机广播或 ROM 行为 |
| 返回/主页/菜单/电源没反应 | `input keyevent` 需要 `INJECT_EVENTS`。v1.3 起：开无障碍可支持 BACK/HOME/RECENTS/锁屏；MENU 和真正的电源开关需要 root/su。看控制端底部 `RESULT` 提示 |
| 后台一会儿就断开 | v1.3 已加前台服务 + CPU/Wi-Fi 锁，心跳放宽到 5 分钟；仍断请把控制端设为“不限制电池/允许后台”，并关闭厂商省电策略 |
| 音量按钮返回失败 | 看被控端日志：`shell ... 未生效` + `AudioManager ...`；确认媒体流没被静音、音量上限 |
| 点音量/按键按钮 App 闪退 | 1.1 及以前在主线程写 Socket 会抛 `NetworkOnMainThreadException`；安装 1.2+（写操作已移到 `lan-writer`） |
| 白板重启后服务没起 | 自启开关是否打开；系统是否禁止了自启动；`RECEIVE_BOOT_COMPLETED` 是否被 ROM 拦截 |
| 白板 IP 显示 `0.0.0.0` | 网卡还没拿到地址（Wi-Fi 未连/有线未就绪），下拉刷新或重新进页面 |

---

## 10. 安全建议（上线前强烈建议补）

当前协议是**明文、无鉴权**的局域网控制协议，能启停应用、注入按键。仅适合可信内网。建议至少加一层：

1. **连接口令**：握手时控制端先发 `AUTH:<token>`，被控端校验失败立即断开；token 存在两边 `SharedPreferences`。
2. **白名单**：被控端只接受指定 IP 段（`socket.getInetAddress()` 判断）。
3. **绑定网卡**：`bind(new InetSocketAddress("192.168.1.20", port))` 只监听内网网卡，避免暴露到其他网络。
4. **TLS**：把 Socket 换成 `SSLServerSocket`/`SSLSocket`（自签证书），协议不用改。
5. **限制指令面**：`LAUNCH:` 只允许白名单包名，`KEY:` 只允许安全键。

---

## 11. 可扩展点

* 增加 `SCREEN_ON`/`SCREEN_OFF`、`REBOOT`（需 root）、`INSTALL_APK` 指令；
* 增加 `TOUCH:x,y`（`input tap`）、`SWIPE:x1,y1,x2,y2`；
* 控制端加“最近使用”与搜索框（列表已按名称排序，加 `Filterable` 即可）；
* 被控端加“连接日志/指令审计”落盘；
* 用同一个 `protocol` 模块再做一个 Windows/PC 控制端（`lan_probe.py` 就是最小示例）。
