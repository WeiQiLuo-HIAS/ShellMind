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
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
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

    public static void show(Activity activity, ThemeManager theme, OnCompleteListener listener) {
        SharedPreferences sp = activity.getSharedPreferences("shellmind_cfg", Activity.MODE_PRIVATE);
        float density = activity.getResources().getDisplayMetrics().density;
        int p12 = Math.round(12 * density);
        int p8 = Math.round(8 * density);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p12 * 2, p12 + p8, p12 * 2, p12);
        root.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        scroll.addView(root);

        TextView header = new TextView(activity);
        header.setText("欢迎使用 ShellMind · 2 分钟快速上手");
        header.setTextColor(Color.parseColor("#F3F4F6"));
        header.setTextSize(16.5f);
        header.setTypeface(null, Typeface.BOLD);
        root.addView(header);

        TextView statusView = new TextView(activity);
        statusView.setTextColor(Color.parseColor("#E2E8F0"));
        statusView.setTextSize(12.5f);
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.parseColor("#08090C")));
        statusBg.setStroke(Math.max(1, Math.round(density)), ThemeManager.parseColorSafe(theme.border, Color.parseColor("#282C3A")));
        statusBg.setCornerRadius(Math.round(10 * density));
        statusView.setBackground(statusBg);
        statusView.setPadding(p12, p8 + 2, p12, p8 + 2);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, p8, 0, p8);
        statusView.setLayoutParams(slp);
        root.addView(statusView);

        // --- 步骤 1：配置手机 AI 模型（选填 · 连电脑可跳过） ---
        root.addView(makeSectionTitle(activity, "第 1 步：配置手机 AI 模型（选填 · 连电脑可跳过）", theme.accent, p8));
        TextView keyHint = new TextView(activity);
        keyHint.setText("如果准备连电脑一起用，这一步可以直接跳过；如果想用手机单独聊天，选下方服务商填入密钥即可（只存在你手机里）。");
        keyHint.setTextColor(Color.parseColor("#94A3B8"));
        keyHint.setTextSize(12f);
        root.addView(keyHint);

        final String[] selectedProto = {ModelProfileManager.inferProtocol(
                sp.getString("base_url", "https://generativelanguage.googleapis.com/v1beta"),
                ConfigManager.getApiProtocol(activity))};
        final String[] selectedLabel = {"当前配置"};
        String initBaseUrl = sp.getString("base_url", "https://generativelanguage.googleapis.com/v1beta");
        String initModel = sp.getString("preferred_model", "gemini-2.5-flash");
        if (initModel.isEmpty() || "gemini-3.8-flash".equals(initModel) || "gemini-4-hydrogen".equals(initModel)) {
            initModel = "gemini-2.5-flash";
        }
        final String[] activeKeyLink = resolveProviderKeyLink("", initBaseUrl);

        EditText etBase = makeStyledEdit(activity, initBaseUrl,
                "模型服务地址（选上方模板会自动填好）", false, density);
        EditText etModel = makeStyledEdit(activity, initModel,
                "模型名称（选上方模板会自动填好）", false, density);

        LinearLayout keyBtnRow = new LinearLayout(activity);
        keyBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        keyBtnRow.setBaselineAligned(false);
        keyBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        keyBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button btnGetKey = makeBtn(activity, activeKeyLink[0], "#1E293B", "#38BDF8", density);
        Button btnPasteKey = makeBtn(activity, "📋 粘贴密钥", "#1E293B", "#F3F4F6", density);

        HorizontalScrollView tplScroll = new HorizontalScrollView(activity);
        tplScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tplRow = new LinearLayout(activity);
        tplRow.setOrientation(LinearLayout.HORIZONTAL);
        tplRow.setBaselineAligned(false);
        tplRow.setGravity(Gravity.CENTER_VERTICAL);
        tplRow.setPadding(0, Math.round(6 * density), 0, Math.round(4 * density));
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            Button tb = makeBtn(activity, tpl[1], "#1E293B", "#CBD5E1", density);
            int minChipH = Math.round(34 * density);
            tb.setMinHeight(minChipH);
            tb.setMinimumHeight(minChipH);
            tb.setPadding(Math.round(10 * density), Math.round(6 * density),
                    Math.round(10 * density), Math.round(6 * density));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.setMarginEnd(Math.round(6 * density));
            tb.setLayoutParams(tlp);
            tb.setOnClickListener(v -> {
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

        EditText etKey = new EditText(activity);
        etKey.setHint("粘贴你的模型密钥（仅加密保存在本机）…");
        etKey.setText(sp.getString("api_key", ""));
        etKey.setTextColor(Color.parseColor("#F3F4F6"));
        etKey.setHintTextColor(Color.parseColor("#64748B"));
        etKey.setTextSize(13.5f);
        etKey.setSingleLine(true);
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(Color.parseColor("#141720"));
        inputBg.setStroke(Math.max(1, Math.round(density)), Color.parseColor("#2D3242"));
        inputBg.setCornerRadius(Math.round(10 * density));
        etKey.setBackground(inputBg);
        etKey.setPadding(p12, p8 + 2, p12, p8 + 2);
        root.addView(etKey);

        Button btnFetchModels = makeBtn(activity, "🔍 查看可用的模型列表", "#182234", "#38BDF8", density);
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
                        new AlertDialog.Builder(activity)
                                .setTitle("选择要使用的模型 (" + arr.length + ")")
                                .setItems(arr, (d2, idx) -> etModel.setText(arr[idx]))
                                .show();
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
        root.addView(makeSectionTitle(activity, "第 2 步：高级系统权限（一次授权 · 拔线有效）", theme.accent, p12));
        TextView permGuide = new TextView(activity);
        permGuide.setText(
                "• 永久免连电脑权限（推荐）：授权一次后拔线和重启都有效，无需额外安装第三方辅助工具。\n"
                        + "• 后台小屏幕与权限共享：可在「🎛 快捷操作」按需一键唤醒。\n"
                        + "• 普通手机完全不需要刷机就能直接用；已获取高级权限的设备直接授权即可。");
        permGuide.setTextColor(Color.parseColor("#94A3B8"));
        permGuide.setTextSize(12f);
        permGuide.setPadding(0, 0, 0, p8 / 2);
        root.addView(permGuide);

        Button btnShizukuAction = makeBtn(activity, "检测权限状态...", "#1E293B", "#4ADE80", density);
        root.addView(btnShizukuAction);

        Button btnPurePhonePair = makeBtn(activity, "📱 纯手机 6 位码配对无线调试（免电脑首次激活）", "#152936", "#38BDF8", density);
        btnPurePhonePair.setOnClickListener(v -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).startWirelessAdbPairingWithPermissionCheck();
                return;
            }
            if (Build.VERSION.SDK_INT >= 33
                    && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                toastApp(activity, "请先允许通知权限，以便在通知栏直接输入 6 位配对码", Toast.LENGTH_LONG);
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2003);
                return;
            }
            dismissActiveDialogQuietly();
            WirelessAdbPairer.startNotificationPairingFlow(activity);
        });
        root.addView(btnPurePhonePair);

        Button btnDevOpts = makeBtn(activity, "打开手机「开发者选项 / 无线调试」↗", "#1E293B", "#CBD5E1", density);
        btnDevOpts.setOnClickListener(v -> {
            try {
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Exception e) {
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
                toastApp(activity, "请先在「关于手机」连续点击版本号 7 次开启开发者选项", Toast.LENGTH_LONG);
            }
        });
        root.addView(btnDevOpts);

        Button btnRefresh = makeBtn(activity, "🔄 重新体检状态", "#171A24", "#94A3B8", density);
        root.addView(btnRefresh);

        Runnable refreshStatus = () -> {
            boolean hasKey = !etKey.getText().toString().trim().isEmpty();
            boolean hasSeed = PrivilegeSeedManager.hasWriteSecureSettings(activity);
            boolean hasRoot = PrivilegeExecutor.hasSuBinary();
            boolean shiInstalled = PrivilegeExecutor.isShizukuInstalled(activity);
            boolean shiRunning = PrivilegeExecutor.isShizukuRunning();
            boolean shiGranted = PrivilegeExecutor.isShizukuGranted();

            StringBuilder sb = new StringBuilder("【当前设备实时体检】\n");
            sb.append(hasKey ? "✅ 手机模型密钥：已填写\n" : "⭕ 手机模型密钥：未填写（连电脑一起用可跳过）\n");
            sb.append(hasSeed ? "✅ 永久免连电脑权限：已激活\n"
                    : "⭕ 永久免连电脑权限：待一次授权\n");
            if (shiGranted) {
                sb.append("✅ 后台小屏幕与权限共享：已就绪\n");
                btnShizukuAction.setText("✅ 完整授权已就绪");
                btnShizukuAction.setOnClickListener(v -> toastApp(activity, "永久权限与后台小屏幕均已就绪", Toast.LENGTH_SHORT));
            } else if (hasSeed) {
                sb.append("⚡ 后台小屏幕：待命（可在「🎛 快捷操作」按需唤醒）\n");
                btnShizukuAction.setText("✅ 永久授权已激活");
                btnShizukuAction.setOnClickListener(v -> toastApp(activity, "永久权限已就绪，如需开启后台小屏幕请前往「🎛 快捷操作」唤醒。", Toast.LENGTH_SHORT));
            } else if (shiRunning) {
                sb.append("⚠️ 权限辅助服务运行中，点下方按钮一键授权\n");
                btnShizukuAction.setText("⚡ 一键完成权限授权");
                btnShizukuAction.setOnClickListener(v -> PrivilegeExecutor.requestShizukuIfAvailable(1001));
            } else if (shiInstalled) {
                sb.append("⚠️ 权限辅助工具已安装但未启动\n");
                btnShizukuAction.setText("打开权限辅助工具并启动 ↗");
                btnShizukuAction.setOnClickListener(v -> {
                    Intent launch = activity.getPackageManager().getLaunchIntentForPackage(PrivilegeExecutor.SHIZUKU_PKG);
                    if (launch != null) activity.startActivity(launch);
                });
            } else {
                sb.append("⭕ 后台小屏幕权限：未连接（可用纯手机 6 位码或连电脑激活）\n");
                btnShizukuAction.setText("打开开发者选项 / 无线调试 ↗");
                btnShizukuAction.setOnClickListener(v -> {
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                    } catch (Exception e) {
                        activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
                        toastApp(activity, "请先在「关于手机」连续点击版本号 7 次开启开发者选项", Toast.LENGTH_LONG);
                    }
                });
            }
            sb.append(hasRoot ? "✅ 刷机高级通道：已检测到" : "⭕ 刷机高级通道：未开启（普通手机不用管这一项）");
            statusView.setText(sb.toString());
        };

        etKey.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshStatus.run(); }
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

        AlertDialog dialog = new AlertDialog.Builder(activity)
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
    }

    private static TextView makeSectionTitle(Activity act, String title, String colorHex, int topPad) {
        TextView tv = new TextView(act);
        tv.setText(title);
        tv.setTextColor(ThemeManager.parseColorSafe(colorHex, Color.parseColor("#FF1E3C")));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, topPad, 0, topPad / 2);
        return tv;
    }

    private static Button makeBtn(Activity act, String text, String bgHex, String fgHex, float d) {
        Button b = new Button(act);
        b.setText(text);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(12.5f);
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
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(Math.round(8 * d));
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Math.round(6 * d), 0, Math.round(4 * d));
        b.setLayoutParams(lp);
        return b;
    }

    private static EditText makeStyledEdit(Activity act, String val, String hint, boolean password, float d) {
        EditText et = new EditText(act);
        et.setText(val);
        et.setHint(hint);
        et.setTextColor(Color.parseColor("#F3F4F6"));
        et.setHintTextColor(Color.parseColor("#64748B"));
        et.setTextSize(12.5f);
        et.setSingleLine(true);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#141720"));
        bg.setStroke(Math.max(1, Math.round(d)), Color.parseColor("#2D3242"));
        bg.setCornerRadius(Math.round(8 * d));
        et.setBackground(bg);
        int p = Math.round(10 * d);
        et.setPadding(p, Math.round(6 * d), p, Math.round(6 * d));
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
