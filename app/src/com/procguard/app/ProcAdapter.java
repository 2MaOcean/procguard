package com.procguard.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 进程列表适配器：第一行 应用名+分组徽标，第二行 pid·adj·CPU%·RSS 等指标。 */
public final class ProcAdapter extends BaseAdapter {

    private final Context ctx;
    private final List<ProcScanner.Proc> data = new ArrayList<>();
    private volatile Map<String, String> labels = new HashMap<>();

    public ProcAdapter(Context c) { ctx = c; }

    public void setLabels(Map<String, String> m) { labels = m; }

    public void replace(List<ProcScanner.Proc> list) {
        data.clear();
        data.addAll(list);
        notifyDataSetChanged();
    }

    public List<ProcScanner.Proc> items() { return data; }

    @Override
    public int getCount() { return data.size(); }

    @Override
    public Object getItem(int position) { return data.get(position); }

    @Override
    public long getItemId(int position) { return data.get(position).pid; }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View v = convertView;
        if (v == null) v = View.inflate(ctx, R.layout.item_proc, null);
        ProcScanner.Proc p = data.get(position);
        TextView name = v.findViewById(R.id.tv_name);
        TextView sub = v.findViewById(R.id.tv_sub);
        TextView badge = v.findViewById(R.id.tv_badge);

        String label = labels.get(p.pkg);
        String title = (label != null && !label.equals(p.pkg)) ? label : p.pkg;
        String child = "";
        if (p.pkg.contains(":")) {
            int i = p.pkg.indexOf(':');
            child = p.pkg.substring(i);
            title = (label != null ? label : p.pkg) + child;
        }
        name.setText(title);
        name.setTextColor(Ui.TXT);

        String metrics = String.format(Locale.CHINA, "pid %d · adj %d · CPU %.1f%% · %s MB",
                p.pid, p.oomAdj, p.cpuPct, p.rssKb >= 1024 ? String.valueOf(p.rssKb / 1024) : "0." + (p.rssKb * 10 / 1024));
        sub.setText(metrics);
        sub.setTextColor(Ui.DIM);

        int g = ProcScanner.group(p);
        badge.setText(ProcScanner.groupName(g));
        badge.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(ProcScanner.groupColor(g));
        badge.setBackground(bg);
        badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        ((LinearLayout) v).setBackgroundColor(Ui.BG);
        return v;
    }

    private int dp(int v) { return Ui.dp(ctx, v); }
}
