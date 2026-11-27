package com.lanremote.protocol;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * JSON 编解码。只使用 Android 自带的 org.json，不引入 Gson/Jackson 等第三方库。
 *
 * <pre>
 * 应用列表（APP_LIST 帧）:
 * {
 *   "device": "HiteVision ...",
 *   "count": 42,
 *   "apps": [ {"name": "设置", "pkg": "com.android.settings"}, ... ]
 * }
 *
 * 执行结果（RESULT 帧）:
 * {"ok": true, "cmd": "VOL_SET", "msg": "音量已设置为 50%", "value": 50}
 *
 * 握手（RESULT 帧，cmd = HELLO）:
 * {"device": "...", "ip": "192.168.1.20", "port": 8899, "ver": 1}
 * </pre>
 */
public final class JsonCodec {
    public static final String K_DEVICE = "device";
    public static final String K_IP = "ip";
    public static final String K_PORT = "port";
    public static final String K_VER = "ver";
    public static final String K_APPS = "apps";
    public static final String K_COUNT = "count";
    public static final String K_NAME = "name";
    public static final String K_PKG = "pkg";
    public static final String K_OK = "ok";
    public static final String K_CMD = "cmd";
    public static final String K_MSG = "msg";
    public static final String K_VALUE = "value";

    private JsonCodec() {
    }

    public static String encodeHello(String device, String ip, int port, int version) {
        try {
            JSONObject o = new JSONObject();
            // 关键：HELLO 也走 RESULT 帧，必须带 cmd，接收端才能识别这是握手包
            o.put(K_CMD, Protocol.CMD_HELLO);
            o.put(K_OK, true);
            o.put(K_DEVICE, device == null ? "" : device);
            o.put(K_IP, ip == null ? "" : ip);
            o.put(K_PORT, port);
            o.put(K_VER, version);
            return o.toString();
        } catch (JSONException e) {
            return "{\"cmd\":\"HELLO\",\"ok\":false,\"ver\":0}";
        }
    }

    public static HelloInfo decodeHello(String json) {
        if (json == null) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(json);
            return new HelloInfo(
                    o.optString(K_DEVICE, ""),
                    o.optString(K_IP, ""),
                    o.optInt(K_PORT, 0),
                    o.optInt(K_VER, 0));
        } catch (JSONException e) {
            return null;
        }
    }

    public static String encodeAppList(List<AppMeta> apps, String device) {
        try {
            JSONObject root = new JSONObject();
            root.put(K_DEVICE, device == null ? "" : device);
            root.put(K_COUNT, apps == null ? 0 : apps.size());
            JSONArray array = new JSONArray();
            if (apps != null) {
                for (int i = 0; i < apps.size(); i++) {
                    AppMeta app = apps.get(i);
                    JSONObject o = new JSONObject();
                    o.put(K_NAME, app.name);
                    o.put(K_PKG, app.pkg);
                    array.put(o);
                }
            }
            root.put(K_APPS, array);
            return root.toString();
        } catch (JSONException e) {
            return "{\"apps\":[],\"count\":0}";
        }
    }

    public static List<AppMeta> decodeAppList(String json) {
        List<AppMeta> result = new ArrayList<AppMeta>();
        if (json == null) {
            return result;
        }
        try {
            JSONObject root = new JSONObject(json);
            JSONArray array = root.optJSONArray(K_APPS);
            if (array == null) {
                return result;
            }
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String pkg = o.optString(K_PKG, "");
                if (pkg.length() == 0) {
                    continue;
                }
                result.add(new AppMeta(o.optString(K_NAME, pkg), pkg));
            }
        } catch (JSONException ignored) {
        }
        return result;
    }

    public static String encodeResult(boolean ok, String cmd, String msg, int value, boolean hasValue) {
        try {
            JSONObject o = new JSONObject();
            o.put(K_OK, ok);
            o.put(K_CMD, cmd == null ? "" : cmd);
            o.put(K_MSG, msg == null ? "" : msg);
            if (hasValue) {
                o.put(K_VALUE, value);
            }
            return o.toString();
        } catch (JSONException e) {
            return "{\"ok\":false,\"cmd\":\"\",\"msg\":\"json encode error\"}";
        }
    }

    public static ResultPayload decodeResult(String json) {
        if (json == null) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(json);
            return new ResultPayload(
                    o.optBoolean(K_OK, false),
                    o.optString(K_CMD, ""),
                    o.optString(K_MSG, ""),
                    o.optInt(K_VALUE, 0),
                    o.has(K_VALUE));
        } catch (JSONException e) {
            return null;
        }
    }
}
