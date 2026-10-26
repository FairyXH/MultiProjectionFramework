package com.fairyxh.multiprojection.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.fairyxh.multiprojection.rule.RulesConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则 Tab：自动授权规则管理（iOS 风格分组卡片）。
 * 前端只做同步：增删规则直接读写 Hook 后端权威文件 /data/system/mpfw/rules.json（经 su）。
 */
public final class RulesTab {
    private static final int[] MODE_VALUES = {
            RulesConfig.MODE_FULL_SCREEN,
            RulesConfig.MODE_SINGLE_SELF,
            RulesConfig.MODE_SINGLE_TARGET
    };
    private static final String[] MODE_LABELS = {"整屏", "单应用-自身", "单应用-自定义"};
    private static final int[] RETURN_VALUES = {
            RulesConfig.AUTO_RETURN_INHERIT, RulesConfig.AUTO_RETURN_ON, RulesConfig.AUTO_RETURN_OFF
    };
    private static final String[] RETURN_LABELS = {"继承全局默认", "自动返回原位置", "保持目标应用"};

    private final Context ctx;
    private LinearLayout listContainer;

    public RulesTab(Context ctx) {
        this.ctx = ctx;
    }

    public LinearLayout build() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(iOSStyle.BG);

        // 提示卡
        root.addView(iOSStyle.sectionTitle(ctx, "自动授权规则"));
        LinearLayout hintCard = iOSStyle.card(ctx);
        TextView hint = iOSStyle.cellDetail(ctx,
                        "规则内 App 发起录屏 / 投屏时自动授权、不弹窗。\n"
                                + "保存后立即生效（system_server 实时读取规则文件）。");
        hint.setLineSpacing(0, 1.2f);
        int padV = iOSStyle.dp(ctx, 10);
        hint.setPadding(0, padV, 0, padV);
        iOSStyle.addCell(hintCard, hint, true);
        root.addView(hintCard);

        // 添加按钮（iOS 蓝色大按钮）
        TextView addBtn = bigBlueButton(ctx, "＋ 添加规则");
        addBtn.setOnClickListener(v -> showAddDialog());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, iOSStyle.dp(ctx, 48));
        btnLp.setMargins(iOSStyle.dp(ctx, 16), 0, iOSStyle.dp(ctx, 16), iOSStyle.dp(ctx, 14));
        root.addView(addBtn, btnLp);

        // 规则列表
        root.addView(iOSStyle.sectionTitle(ctx, "已配置规则"));
        listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(listContainer);

        refreshList();

        // 底部留白
        TextView footer = new TextView(ctx);
        footer.setMinimumHeight(iOSStyle.dp(ctx, 40));
        root.addView(footer);
        return root;
    }

    private void refreshList() {
            if (listContainer == null) return;
            listContainer.removeAllViews();
        List<RulesConfig.Rule> rules = RulesConfig.loadForApp(ctx);
        if (rules.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("暂无规则\n（不配置规则时，本模块不影响任何 App）");
            empty.setTextColor(iOSStyle.TEXT_SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, iOSStyle.dp(ctx, 20), 0, iOSStyle.dp(ctx, 20));
            empty.setBackground(iOSStyle.cardBg(ctx, 14));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(iOSStyle.dp(ctx, 16), 0, iOSStyle.dp(ctx, 16), 0);
            listContainer.addView(empty, lp);
            return;
        }
        for (RulesConfig.Rule r : rules) {
            listContainer.addView(buildRuleCard(r));
        }
    }

    private View buildRuleCard(final RulesConfig.Rule rule) {
        LinearLayout card = iOSStyle.card(ctx);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.VERTICAL);
        int padV = iOSStyle.dp(ctx, 10);
        header.setPadding(0, padV, 0, 0);

        TextView pkg = iOSStyle.cellTitle(ctx, rule.appPkg);
        pkg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        pkg.setTypeface(pkg.getTypeface(), Typeface.BOLD);
        header.addView(pkg);

        TextView mode = iOSStyle.cellDetail(ctx, describe(rule));
        mode.setPadding(0, iOSStyle.dp(ctx, 3), 0, 0);
        header.addView(mode);
        header.setOnClickListener(v -> showRuleDialog(rule));
        iOSStyle.addCell(card, header, false);

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView edit = action("编辑", iOSStyle.ACCENT);
        edit.setOnClickListener(v -> showRuleDialog(rule));
        actions.addView(edit, new LinearLayout.LayoutParams(0, iOSStyle.dp(ctx, 44), 1f));
        TextView del = new TextView(ctx);
        del.setText("删除");
        del.setTextColor(iOSStyle.DANGER);
        del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        del.setGravity(Gravity.CENTER);
        del.setPadding(0, iOSStyle.dp(ctx, 12), 0, iOSStyle.dp(ctx, 12));
        del.setOnClickListener(v -> confirmDelete(rule));
        actions.addView(del, new LinearLayout.LayoutParams(0, iOSStyle.dp(ctx, 44), 1f));
        iOSStyle.addCell(card, actions, true);
        return card;
    }

    private TextView action(String label, int color) {
        TextView view = new TextView(ctx);
        view.setText(label);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private void confirmDelete(RulesConfig.Rule rule) {
        AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle("删除规则")
                .setMessage("确定删除 " + rule.appPkg + " 的自动授权规则？")
                .setPositiveButton("删除", (d, w) -> {
                    List<RulesConfig.Rule> next = new ArrayList<>(RulesConfig.loadForApp(ctx));
                    next.remove(rule);
                    if (persistRules(next)) refreshList();
                })
                .setNegativeButton("取消", null).create();
        iOSStyle.showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(iOSStyle.DANGER);
    }

    private String describe(RulesConfig.Rule r) {
        String label = MODE_LABELS[0];
        for (int i = 0; i < MODE_VALUES.length; i++) {
            if (MODE_VALUES[i] == r.mode) {
                label = MODE_LABELS[i];
                break;
            }
        }
        String extra = r.mode == RulesConfig.MODE_SINGLE_TARGET
                ? (r.targetPkg == null ? "" : " → " + r.targetPkg) : "";
        String returnLabel = r.mode == RulesConfig.MODE_SINGLE_SELF
                ? " · 返回：" + returnLabelOf(r.autoReturn)
                + " · 延时：" + (r.autoReturnDelayMs < 0
                ? "继承全局" : r.autoReturnDelayMs + " ms") : "";
        return "录制范围：" + label + extra + returnLabel;
    }

    private void showAddDialog() {
        showRuleDialog(null);
    }

    private void showRuleDialog(RulesConfig.Rule original) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(iOSStyle.dp(ctx, 20), iOSStyle.dp(ctx, 8), iOSStyle.dp(ctx, 20), 0);

        final EditText pkgInput = new EditText(ctx);
        pkgInput.setHint("申请包名（发起录屏的 App）");
        pkgInput.setSingleLine(true);
        styleInput(pkgInput);
        if (original != null) pkgInput.setText(original.appPkg);
        form.addView(pkgInput);
        TextView chooseApp = iOSStyle.actionRow(ctx, "从已安装应用中选择", "");
        chooseApp.setTextColor(iOSStyle.ACCENT);
        chooseApp.setOnClickListener(v -> AppPickerDialog.show(ctx, "选择申请应用",
                pkg -> pkgInput.setText(pkg)));
        form.addView(chooseApp);

        final EditText targetInput = new EditText(ctx);
        targetInput.setHint("目标包名（仅单应用-自定义时填写）");
        targetInput.setSingleLine(true);
        styleInput(targetInput);
        if (original != null && original.targetPkg != null) targetInput.setText(original.targetPkg);
        form.addView(targetInput);
        TextView chooseTarget = iOSStyle.actionRow(ctx, "选择目标应用", "");
        chooseTarget.setTextColor(iOSStyle.ACCENT);
        chooseTarget.setOnClickListener(v -> AppPickerDialog.show(ctx, "选择录制目标",
                pkg -> targetInput.setText(pkg)));
        form.addView(chooseTarget);

        final int[] mode = {original == null ? RulesConfig.MODE_FULL_SCREEN : original.mode};
        final int[] autoReturn = {original == null ? RulesConfig.AUTO_RETURN_INHERIT : original.autoReturn};
        final TextView returnBtn = new TextView(ctx);
        final EditText delayInput = new EditText(ctx);
        final TextView modeBtn = new TextView(ctx);
        modeBtn.setText("录制范围：" + labelOf(mode[0]) + "  ›");
        modeBtn.setTextColor(iOSStyle.ACCENT);
        modeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setPadding(0, iOSStyle.dp(ctx, 12), 0, iOSStyle.dp(ctx, 12));
        modeBtn.setOnClickListener(v -> {
            AlertDialog picker = new AlertDialog.Builder(ctx)
                    .setTitle("选择录制范围")
                    .setSingleChoiceItems(MODE_LABELS, mode[0], (d, which) -> {
                        mode[0] = MODE_VALUES[which];
                        modeBtn.setText("录制范围：" + labelOf(mode[0]) + "  ›");
                        targetInput.setVisibility(mode[0] == RulesConfig.MODE_SINGLE_TARGET
                                ? View.VISIBLE : View.GONE);
                        chooseTarget.setVisibility(targetInput.getVisibility());
                        returnBtn.setVisibility(mode[0] == RulesConfig.MODE_SINGLE_SELF
                                ? View.VISIBLE : View.GONE);
                        delayInput.setVisibility(returnBtn.getVisibility());
                        d.dismiss();
                    }).setNegativeButton("取消", null).create();
            iOSStyle.showDialog(picker);
        });
        form.addView(modeBtn);
        targetInput.setVisibility(mode[0] == RulesConfig.MODE_SINGLE_TARGET ? View.VISIBLE : View.GONE);
        chooseTarget.setVisibility(targetInput.getVisibility());

        returnBtn.setText("自动返回：" + returnLabelOf(autoReturn[0]) + "  ›");
        returnBtn.setTextColor(iOSStyle.ACCENT);
        returnBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        returnBtn.setGravity(Gravity.CENTER);
        returnBtn.setPadding(0, iOSStyle.dp(ctx, 12), 0, iOSStyle.dp(ctx, 12));
        returnBtn.setOnClickListener(v -> {
            int checked = 0;
            for (int i = 0; i < RETURN_VALUES.length; i++) {
                if (RETURN_VALUES[i] == autoReturn[0]) checked = i;
            }
            AlertDialog picker = new AlertDialog.Builder(ctx)
                    .setTitle("后台切回后自动返回")
                    .setSingleChoiceItems(RETURN_LABELS, checked, (d, which) -> {
                        autoReturn[0] = RETURN_VALUES[which];
                        returnBtn.setText("自动返回：" + returnLabelOf(autoReturn[0]) + "  ›");
                        d.dismiss();
                    }).setNegativeButton("取消", null).create();
            iOSStyle.showDialog(picker);
        });
        form.addView(returnBtn);
        returnBtn.setVisibility(mode[0] == RulesConfig.MODE_SINGLE_SELF ? View.VISIBLE : View.GONE);

        delayInput.setHint("返回延时（毫秒；留空继承全局，0 立即返回）");
        delayInput.setSingleLine(true);
        delayInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        styleInput(delayInput);
        if (original != null && original.autoReturnDelayMs >= 0) {
            delayInput.setText(String.valueOf(original.autoReturnDelayMs));
        }
        form.addView(delayInput);
        delayInput.setVisibility(returnBtn.getVisibility());

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(false);
        scroll.addView(form);

        AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle(original == null ? "添加规则" : "编辑规则")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null).create();
        iOSStyle.showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    String pkg = pkgInput.getText().toString().trim();
                    if (!validPackage(pkg)) {
                        pkgInput.setError("请输入有效包名");
                        return;
                    }
                    String target = mode[0] == RulesConfig.MODE_SINGLE_TARGET
                            ? targetInput.getText().toString().trim() : null;
                    if (mode[0] == RulesConfig.MODE_SINGLE_TARGET && !validPackage(target)) {
                        targetInput.setError("请选择或输入有效目标包名");
                        return;
                    }
                    List<RulesConfig.Rule> all = RulesConfig.loadForApp(ctx);
                    if (original != null) all.remove(original);
                    for (RulesConfig.Rule existing : all) {
                        if (pkg.equals(existing.appPkg)) {
                            pkgInput.setError("此应用已有规则，请编辑现有规则");
                            return;
                        }
                    }
                    int delayMs = -1;
                    if (mode[0] == RulesConfig.MODE_SINGLE_SELF) {
                        String rawDelay = delayInput.getText().toString().trim();
                        if (!rawDelay.isEmpty()) {
                            try {
                                delayMs = Integer.parseInt(rawDelay);
                            } catch (NumberFormatException e) {
                                delayInput.setError("请输入非负毫秒数");
                                return;
                            }
                        }
                    }
                    all.add(new RulesConfig.Rule(pkg, mode[0], target,
                            mode[0] == RulesConfig.MODE_SINGLE_SELF
                                    ? autoReturn[0] : RulesConfig.AUTO_RETURN_INHERIT,
                            delayMs));
                    if (persistRules(all)) {
                        dialog.dismiss();
                        refreshList();
                    }
                });
    }

    private static boolean validPackage(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+");
    }

    private void styleInput(EditText input) {
        input.setTextColor(iOSStyle.TEXT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        input.setBackground(iOSStyle.inputBg(ctx));
        input.setPadding(iOSStyle.dp(ctx, 12), 0, iOSStyle.dp(ctx, 12), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, iOSStyle.dp(ctx, 44));
        params.bottomMargin = iOSStyle.dp(ctx, 8);
        input.setLayoutParams(params);
    }

    private static String labelOf(int mode) {
        for (int i = 0; i < MODE_VALUES.length; i++) {
            if (MODE_VALUES[i] == mode) return MODE_LABELS[i];
        }
        return MODE_LABELS[0];
    }

    private boolean persistRules(List<RulesConfig.Rule> rules) {
        if (!RulesConfig.syncToSystemPath(RulesConfig.toJson(rules))) {
            Toast.makeText(ctx, "保存失败：请检查 Root 授权", Toast.LENGTH_LONG).show();
            return false;
        }
        RulesConfig.save(ctx.getFilesDir(), rules);
        return true;
    }

    private static String returnLabelOf(int value) {
        for (int i = 0; i < RETURN_VALUES.length; i++) {
            if (RETURN_VALUES[i] == value) return RETURN_LABELS[i];
        }
        return RETURN_LABELS[0];
    }

    /** iOS 风格蓝色大按钮（圆角 12dp 实心）。 */
    private static TextView bigBlueButton(Context c, String text) {
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextColor(android.graphics.Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(b.getTypeface(), Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(iOSStyle.ACCENT);
        g.setCornerRadius(iOSStyle.dp(c, 12));
        b.setBackground(g);
        return b;
    }
}
