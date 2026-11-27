package com.lanremote.protocol;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** KEY: 指令支持数字 keycode 和少量常用别名（如 KEY:BACK、KEY:HOME）。 */
public final class KeyCodes {
    private static final Map<String, Integer> BY_NAME = new HashMap<String, Integer>();

    static {
        BY_NAME.put("HOME", 3);
        BY_NAME.put("BACK", 4);
        BY_NAME.put("CALL", 5);
        BY_NAME.put("ENDCALL", 6);
        BY_NAME.put("DPAD_UP", 19);
        BY_NAME.put("DPAD_DOWN", 20);
        BY_NAME.put("DPAD_LEFT", 21);
        BY_NAME.put("DPAD_RIGHT", 22);
        BY_NAME.put("DPAD_CENTER", 23);
        BY_NAME.put("VOLUME_UP", 24);
        BY_NAME.put("VOLUME_DOWN", 25);
        BY_NAME.put("POWER", 26);
        BY_NAME.put("CAMERA", 27);
        BY_NAME.put("ENTER", 66);
        BY_NAME.put("DEL", 67);
        BY_NAME.put("MENU", 82);
        BY_NAME.put("SEARCH", 84);
        BY_NAME.put("PLAY_PAUSE", 85);
        BY_NAME.put("NEXT", 87);
        BY_NAME.put("PREVIOUS", 88);
        BY_NAME.put("TAB", 61);
        BY_NAME.put("SPACE", 62);
        BY_NAME.put("ESCAPE", 111);
        BY_NAME.put("MUTE", 164);
        BY_NAME.put("APP_SWITCH", 187);
        BY_NAME.put("WAKEUP", 224);
        BY_NAME.put("SLEEP", 223);
        BY_NAME.put("SETTINGS", 176);
    }

    private KeyCodes() {
    }

    /** 解析失败返回 -1。 */
    public static int parse(String token) {
        if (token == null) {
            return -1;
        }
        String text = token.trim();
        if (text.length() == 0) {
            return -1;
        }
        boolean allDigits = true;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                allDigits = false;
                break;
            }
        }
        if (allDigits) {
            try {
                int code = Integer.parseInt(text);
                return code > 0 ? code : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        Integer code = BY_NAME.get(text.toUpperCase(Locale.US));
        return code == null ? -1 : code.intValue();
    }
}
