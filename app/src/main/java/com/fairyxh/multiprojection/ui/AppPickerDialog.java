package com.fairyxh.multiprojection.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 可搜索的已安装应用选择器，返回包名。 */
public final class AppPickerDialog {
    private AppPickerDialog() {}

    public static void show(Context context, String title, Consumer<String> onSelected) {
        PackageManager pm = context.getPackageManager();
        List<ApplicationInfo> all = new ArrayList<>(pm.getInstalledApplications(0));
        Collator collator = Collator.getInstance(Locale.CHINA);
        all.sort(Comparator.comparing(info -> label(pm, info), collator));

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(iOSStyle.dp(context, 18), iOSStyle.dp(context, 4),
                iOSStyle.dp(context, 18), 0);
        EditText search = new EditText(context);
        search.setSingleLine(true);
        search.setHint("搜索应用名或包名");
        search.setTextSize(15);
        search.setBackground(iOSStyle.inputBg(context));
        search.setPadding(iOSStyle.dp(context, 12), 0, iOSStyle.dp(context, 12), 0);
        root.addView(search, new LinearLayout.LayoutParams(-1, iOSStyle.dp(context, 44)));

        ListView list = new ListView(context);
        list.setDividerHeight(0);
        AppAdapter adapter = new AppAdapter(context, pm, all);
        list.setAdapter(adapter);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(-1,
                iOSStyle.dp(context, 400));
        listParams.topMargin = iOSStyle.dp(context, 8);
        root.addView(list, listParams);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(title)
                .setView(root)
                .setNegativeButton("取消", null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            onSelected.accept(adapter.getItem(position).packageName);
            dialog.dismiss();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                adapter.filter(s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        iOSStyle.showDialog(dialog);
    }

    private static String label(PackageManager pm, ApplicationInfo info) {
        CharSequence text = pm.getApplicationLabel(info);
        return text == null ? info.packageName : text.toString();
    }

    private static final class AppAdapter extends BaseAdapter {
        private final Context context;
        private final PackageManager pm;
        private final List<ApplicationInfo> all;
        private final List<ApplicationInfo> shown = new ArrayList<>();

        AppAdapter(Context context, PackageManager pm, List<ApplicationInfo> all) {
            this.context = context;
            this.pm = pm;
            this.all = all;
            shown.addAll(all);
        }

        void filter(String query) {
            String needle = query.trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (ApplicationInfo app : all) {
                if (needle.isEmpty() || app.packageName.toLowerCase(Locale.ROOT).contains(needle)
                        || label(pm, app).toLowerCase(Locale.ROOT).contains(needle)) {
                    shown.add(app);
                }
            }
            notifyDataSetChanged();
        }

        @Override public int getCount() { return shown.size(); }
        @Override public ApplicationInfo getItem(int position) { return shown.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            ApplicationInfo app = getItem(position);
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(iOSStyle.dp(context, 4), iOSStyle.dp(context, 8),
                    iOSStyle.dp(context, 4), iOSStyle.dp(context, 8));
            ImageView icon = new ImageView(context);
            Drawable image = pm.getApplicationIcon(app);
            icon.setImageDrawable(image);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                    iOSStyle.dp(context, 36), iOSStyle.dp(context, 36));
            iconParams.rightMargin = iOSStyle.dp(context, 12);
            row.addView(icon, iconParams);
            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = iOSStyle.cellTitle(context, label(pm, app));
            name.setTextSize(15);
            texts.addView(name);
            TextView pkg = iOSStyle.cellDetail(context, app.packageName);
            pkg.setSingleLine(true);
            texts.addView(pkg);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            return row;
        }
    }
}
