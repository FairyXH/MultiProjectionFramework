package com.fairyxh.multiprojection.ui;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.fairyxh.multiprojection.rule.CaptureSettings;

/** 模块行为设置。 */
public final class SettingsTab {
    private final Context context;
    private LinearLayout policyCard;
    private LinearLayout returnCard;

    public SettingsTab(Context context) {
        this.context = context;
    }

    public View build() {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(iOSStyle.BG);

        root.addView(iOSStyle.sectionTitle(context, "后台单应用截图"));
        policyCard = iOSStyle.card(context);
        root.addView(policyCard);
        refreshPolicy();
        TextView explanation = iOSStyle.note(context,
                "目标应用在后台时，系统可能停止输出画面。临时切回模式先显示目标应用，是否自动返回由下方默认值及单条规则决定。录屏围栏建议选取消后台截图。保存后立即生效。");
        root.addView(explanation);

        root.addView(iOSStyle.sectionTitle(context, "自动返回原位置"));
        returnCard = iOSStyle.card(context);
        root.addView(returnCard);
        refreshAutoReturn();
        root.addView(iOSStyle.note(context,
                "仅适用于后台切回的“单应用-自身”规则。应用建立录制画面后稍等片刻再返回；持续录屏应用可能停止输出。单条规则可以覆盖此默认值。"));

        root.addView(iOSStyle.sectionTitle(context, "外观"));
        LinearLayout appearance = iOSStyle.card(context);
        TextView icon = iOSStyle.actionRow(context, "桌面图标", iconState());
        icon.setOnClickListener(v -> toggleLauncherIcon(icon));
        iOSStyle.addCell(appearance, icon, true);
        root.addView(appearance);
        root.addView(iOSStyle.note(context, "隐藏后仍可从 LSPosed 管理器打开模块。"));
        return root;
    }

    private void refreshPolicy() {
        policyCard.removeAllViews();
        int selected = CaptureSettings.readForApp(context);
        addPolicy("临时切回目标应用", "目标不可见时切回；可按规则自动返回",
                CaptureSettings.RAISE_TASK, selected, false);
        addPolicy("取消后台截图", "目标不可见时停止本次投影并提示",
                CaptureSettings.CANCEL_CAPTURE, selected, true);
    }

    private void addPolicy(String title, String subtitle, int mode, int selected, boolean last) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, iOSStyle.dp(context, 13), 0, iOSStyle.dp(context, 13));
        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(iOSStyle.cellTitle(context, title));
        texts.addView(iOSStyle.cellDetail(context, subtitle));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView check = iOSStyle.cellTitle(context, selected == mode ? "✓" : "");
        check.setTextColor(iOSStyle.ACCENT);
        check.setGravity(Gravity.CENTER);
        row.addView(check, new LinearLayout.LayoutParams(iOSStyle.dp(context, 30), -2));
        row.setOnClickListener(v -> {
            if (CaptureSettings.save(context, mode)) {
                refreshPolicy();
            } else {
                AlertDialog dialog = new AlertDialog.Builder(context)
                        .setTitle("保存失败")
                        .setMessage("无法写入系统设置。请检查模块的 Root 授权后重试。")
                        .setPositiveButton("好的", null).create();
                iOSStyle.showDialog(dialog);
            }
        });
        iOSStyle.addCell(policyCard, row, last);
    }

    private void refreshAutoReturn() {
        returnCard.removeAllViews();
        boolean enabled = CaptureSettings.readAutoReturnForApp(context);
        TextView row = iOSStyle.actionRow(context, "全局默认", enabled ? "开启" : "关闭");
        row.setOnClickListener(v -> {
            if (CaptureSettings.saveAutoReturnDefault(context, !enabled)) {
                refreshAutoReturn();
            } else {
                Toast.makeText(context, "保存失败：请检查 Root 授权", Toast.LENGTH_SHORT).show();
            }
        });
        iOSStyle.addCell(returnCard, row, true);
    }

    private String iconState() {
        ComponentName alias = new ComponentName(context.getPackageName(),
                "com.fairyxh.multiprojection.ui.LauncherAlias");
        return context.getPackageManager().getComponentEnabledSetting(alias)
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ? "已隐藏" : "显示中";
    }

    private void toggleLauncherIcon(TextView row) {
        try {
            PackageManager manager = context.getPackageManager();
            ComponentName alias = new ComponentName(context.getPackageName(),
                    "com.fairyxh.multiprojection.ui.LauncherAlias");
            boolean hidden = manager.getComponentEnabledSetting(alias)
                    == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            manager.setComponentEnabledSetting(alias, hidden
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
            row.setText("桌面图标    " + iconState() + "  ›");
        } catch (Throwable t) {
            Toast.makeText(context, "桌面图标状态修改失败", Toast.LENGTH_SHORT).show();
        }
    }
}
