package com.lanremote.host;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Locale;

/**
 * 设备信息：局域网 IP / 设备名。
 *
 * 优先枚举网卡（wlan0 / eth0），这样有线白板、多网卡设备也能拿到正确地址；
 * 拿不到时退回 WifiManager.getConnectionInfo().getIpAddress()（注意它是小端 int）。
 */
public final class DeviceInfo {

    private DeviceInfo() {
    }

    public static String getDeviceName() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String name = (manufacturer + " " + model).trim();
        return name.length() == 0 ? "Android" : name;
    }

    public static String getLocalIp(Context context) {
        String ip = findInterfaceIp();
        if (ip != null && ip.length() > 0) {
            return ip;
        }
        try {
            WifiManager wifiManager = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifiManager != null) {
                int value = wifiManager.getConnectionInfo().getIpAddress();
                if (value != 0) {
                    return String.format(Locale.US, "%d.%d.%d.%d",
                            value & 0xFF,
                            (value >>> 8) & 0xFF,
                            (value >>> 16) & 0xFF,
                            (value >>> 24) & 0xFF);
                }
            }
        } catch (Throwable ignored) {
        }
        return "0.0.0.0";
    }

    private static String findInterfaceIp() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (networkInterface == null) {
                    continue;
                }
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                String name = networkInterface.getName() == null
                        ? "" : networkInterface.getName().toLowerCase(Locale.US);
                for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                    if (interfaceAddress == null) {
                        continue;
                    }
                    InetAddress address = interfaceAddress.getAddress();
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = address.getHostAddress();
                    if (ip == null || ip.length() == 0) {
                        continue;
                    }
                    if (name.startsWith("wlan") || name.startsWith("eth")) {
                        return ip;
                    }
                    if (fallback == null) {
                        fallback = ip;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }
}
