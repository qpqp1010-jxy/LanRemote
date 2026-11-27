package com.lanremote.host;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import com.lanremote.protocol.AppMeta;

import java.io.ByteArrayOutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 已安装应用读取（多个控制端共享同一份缓存）：
 *  1) getInstalledApplications 遍历（Android 11+ 需要 QUERY_ALL_PACKAGES）；
 *  2) getLaunchIntentForPackage == null 的应用直接过滤；
 *  3) 显示名称用 getApplicationLabel；
 *  4) 图标统一缩放到 96x96 并压成 PNG，按包名做 LRU 缓存；
 *  5) 应用列表缓存 5 秒，两个控制端同时拉列表时只扫描一次。
 */
public final class AppRepository {
    public static final int ICON_SIZE = 96;
    private static final long APP_LIST_TTL_MS = 5000L;

    private final Context context;
    private final PackageManager packageManager;
    private final LruCache<String, byte[]> iconCache;
    private List<AppMeta> cachedApps;
    private long cachedAppsAt;

    public AppRepository(Context context) {
        this.context = context.getApplicationContext();
        this.packageManager = this.context.getPackageManager();
        int maxMemoryKb = (int) (Runtime.getRuntime().maxMemory() / 1024L / 8L);
        if (maxMemoryKb < 2048) {
            maxMemoryKb = 2048;
        }
        if (maxMemoryKb > 16384) {
            maxMemoryKb = 16384;
        }
        iconCache = new LruCache<String, byte[]>(maxMemoryKb) {
            @Override
            protected int sizeOf(String key, byte[] value) {
                return Math.max(1, value.length / 1024);
            }
        };
    }

    public synchronized List<AppMeta> listLaunchableApps() {
        long now = System.currentTimeMillis();
        if (cachedApps != null && (now - cachedAppsAt) < APP_LIST_TTL_MS) {
            return new ArrayList<AppMeta>(cachedApps);
        }
        List<AppMeta> result = new ArrayList<AppMeta>();
        List<ApplicationInfo> installed;
        try {
            installed = packageManager.getInstalledApplications(0);
        } catch (Throwable t) {
            StatusBus.log("读取已安装应用失败：" + t);
            return result;
        }
        if (installed == null) {
            return result;
        }
        for (int i = 0; i < installed.size(); i++) {
            ApplicationInfo info = installed.get(i);
            if (info == null || info.packageName == null) {
                continue;
            }
            try {
                Intent launchIntent = packageManager.getLaunchIntentForPackage(info.packageName);
                if (launchIntent == null) {
                    continue;
                }
                CharSequence label = packageManager.getApplicationLabel(info);
                String name = label == null ? "" : label.toString().trim();
                if (name.length() == 0) {
                    name = info.packageName;
                }
                result.add(new AppMeta(name, info.packageName));
            } catch (Throwable ignored) {
                // 个别应用被卸载/损坏，跳过
            }
        }
        final Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(result, new Comparator<AppMeta>() {
            @Override
            public int compare(AppMeta left, AppMeta right) {
                return collator.compare(left.name, right.name);
            }
        });
        cachedApps = result;
        cachedAppsAt = System.currentTimeMillis();
        return new ArrayList<AppMeta>(result);
    }

    /** 返回 96x96 PNG 字节；失败返回 null（接收端会显示默认图标）。多会话共享缓存。 */
    public synchronized byte[] loadIconPng(String pkg) {
        if (pkg == null || pkg.length() == 0) {
            return null;
        }
        byte[] cached = iconCache.get(pkg);
        if (cached != null) {
            return cached;
        }
        Bitmap bitmap;
        try {
            ApplicationInfo info = packageManager.getApplicationInfo(pkg, 0);
            Drawable drawable = packageManager.getApplicationIcon(info);
            bitmap = drawToBitmap(drawable);
        } catch (Throwable t) {
            return null;
        }
        if (bitmap == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(8 * 1024);
        boolean compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        bitmap.recycle();
        if (!compressed) {
            return null;
        }
        byte[] png = out.toByteArray();
        iconCache.put(pkg, png);
        return png;
    }

    private static Bitmap drawToBitmap(Drawable drawable) {
        if (drawable == null) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE);
        drawable.draw(canvas);
        return bitmap;
    }
}
