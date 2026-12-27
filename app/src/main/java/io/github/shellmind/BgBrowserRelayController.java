package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 后台小屏托管正版浏览器中继控制器 (BgBrowserRelayController)：
 * 1. 严禁硬编码任何商业网站 URL、商业 DOM 选择器或商业浏览器包名；
 * 2. 一旦识别到登录页、账号选择页、二次验证或人机校验界面，立即停止托管并提示交由机主本人切回官方原页完成；
 * 3. 若机主正在主屏前台使用同一浏览器包名，礼貌让路（YIELDED_FOREGROUND）绝不抢夺前台窗口；
 * 4. 任意一步遇到副屏未就绪或页面结构无法自动定位时，安全优雅返回 FALLBACK_CCT，由界面一键切回 Chrome Custom Tabs。
 */
public final class BgBrowserRelayController {

    public enum Status {
        OK,
        YIELDED_FOREGROUND,
        NEEDS_HUMAN_LOGIN,
        FALLBACK_CCT,
        INVALID_CONFIG
    }

    public static final class RelayResult {
        public final Status status;
        public final String replyText;
        public final String userMessage;
        public final boolean beaconExecuted;
        public final String beaconSummary;

        public RelayResult(
                Status status,
                String replyText,
                String userMessage,
                boolean beaconExecuted,
                String beaconSummary
        ) {
            this.status = status != null ? status : Status.FALLBACK_CCT;
            this.replyText = replyText != null ? replyText.trim() : "";
            this.userMessage = userMessage != null ? userMessage.trim() : "";
            this.beaconExecuted = beaconExecuted;
            this.beaconSummary = beaconSummary != null ? beaconSummary.trim() : "";
        }
    }

    // 强人机校验 / 登录拦截短语（零商业网站私有选择器，仅通用认证与验证特征）
    private static final String[] STRONG_AUTH_OR_CHALLENGE_SIGNALS = {
            "verify you are human",
            "confirm you are not a robot",
            "i'm not a robot",
            "checking your browser",
            "complete the security check",
            "2-step verification",
            "two-factor authentication",
            "choose an account",
            "use your passkey",
            "enter your password",
            "forgot password",
            "sign in to continue",
            "log in to continue",
            "captcha",
            "turnstile",
            "recaptcha",
            "hcaptcha",
            "请完成人机验证",
            "人机验证",
            "安全验证",
            "滑块验证",
            "拖动滑块",
            "两步验证",
            "二次验证",
            "双重验证",
            "选择要登录的账号",
            "选择账号",
            "请输入密码",
            "输入密码",
            "忘记密码",
            "登录以继续",
            "请先登录",
            "手机号登录",
            "扫码登录",
            "验证码登录",
            "通行密钥"
    };

    private static final String[] LOGIN_PRIMARY_TOKENS = {
            "sign in", "log in", "login", "登录", "登入"
    };

    private static final String[] LOGIN_SECONDARY_TOKENS = {
            "password", "passkey", "email", "phone number", "verification code", "continue with",
            "next", "密码", "验证码", "手机号", "邮箱", "账号", "下一步", "同意并登录"
    };

    private static final String[] SEND_BUTTON_HINTS = {
            "发送", "Send", "提交", "Submit"
    };

    private BgBrowserRelayController() {}

    /**
     * 识别当前页面文本是否处于登录页、账号选择页、二次验证或人机校验界面。
     * 为避免正常聊天长文（如讨论登录机制）误判，长文必须出现独立短行级强信号才会触发。
     */
    public static boolean detectAuthOrChallengeScreen(String screenText) {
        if (screenText == null || screenText.trim().isEmpty()) return false;
        String trimmed = screenText.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean isLongChatLike = trimmed.length() > 900;

        String[] lines = trimmed.split("\\r?\\n");
        if (isLongChatLike) {
            int shortStrongLineHits = 0;
            for (String rawLine : lines) {
                String line = rawLine != null ? rawLine.trim() : "";
                if (line.isEmpty() || line.length() > 42) continue;
                String lowLine = line.toLowerCase(Locale.ROOT);
                for (String sig : STRONG_AUTH_OR_CHALLENGE_SIGNALS) {
                    if (lowLine.contains(sig)) {
                        shortStrongLineHits++;
                        break;
                    }
                }
            }
            return shortStrongLineHits >= 2;
        }

        for (String sig : STRONG_AUTH_OR_CHALLENGE_SIGNALS) {
            if (lower.contains(sig)) {
                return true;
            }
        }

        // 短页面（表单型）同时出现登录主词与凭据/下一步副词
        if (trimmed.length() <= 650) {
            boolean hasPrimary = false;
            for (String p : LOGIN_PRIMARY_TOKENS) {
                if (lower.contains(p)) {
                    hasPrimary = true;
                    break;
                }
            }
            if (hasPrimary) {
                for (String s : LOGIN_SECONDARY_TOKENS) {
                    if (lower.contains(s)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    /**
     * 若机主正在主屏前台使用同一浏览器包名，必须礼貌让路，避免后台虚拟副屏抢夺前台焦点。
     */
    public static boolean shouldYieldToForegroundBrowser(String foregroundPkg, String relayBrowserPkg) {
        if (foregroundPkg == null || relayBrowserPkg == null) return false;
        String fg = foregroundPkg.trim();
        String relay = relayBrowserPkg.trim();
        if (fg.isEmpty() || relay.isEmpty()) return false;
        return fg.equalsIgnoreCase(relay);
    }

    public static boolean isBgDisplayReady(Context ctx) {
        if (ctx == null) return false;
        try {
            if (ConfigManager.isCleanShieldStealthActive(ctx)) return false;
            return PrivilegeExecutor.isShizukuGranted() || PrivilegeExecutor.getActiveBgDisplayId() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 通过后台小屏托管正版浏览器收发指令并处理安全双向回呼信标。
     * 遇到登录/验证绝不绕过；遇到前台同浏览器冲突立即让路；遇到页面暂无法定位安全回退 Custom Tabs。
     */
    public static RelayResult sendAndCollectViaBgBrowser(
            Context ctx,
            RemoteWebChannelManager.Config cfg,
            String userText,
            String foregroundPkg
    ) {
        if (cfg == null || !cfg.hasValidUrl()) {
            return new RelayResult(Status.INVALID_CONFIG, "",
                    "尚未配置有效的远程网页通道地址。", false, "");
        }
        String prompt = userText != null ? userText.trim() : "";
        String relayPkg = ctx != null
                ? RemoteWebChannelManager.selectBrowserPackage(ctx, cfg.preferredBrowserPackage)
                : (cfg.preferredBrowserPackage != null ? cfg.preferredBrowserPackage : "");

        if (shouldYieldToForegroundBrowser(foregroundPkg, relayPkg)) {
            return new RelayResult(Status.YIELDED_FOREGROUND, "",
                    "你正在使用同一款浏览器，后台小屏已礼貌让路，已帮你复制好刚才的话，点下方按钮直接打开备用远程网页粘贴发送。",
                    false, "");
        }

        if (ctx == null || !isBgDisplayReady(ctx)) {
            BgDisplayRecoveryEngine.RecoveryOutcome recovery =
                    ctx != null ? BgDisplayRecoveryEngine.recoverOnDevice(ctx, relayPkg) : null;
            if (recovery == null || !recovery.isReady()) {
                String diagSuffix = recovery != null
                        ? ("\n\n" + BgDisplayRecoveryEngine.buildLocalFailureDiagnostic(recovery))
                        : "";
                return new RelayResult(Status.FALLBACK_CCT, "",
                        "后台小屏当前未就绪，已帮你复制好这句话，点下方按钮直接通过本机浏览器免密打开备用远程网页。" + diagSuffix,
                        false, "");
            }
        }

        if (relayPkg.isEmpty()) {
            return new RelayResult(Status.FALLBACK_CCT, "",
                    "暂未找到可用于后台托管的浏览器，已帮你复制好这句话，点下方按钮直接打开备用远程网页。",
                    false, "");
        }

        try {
            // 1. 在后台虚拟副屏打开目标浏览器与用户配置的官方远程网页地址
            JSONObject openArgs = new JSONObject();
            openArgs.put("packageName", relayPkg);
            openArgs.put("uri", cfg.url);
            openArgs.put("includeScreenshot", false);
            JSONObject openRes = BgVirtualDisplayManager.executeMobileOp(ctx, "bg_open", openArgs);
            if (openRes == null || !openRes.optBoolean("ok", false)) {
                String diag = openRes != null ? openRes.optString("recoveryDiagnostic", "").trim() : "";
                if (diag.isEmpty()) {
                    BgDisplayRecoveryEngine.RecoveryOutcome recovery =
                            BgDisplayRecoveryEngine.recoverOnDevice(ctx, relayPkg);
                    if (recovery != null && !recovery.isReady()) {
                        diag = BgDisplayRecoveryEngine.buildLocalFailureDiagnostic(recovery);
                    }
                }
                String diagSuffix = diag.isEmpty() ? "" : ("\n\n" + diag);
                return new RelayResult(Status.FALLBACK_CCT, "",
                        "后台小屏暂时无法拉起远程网页，已为你复制好这句话，点下方按钮直接打开备用远程网页。" + diagSuffix,
                        false, "");
            }

            List<String> initialLines = extractLinesFromBgResult(openRes);
            String initialJoined = joinLines(initialLines);
            if (isAuthOrGuardBlocked(openRes, initialJoined)) {
                return new RelayResult(Status.NEEDS_HUMAN_LOGIN, "",
                        "远程网页当前需要你本人登录或完成安全验证，后台小屏已自动停止操作，请点下方按钮在官方原页完成。",
                        false, "");
            }

            // 2. 在通用无障碍节点中寻找可编辑输入框（绝不硬编码任何商业网站 DOM 选择器）
            JSONObject inputNode = findFirstEditableNode(openRes.optJSONArray("nodes"));
            if (inputNode == null) {
                return new RelayResult(Status.FALLBACK_CCT, "",
                        "远程网页输入框暂未自动定位到，已帮你复制好这句话，点下方按钮直接进远程页粘贴发送。",
                        false, "");
            }

            // 3. 投递用户输入并触发发送
            if (!dispatchTextToBgInput(ctx, relayPkg, inputNode, prompt, openRes.optJSONArray("nodes"))) {
                return new RelayResult(Status.FALLBACK_CCT, "",
                        "后台小屏未能完成文字发送，已帮你复制好这句话，点下方按钮直接打开备用远程网页粘贴发送。",
                        false, "");
            }

            // 4. 温和轮询增量回复（每次先做登录/人机校验检测）
            String replyDelta = pollForReplyDelta(ctx, relayPkg, initialLines, prompt);
            if ("__NEEDS_HUMAN_LOGIN__".equals(replyDelta)) {
                return new RelayResult(Status.NEEDS_HUMAN_LOGIN, "",
                        "远程网页弹出登录或安全验证提示，后台小屏已立刻停手，请点下方按钮在官方原页亲自确认。",
                        false, "");
            }
            if (replyDelta.isEmpty()) {
                return new RelayResult(Status.FALLBACK_CCT, "",
                        "远程网页暂未返回可读回复，已帮你复制好刚才的话，点下方按钮直接打开备用远程网页查看。",
                        false, "");
            }

            // 5. 若远端回复携带 [[EXO_MOBILE_CALL:{...}]] 双向回呼信标，按物理白名单安全执行并回传
            RelayBeaconProtocol.BeaconCall beaconCall = RelayBeaconProtocol.parseLastMobileCall(replyDelta);
            if (beaconCall != null) {
                String resultBeacon = RelayBeaconProtocol.executeSafeMobileCall(ctx, beaconCall);
                boolean delivered = false;
                JSONObject snapAfter = BgVirtualDisplayManager.executeMobileOp(
                        ctx, "bg_snapshot", new JSONObject().put("packageName", relayPkg).put("includeScreenshot", false));
                JSONObject nextInput = snapAfter != null ? findFirstEditableNode(snapAfter.optJSONArray("nodes")) : inputNode;
                if (nextInput != null) {
                    delivered = dispatchTextToBgInput(ctx, relayPkg, nextInput, resultBeacon,
                            snapAfter != null ? snapAfter.optJSONArray("nodes") : null);
                }
                if (delivered) {
                    List<String> preBeaconLines = snapAfter != null ? extractLinesFromBgResult(snapAfter) : initialLines;
                    String finalReply = pollForReplyDelta(ctx, relayPkg, preBeaconLines, resultBeacon);
                    if ("__NEEDS_HUMAN_LOGIN__".equals(finalReply)) {
                        return new RelayResult(Status.NEEDS_HUMAN_LOGIN, "",
                                "远程网页需要你本人登录或验证，后台小屏已停止操作，请点下方按钮在官方原页处理。",
                                true, resultBeacon);
                    }
                    if (!finalReply.isEmpty()) {
                        return new RelayResult(Status.OK, finalReply, "", true, resultBeacon);
                    }
                }
                return new RelayResult(Status.OK, replyDelta + "\n\n" + resultBeacon, "", true, resultBeacon);
            }

            return new RelayResult(Status.OK, replyDelta, "", false, "");
        } catch (Throwable ignored) {
            return new RelayResult(Status.FALLBACK_CCT, "",
                    "后台小屏暂无法自动接管该页面，已帮你复制好这句话，点下方按钮直接打开备用远程网页粘贴发送。",
                    false, "");
        }
    }

    private static boolean isAuthOrGuardBlocked(JSONObject bgRes, String joinedText) {
        if (bgRes != null) {
            if (bgRes.optBoolean("loginOrCaptchaHint", false)) return true;
            String gs = bgRes.optString("guardState", "normal");
            if ("captcha_or_login".equals(gs) || "payment_blocked".equals(gs)) return true;
        }
        return detectAuthOrChallengeScreen(joinedText);
    }

    private static JSONObject findFirstEditableNode(JSONArray nodes) {
        if (nodes == null) return null;
        JSONObject fallback = null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || !n.optBoolean("edit", false)) continue;
            int cy = n.optInt("cy", -1);
            // 优先页面中下部的对话输入框，避开浏览器顶部地址栏
            if (cy >= 320) {
                return n;
            }
            if (fallback == null) fallback = n;
        }
        return fallback;
    }

    private static JSONObject findSendButtonNode(JSONArray nodes) {
        if (nodes == null) return null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || n.optBoolean("edit", false) || !n.optBoolean("click", false)) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            for (String hint : SEND_BUTTON_HINTS) {
                if (hint.equalsIgnoreCase(text) || hint.equalsIgnoreCase(desc)) {
                    return n;
                }
            }
        }
        return null;
    }

    private static boolean dispatchTextToBgInput(
            Context ctx, String relayPkg, JSONObject inputNode, String content, JSONArray nodes) {
        if (content == null || content.trim().isEmpty()) return false;
        try {
            JSONArray steps = new JSONArray();
            int cx = inputNode.optInt("cx", -1);
            int cy = inputNode.optInt("cy", -1);
            if (cx >= 0 && cy >= 0) {
                steps.put(new JSONObject().put("op", "tap_xy").put("x", cx).put("y", cy));
            }
            steps.put(new JSONObject().put("op", "set_text").put("text", content));
            JSONObject sendBtn = findSendButtonNode(nodes);
            if (sendBtn != null && sendBtn.optInt("cx", -1) >= 0 && sendBtn.optInt("cy", -1) >= 0) {
                steps.put(new JSONObject().put("op", "tap_xy")
                        .put("x", sendBtn.optInt("cx"))
                        .put("y", sendBtn.optInt("cy")));
            } else {
                steps.put(new JSONObject().put("op", "enter"));
            }

            JSONObject actArgs = new JSONObject();
            actArgs.put("packageName", relayPkg);
            actArgs.put("steps", steps);
            actArgs.put("includeScreenshot", false);
            JSONObject actRes = BgVirtualDisplayManager.executeMobileOp(ctx, "bg_act_batch", actArgs);
            return actRes != null && actRes.optBoolean("ok", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String pollForReplyDelta(
            Context ctx, String relayPkg, List<String> beforeLines, String sentText) {
        long[] waits = {1800L, 2200L, 2500L};
        String bestDelta = "";
        for (long w : waits) {
            try {
                Thread.sleep(w);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            try {
                JSONObject snap = BgVirtualDisplayManager.executeMobileOp(
                        ctx,
                        "bg_snapshot",
                        new JSONObject().put("packageName", relayPkg).put("includeScreenshot", false));
                if (snap == null || !snap.optBoolean("ok", false)) continue;
                List<String> afterLines = extractLinesFromBgResult(snap);
                String joined = joinLines(afterLines);
                if (isAuthOrGuardBlocked(snap, joined)) {
                    return "__NEEDS_HUMAN_LOGIN__";
                }
                String delta = extractIncrementalReply(beforeLines, afterLines, sentText);
                if (!delta.isEmpty()) {
                    bestDelta = delta;
                    if (RelayBeaconProtocol.parseLastMobileCall(delta) != null) {
                        return delta;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return bestDelta;
    }

    static List<String> extractLinesFromBgResult(JSONObject bgRes) {
        List<String> out = new ArrayList<>();
        if (bgRes == null) return out;
        JSONArray nodes = bgRes.optJSONArray("nodes");
        if (nodes != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n == null) continue;
                String t = n.optString("text", "").trim();
                String d = n.optString("desc", "").trim();
                if (!t.isEmpty() && seen.add(t)) out.add(t);
                if (!d.isEmpty() && !d.equals(t) && seen.add(d)) out.add(d);
            }
        }
        if (out.isEmpty()) {
            JSONArray digest = bgRes.optJSONArray("pageDigest");
            if (digest != null) {
                for (int i = 0; i < digest.length(); i++) {
                    String s = digest.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        }
        return out;
    }

    static String extractIncrementalReply(
            List<String> beforeLines, List<String> afterLines, String sentText) {
        if (afterLines == null || afterLines.isEmpty()) return "";
        Set<String> oldSet = new LinkedHashSet<>();
        if (beforeLines != null) {
            for (String b : beforeLines) {
                if (b != null && !b.trim().isEmpty()) oldSet.add(b.trim());
            }
        }
        String cleanSent = sentText != null ? sentText.trim() : "";
        StringBuilder sb = new StringBuilder();
        for (String a : afterLines) {
            if (a == null) continue;
            String t = a.trim();
            if (t.isEmpty() || oldSet.contains(t)) continue;
            if (!cleanSent.isEmpty() && t.equals(cleanSent)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString().trim();
    }

    private static String joinLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : lines) {
            if (s == null || s.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s.trim());
        }
        return sb.toString();
    }
}
