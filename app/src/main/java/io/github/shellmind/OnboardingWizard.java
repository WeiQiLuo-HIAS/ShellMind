package io.github.shellmind;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

/**
 * 面向新手的交互式首次安装引导向导：
 * 1. 自动体检当前设备状态（API Key / Shizuku UserService / Root）并监听授权实时刷新
 * 2. 一键跳转领取免费 Gemini API Key + 一键从剪贴板粘贴
 * 3. 一键下载、拉起或授权 Shizuku，或一键进入开发者选项开启无线调试
 */
public class OnboardingWizard {

    public interface OnCompleteListener {
        void onComplete(PrivilegeExecutor.Mode recommendedMode);
    }

    private static java.lang.ref.WeakReference<AlertDialog> activeDialogRef;

    public static void dismissActiveDialogQuietly() {
        if (activeDialogRef == null) return;
        AlertDialog dlg = activeDialogRef.get();
        activeDialogRef = null;
        if (dlg != null && dlg.isShowing()) {
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 根据所选模型服务商返回对应的获取 API Key 按钮文案与控制台网址。
     */
    public static String[] resolveProviderKeyLink(String providerIdOrLabel, String baseUrl) {
        String id = providerIdOrLabel != null ? providerIdOrLabel.toLowerCase(java.util.Locale.ROOT) : "";
        String url = baseUrl != null ? baseUrl.toLowerCase(java.util.Locale.ROOT) : "";
        if (id.contains("deepseek") || url.contains("deepseek.com")) {
            return new String[]{"获取 DeepSeek 密钥 ↗", "https://platform.deepseek.com/api_keys"};
        }
        if (id.contains("siliconflow") || id.contains("硅基") || url.contains("siliconflow.cn")) {
            return new String[]{"获取硅基流动 密钥 ↗", "https://cloud.siliconflow.cn"};
        }
        if (id.contains("qwen") || id.contains("百炼") || id.contains("通义") || url.contains("dashscope.aliyuncs.com")) {
            return new String[]{"打开百炼控制台 ↗", "https://bailian.console.aliyun.com"};
        }
        if (id.contains("doubao") || id.contains("豆包") || id.contains("火山") || url.contains("volces.com")) {
            return new String[]{"打开火山方舟 ↗", "https://console.volcengine.com/ark"};
        }
        if (id.contains("openrouter") || url.contains("openrouter.ai")) {
            return new String[]{"获取 OpenRouter 密钥 ↗", "https://openrouter.ai/keys"};
        }
        if (id.contains("gemini") || id.contains("google") || url.contains("generativelanguage.googleapis.com")) {
            return new String[]{"领取免费 Gemini 密钥 ↗", "https://aistudio.google.com/apikey"};
        }
        if (id.contains("custom") || id.contains("自定义")) {
            return new String[]{"请从服务商后台获取密钥", ""};
        }
        return new String[]{"领取免费 Gemini 密钥 ↗", "https://aistudio.google.com/apikey"};
    }

    private static void toastApp(Context ctx, String msg, int duration) {
        if (ctx != null) {
            Toast.makeText(ctx.getApplicationContext(), msg, duration).show();
        }
    }

    private static AlertDialog.Builder createThemedDialogBuilder(Activity act, ThemeManager theme) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(act);
        int resId = t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        return new AlertDialog.Builder(act, resId);
    }

    private static void styleRoundedDialog(Activity act, AlertDialog dialog, ThemeManager theme) {
        if (act == null || dialog == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(act);
        float density = act.getResources().getDisplayMetrics().density;
        int bgColor = ThemeManager.parseColorSafe(t.bg, t.isDark ? Color.parseColor(ThemeManager.DARK_BG) : Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(t.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);

        Window win = dialog.getWindow();
        if (win != null) {
            GradientDrawable dlgBg = new GradientDrawable();
            dlgBg.setColor(bgColor);
            dlgBg.setCornerRadius(Math.round(16 * density));
            dlgBg.setStroke(Math.max(1, Math.round(density)), borderColor);
            win.setBackgroundDrawable(dlgBg);
        }
        int alertTitleId = act.getResources().getIdentifier("alertTitle", "id", "android");
        if (alertTitleId != 0) {
            View tvTitle = dialog.findViewById(alertTitleId);
            if (tvTitle instanceof TextView) {
                ((TextView) tvTitle).setTextColor(textPrimary);
                ((TextView) tvTitle).setTypeface(null, Typeface.BOLD);
            }
        }
        View sysTitle = dialog.findViewById(android.R.id.title);
        if (sysTitle instanceof TextView) {
            ((TextView) sysTitle).setTextColor(textPrimary);
        }
        View msgView = dialog.findViewById(android.R.id.message);
        if (msgView instanceof TextView) {
            ((TextView) msgView).setTextColor(textSub);
        }
        ListView lv = dialog.getListView();
        if (lv != null) {
            lv.setBackgroundColor(Color.TRANSPARENT);
            lv.setCacheColorHint(Color.TRANSPARENT);
            lv.setDivider(new ColorDrawable(ThemeManager.parseColorSafe(t.border, Color.GRAY)));
            lv.setDividerHeight(1);
        }
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button neu = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (pos != null) {
            pos.setTextColor(textPrimary);
            pos.setAllCaps(false);
        }
        if (neg != null) {
            neg.setTextColor(pos != null ? textSub : textPrimary);
            neg.setAllCaps(false);
        }
        if (neu != null) {
            neu.setTextColor(textSub);
            neu.setAllCaps(false);
        }
        Button anyBtn = neg != null ? neg : (pos != null ? pos : neu);
        if (anyBtn != null && anyBtn.getParent() instanceof View) {
            View bar = (View) anyBtn.getParent();
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setPadding(bar.getPaddingLeft(), Math.round(2 * density), bar.getPaddingRight(), Math.round(8 * density));
            if (bar.getParent() instanceof View) {
                View outerBar = (View) bar.getParent();
                outerBar.setBackgroundColor(Color.TRANSPARENT);
                outerBar.setPadding(outerBar.getPaddingLeft(), 0, outerBar.getPaddingRight(), Math.round(4 * density));
            }
        }
    }

    private static ArrayAdapter<String> createThemedListAdapter(Activity act, ThemeManager theme, String[] items) {
        final ThemeManager t = theme != null ? theme : ThemeManager.load(act);
        final float d = act.getResources().getDisplayMetrics().density;
        final int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        return new ArrayAdapter<String>(act, android.R.layout.simple_list_item_1, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (convertView instanceof TextView)
                        ? (TextView) convertView
                        : new TextView(act);
                tv.setText(getItem(position));
                tv.setTextColor(textPrimary);
                tv.setTextSize(14f);
                tv.setBackgroundColor(Color.TRANSPARENT);
                int padH = Math.round(20 * d);
                int padV = Math.round(12 * d);
                tv.setPadding(padH, padV, padH, padV);
                return tv;
            }
        };
    }

    public static void show(Activity activity, ThemeManager rawTheme, OnCompleteListener listener) {
        final ThemeManager theme = rawTheme != null ? rawTheme : ThemeManager.load(activity);
        SharedPreferences sp = activity.getSharedPreferences("shellmind_cfg", Activity.MODE_PRIVATE);
        float density = activity.getResources().getDisplayMetrics().density;
        int p12 = Math.round(12 * density);
        int p8 = Math.round(8 * density);

        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(activity);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p12 * 2, p12 + p8, p12 * 2, p12);
        root.setBackgroundColor(bgColor);
        scroll.addView(root);

        TextView header = new TextView(activity);
        header.setText("欢迎使用 ShellMind · 2 分钟快速上手");
        header.setTextColor(textPrimary);
        header.setTextSize(16.5f);
        header.setTypeface(null, Typeface.BOLD);
        root.addView(header);

        TextView statusView = new TextView(activity);
        statusView.setTextColor(textPrimary);
        statusView.setTextSize(12.5f);
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(surfaceColor);
        statusBg.setStroke(Math.max(1, Math.round(density)), borderColor);
        statusBg.setCornerRadius(Math.round(12 * density));
        statusView.setBackground(statusBg);
        statusView.setPadding(p12, p8 + 2, p12, p8 + 2);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, p8, 0, p8);
        statusView.setLayoutParams(slp);
        root.addView(statusView);

        // --- 步骤 1：配置手机 AI 模型（选填 · 连电脑可跳过） ---
        root.addView(makeSectionTitle(activity, "第 1 步：配置手机 AI 模型（选填 · 连电脑可跳过）", theme.textPrimary, p8));
        TextView keyHint = new TextView(activity);
        keyHint.setText("如果准备连电脑一起用，这一步可以直接跳过；如果想用手机单独聊天，选下方服务商填入密钥即可（只存在你手机里）。");
        keyHint.setTextColor(textSub);
        keyHint.setTextSize(12f);
        root.addView(keyHint);

        final String[] selectedProto = {ModelProfileManager.inferProtocol(
                sp.getString("base_url", "https://generativelanguage.googleapis.com/v1beta"),
                ConfigManager.getApiProtocol(activity))};
        final String[] selectedLabel = {"当前配置"};
        String initBaseUrl = sp.getString("base_url", "https://generativelanguage.googleapis.com/v1beta");
        final String[] activeProviderId = {"custom"};
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            if (!tpl[2].isEmpty() && initBaseUrl != null && initBaseUrl.contains(tpl[2])) {
                activeProviderId[0] = tpl[0];
                selectedLabel[0] = tpl[1];
                selectedProto[0] = tpl[3];
                break;
            }
        }
        String initModel = sp.getString("preferred_model", "gemini-2.5-flash");
        if (initModel.isEmpty() || "gemini-3.8-flash".equals(initModel) || "gemini-4-hydrogen".equals(initModel)) {
            initModel = "gemini-2.5-flash";
        }
        final String[] activeKeyLink = resolveProviderKeyLink(activeProviderId[0], initBaseUrl);

        EditText etBase = makeStyledEdit(activity, theme, initBaseUrl,
                "模型服务地址（选上方模板会自动填好）", false, density);
        EditText etModel = makeStyledEdit(activity, theme, initModel,
                "模型名称（选上方模板会自动填好）", false, density);

        LinearLayout keyBtnRow = new LinearLayout(activity);
        keyBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        keyBtnRow.setBaselineAligned(false);
        keyBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        keyBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button btnGetKey = makeBtn(activity, activeKeyLink[0], theme.surface, theme.textPrimary, theme.borderStrong, density);
        Button btnPasteKey = makeBtn(activity, "粘贴密钥", theme.surface, theme.textPrimary, theme.borderStrong, density);

        HorizontalScrollView tplScroll = new HorizontalScrollView(activity);
        tplScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tplRow = new LinearLayout(activity);
        tplRow.setOrientation(LinearLayout.HORIZONTAL);
        tplRow.setBaselineAligned(false);
        tplRow.setGravity(Gravity.CENTER_VERTICAL);
        tplRow.setPadding(0, Math.round(6 * density), Math.round(8 * density), Math.round(4 * density));
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            Button tb = makeBtn(activity, tpl[1], theme.inputBg, theme.textPrimary, theme.border, density);
            int minChipH = Math.round(34 * density);
            tb.setMinHeight(minChipH);
            tb.setMinimumHeight(minChipH);
            tb.setSingleLine(true);
            tb.setPadding(Math.round(10 * density), Math.round(6 * density),
                    Math.round(10 * density), Math.round(6 * density));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.setMarginEnd(Math.round(6 * density));
            tb.setLayoutParams(tlp);
            tb.setOnClickListener(v -> {
                activeProviderId[0] = tpl[0];
                selectedLabel[0] = tpl[1];
                selectedProto[0] = tpl[3];
                if (!tpl[2].isEmpty()) etBase.setText(tpl[2]);
                if (!tpl[4].isEmpty()) {
                    String m = ("gemini-3.8-flash".equals(tpl[4]) || "gemini-4-hydrogen".equals(tpl[4]))
                            ? "gemini-2.5-flash" : tpl[4];
                    etModel.setText(m);
                }
                String[] link = resolveProviderKeyLink(tpl[0], tpl[2]);
                activeKeyLink[0] = link[0];
                activeKeyLink[1] = link[1];
                btnGetKey.setText(link[0]);
                toastApp(activity, tpl[1] + "：" + tpl[5], Toast.LENGTH_SHORT);
            });
            tplRow.addView(tb);
        }
        tplScroll.addView(tplRow);
        root.addView(tplScroll);
        root.addView(etBase);
        root.addView(etModel);

        LinearLayout.LayoutParams rowLeft = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.3f);
        rowLeft.setMargins(0, Math.round(6 * density), Math.round(6 * density), Math.round(6 * density));
        btnGetKey.setLayoutParams(rowLeft);
        LinearLayout.LayoutParams rowRight = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rowRight.setMargins(0, Math.round(6 * density), 0, Math.round(6 * density));
        btnPasteKey.setLayoutParams(rowRight);
        keyBtnRow.addView(btnGetKey);
        keyBtnRow.addView(btnPasteKey);
        root.addView(keyBtnRow);

        EditText etKey = makeStyledEdit(activity, theme, sp.getString("api_key", ""),
                "粘贴你的模型密钥（仅加密保存在本机）…", true, density);
        root.addView(etKey);

        TextView tvAutoMatch = new TextView(activity);
        tvAutoMatch.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
        tvAutoMatch.setTextSize(11.5f);
        tvAutoMatch.setPadding(Math.round(2 * density), Math.round(4 * density), Math.round(2 * density), 0);
        tvAutoMatch.setVisibility(View.GONE);
        root.addView(tvAutoMatch);

        Button btnFetchModels = makeBtn(activity, "查看可用的模型列表", theme.surface, theme.textPrimary, theme.borderStrong, density);
        btnFetchModels.setOnClickListener(v -> {
            String u = etBase.getText().toString().trim();
            String k = etKey.getText().toString().trim();
            if (u.isEmpty() || k.isEmpty()) {
                toastApp(activity, "请先填好模型服务地址和密钥", Toast.LENGTH_SHORT);
                return;
            }
            new Thread(() -> {
                try {
                    java.util.List<String> list = ModelProfileManager.fetchRemoteModels(activity, u, k, selectedProto[0]);
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        if (list.isEmpty()) {
                            toastApp(activity, "未返回模型清单，可直接手动填写模型名称", Toast.LENGTH_LONG);
                            return;
                        }
                        String[] arr = list.toArray(new String[0]);
                        AlertDialog pickDlg = createThemedDialogBuilder(activity, theme)
                                .setTitle("选择要使用的模型 (" + arr.length + ")")
                                .setAdapter(createThemedListAdapter(activity, theme, arr),
                                        (d2, idx) -> etModel.setText(arr[idx]))
                                .setNegativeButton("取消", null)
                                .create();
                        pickDlg.show();
                        styleRoundedDialog(activity, pickDlg, theme);
                    });
                } catch (Throwable err) {
                    activity.runOnUiThread(() -> toastApp(activity, "拉取失败: " + err.getMessage(), Toast.LENGTH_LONG));
                }
            }).start();
        });
        root.addView(btnFetchModels);

        btnGetKey.setOnClickListener(v -> {
            if (activeKeyLink[1] != null && !activeKeyLink[1].isEmpty()) {
                openUrl(activity, activeKeyLink[1]);
            } else {
                toastApp(activity, "请从对应模型服务商后台复制密钥，再点右侧「粘贴密钥」", Toast.LENGTH_LONG);
            }
        });
        btnPasteKey.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null && cs.length() > 0) {
                    etKey.setText(cs.toString().trim());
                    toastApp(activity, "已从剪贴板填入模型密钥", Toast.LENGTH_SHORT);
                    return;
                }
            }
            toastApp(activity, "剪贴板为空，请先复制模型密钥", Toast.LENGTH_SHORT);
        });

        // --- 步骤 2：高级系统权限（连电脑授权一次，拔线长期有效） ---
        root.addView(makeSectionTitle(activity, "第 2 步：高级系统权限（一次授权 · 拔线有效）", theme.textPrimary, p12));
        TextView permGuide = new TextView(activity);
        permGuide.setText(
                "• 永久免连电脑权限（推荐）：授权一次后拔线和重启都有效，无需额外安装第三方辅助工具。\n"
                        + "• 后台小屏幕与权限共享：可在「快捷操作」按需一键唤醒。\n"
                        + "• 普通手机完全不需要刷机就能直接用；已获取高级权限的设备直接授权即可。");
        permGuide.setTextColor(textSub);
        permGuide.setTextSize(12f);
        permGuide.setPadding(0, 0, 0, p8 / 2);
        root.addView(permGuide);

        Button btnShizukuAction = makeBtn(activity, "检测权限状态...", theme.surface, theme.textPrimary, theme.borderStrong, density);
        root.addView(btnShizukuAction);

        Button btnPurePhonePair = makeBtn(activity, "开启后台副屏（3 关前置 + 6 位码向导）",
                theme.primaryBtnBg, theme.primaryBtnFg, null, density);
        btnPurePhonePair.setOnClickListener(v -> {
            if (activity instanceof MainActivity) {
                dismissActiveDialogQuietly();
                ((MainActivity) activity).showWirelessPairingStepWizard();
                return;
            }
            ConnectionStateEngine.Snapshot pairSnap = ConnectionStateEngine.capture(activity, false);
            if (!pairSnap.wirelessPairLaunchGate.isReady()) {
                toastApp(activity, pairSnap.wirelessPairLaunchGate.reason, Toast.LENGTH_LONG);
                return;
            }
            dismissActiveDialogQuietly();
            WirelessAdbPairer.launchSplitScreenPairing(activity, false);
        });
        root.addView(btnPurePhonePair);

        Button btnDevOpts = makeBtn(activity, "打开手机「开发者选项 / 无线调试」↗", theme.surface, theme.textPrimary, theme.borderStrong, density);
        btnDevOpts.setOnClickListener(v -> {
            if (!WirelessAdbPairer.isDeveloperOptionsEnabled(activity)) {
                toastApp(activity, "请先在「关于手机」连续点击版本号 7 次开启开发者选项", Toast.LENGTH_LONG);
                WirelessAdbPairer.openAboutPhoneSettings(activity);
                return;
            }
            WirelessAdbPairer.openDeveloperOptionsSettings(activity);
        });
        root.addView(btnDevOpts);

        Button btnRefresh = makeBtn(activity, "重新体检状态", theme.inputBg, theme.textSecondary, theme.border, density);
        root.addView(btnRefresh);

        Runnable refreshStatus = () -> {
            ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.capture(activity, false);
            boolean hasKey = !etKey.getText().toString().trim().isEmpty();
            boolean hasSeed = PrivilegeSeedManager.hasWriteSecureSettings(activity);
            boolean hasRoot = PrivilegeExecutor.hasSuBinary();
            boolean shiInstalled = PrivilegeExecutor.isShizukuInstalled(activity);
            boolean shiRunning = PrivilegeExecutor.isShizukuRunning();
            boolean shiGranted = PrivilegeExecutor.isShizukuGranted();

            btnDevOpts.setEnabled(snap.devOptionsEnabled);
            btnDevOpts.setAlpha(snap.devOptionsEnabled ? 1.0f : 0.45f);
            btnDevOpts.setText(snap.devOptionsEnabled
                    ? "打开手机「开发者选项 / 无线调试」↗"
                    : "开发者选项（先在关于手机连点 7 次版本号开启）");

            StringBuilder sb = new StringBuilder("【当前设备实时体检】\n");
            sb.append(hasKey ? "• 手机模型密钥：已填写\n" : "• 手机模型密钥：未填写（连电脑一起用可跳过）\n");
            sb.append("• 无线调试 3 关前置：").append(snap.wirelessPairReadyStepsCount()).append(" / 3 就绪");
            if (!snap.wirelessPairLaunchGate.isReady()) {
                sb.append("（").append(snap.wirelessPairLaunchGate.reason).append("）");
            }
            sb.append("\n");
            sb.append(hasSeed ? "• 永久免连电脑权限：已激活\n"
                    : "• 永久免连电脑权限：待一次授权\n");
            if (shiGranted) {
                sb.append("• 后台小屏幕与权限共享：已就绪\n");
                btnShizukuAction.setText("完整授权已就绪");
                btnShizukuAction.setOnClickListener(v -> toastApp(activity, "永久权限与后台小屏幕均已就绪", Toast.LENGTH_SHORT));
            } else if (hasSeed) {
                sb.append("• 后台小屏幕：待命（可在「快捷操作」按需唤醒）\n");
                btnShizukuAction.setText("永久授权已激活");
                btnShizukuAction.setOnClickListener(v -> toastApp(activity, "永久权限已就绪，如需开启后台小屏幕请前往「快捷操作」唤醒。", Toast.LENGTH_SHORT));
            } else if (shiRunning) {
                sb.append("• 权限辅助服务运行中，点下方按钮一键授权\n");
                btnShizukuAction.setText("一键完成权限授权");
                btnShizukuAction.setOnClickListener(v -> PrivilegeExecutor.requestShizukuIfAvailable(1001));
            } else if (shiInstalled) {
                sb.append("• 权限辅助工具已安装但未启动\n");
                btnShizukuAction.setText("打开权限辅助工具并启动 ↗");
                btnShizukuAction.setOnClickListener(v -> {
                    Intent launch = activity.getPackageManager().getLaunchIntentForPackage(PrivilegeExecutor.SHIZUKU_PKG);
                    if (launch != null) activity.startActivity(launch);
                });
            } else {
                sb.append("• 后台小屏幕权限：未连接（可用纯手机 6 位码或连电脑激活）\n");
                btnShizukuAction.setText("打开开发者选项 / 无线调试 ↗");
                btnShizukuAction.setOnClickListener(v -> {
                    if (!WirelessAdbPairer.isDeveloperOptionsEnabled(activity)) {
                        toastApp(activity, "请先在「关于手机」连续点击版本号 7 次开启开发者选项", Toast.LENGTH_LONG);
                        WirelessAdbPairer.openAboutPhoneSettings(activity);
                        return;
                    }
                    WirelessAdbPairer.openDeveloperOptionsSettings(activity);
                });
            }
            sb.append(hasRoot ? "• 刷机高级通道：已检测到" : "• 刷机高级通道：未开启（普通手机不用管这一项）");
            statusView.setText(sb.toString());
        };

        etKey.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String raw = s != null ? s.toString().trim() : "";
                String detected = MainActivity.detectProviderIdFromApiKey(raw, activeProviderId[0]);
                if (!detected.isEmpty() && !detected.equals(activeProviderId[0])) {
                    for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
                        if (tpl[0].equals(detected)) {
                            activeProviderId[0] = tpl[0];
                            selectedLabel[0] = tpl[1];
                            selectedProto[0] = tpl[3];
                            if (!tpl[2].isEmpty()) etBase.setText(tpl[2]);
                            if (!tpl[4].isEmpty()) {
                                etModel.setText(ModelProfileManager.normalizeRealModelOrDefault(tpl[4]));
                            }
                            String[] link = resolveProviderKeyLink(tpl[0], tpl[2]);
                            activeKeyLink[0] = link[0];
                            activeKeyLink[1] = link[1];
                            btnGetKey.setText(link[0]);
                            String shortName = MainActivity.resolveCompactProviderChipLabel(tpl[0], tpl[1]);
                            tvAutoMatch.setText("已按密钥格式自动匹配 " + shortName + " 地址，如需更改可点上方切换");
                            tvAutoMatch.setVisibility(View.VISIBLE);
                            break;
                        }
                    }
                }
                refreshStatus.run();
            }
        });

        Shizuku.OnRequestPermissionResultListener permListener = (requestCode, grantResult) -> {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                PrivilegeExecutor.ensureUserServiceAsync();
            }
            activity.runOnUiThread(refreshStatus);
        };
        try {
            Shizuku.addRequestPermissionResultListener(permListener);
        } catch (Throwable ignored) {}

        btnRefresh.setOnClickListener(v -> refreshStatus.run());
        refreshStatus.run();

        AlertDialog dialog = createThemedDialogBuilder(activity, theme)
                .setView(scroll)
                .setCancelable(true)
                .setPositiveButton("保存并开始使用", (d, w) -> {
                    String key = etKey.getText().toString().trim();
                    String bUrl = etBase.getText().toString().trim();
                    String mdl = etModel.getText().toString().trim();
                    String proto = ModelProfileManager.inferProtocol(bUrl, "");
                    ModelProfileManager.saveCredentialsAndEndpoint(
                            activity.getApplicationContext(), "primary", selectedLabel[0], bUrl, proto, mdl, key);
                    sp.edit().putBoolean("onboarding_done", true).apply();
                    if (listener != null) {
                        listener.onComplete(PrivilegeExecutor.detectBestMode());
                    }
                })
                .setNegativeButton("稍后再说", (d, w) -> {
                    sp.edit().putBoolean("onboarding_done", true).apply();
                    if (listener != null) {
                        listener.onComplete(PrivilegeExecutor.detectBestMode());
                    }
                })
                .create();

        activeDialogRef = new java.lang.ref.WeakReference<>(dialog);
        dialog.setOnDismissListener(d -> {
            if (activeDialogRef != null && activeDialogRef.get() == dialog) {
                activeDialogRef = null;
            }
            try {
                Shizuku.removeRequestPermissionResultListener(permListener);
            } catch (Throwable ignored) {}
        });
        dialog.show();
        styleRoundedDialog(activity, dialog, theme);
    }

    private static TextView makeSectionTitle(Activity act, String title, String colorHex, int topPad) {
        TextView tv = new TextView(act);
        tv.setText(title);
        tv.setTextColor(ThemeManager.parseColorSafe(colorHex, Color.BLACK));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, topPad, 0, topPad / 2);
        return tv;
    }

    private static Button makeBtn(Activity act, String text, String bgHex, String fgHex, String strokeHex, float d) {
        Button b = new Button(act);
        b.setText(text);
        b.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.BLACK));
        b.setTextSize(12.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setAllCaps(false);
        int minH = Math.round(38 * d);
        b.setMinHeight(minH);
        b.setMinimumHeight(minH);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Math.round(10 * d), Math.round(7 * d), Math.round(10 * d), Math.round(7 * d));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, Color.LTGRAY));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            gd.setStroke(Math.max(1, Math.round(d)), ThemeManager.parseColorSafe(strokeHex, Color.GRAY));
        }
        gd.setCornerRadius(Math.round(10 * d));
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Math.round(6 * d), 0, Math.round(4 * d));
        b.setLayoutParams(lp);
        return b;
    }

    private static EditText makeStyledEdit(Activity act, ThemeManager theme, String val, String hint, boolean password, float d) {
        EditText et = new EditText(act);
        et.setText(val);
        et.setHint(hint);
        et.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        et.setHintTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        et.setTextSize(12.5f);
        et.setSingleLine(true);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        bg.setStroke(Math.max(1, Math.round(d)), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        bg.setCornerRadius(Math.round(10 * d));
        et.setBackground(bg);
        int p = Math.round(10 * d);
        et.setPadding(p, Math.round(8 * d), p, Math.round(8 * d));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Math.round(5 * d), 0, 0);
        et.setLayoutParams(lp);
        return et;
    }

    private static void openUrl(Activity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toastApp(act, "请用浏览器打开: " + url, Toast.LENGTH_LONG);
        }
    }
}
