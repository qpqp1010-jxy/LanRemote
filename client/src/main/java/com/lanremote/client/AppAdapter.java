package com.lanremote.client;

import android.graphics.Bitmap;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.lanremote.protocol.AppMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 应用列表适配器：
 *  - 元数据先到（一次 notifyDataSetChanged）；
 *  - 图标随后一包一个，按包名 putIcon，只刷新对应 item；
 *  - 图标 Bitmap 用 LruCache(按包名) 缓存，滚动/刷新不会重复解码。
 */
public final class AppAdapter extends RecyclerView.Adapter<AppAdapter.AppViewHolder> {

    public interface OnAppClickListener {
        void onAppClick(AppMeta app);
    }

    private final List<AppMeta> items = new ArrayList<AppMeta>();
    private final Map<String, Integer> indexByPackage = new HashMap<String, Integer>();
    private final LruCache<String, Bitmap> iconCache;
    private final OnAppClickListener clickListener;

    public AppAdapter(OnAppClickListener clickListener) {
        this.clickListener = clickListener;
        int maxMemoryKb = (int) (Runtime.getRuntime().maxMemory() / 1024L / 8L);
        if (maxMemoryKb < 1024) {
            maxMemoryKb = 1024;
        }
        iconCache = new LruCache<String, Bitmap>(maxMemoryKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
    }

    public void setApps(List<AppMeta> apps) {
        items.clear();
        indexByPackage.clear();
        if (apps != null) {
            for (int i = 0; i < apps.size(); i++) {
                AppMeta app = apps.get(i);
                items.add(app);
                if (!indexByPackage.containsKey(app.pkg)) {
                    indexByPackage.put(app.pkg, Integer.valueOf(i));
                }
            }
        }
        notifyDataSetChanged();
    }

    public void putIcon(String pkg, Bitmap bitmap) {
        if (pkg == null || bitmap == null) {
            return;
        }
        iconCache.put(pkg, bitmap);
        Integer index = indexByPackage.get(pkg);
        if (index != null) {
            notifyItemChanged(index.intValue());
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @Override
    public AppViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_app, parent, false);
        return new AppViewHolder(view);
    }

    @Override
    public void onBindViewHolder(AppViewHolder holder, int position) {
        AppMeta app = items.get(position);
        holder.tvName.setText(app.name);
        holder.tvPkg.setText(app.pkg);
        Bitmap bitmap = iconCache.get(app.pkg);
        if (bitmap == null) {
            holder.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
        } else {
            holder.ivIcon.setImageBitmap(bitmap);
        }
        holder.app = app;
    }

    final class AppViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener {
        final ImageView ivIcon;
        final TextView tvName;
        final TextView tvPkg;
        AppMeta app;

        AppViewHolder(View itemView) {
            super(itemView);
            ivIcon = (ImageView) itemView.findViewById(R.id.ivIcon);
            tvName = (TextView) itemView.findViewById(R.id.tvName);
            tvPkg = (TextView) itemView.findViewById(R.id.tvPkg);
            itemView.setOnClickListener(this);
        }

        @Override
        public void onClick(View view) {
            if (app != null && clickListener != null) {
                clickListener.onAppClick(app);
            }
        }
    }
}
