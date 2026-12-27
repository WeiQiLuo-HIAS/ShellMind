package io.github.shellmind;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 路由层与执行层硬防错守卫（原则 4 & 原则 5）：
 * 1. localOnly 隐私硬锁：用户明确要求不上传/仅本机处理时，在物理发起云端或远端请求前强制阻断，绝不靠提示词祈祷。
 * 2. 人类接管强取消：执行中收到「我来 / 停一下 / 别动」等接管指令或急停时，立刻使当前回合的 CancellationToken 失效，
 *    阻断后续任何工具动作与联网请求，并标记待恢复重读状态。
 * 3. 恢复重读现状：机主操作完毕说「继续」时，单次注入“先重新读取真实状态，勿沿用旧假设”的系统事实前缀。
 */
public final class ExecutionGuard {

    public static final class LocalOnlyBlockedException extends IllegalStateException {
        public final String targetLabel;

        public LocalOnlyBlockedException(String targetLabel) {
            super("已按你的要求留在手机本地，已阻止发往「" + (targetLabel == null ? "外部服务" : targetLabel) + "」");
            this.targetLabel = targetLabel == null ? "" : targetLabel;
        }
    }

    public static final class TurnCancelledException extends IllegalStateException {
        public final String cancelReason;

        public TurnCancelledException(String cancelReason) {
            super("当前任务已停止：" + (cancelReason == null ? "人工接管" : cancelReason));
            this.cancelReason = cancelReason == null ? "" : cancelReason;
        }
    }

    public static final class ExecutionContext {
        public final long turnId;
        public final boolean localOnly;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<String> cancelReason = new AtomicReference<>("");

        ExecutionContext(long turnId, boolean localOnly) {
            this.turnId = turnId;
            this.localOnly = localOnly;
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public String getCancelReason() {
            String r = cancelReason.get();
            return r == null ? "" : r;
        }

        public void cancel(String reason) {
            cancelReason.compareAndSet("", reason == null ? "cancelled" : reason);
            cancelled.set(true);
        }
    }

    private static final AtomicLong TURN_SEQ = new AtomicLong(0L);
    private static final AtomicReference<ExecutionContext> ACTIVE_TURN = new AtomicReference<>(null);
    private static final ThreadLocal<ExecutionContext> THREAD_TURN = new ThreadLocal<>();
    private static final AtomicBoolean AWAITING_RESUME_AFTER_TAKEOVER = new AtomicBoolean(false);
    private static final AtomicBoolean EXPLICIT_OFFLINE_MODE_ENABLED = new AtomicBoolean(false);

    // 识别明确要求纯离线/纯本地/禁传云端的整句表达；混合句中的局部限制仍由 isMixedMultiTaskSentence 拦截以免误锁整回合
    private static final String[] WHOLE_TURN_OFFLINE_PHRASES = {
            "全流程纯离线", "全流程离线", "全流程纯本地", "全流程仅本机",
            "全程纯离线", "全程离线", "全程纯本地", "全程仅本机", "全程本地",
            "完全离线", "纯离线执行", "纯离线处理", "纯本地执行", "纯本地处理",
            "本地离线处理", "本地离线执行", "离线本地处理",
            "只做离线", "仅本机处理", "只在本机处理", "只在本地处理", "仅本地处理",
            "别传到网上", "不要传到网上", "不传到网上",
            "别发云端", "不要发云端", "不发云端",
            "别发到云端", "不要发到云端", "不发到云端",
            "别上传到网上", "不要上传到网上",
            "offline only", "local only", "strictly offline", "full offline"
    };

    // 整句本身纯粹就是离线/不上传声明子句（与核心表达组合时视为整句纯离线）
    private static final String[] PURE_OFFLINE_SUPPORT_CLAUSES = {
            "不要上传", "别上传", "别传到网上", "不要传到网上", "别发云端", "不要发云端",
            "别发到云端", "不要发到云端", "本地离线处理", "本地离线",
            "不要联网", "别联网", "留在本地", "留在本机", "只在本机", "仅本机", "仅本地"
    };

    // 混合句/跨端或在线并列任务特征：出现这些上下文时，“别上传/留在本地”仅修饰局部对象，绝不锁死整回合
    private static final String[] MIXED_REMOTE_OR_MULTI_TASK_SIGNALS = {
            "电脑", "桌面", "远端", "服务器", "代码", "仓库", "项目", "分支", "终端",
            "帮我改", "改一下", "改下", "写代码", "查一下", "查下", "搜一下", "搜下",
            "搜索", "天气", "发给", "发到", "同步", "汇总", "整理", "分析", "总结",
            "顺便", "然后", "再帮我", "同时", "另外"
    };

    private static final String[] HUMAN_TAKEOVER_EXACT = {
            "我来", "我来弄", "我来操作", "我接手", "让我来", "我先来",
            "停一下", "先停一下", "先停下", "停下", "停止", "别动", "先别动", "暂停", "停手",
            "stop", "hold on", "my turn", "i got it"
    };

    private static final String[] RESUME_EXACT = {
            "继续", "继续吧", "继续做", "我弄好了", "弄好了", "好了", "交给你", "交回给你",
            "接着来", "接着做", "你可以继续了", "resume", "continue"
    };

    private ExecutionGuard() {}

    public static void setExplicitOfflineModeEnabled(boolean enabled) {
        EXPLICIT_OFFLINE_MODE_ENABLED.set(enabled);
    }

    public static boolean isExplicitOfflineModeEnabled() {
        return EXPLICIT_OFFLINE_MODE_ENABLED.get();
    }

    /**
     * 仅当显式开启纯本地/离线模式开关，或用户输入整句明确要求全流程纯离线执行（非混合句）时才触发全局阻断。
     */
    public static boolean shouldEnforceLocalOnly(boolean explicitOfflineModeEnabled, String userText) {
        if (explicitOfflineModeEnabled) {
            return true;
        }
        return detectExplicitLocalOnlyConstraint(userText);
    }

    public static boolean detectExplicitLocalOnlyConstraint(String userText) {
        if (EXPLICIT_OFFLINE_MODE_ENABLED.get()) {
            return true;
        }
        if (userText == null || userText.trim().isEmpty()) return false;
        String clean = stripTrailingPunctuation(userText.trim()).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return false;

        // 1. 整句由一个或多个纯离线/不上传声明子句构成（例如“仅本机处理，不要上传”、“offline only”）
        if (isPureOfflineDirectiveSentence(clean)) {
            return true;
        }

        // 2. 混合句（如“这个截图别上传，帮我改下电脑代码”或局部限定对象 + 其他任务）绝不锁死整回合
        if (isMixedMultiTaskSentence(clean)) {
            return false;
        }

        // 3. 明确声明全流程/整回合纯离线或纯本地执行（无混合跨端任务）
        for (String p : WHOLE_TURN_OFFLINE_PHRASES) {
            if (clean.contains(p)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPureOfflineDirectiveSentence(String lowerClean) {
        String[] clauses = lowerClean.split("[，,。；;、/]+");
        int matched = 0;
        boolean hasCoreWholeTurnPhrase = false;
        for (String rawClause : clauses) {
            String c = rawClause.trim();
            if (c.isEmpty()) continue;
            boolean ok = false;
            for (String core : WHOLE_TURN_OFFLINE_PHRASES) {
                if (c.equals(core)) {
                    ok = true;
                    hasCoreWholeTurnPhrase = true;
                    break;
                }
            }
            if (!ok) {
                for (String sup : PURE_OFFLINE_SUPPORT_CLAUSES) {
                    if (c.equals(sup)) {
                        ok = true;
                        break;
                    }
                }
            }
            if (!ok) {
                return false;
            }
            matched++;
        }
        return matched > 0 && hasCoreWholeTurnPhrase;
    }

    private static boolean isMixedMultiTaskSentence(String lowerClean) {
        // 含跨端/联网/多动作并列信号，且句子包含分句标点或对象修饰
        boolean hasMultiClause = lowerClean.contains("，") || lowerClean.contains(",")
                || lowerClean.contains("；") || lowerClean.contains(";")
                || lowerClean.contains("。") || lowerClean.contains("但")
                || lowerClean.contains("不过") || lowerClean.contains("顺便")
                || lowerClean.contains("然后") || lowerClean.contains("再帮我");
        for (String sig : MIXED_REMOTE_OR_MULTI_TASK_SIGNALS) {
            if (lowerClean.contains(sig)) {
                if (hasMultiClause || lowerClean.contains("电脑") || lowerClean.contains("代码")
                        || lowerClean.contains("远端") || lowerClean.contains("服务器")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isHumanTakeoverCommand(String userText) {
        if (userText == null) return false;
        String clean = stripTrailingPunctuation(userText.trim()).toLowerCase(Locale.ROOT);
        if (clean.isEmpty() || clean.length() > 14) return false;
        for (String kw : HUMAN_TAKEOVER_EXACT) {
            if (clean.equals(kw)) return true;
        }
        return false;
    }

    public static boolean isResumeAfterTakeoverCommand(String userText) {
        if (!AWAITING_RESUME_AFTER_TAKEOVER.get() || userText == null) return false;
        String clean = stripTrailingPunctuation(userText.trim()).toLowerCase(Locale.ROOT);
        if (clean.isEmpty() || clean.length() > 16) return false;
        for (String kw : RESUME_EXACT) {
            if (clean.equals(kw)) return true;
        }
        return false;
    }

    public static ExecutionContext beginTurn(boolean localOnly) {
        ExecutionContext next = new ExecutionContext(TURN_SEQ.incrementAndGet(), localOnly);
        ExecutionContext prev = ACTIVE_TURN.getAndSet(next);
        if (prev != null && !prev.isCancelled()) {
            prev.cancel("superseded_by_new_turn");
        }
        return next;
    }

    public static void bindThreadTurn(ExecutionContext ctx) {
        if (ctx == null) {
            THREAD_TURN.remove();
        } else {
            THREAD_TURN.set(ctx);
        }
    }

    public static void unbindThreadTurn() {
        THREAD_TURN.remove();
    }

    public static ExecutionContext getActiveTurn() {
        return ACTIVE_TURN.get();
    }

    public static ExecutionContext getCurrentOrActiveTurn() {
        ExecutionContext t = THREAD_TURN.get();
        return t != null ? t : ACTIVE_TURN.get();
    }

    public static void clearTurnIfMatches(ExecutionContext ctx) {
        if (ctx != null) {
            ACTIVE_TURN.compareAndSet(ctx, null);
        }
    }

    public static boolean cancelActiveTurn(String reason, boolean markHumanTakeover) {
        if (markHumanTakeover) {
            AWAITING_RESUME_AFTER_TAKEOVER.set(true);
        }
        ExecutionContext cur = ACTIVE_TURN.get();
        if (cur != null) {
            cur.cancel(reason);
            return true;
        }
        return false;
    }

    public static boolean isAwaitingResumeAfterTakeover() {
        return AWAITING_RESUME_AFTER_TAKEOVER.get();
    }

    public static String consumeResumePromptPrefix() {
        if (!AWAITING_RESUME_AFTER_TAKEOVER.compareAndSet(true, false)) {
            return "";
        }
        return "[系统事实：机主刚刚亲自接管并操作了手机。继续前请先重新读取当前屏幕或设备真实状态，不要沿用接管前的旧页面假设。]\n";
    }

    public static void assertCloudCallPermitted(ExecutionContext ctx, String targetLabel) {
        if (ctx != null && ctx.isCancelled()) {
            throw new TurnCancelledException(ctx.getCancelReason());
        }
        if (EXPLICIT_OFFLINE_MODE_ENABLED.get() || (ctx != null && ctx.localOnly)) {
            throw new LocalOnlyBlockedException(targetLabel);
        }
    }

    public static void assertActionPermitted(ExecutionContext ctx, String actionLabel) {
        if (ctx == null) return;
        if (ctx.isCancelled()) {
            throw new TurnCancelledException(ctx.getCancelReason());
        }
    }

    public static void resetForTest() {
        ExecutionContext prev = ACTIVE_TURN.getAndSet(null);
        if (prev != null) prev.cancel("test_reset");
        THREAD_TURN.remove();
        AWAITING_RESUME_AFTER_TAKEOVER.set(false);
        EXPLICIT_OFFLINE_MODE_ENABLED.set(false);
    }

    private static String stripTrailingPunctuation(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '。' || c == '！' || c == '!' || c == '，' || c == ',' || c == '？' || c == '?' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end);
    }
}
