package io.github.shellmind;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 自动场景隐身本能 (AutoStealthGuard)：
 * 1. 100% 零商业包名源码硬编码：完全基于 Android 系统 ApplicationInfo.CATEGORY_GAME、
 *    通用金融/银行/支付/反作弊包名分段词干、通用应用标题语义特征及用户自选保护清单判定；
 * 2. 当前台切入受保护敏感场景时自动暂缓后台虚拟副屏与非必要调试辅助状态并记入诊断日志，
 *    退出切回常规应用后按需自动恢复；
 * 3. 严格尊重用户手动隐身覆盖权（若用户手动开启了隐身模式，自动护卫绝不擅自恢复）。
 */
public final class AutoStealthGuard {

    public static final int CATEGORY_GAME_COMPAT = 0; // ApplicationInfo.CATEGORY_GAME == 0 (API 26+)
    public static final int CATEGORY_UNDEFINED_COMPAT = -1;

    private static final Set<String> SAFE_SYSTEM_PACKAGES = new HashSet<>(Arrays.asList(
            "io.github.shellmind",
            "android",
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.inputmethod.latin"
    ));

    // 通用行业分段词干（仅做包名段匹配，绝不包含任何商业品牌/公司名称）
    private static final String[] FINANCE_PKG_TOKENS = {
            "bank", "banking", "ebank", "mbank", "mobilebank",
            "finance", "financial", "wallet", "pay", "payment",
            "credit", "creditcard", "debit", "securities", "stock",
            "fund", "broker", "wealth", "loan", "insure", "insurance",
            "tax", "medicare", "socialsecurity"
    };

    private static final String[] GAME_OR_ANTICHEAT_PKG_TOKENS = {
            "game", "games", "gaming", "esports", "anticheat", "tgp", "arcade"
    };

    // 通用中文/英文行业标题关键词（零品牌名）
    private static final String[] FINANCE_LABEL_KEYWORDS = {
            "银行", "支付", "钱包", "证券", "基金", "理财", "金融", "信用卡",
            "手机银行", "个人所得税", "医保", "社保", "公积金", "保险", "期货",
            "bank", "banking", "wallet", "payment", "finance", "securities"
    };

    private static final String[] GAME_LABEL_KEYWORDS = {
            "游戏中心", "游戏空间", "云游戏", "电竞"
    };

    public static final class Decision {
        public final boolean shouldStealth;
        public final String category; // "none" | "custom" | "game" | "finance"
        public final String reason;

        public Decision(boolean shouldStealth, String category, String reason) {
            this.shouldStealth = shouldStealth;
            this.category = category != null ? category : "none";
            this.reason = reason != null ? reason : "";
        }
    }

    public static final class Transition {
        public final String action; // "noop" | "enter_auto_stealth" | "exit_auto_stealth"
        public final Decision decision;

        public Transition(String action, Decision decision) {
            this.action = action;
            this.decision = decision;
        }
    }

    /**
     * 可独立纯 JVM 单测的确定性状态机：追踪自动暂缓与退出恢复，并严格尊重用户手动隐身锁定权。
     */
    public static final class RuntimeState {
        private boolean autoStealthActive = false;
        private boolean manualStealthLocked = false;
        private String lastProtectedPackage = "";
        private String lastProtectedCategory = "none";

        public synchronized void setManualStealthLocked(boolean locked) {
            this.manualStealthLocked = locked;
            if (!locked) {
                this.autoStealthActive = false;
                this.lastProtectedPackage = "";
                this.lastProtectedCategory = "none";
            }
        }

        public synchronized boolean isAutoStealthActive() {
            return autoStealthActive;
        }

        public synchronized boolean isManualStealthLocked() {
            return manualStealthLocked;
        }

        public synchronized String getLastProtectedPackage() {
            return lastProtectedPackage;
        }

        public synchronized Transition onForegroundEvaluated(
                boolean guardEnabled,
                String packageName,
                Decision decision
        ) {
            Decision safeDecision = decision != null ? decision : new Decision(false, "none", "");
            if (!guardEnabled) {
                if (autoStealthActive && !manualStealthLocked) {
                    autoStealthActive = false;
                    lastProtectedPackage = "";
                    lastProtectedCategory = "none";
                    return new Transition("exit_auto_stealth", safeDecision);
                }
                return new Transition("noop", safeDecision);
            }

            if (safeDecision.shouldStealth) {
                lastProtectedPackage = packageName != null ? packageName.trim() : "";
                lastProtectedCategory = safeDecision.category;
                if (manualStealthLocked || autoStealthActive) {
                    return new Transition("noop", safeDecision);
                }
                autoStealthActive = true;
                return new Transition("enter_auto_stealth", safeDecision);
            }

            // 切回普通非受保护应用：若之前是自动隐身触发且用户未手动锁定，则按需恢复
            if (autoStealthActive && !manualStealthLocked) {
                autoStealthActive = false;
                lastProtectedPackage = "";
                lastProtectedCategory = "none";
                return new Transition("exit_auto_stealth", safeDecision);
            }
            return new Transition("noop", safeDecision);
        }

        public synchronized void reset() {
            autoStealthActive = false;
            manualStealthLocked = false;
            lastProtectedPackage = "";
            lastProtectedCategory = "none";
        }
    }

    private static final RuntimeState GLOBAL_STATE = new RuntimeState();

    private AutoStealthGuard() {}

    /**
     * 确定性核心判定函数（纯 JVM 可直接单测，零商业包名硬编码）。
     */
    public static boolean shouldAutoStealth(
            String packageName,
            int appCategory,
            String appLabel,
            Set<String> customProtectedSet
    ) {
        return evaluate(packageName, appCategory, appLabel, customProtectedSet).shouldStealth;
    }

    public static Decision evaluate(
            String packageName,
            int appCategory,
            String appLabel,
            Set<String> customProtectedSet
    ) {
        String pkg = packageName != null ? packageName.trim() : "";
        String lowPkg = pkg.toLowerCase(Locale.ROOT);
        String label = appLabel != null ? appLabel.trim() : "";
        String lowLabel = label.toLowerCase(Locale.ROOT);

        if (lowPkg.isEmpty() || SAFE_SYSTEM_PACKAGES.contains(lowPkg) || lowPkg.startsWith("com.android.launcher")) {
            return new Decision(false, "none", "系统界面或本应用无需隐身");
        }

        // 1. 用户自选保护清单优先
        if (customProtectedSet != null && !customProtectedSet.isEmpty()) {
            for (String item : customProtectedSet) {
                if (item == null) continue;
                String clean = item.trim().toLowerCase(Locale.ROOT);
                if (clean.isEmpty()) continue;
                if (clean.equals(lowPkg) || (!lowLabel.isEmpty() && clean.equals(lowLabel))) {
                    return new Decision(true, "custom", "命中用户自选隐身保护清单");
                }
            }
        }

        // 2. Android 系统原生 CATEGORY_GAME 分类（API 26+ 标准值 0）
        if (appCategory == CATEGORY_GAME_COMPAT) {
            return new Decision(true, "game", "系统识别为游戏分类 (CATEGORY_GAME)");
        }

        // 3. 通用包名分段语义特征（按 . / _ / - 分段精确或前后缀匹配，避免普通单词误判）
        String[] segments = lowPkg.split("[._\\-]+");
        for (String seg : segments) {
            if (seg.isEmpty()) continue;
            for (String token : FINANCE_PKG_TOKENS) {
                if (seg.equals(token) || (token.length() >= 4 && seg.startsWith(token))
                        || (token.length() >= 4 && seg.endsWith(token))) {
                    return new Decision(true, "finance", "包名命中通用金融/支付语义特征 (" + token + ")");
                }
            }
            for (String token : GAME_OR_ANTICHEAT_PKG_TOKENS) {
                if (seg.equals(token) || (token.length() >= 4 && seg.endsWith(token))) {
                    return new Decision(true, "game", "包名命中通用游戏/安全保护语义特征 (" + token + ")");
                }
            }
        }

        // 4. 通用应用标题语义特征（仅通用行业词，零商业品牌）
        if (!lowLabel.isEmpty()) {
            for (String kw : FINANCE_LABEL_KEYWORDS) {
                if (lowLabel.contains(kw)) {
                    return new Decision(true, "finance", "应用标题命中金融/支付保护特征 (" + kw + ")");
                }
            }
            for (String kw : GAME_LABEL_KEYWORDS) {
                if (lowLabel.contains(kw)) {
                    return new Decision(true, "game", "应用标题命中游戏保护特征 (" + kw + ")");
                }
            }
        }

        return new Decision(false, "none", "");
    }

    public static Set<String> parseCustomProtectedSet(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new HashSet<>();
        for (String part : csv.split("[,;\\n]+")) {
            String t = part != null ? part.trim() : "";
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    public static void syncManualStealthOverride(boolean manualActive) {
        GLOBAL_STATE.setManualStealthLocked(manualActive);
    }

    public static boolean isAutoStealthCurrentlyActive() {
        return GLOBAL_STATE.isAutoStealthActive();
    }

    public static String getLastProtectedPackage() {
        return GLOBAL_STATE.getLastProtectedPackage();
    }

    /**
     * 前台应用切换回调：结合系统包信息与用户开关执行确定性自动隐身退守与按需恢复。
     */
    public static Transition onForegroundAppObserved(Context ctx, String packageName) {
        if (ctx == null || packageName == null || packageName.trim().isEmpty()) {
            return new Transition("noop", new Decision(false, "none", ""));
        }
        Context app = ctx.getApplicationContext();
        String pkg = packageName.trim();
        if ("io.github.shellmind".equals(pkg)) {
            return new Transition("noop", new Decision(false, "none", ""));
        }

        boolean guardEnabled = ConfigManager.isAutoStealthEnabled(app);
        int category = CATEGORY_UNDEFINED_COMPAT;
        String label = "";
        try {
            PackageManager pm = app.getPackageManager();
            if (pm != null) {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                if (ai != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        category = ai.category;
                    }
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) label = cs.toString().trim();
                }
            }
        } catch (Throwable ignored) {}

        Set<String> customSet = parseCustomProtectedSet(ConfigManager.getPrivacyBlacklist(app));
        Decision decision = evaluate(pkg, category, label, customSet);
        Transition tr = GLOBAL_STATE.onForegroundEvaluated(guardEnabled, pkg, decision);

        if ("enter_auto_stealth".equals(tr.action)) {
            suspendNonEssentialAssistQuietly(app, pkg, decision);
        } else if ("exit_auto_stealth".equals(tr.action)) {
            resumeAfterAutoStealthQuietly(app, pkg);
        }
        return tr;
    }

    private static void suspendNonEssentialAssistQuietly(Context app, String pkg, Decision decision) {
        try {
            PrivilegeExecutor.releaseBgDisplay();
            if (PrivilegeSeedManager.hasWriteSecureSettings(app)) {
                PrivilegeSeedManager.putGlobal(app, "adb_wifi_enabled", "0");
            }
            SelfDiagnostics.log("AUTO_STEALTH",
                    "自动场景隐身触发: pkg=" + pkg + " cat=" + decision.category + " reason=" + decision.reason);
        } catch (Throwable ignored) {}
    }

    private static void resumeAfterAutoStealthQuietly(Context app, String nextPkg) {
        try {
            if (!ConfigManager.isCleanShieldStealthActive(app)
                    && ConfigManager.isPartEnabled(app, "exo-remote")) {
                MobileCompanionServer.ensureStarted(app);
            }
            SelfDiagnostics.log("AUTO_STEALTH",
                    "已离开受保护敏感场景，恢复常规待命: nextPkg=" + nextPkg);
        } catch (Throwable ignored) {}
    }
}
