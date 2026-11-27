package com.lanremote.protocol;

/** 应用列表里的一个条目（只含元数据，图标单独走 ICON 帧）。 */
public final class AppMeta {
    public final String name;
    public final String pkg;

    public AppMeta(String name, String pkg) {
        this.name = name == null ? "" : name;
        this.pkg = pkg == null ? "" : pkg;
    }

    @Override
    public String toString() {
        return name + " (" + pkg + ')';
    }
}
