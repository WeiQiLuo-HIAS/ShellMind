package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import io.github.shellmind.HarnessV2Contracts.AccessMode;
import io.github.shellmind.HarnessV2Contracts.ApprovalDecision;
import io.github.shellmind.HarnessV2Contracts.InlineApprovalRequest;

/**
 * 手机端双档权限管理与内嵌单次审批 (Harness v2 - F2)。
 *
 * 权限档位：
 * 1. {@link HarnessV2Contracts.AccessMode#STANDARD}（默认标准档）：
 *    常规读写与对话工具直通；高危系统写操作（如修改系统设置、强停/卸载应用、删除文件、
 *    或可疑子 shell 包装命令）返回 {@link PolicyVerdict#NEEDS_INLINE_APPROVAL} 与
 *    {@link HarnessV2Contracts.InlineApprovalRequest}，由聊天气泡内嵌「允许本次 / 拒绝」卡片决策，
 *    绝不暗中死锁。
 * 2. {@link HarnessV2Contracts.AccessMode#FULL_ACCESS}（DSH 同款完全访问模式）：
 *    放行全部本地/Shell/跨应用/系统设置/应用控制操作，绝不硬锁或弹窗拦截，仅附带真实设备上下文
 *    （如 {@code mainScreenOn}）帮助模型判断当前屏幕状态。
 * 3. 隐私红线最高优：当机主明确要求“别传到网上”（{@code explicitLocalOnly == true}）时，
 *    无论当前处于 STANDARD 还是 FULL_ACCESS，任何可能联网/云端外发的动作一律返回
 *    {@link PolicyVerdict#BLOCKED_PRIVACY}。
 */
public final class AccessPolicyManager {

    public static final String PREFS_NAME = "shellmind_access_policy";
    public static final String KEY_ACCESS_MODE = "access_mode";
    public static final String KEY_MODE_UPDATED_AT_MS = "access_mode_updated_at_ms";

    /** 内嵌单次审批的默认有效窗口，从出示卡片时起算。 */
    public static final long DEFAULT_APPROVAL_TTL_MS = 3L * 60L * 1000L;

    public enum PolicyVerdict {
        ALLOWED,
        NEEDS_INLINE_APPROVAL,
        BLOCKED_PRIVACY
    }

    public static final class DecisionResult {
        public final PolicyVerdict verdict;
        public final HarnessV2Contracts.InlineApprovalRequest request;
        public final String reason;
        public final boolean mainScreenOn;
        public final String contextHint;

        public DecisionResult(
                PolicyVerdict verdict,
                HarnessV2Contracts.InlineApprovalRequest request,
                String reason
        ) {
            this(verdict, request, reason, false, "");
        }

        public DecisionResult(
                PolicyVerdict verdict,
                HarnessV2Contracts.InlineApprovalRequest request,
                String reason,
                boolean mainScreenOn,
                String contextHint
        ) {
            this.verdict = verdict == null ? PolicyVerdict.NEEDS_INLINE_APPROVAL : verdict;
            this.request = request;
            this.reason = safe(reason);
            this.mainScreenOn = mainScreenOn;
            this.contextHint = safe(contextHint);
        }

        public boolean isAllowed() {
            return verdict == PolicyVerdict.ALLOWED;
        }

        public boolean needsInlineApproval() {
            return verdict == PolicyVerdict.NEEDS_INLINE_APPROVAL;
        }

        public boolean isBlockedPrivacy() {
            return verdict == PolicyVerdict.BLOCKED_PRIVACY;
        }
    }

    // 只存于当前进程。卡片展示的预览可能折行或截短，不能充当执行凭据。
    private static final class ApprovalRecord {
        final long createdAtMs;
        final long createdElapsedMs = android.os.SystemClock.elapsedRealtime();
        final String tool;
        final String target;
        final boolean localOnly;
        final ExecutionGuard.ExecutionContext turn;
        ApprovalDecision decision;

        ApprovalRecord(InlineApprovalRequest request, String tool, String target, boolean localOnly) {
            this.createdAtMs = request.createdAtMs;
            this.tool = tool;
            this.target = target;
            this.localOnly = localOnly;
            this.turn = ExecutionGuard.getCurrentOrActiveTurn();
        }

        boolean expired(long nowMs, long elapsedMs) {
            return nowMs < createdAtMs || nowMs - createdAtMs >= DEFAULT_APPROVAL_TTL_MS
                    || elapsedMs < createdElapsedMs || elapsedMs - createdElapsedMs >= DEFAULT_APPROVAL_TTL_MS
                    || (turn != null && turn.isCancelled());
        }
    }

    private static final int MAX_PENDING = 128;
    private static final Map<String, ApprovalRecord> APPROVAL_STORE = new LinkedHashMap<>();
    private static final Object APPROVAL_LOCK = new Object();
    private static final Object MODE_LOCK = new Object();
    private static boolean modeWriteFailed;

    private AccessPolicyManager() {}

    public static AccessMode getAccessMode(Context ctx) {
        synchronized (MODE_LOCK) {
            if (ctx == null || modeWriteFailed) return AccessMode.STANDARD;
            try {
                SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                return prefs != null && AccessMode.FULL_ACCESS.wire.equals(prefs.getString(KEY_ACCESS_MODE, ""))
                        && prefs.getLong(KEY_MODE_UPDATED_AT_MS, 0L) > 0L
                        ? AccessMode.FULL_ACCESS : AccessMode.STANDARD;
            } catch (RuntimeException unavailable) {
                return AccessMode.STANDARD;
            }
        }
    }

    /** 仅供本机设置页的明确选择。不会申请系统权限，也不接受远程档位。 */
    public static void setAccessMode(Context ctx, AccessMode mode) {
        trySetAccessMode(ctx, mode);
    }

    /** 后台线程调用，只有私有配置真正写入才报告成功。切档使旧批准失效。 */
    public static boolean trySetAccessMode(Context ctx, AccessMode mode) {
        if (ctx == null) return false;
        synchronized (MODE_LOCK) {
            AccessMode target = mode == null ? AccessMode.STANDARD : mode;
            clearTransientApprovals();
            modeWriteFailed = true;
            try {
                SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                if (prefs == null) return false;
                boolean written = prefs.edit().putString(KEY_ACCESS_MODE, target.wire)
                        .putLong(KEY_MODE_UPDATED_AT_MS, System.currentTimeMillis()).commit();
                // Android 提交失败也可能已修改进程内副本。失败后只允许标准档。
                if (!written || !target.wire.equals(prefs.getString(KEY_ACCESS_MODE, ""))
                        || prefs.getLong(KEY_MODE_UPDATED_AT_MS, 0L) <= 0L) {
                    prefs.edit().putString(KEY_ACCESS_MODE, AccessMode.STANDARD.wire).commit();
                    return false;
                }
                modeWriteFailed = false;
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    public static boolean isFullAccessEnabled(Context ctx) {
        return getAccessMode(ctx) == AccessMode.FULL_ACCESS;
    }

    /** 执行端使用此入口，档位和主屏状态均取自本机，不能由工具参数指定。 */
    public static DecisionResult evaluateLocalAction(Context ctx, String toolName, String commandOrTarget,
                                                     boolean explicitLocalOnly) {
        ExecutionGuard.ExecutionContext turn = ExecutionGuard.getCurrentOrActiveTurn();
        return evaluateAction(getAccessMode(ctx), toolName, commandOrTarget,
                UnifiedScreenEngine.isMainScreenInteractive(ctx), explicitLocalOnly || (turn != null && turn.localOnly));
    }

    /** 策略计算本身既不执行命令，也不更改任何权限。 */
    public static DecisionResult evaluateAction(AccessMode mode, String toolName, String commandOrTarget,
                                                boolean mainScreenOn, boolean explicitLocalOnly) {
        String hint = buildDeviceContextHint(mainScreenOn);
        Risk risk = classify(toolName, commandOrTarget);
        if (explicitLocalOnly && risk.possibleOutbound) {
            return new DecisionResult(PolicyVerdict.BLOCKED_PRIVACY, null,
                    "已按仅本机处理的要求拦截可能外发或无法确认边界的操作。", mainScreenOn, hint);
        }
        if (mode == AccessMode.FULL_ACCESS || risk.actionKind == null) {
            return new DecisionResult(PolicyVerdict.ALLOWED, null,
                    (mode == AccessMode.FULL_ACCESS ? "应用内完全访问已放行。" : "标准模式已放行。") + hint,
                    mainScreenOn, hint);
        }

        String preview = buildCommandPreview(safe(toolName), commandOrTarget == null ? "" : commandOrTarget);
        InlineApprovalRequest request = new InlineApprovalRequest(
                "appr_" + UUID.randomUUID(), risk.actionKind, risk.title,
                "仅允许这一次操作，有效期三分钟。拒绝或过期后不会执行。",
                preview, System.currentTimeMillis());
        synchronized (APPROVAL_LOCK) {
            pruneLocked(System.currentTimeMillis());
            if (APPROVAL_STORE.size() >= MAX_PENDING) {
                APPROVAL_STORE.remove(APPROVAL_STORE.keySet().iterator().next());
            }
            APPROVAL_STORE.put(request.approvalId,
                    new ApprovalRecord(request, toolName, commandOrTarget, explicitLocalOnly));
        }
        return new DecisionResult(PolicyVerdict.NEEDS_INLINE_APPROVAL, request,
                "请在消息中选择「允许本次」或「拒绝」。", mainScreenOn, hint);
    }

    private static void pruneLocked(long nowMs) {
        long elapsed = android.os.SystemClock.elapsedRealtime();
        APPROVAL_STORE.values().removeIf(record -> record.expired(nowMs, elapsed));
    }

    /** 仅做失效清理，不能用外部时间创建、批准或延长审批。 */
    static void pruneExpiredApprovals(long nowMs) {
        synchronized (APPROVAL_LOCK) {
            pruneLocked(nowMs);
        }
    }

    public static boolean recordInlineDecision(String approvalId, ApprovalDecision decision) {
        synchronized (APPROVAL_LOCK) {
            pruneLocked(System.currentTimeMillis());
            ApprovalRecord record = APPROVAL_STORE.get(approvalId);
            if (record == null || decision == null || record.decision != null) return false;
            record.decision = decision;
            return true;
        }
    }

    /**
     * 兼容仅持有原始闭包的卡片。重新构造动作时必须使用核对完整命令的重载。
     */
    public static boolean consumeApprovedOnce(String approvalId) {
        synchronized (APPROVAL_LOCK) {
            ApprovalRecord record = APPROVAL_STORE.get(approvalId);
            return record != null && consumeApprovedOnce(approvalId, record.tool, record.target, record.localOnly);
        }
    }

    /** 模式、工具、命令和隐私边界不可被卡片预览或后续输入偷换。 */
    public static boolean consumeApprovedOnce(String approvalId, String toolName, String commandOrTarget,
                                              boolean explicitLocalOnly) {
        synchronized (APPROVAL_LOCK) {
            pruneLocked(System.currentTimeMillis());
            ApprovalRecord record = APPROVAL_STORE.get(approvalId);
            ExecutionGuard.ExecutionContext current = ExecutionGuard.getCurrentOrActiveTurn();
            if (record == null || record.decision != ApprovalDecision.ALLOW_ONCE
                    || !java.util.Objects.equals(toolName, record.tool)
                    || !java.util.Objects.equals(commandOrTarget, record.target)
                    || record.localOnly != (explicitLocalOnly || current != null && current.localOnly)
                    || record.turn != current || (current != null && current.isCancelled())) {
                return false;
            }
            APPROVAL_STORE.remove(approvalId);
            return true;
        }
    }

    public static ApprovalDecision getRecordedDecision(String approvalId) {
        synchronized (APPROVAL_LOCK) {
            pruneLocked(System.currentTimeMillis());
            ApprovalRecord record = APPROVAL_STORE.get(approvalId);
            return record == null ? null : record.decision;
        }
    }

    public static void clearTransientApprovals() {
        synchronized (APPROVAL_LOCK) {
            APPROVAL_STORE.clear();
        }
    }

    private enum Risk {
        LOCAL(false, null, ""),
        NETWORK(true, null, ""),
        SETTINGS(false, "system_settings_write", "确认修改系统设置"),
        APP(false, "app_lifecycle_control", "确认变更应用状态"),
        DESTRUCTIVE(false, "destructive_file_op", "确认删除或覆盖文件"),
        PRIVILEGED(false, "system_privilege_op", "确认更改系统或权限"),
        EXTERNAL_CONTROL(true, "external_control", "确认可能外发的应用或系统操作"),
        OPAQUE(true, "subshell_command", "确认无法完整识别的操作");

        final boolean possibleOutbound;
        final String actionKind;
        final String title;

        Risk(boolean possibleOutbound, String actionKind, String title) {
            this.possibleOutbound = possibleOutbound;
            this.actionKind = actionKind;
            this.title = title;
        }
    }

    // 仅把已知本地语义归为本地。新工具、动态解释器和不完整命令没有默认通行证。
    private static final Set<String> SHELL_TOOLS = names("shell local_shell run_shell shell_command execute_shell"
            + " exec_shell shell_exec local_status");
    private static final Set<String> LOCAL_TOOLS = names("local_chat chat_local local_ocr ocr_local"
            + " inspect_self_diagnostics inspect_ui_layout query_ui_tree get_device_info local_time"
            + " read_local_document read_local_file read_file write_file write_local_file list_files"
            + " local_read local_write file_read file_write local_search clipboard_read read_clipboard");
    private static final Set<String> NETWORK_TOOLS = names("web_search_and_digest fetch_return_catchup"
            + " delegate_to_desktop_session remote_delegate exo_remote read_share_link search_web web_search"
            + " fetch_url open_url http_request upload_file sync_clipboard clipboard_sync");
    private static final Set<String> SIMPLE_READS = names("ls pwd whoami id uname getprop cat head tail stat"
            + " wc cut grep egrep fgrep uniq tr basename dirname readlink realpath df du uptime free ps"
            + " true false echo printf md5sum sha1sum sha256sum");
    private static final Set<String> FILE_MUTATIONS = names("rm rmdir mv truncate dd shred unlink tee cp"
            + " mkfs wipe wipefs install");
    private static final Set<String> SYSTEM_MUTATIONS = names("reboot poweroff shutdown kill killall pkill"
            + " chmod chgrp chown setprop setenforce chcon restorecon mount umount stop start wm");
    private static final Set<String> APP_MUTATIONS = names("force-stop kill kill-all disable disable-user"
            + " disable-until-used enable suspend unsuspend uninstall clear reset-permissions grant revoke"
            + " hide unhide trim-caches reset-app-preferences set-enabled-setting");
    private static final Pattern EXTERNAL_REFERENCE = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]{0,30}://|(?:^|\\s)(?:www\\.|//|\\\\\\\\)|/dev/(?:tcp|udp)/"
                    + "|(?:intent|mailto|sms|tel|market|geo):|android\\.intent\\.action\\.(?:send|view)"
                    + "|(?:http|https|all|socks|ftp)_proxy\\s*=)");
    private static final Pattern SAFE_EXE = Pattern.compile("(?:(?:/system/(?:x?bin)|/bin|/usr/bin)/)?[a-z0-9_-]+");

    private static Set<String> names(String words) {
        return new HashSet<>(Arrays.asList(words.split(" ")));
    }

    public static boolean isPotentialOutboundAction(String toolName, String commandOrTarget) {
        return classify(toolName, commandOrTarget).possibleOutbound;
    }

    private static Risk classify(String toolName, String commandOrTarget) {
        String tool = safe(toolName).toLowerCase(Locale.ROOT).replace('-', '_');
        String raw = commandOrTarget == null ? "" : commandOrTarget;
        if (tool.isEmpty() || raw.length() > 32768 || raw.indexOf('\0') >= 0) return Risk.OPAQUE;
        if (SHELL_TOOLS.contains(tool)) {
            if ("local_status".equals(tool) && raw.trim().isEmpty()) return Risk.LOCAL;
            return inspectShell(raw);
        }
        if (NETWORK_TOOLS.contains(tool)) return Risk.NETWORK;
        if (EXTERNAL_REFERENCE.matcher(raw).find()) return Risk.OPAQUE;
        if (LOCAL_TOOLS.contains(tool)) return Risk.LOCAL;
        switch (tool) {
            case "settings_put": case "settings_write": case "system_settings":
            case "write_system_setting": case "system_settings_write":
                return hasNetworkSetting(raw) ? Risk.EXTERNAL_CONTROL : Risk.SETTINGS;
            case "force_stop": case "kill_app": case "uninstall": case "uninstall_app":
            case "pm_disable": case "clear_app_data":
                return Risk.APP;
            case "delete_file": case "remove_file": case "delete_directory":
                return Risk.DESTRUCTIVE;
            case "grant_permission": case "revoke_permission": case "appops": case "reboot":
                return Risk.PRIVILEGED;
            default:
                return Risk.OPAQUE;
        }
    }

    /**
     * 只解析不需要求值的简单命令。引号内的参数是字面量，连在一起的引号片段仍是一个词。
     * 逐段检查管道、逻辑连接及换行，任一段不透明就停止，不解码、不执行其中的内容。
     */
    private static Risk inspectShell(String raw) {
        List<String> argv = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        Risk combined = null;
        for (int i = 0; i <= raw.length(); i++) {
            char c = i == raw.length() ? '\n' : raw.charAt(i);
            if (quote != 0 && c == quote) {
                quote = 0;
                continue;
            }
            if (quote != '\'' && c == '\\') {
                if (++i >= raw.length()) return Risk.OPAQUE;
                char next = raw.charAt(i);
                if (next == '\n') continue;
                if (next == '\r') return Risk.OPAQUE;
                if (quote == '"' && "\\\"$`".indexOf(next) < 0) word.append('\\');
                word.append(next);
                inWord = true;
                continue;
            }
            if (quote != '\'' && (c == '$' || c == '`')) return Risk.OPAQUE;
            if (quote != 0) {
                word.append(c);
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                inWord = true;
                continue;
            }
            if (c == '#' && !inWord) {
                while (i < raw.length() && raw.charAt(i) != '\n') i++;
                c = '\n';
            }
            if ("<>(){}*?[".indexOf(c) >= 0) return Risk.OPAQUE;
            boolean boundary = "\n\r;&|".indexOf(c) >= 0;
            if (boundary || c == ' ' || c == '\t') {
                if (inWord) {
                    argv.add(word.toString());
                    inWord = false;
                    word.setLength(0);
                }
                if (boundary && !argv.isEmpty()) {
                    Risk part = inspectCommand(argv);
                    if (part.possibleOutbound) return part;
                    if (combined == null || combined == Risk.LOCAL) combined = part;
                    argv.clear();
                }
            } else {
                if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) return Risk.OPAQUE;
                word.append(c);
                inWord = true;
            }
        }
        return quote == 0 && combined != null ? combined : Risk.OPAQUE;
    }

    private static Risk inspectCommand(List<String> argv) {
        int index = 0;
        String program;
        for (;;) {
            if (index >= argv.size()) return Risk.OPAQUE;
            String path = argv.get(index++);
            if (!SAFE_EXE.matcher(path).matches()) return Risk.OPAQUE;
            program = path.substring(path.lastIndexOf('/') + 1);
            if (!"toybox".equals(program) && !"busybox".equals(program)
                    && !"command".equals(program) && !"env".equals(program)) break;
            if (index < argv.size() && "--".equals(argv.get(index))) index++;
        }
        if ("echo".equals(program) || "printf".equals(program)) return Risk.LOCAL;
        for (int i = index; i < argv.size(); i++) {
            if (EXTERNAL_REFERENCE.matcher(argv.get(i)).find()) return Risk.OPAQUE;
        }
        if (SIMPLE_READS.contains(program)) return Risk.LOCAL;
        if (FILE_MUTATIONS.contains(program)) return Risk.DESTRUCTIVE;
        if (SYSTEM_MUTATIONS.contains(program)) return Risk.PRIVILEGED;
        if ("cmd".equals(program) && index < argv.size()) {
            program = argv.get(index++);
            if ("package".equals(program)) program = "pm";
            else if ("activity".equals(program)) program = "am";
        }
        if ("settings".equals(program)) {
            if (index + 1 < argv.size() && "--user".equals(argv.get(index))) index += 2;
            if (index >= argv.size()) return Risk.OPAQUE;
            String verb = argv.get(index);
            if ("get".equals(verb) || "list".equals(verb)) return Risk.LOCAL;
            if ("put".equals(verb) || "delete".equals(verb) || "reset".equals(verb)) {
                return hasNetworkSetting(String.join(" ", argv)) ? Risk.EXTERNAL_CONTROL : Risk.SETTINGS;
            }
            return Risk.OPAQUE;
        }
        String verb = index < argv.size() ? argv.get(index) : "";
        if ("pm".equals(program) || "am".equals(program)) {
            if (APP_MUTATIONS.contains(verb)) return Risk.APP;
            if ("pm".equals(program) && ("list".equals(verb) || "path".equals(verb)
                    || "dump".equals(verb) || "get-app-links".equals(verb))) return Risk.LOCAL;
            // Intent、分享、广播和应用启动可能产生隐式外发。
            return Risk.EXTERNAL_CONTROL;
        }
        if ("appops".equals(program)) {
            return "get".equals(verb) || "query-op".equals(verb) ? Risk.LOCAL : Risk.PRIVILEGED;
        }
        return Risk.OPAQUE;
    }

    private static boolean hasNetworkSetting(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.contains("proxy") || lower.contains("dns") || lower.contains("wifi")
                || lower.contains("mobile_data") || lower.contains("airplane_mode")
                || lower.contains("network") || lower.contains("sync");
    }

    private static String buildCommandPreview(String toolName, String commandOrTarget) {
        // UI 可折叠，但机主必须能展开查看完整命令，特别是换行后的后续动作。
        if (commandOrTarget.isEmpty()) return toolName;
        return toolName + "\n" + commandOrTarget + "\n〔操作内容结束〕";
    }

    private static String buildDeviceContextHint(boolean mainScreenOn) {
        return mainScreenOn
                ? "当前设备主屏处于亮屏状态，请留意不要干扰机主前台操作。"
                : "当前设备主屏处于熄屏或待机状态。";
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
