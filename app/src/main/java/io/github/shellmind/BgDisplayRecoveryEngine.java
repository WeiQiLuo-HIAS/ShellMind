package io.github.shellmind;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Looper;
import android.provider.Settings;
import android.util.Base64;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 离机无电脑场景下的后台副屏 5 阶段诚实就绪探测与分阶段自恢复引擎 (Harness v2 - F2)。
 *
 * 设计不变量：
 * 1. 严禁假报就绪：必须依次通过 {@link Stage#SERVICE_ALIVE} -> {@link Stage#PERMISSION_GRANTED}
 *    -> {@link Stage#DISPLAY_ALLOCATED} -> {@link Stage#TARGET_APP_FOREGROUND}
 *    -> {@link Stage#FIRST_FRAME_VALID} 全部 5 个阶段，且 {@code displayId > 0} 并拿到真实非空非纯黑首帧，
 *    才能判定为就绪。
 * 2. 严禁强切主屏：任何探测失败、离线重试或异常恢复分支，都绝对不允许把目标应用强切到主屏（displayId == 0），
 *    {@link RecoveryOutcome#mainDisplayTouched} 恒为 {@code false}。
 * 3. 离机可诊断：无法在无电脑状态下自愈时，诚实返回需用户一键修复或保留完整本地失败诊断文本供机主查看。
 */
public final class BgDisplayRecoveryEngine {

    /**
     * 后台副屏严格 5 阶段就绪探测顺序。
     */
    public enum Stage {
        SERVICE_ALIVE(1, "service_alive", "守护服务存活"),
        PERMISSION_GRANTED(2, "permission_granted", "授权有效"),
        DISPLAY_ALLOCATED(3, "display_allocated", "真实虚拟屏已分配"),
        TARGET_APP_FOREGROUND(4, "target_app_foreground", "目标应用已在副屏前台"),
        FIRST_FRAME_VALID(5, "first_frame_valid", "首帧有效画面确认");

        public final int order;
        public final String wire;
        public final String label;

        Stage(int order, String wire, String label) {
            this.order = order;
            this.wire = wire;
            this.label = label;
        }
    }

    public enum RecoveryStatus {
        READY,
        RECOVERED,
        NEEDS_USER_ONE_TAP_FIX,
        FAILED_LOCAL_DIAGNOSTIC
    }

    /**
     * 单阶段独立探测证据，绝不合并或伪造就绪状态。
     */
    public static final class StageProbeResult {
        public final Stage stage;
        public final boolean passed;
        public final String errorCode;
        public final String reason;
        public final long timestampMs;
        public final int displayId;

        public StageProbeResult(
                Stage stage,
                boolean passed,
                String errorCode,
                String reason,
                long timestampMs,
                int displayId
        ) {
            this.stage = stage == null ? Stage.SERVICE_ALIVE : stage;
            this.passed = passed;
            this.errorCode = safe(errorCode);
            this.reason = safe(reason);
            this.timestampMs = timestampMs;
            this.displayId = displayId;
        }

        public static StageProbeResult pass(Stage stage, String reason, int displayId, long timestampMs) {
            return new StageProbeResult(stage, true, "", reason, timestampMs, displayId);
        }

        public static StageProbeResult fail(
                Stage stage,
                String errorCode,
                String reason,
                int displayId,
                long timestampMs
        ) {
            return new StageProbeResult(stage, false, errorCode, reason, timestampMs, displayId);
        }
    }

    /**
     * 离线自恢复结果与本地诊断快照。
     */
    public static final class RecoveryOutcome {
        public final RecoveryStatus status;
        public final boolean ready;
        public final String targetPackage;
        public final int displayId;
        public final Stage failedStage;
        public final List<StageProbeResult> stageResults;
        public final List<String> recoveryActionsAttempted;
        /** 架构不变量：绝不靠重试强切主屏，因此恒为 false。 */
        public final boolean mainDisplayTouched;
        public final String userActionHint;
        public final String failureSummary;
        public final long finishedAtMs;

        public RecoveryOutcome(
                RecoveryStatus status,
                String targetPackage,
                int displayId,
                Stage failedStage,
                List<StageProbeResult> stageResults,
                List<String> recoveryActionsAttempted,
                String userActionHint,
                String failureSummary,
                long finishedAtMs
        ) {
            this.targetPackage = safe(targetPackage);
            this.stageResults = stageResults == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(stageResults));
            this.recoveryActionsAttempted = recoveryActionsAttempted == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(recoveryActionsAttempted));
            boolean allPassed = isAllStagesPassed(this.stageResults);
            boolean readyStatus = status == RecoveryStatus.READY || status == RecoveryStatus.RECOVERED;
            this.ready = readyStatus && allPassed && failedStage == null && displayId > 0
                    && displayId == extractPassedDisplayId(this.stageResults) && validPackage(this.targetPackage);
            this.status = status == null || readyStatus && !this.ready ? RecoveryStatus.FAILED_LOCAL_DIAGNOSTIC : status;
            this.displayId = this.ready ? displayId : -1;
            this.failedStage = this.ready ? null : (failedStage != null ? failedStage : findFirstFailedStage(this.stageResults));
            this.mainDisplayTouched = false;
            this.userActionHint = safe(userActionHint);
            this.failureSummary = safe(failureSummary);
            this.finishedAtMs = finishedAtMs;
        }

        public boolean isReady() {
            return ready;
        }

        public boolean needsUserOneTapFix() {
            return status == RecoveryStatus.NEEDS_USER_ONE_TAP_FIX;
        }
    }

    /**
     * 解耦底层真实实现（BgVirtualDisplayManager / ShizukuCompatHub / UnifiedScreenEngine）的探测与恢复适配器。
     * 注意：接口严格不包含任何切主屏能力，从类型边界杜绝强切主屏。
     */
    public interface ProbeAdapter {
        boolean isDaemonServiceAlive();

        boolean isPermissionGranted();

        /**
         * 返回已分配的真实虚拟副屏 ID；仅 {@code > 0} 视为有效虚拟屏（{@code 0} 为主屏，{@code <= 0} 视为未分配）。
         */
        int getAllocatedVirtualDisplayId();

        boolean isTargetAppForegroundOnDisplay(int displayId, String targetPackage);

        /**
         * 校验该虚拟屏首帧是否为非空、非纯黑的有效渲染画面。
         */
        boolean isFirstFrameValid(int displayId);

        /** 必须在每次取帧之后读取，说明本次样本是否仍可能来自静态缓存。 */
        default boolean isFrameFreshnessUnknown() { return false; }

        default boolean tryReconnectDaemonService() {
            return false;
        }

        default boolean tryRefreshPermissionBinding() {
            return false;
        }

        default int tryRecreateVirtualDisplay() {
            return -1;
        }

        default boolean tryLaunchTargetOnVirtualDisplay(int displayId, String targetPackage) {
            return false;
        }

        default boolean tryWarmupFirstFrame(int displayId, String targetPackage) {
            return false;
        }

        /**
         * 可随时出现的回避条件，在每个阶段及恢复动作之前复查。
         * 只返回枚举值，禁止让设备原始文本进入诊断。
         */
        default BlockReason blockReason(Stage stage, int displayId, String targetPackage) {
            return null;
        }

        /** 守护条件与只读探测分离。例如，已运行的应用可读，不代表可另行启动。 */
        default BlockReason avoidRecovery(Stage stage, int displayId, String targetPackage) {
            return null;
        }

        default boolean wirelessDebuggingOff() {
            return false;
        }

        default void pauseBeforeRecheck(long millis) throws InterruptedException {
            Thread.sleep(millis);
        }

        // 兼容旧适配器。原始诊断可能带包名、网址、令牌及设备标识，不能直接记录。
        default String getDiagnosticMetadata() {
            return "";
        }
    }

    public enum BlockReason {
        PRIVACY_SHIELD, SENSITIVE_SCREEN, TARGET_SUSPENDED, TARGET_UNAVAILABLE,
        MAIN_DISPLAY_BUSY, DISPLAY_BUSY, BACKGROUND_RESTRICTED, LOCAL_ONLY,
        WRONG_THREAD, RECOVERY_BUSY, CANCELLED
    }

    private enum Failure {
        ADAPTER_NULL("未接入副屏探测器。"),
        SERVICE_DEAD("本机守护服务未运行。"),
        WIRELESS_DEBUG_OFF("本机守护服务未运行，无线调试当前已关闭。"),
        PERMISSION_DENIED("当前没有有效的本机授权。"),
        DISPLAY_NOT_ALLOCATED("尚未分配真实副屏。"),
        MAIN_DISPLAY_REJECTED("检测到主屏编号，已停止副屏操作。"),
        DISPLAY_CHANGED("探测期间副屏已变更，本次结果无效。"),
        TARGET_PACKAGE_EMPTY("没有指定目标应用。"),
        TARGET_PACKAGE_INVALID("目标应用标识无效。"),
        TARGET_NOT_FOREGROUND("尚未确认目标应用在该副屏前台。"),
        FIRST_FRAME_INVALID("未取得有效画面，或画面为空白、纯黑。"),
        FRAME_FRESHNESS_UNCONFIRMED("画面可能来自静态缓存，服务未提供帧时间，无法确认新首帧。"),
        PRIVACY_SHIELD("隐私保护已开启，已暂停探测。"),
        SENSITIVE_SCREEN("目标或页面受保护，已暂停读取。"),
        TARGET_SUSPENDED("系统已暂停目标应用。"),
        TARGET_UNAVAILABLE("无法确认目标应用可用。"),
        MAIN_DISPLAY_BUSY("目标应用正在主屏使用，已避让。"),
        DISPLAY_BUSY("副屏正在显示其他应用，已避让。"),
        BACKGROUND_RESTRICTED("系统限制了当前应用的后台活动。"),
        LOCAL_ONLY("仅本机处理时不自动启动其他应用。"),
        WRONG_THREAD("请在后台线程执行副屏恢复。"),
        RECOVERY_BUSY("另一次副屏恢复仍在进行。"),
        CANCELLED("本次操作已停止。"),
        SECURITY_EXCEPTION("系统拒绝访问，请检查现有授权。"),
        DEAD_OBJECT("服务连接已失效。"),
        SURFACE_INVALID("副屏画面通道已失效。"),
        PROBE_ERROR("无法完成本次探测。"),
        RECOVERY_ERROR("恢复动作未能完成。"),
        SKIPPED_PREVIOUS_STAGE_FAILED("前置阶段未通过，本阶段未执行。");

        final String description;
        Failure(String description) { this.description = description; }
    }

    private static final int MAX_ATTEMPTS = 2;
    private static final int MAX_FRAME_ATTEMPTS = 3;
    private static final long BASE_RECHECK_MS = 120L;
    private static final Pattern PACKAGE_NAME =
            Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final AtomicBoolean DEVICE_RECOVERY = new AtomicBoolean();

    private BgDisplayRecoveryEngine() {}

    private static boolean validPackage(String pkg) {
        return pkg != null && pkg.length() <= 255 && PACKAGE_NAME.matcher(pkg).matches();
    }

    /** 每个阶段只读探测，任一前提失败就停止。未探测的阶段明确标为跳过。 */
    public static List<StageProbeResult> probeReadiness(ProbeAdapter adapter, String targetPackage) {
        return probeReadiness(adapter, targetPackage, -1);
    }

    private static List<StageProbeResult> probeReadiness(ProbeAdapter adapter, String targetPackage, int expectedId) {
        List<StageProbeResult> results = new ArrayList<>(Stage.values().length);
        String pkg = safe(targetPackage);
        int id = -1;
        for (Stage stage : Stage.values()) {
            try {
                if (adapter == null) return failed(results, stage, Failure.ADAPTER_NULL, id);
                Failure block = guard(adapter, stage, id, pkg);
                if (block != null) return failed(results, stage, block, id);
                switch (stage) {
                    case SERVICE_ALIVE:
                        if (!adapter.isDaemonServiceAlive()) {
                            return failed(results, stage, adapter.wirelessDebuggingOff()
                                    ? Failure.WIRELESS_DEBUG_OFF : Failure.SERVICE_DEAD, id);
                        }
                        break;
                    case PERMISSION_GRANTED:
                        if (!adapter.isPermissionGranted()) return failed(results, stage, Failure.PERMISSION_DENIED, id);
                        break;
                    case DISPLAY_ALLOCATED:
                        id = adapter.getAllocatedVirtualDisplayId();
                        if (id <= 0) return failed(results, stage, id == 0
                                ? Failure.MAIN_DISPLAY_REJECTED : Failure.DISPLAY_NOT_ALLOCATED, id);
                        if (expectedId > 0 && id != expectedId) {
                            return failed(results, stage, Failure.DISPLAY_CHANGED, id);
                        }
                        break;
                    case TARGET_APP_FOREGROUND:
                        if (!validPackage(pkg)) return failed(results, stage, pkg.isEmpty()
                                ? Failure.TARGET_PACKAGE_EMPTY : Failure.TARGET_PACKAGE_INVALID, id);
                        if (!adapter.isTargetAppForegroundOnDisplay(id, pkg)) {
                            return failed(results, stage, Failure.TARGET_NOT_FOREGROUND, id);
                        }
                        break;
                    case FIRST_FRAME_VALID:
                        if (adapter.getAllocatedVirtualDisplayId() != id) {
                            return failed(results, Stage.DISPLAY_ALLOCATED, Failure.DISPLAY_CHANGED, id);
                        }
                        // 有内容与有新画面是两项证据。先取样，再核对同一次样本，禁止短路跳过后者。
                        boolean validFrame = adapter.isFirstFrameValid(id);
                        boolean freshnessUnknown = adapter.isFrameFreshnessUnknown();
                        if (!validFrame || freshnessUnknown) {
                            return failed(results, stage, freshnessUnknown
                                    ? Failure.FRAME_FRESHNESS_UNCONFIRMED : Failure.FIRST_FRAME_INVALID, id);
                        }
                        // 截帧可能等待 Binder。若期间撤权、换屏或换应用，刚才的画面不能作为当前证据。
                        Failure after = guard(adapter, stage, id, pkg);
                        if (after != null) return failed(results, stage, after, id);
                        if (!adapter.isDaemonServiceAlive()) return failed(results, Stage.SERVICE_ALIVE, Failure.SERVICE_DEAD, -1);
                        if (!adapter.isPermissionGranted()) return failed(results, Stage.PERMISSION_GRANTED, Failure.PERMISSION_DENIED, -1);
                        if (adapter.getAllocatedVirtualDisplayId() != id) {
                            return failed(results, Stage.DISPLAY_ALLOCATED, Failure.DISPLAY_CHANGED, id);
                        }
                        if (!adapter.isTargetAppForegroundOnDisplay(id, pkg)) {
                            return failed(results, Stage.TARGET_APP_FOREGROUND, Failure.TARGET_NOT_FOREGROUND, id);
                        }
                        break;
                }
                String evidence = stage == Stage.FIRST_FRAME_VALID && adapter instanceof DeviceProbe
                        ? "已观察到同一副屏目标的有效画面变化，服务未提供原始帧时间。"
                        : stage.label + "已核验。";
                results.add(StageProbeResult.pass(stage, evidence, id, System.currentTimeMillis()));
            } catch (Exception e) {
                return failed(results, stage, exceptionCode(e, Failure.PROBE_ERROR), id);
            }
        }
        return Collections.unmodifiableList(results);
    }

    private static Failure guard(ProbeAdapter adapter, Stage stage, int id, String pkg) {
        if (Thread.currentThread().isInterrupted()) return Failure.CANCELLED;
        BlockReason reason = adapter.blockReason(stage, id, pkg);
        return reason == null ? null : Failure.valueOf(reason.name());
    }

    private static List<StageProbeResult> failed(List<StageProbeResult> previous, Stage stage, Failure code, int id) {
        List<StageProbeResult> result = new ArrayList<>(previous.subList(0, stage.order - 1));
        long now = System.currentTimeMillis();
        result.add(StageProbeResult.fail(stage, code.name(), code.description, id, now));
        for (Stage next : Stage.values()) {
            if (next.order > stage.order) {
                Failure skipped = Failure.SKIPPED_PREVIOUS_STAGE_FAILED;
                result.add(StageProbeResult.fail(next, skipped.name(), skipped.description, -1, now));
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static Failure exceptionCode(Exception error, Failure fallback) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 6; depth++, cause = cause.getCause()) {
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return Failure.CANCELLED;
            }
            if (cause instanceof SecurityException) return Failure.SECURITY_EXCEPTION;
            if (cause instanceof android.os.DeadObjectException) return Failure.DEAD_OBJECT;
            String message = cause.getMessage();
            if (cause instanceof android.view.Surface.OutOfResourcesException
                    || (message != null && message.toLowerCase(Locale.ROOT).contains("surface"))) {
                return Failure.SURFACE_INVALID;
            }
        }
        return fallback;
    }

    /**
     * 每轮只修复第一个阻塞项。即使修复方法报告成功，也必须从第一阶段重读真实状态。
     * 每次重试都占用原阶段的限额，前序阶段反复失效也不会无限循环。
     */
    public static RecoveryOutcome attemptOfflineRecovery(ProbeAdapter adapter, String targetPackage) {
        String pkg = safe(targetPackage);
        List<String> actions = new ArrayList<>();
        int[] attempts = new int[Stage.values().length];
        List<StageProbeResult> results = probeReadiness(adapter, pkg);
        int launchedDisplay = -1;
        while (true) {
            Stage stage = findFirstFailedStage(results);
            if (stage == null) {
                return new RecoveryOutcome(actions.isEmpty() ? RecoveryStatus.READY : RecoveryStatus.RECOVERED,
                        pkg, extractPassedDisplayId(results), null, results, actions, "", "", System.currentTimeMillis());
            }
            Failure cause = failureOf(results.get(stage.order - 1));
            int limit = stage == Stage.FIRST_FRAME_VALID ? MAX_FRAME_ATTEMPTS : MAX_ATTEMPTS;
            if (adapter == null || !validPackage(pkg) || !canRetry(cause)
                    || attempts[stage.ordinal()] >= limit) break;
            int attempt = attempts[stage.ordinal()]++;
            int id = extractPassedDisplayId(results);
            int expectedDisplay = id;
            try {
                Failure blocked = guard(adapter, stage, id, pkg);
                if (blocked == null && !(stage == Stage.TARGET_APP_FOREGROUND && launchedDisplay == id)) {
                    BlockReason avoid = adapter.avoidRecovery(stage, id, pkg);
                    if (avoid != null) blocked = Failure.valueOf(avoid.name());
                }
                if (blocked != null) {
                    results = failed(results, stage, blocked, id);
                    break;
                }
                // 只在原副屏上继续，检查和操作之间换屏时绝不沿用旧编号。
                if (stage.order >= Stage.TARGET_APP_FOREGROUND.order
                        && (id <= 0 || adapter.getAllocatedVirtualDisplayId() != id)) {
                    results = failed(results, Stage.DISPLAY_ALLOCATED, Failure.DISPLAY_CHANGED, id);
                    break;
                }
                switch (stage) {
                    case SERVICE_ALIVE:
                        actions.add("reconnect_daemon_service");
                        adapter.tryReconnectDaemonService();
                        break;
                    case PERMISSION_GRANTED:
                        actions.add("refresh_permission_binding");
                        adapter.tryRefreshPermissionBinding();
                        break;
                    case DISPLAY_ALLOCATED:
                        actions.add("recreate_virtual_display");
                        expectedDisplay = adapter.tryRecreateVirtualDisplay();
                        if (expectedDisplay == 0) {
                            results = failed(results, stage, Failure.MAIN_DISPLAY_REJECTED, 0);
                            return unsuccessful(pkg, results, actions);
                        }
                        break;
                    case TARGET_APP_FOREGROUND:
                        // 启动请求已被接受但系统尚未切换时，只等待复查，不重复启动。
                        if (launchedDisplay != id) {
                            actions.add("launch_target_on_virtual_display");
                            if (adapter.tryLaunchTargetOnVirtualDisplay(id, pkg)) launchedDisplay = id;
                        }
                        break;
                    case FIRST_FRAME_VALID:
                        actions.add("warmup_first_frame");
                        adapter.tryWarmupFirstFrame(id, pkg);
                        break;
                }
                adapter.pauseBeforeRecheck(BASE_RECHECK_MS << attempt);
            } catch (Exception e) {
                results = failed(results, stage, exceptionCode(e, Failure.RECOVERY_ERROR), id);
                break;
            }
            results = probeReadiness(adapter, pkg, expectedDisplay);
        }
        return unsuccessful(pkg, results, actions);
    }

    private static boolean canRetry(Failure failure) {
        switch (failure) {
            case SERVICE_DEAD: case WIRELESS_DEBUG_OFF: case PERMISSION_DENIED:
            case DISPLAY_NOT_ALLOCATED: case TARGET_NOT_FOREGROUND: case FIRST_FRAME_INVALID:
            case FRAME_FRESHNESS_UNCONFIRMED:
                return true;
            default:
                return false;
        }
    }

    private static RecoveryOutcome unsuccessful(String pkg, List<StageProbeResult> results, List<String> actions) {
        Stage stage = findFirstFailedStage(results);
        Failure code = failureOf(results.get(stage.order - 1));
        boolean manual = code == Failure.SERVICE_DEAD || code == Failure.WIRELESS_DEBUG_OFF
                || code == Failure.PERMISSION_DENIED || code == Failure.SECURITY_EXCEPTION || code == Failure.DEAD_OBJECT;
        return new RecoveryOutcome(manual ? RecoveryStatus.NEEDS_USER_ONE_TAP_FIX : RecoveryStatus.FAILED_LOCAL_DIAGNOSTIC,
                pkg, -1, stage, results, actions, hint(code), code.description, System.currentTimeMillis());
    }

    private static String hint(Failure code) {
        switch (code) {
            case SERVICE_DEAD: case WIRELESS_DEBUG_OFF: case DEAD_OBJECT:
                return "请在本机检查守护服务，按需选择「一键修复后台小屏」。";
            case SECURITY_EXCEPTION: case PERMISSION_DENIED:
                return "请在本机核对授权后重试。没有自动申请或更改系统权限。";
            case FRAME_FRESHNESS_UNCONFIRMED:
                return "还没有观察到新的副屏画面，请等页面自然更新后再检查。";
            case FIRST_FRAME_INVALID: case SURFACE_INVALID:
                return "请稍后重试副屏画面检查。当前不能确认页面已就绪。";
            case DISPLAY_NOT_ALLOCATED: case DISPLAY_CHANGED:
                return "请在本机重新检查副屏分配。";
            case TARGET_NOT_FOREGROUND:
                return "请检查目标应用是否支持副屏以及系统后台限制。";
            default:
                return code.description;
        }
    }

    /** 严格要求五个按顺序取得的证据，最后三项必须属于同一个正数副屏编号。 */
    public static boolean isAllStagesPassed(List<StageProbeResult> results) {
        return findFirstFailedStage(results) == null;
    }

    public static Stage findFirstFailedStage(List<StageProbeResult> results) {
        int displayId = -1;
        for (Stage stage : Stage.values()) {
            if (results == null || results.size() < stage.order) return stage;
            StageProbeResult item = results.get(stage.order - 1);
            if (item == null || item.stage != stage || !item.passed || !item.errorCode.isEmpty()) return stage;
            if (stage == Stage.DISPLAY_ALLOCATED) displayId = item.displayId;
            if (stage.order >= Stage.DISPLAY_ALLOCATED.order && (displayId <= 0 || item.displayId != displayId)) {
                return stage;
            }
        }
        return results.size() == Stage.values().length ? null : Stage.FIRST_FRAME_VALID;
    }

    private static int extractPassedDisplayId(List<StageProbeResult> results) {
        if (results == null || results.size() < Stage.DISPLAY_ALLOCATED.order) return -1;
        StageProbeResult result = results.get(Stage.DISPLAY_ALLOCATED.order - 1);
        return result != null && result.stage == Stage.DISPLAY_ALLOCATED && result.passed && result.displayId > 0
                ? result.displayId : -1;
    }

    private static Failure failureOf(StageProbeResult item) {
        try {
            return Failure.valueOf(item.errorCode);
        } catch (IllegalArgumentException unknown) {
            return Failure.PROBE_ERROR;
        }
    }

    /** 调用方只能在后台工作线程使用此适配器。它没有申请授权、修改设置或主屏回退入口。 */
    public static ProbeAdapter forDevice(Context ctx) {
        return forDevice(ctx, false, false);
    }

    /**
     * 按需静默自动恢复适配器：在非隐身、非锁屏且已备好前置授权与密钥时，
     * 允许 {@link Stage#SERVICE_ALIVE} 经由 {@link SelfAdbReviver#ensureHubReadyOnDemand(Context, boolean)}
     * 执行单飞、原值守恒、可瞬时取消的按需恢复；仍严禁强切主屏。
     */
    public static ProbeAdapter forDevice(Context ctx, boolean allowOnDemandAutoResume, boolean userExplicitRetry) {
        if (ctx == null) return null;
        Context app = ctx.getApplicationContext();
        return new DeviceProbe(app == null ? ctx : app, allowOnDemandAutoResume, userExplicitRetry);
    }

    /** 真实宿主入口。避免不同请求并发修改唯一副屏。只保留最近八条脱敏失败记录。 */
    public static RecoveryOutcome recoverOnDevice(Context ctx, String targetPackage) {
        return recoverOnDevice(ctx, targetPackage, false, false);
    }

    public static RecoveryOutcome recoverOnDevice(
            Context ctx, String targetPackage, boolean allowOnDemandAutoResume, boolean userExplicitRetry) {
        if (ctx == null) return attemptOfflineRecovery(null, targetPackage);
        if (onMainThread()) return unavailable(targetPackage, Failure.WRONG_THREAD);
        if (!DEVICE_RECOVERY.compareAndSet(false, true)) return unavailable(targetPackage, Failure.RECOVERY_BUSY);
        try {
            RecoveryOutcome result = attemptOfflineRecovery(
                    forDevice(ctx, allowOnDemandAutoResume, userExplicitRetry), targetPackage);
            if (!result.ready) saveLocalFailure(ctx, result);
            return result;
        } finally {
            DEVICE_RECOVERY.set(false);
        }
    }

    private static boolean onMainThread() {
        Looper main = Looper.getMainLooper();
        return main != null && main == Looper.myLooper();
    }

    private static RecoveryOutcome unavailable(String pkg, Failure failure) {
        return unsuccessful(pkg, failed(Collections.emptyList(), Stage.SERVICE_ALIVE, failure, -1),
                Collections.emptyList());
    }

    private static final class DeviceProbe implements ProbeAdapter {
        private final Context app;
        private final boolean allowOnDemandAutoResume;
        private final boolean userExplicitRetry;
        private final ExecutionGuard.ExecutionContext turn;
        private final FrameEvidence frameEvidence = new FrameEvidence();
        private String foregroundPkg = "";
        private int foregroundDisplay = -1;

        DeviceProbe(Context app, boolean allowOnDemandAutoResume, boolean userExplicitRetry) {
            this.app = app;
            this.allowOnDemandAutoResume = allowOnDemandAutoResume;
            this.userExplicitRetry = userExplicitRetry;
            this.turn = ExecutionGuard.getCurrentOrActiveTurn();
        }

        @Override public BlockReason blockReason(Stage stage, int id, String pkg) {
            if (onMainThread()) return BlockReason.WRONG_THREAD;
            if ((turn != null && turn.isCancelled()) || ExecutionGuard.isAwaitingResumeAfterTakeover()) {
                return BlockReason.CANCELLED;
            }
            if (AutoStealthGuard.isTrueStealthActive(app) || AutoStealthGuard.isAutoStealthCurrentlyActive()) {
                return BlockReason.PRIVACY_SHIELD;
            }
            if (stage == Stage.SERVICE_ALIVE && validPackage(pkg)) {
                if (UnifiedScreenEngine.isSensitiveForOcr(app, null, pkg, Collections.emptyList())) {
                    return BlockReason.SENSITIVE_SCREEN;
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    ActivityManager manager = app.getSystemService(ActivityManager.class);
                    if (manager != null && manager.isBackgroundRestricted()) return BlockReason.BACKGROUND_RESTRICTED;
                    try {
                        if (app.getPackageManager().isPackageSuspended(pkg)) return BlockReason.TARGET_SUSPENDED;
                    } catch (PackageManager.NameNotFoundException hidden) {
                        return BlockReason.TARGET_UNAVAILABLE;
                    }
                }
            }
            if (stage == Stage.FIRST_FRAME_VALID && id > 0) {
                ShellMindAccessibilityService svc = ShellMindAccessibilityService.getActiveInstance();
                if (svc != null && !"normal".equals(svc.evaluateGuardAcrossDisplay(id)[0])) {
                    return BlockReason.SENSITIVE_SCREEN;
                }
            }
            return null;
        }

        @Override public boolean isDaemonServiceAlive() {
            return PrivilegeExecutor.isShizukuRunning();
        }

        @Override public boolean wirelessDebuggingOff() {
            return Build.VERSION.SDK_INT >= 30
                    && Settings.Global.getInt(app.getContentResolver(), "adb_wifi_enabled", -1) == 0;
        }

        @Override public boolean isPermissionGranted() {
            return PrivilegeExecutor.isShizukuGranted();
        }

        @Override public boolean tryReconnectDaemonService() {
            if (!isDaemonServiceAlive()) {
                if (!allowOnDemandAutoResume) {
                    return false;
                }
                if (AutoStealthGuard.isAnyStealthActive(app)) {
                    return false;
                }
                SelfAdbReviver.ReviveResult rev =
                        SelfAdbReviver.ensureHubReadyOnDemand(app, userExplicitRetry);
                if (rev == null || !rev.hubAlive) {
                    return false;
                }
            }
            if (!isPermissionGranted()) return false;
            PrivilegeExecutor.ensureUserServiceAsync();
            return BgVirtualDisplayManager.awaitShizukuServiceReady(app, 1800L);
        }

        @Override public boolean tryRefreshPermissionBinding() {
            return tryReconnectDaemonService();
        }

        @Override public int getAllocatedVirtualDisplayId() {
            int id = PrivilegeExecutor.getActiveBgDisplayId();
            if (id <= 0) return id;
            DisplayManager dm = app.getSystemService(DisplayManager.class);
            Display display = dm == null ? null : dm.getDisplay(id);
            return display != null && display.isValid() && display.getDisplayId() == id ? id : -1;
        }

        @Override public int tryRecreateVirtualDisplay() {
            if (isPermissionGranted() && PrivilegeExecutor.getActiveBgDisplayId() < 0) {
                return PrivilegeExecutor.ensureBgDisplay(720, 1600, 320);
            }
            return getAllocatedVirtualDisplayId();
        }

        @Override public boolean isTargetAppForegroundOnDisplay(int id, String pkg) {
            foregroundDisplay = -1;
            foregroundPkg = "";
            if (id <= 0 || !validPackage(pkg) || getAllocatedVirtualDisplayId() != id) return false;
            String top = focusedWindowPackage(id);
            if (top.isEmpty()) top = readDisplayState(activityReport(), id).foreground;
            if (!pkg.equals(top)) {
                frameEvidence.clear();
                return false;
            }
            foregroundPkg = pkg;
            foregroundDisplay = id;
            return true;
        }

        private String focusedWindowPackage(int id) {
            ShellMindAccessibilityService svc = ShellMindAccessibilityService.getActiveInstance();
            if (id <= 0 || svc == null || Build.VERSION.SDK_INT < 30) return "";
            for (AccessibilityWindowInfo window : svc.getWindowsForDisplay(id)) {
                if (window == null || window.getDisplayId() != id
                        || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                        || !window.isFocused()) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && root.getPackageName() != null) return root.getPackageName().toString();
            }
            return "";
        }

        private String activityReport() {
            if (!isPermissionGranted()) return "";
            // 固定只读查询，没有拼接任何外部输入，原始报告仅在当前方法链使用。
            return PrivilegeExecutor.execute(PrivilegeExecutor.Mode.SHIZUKU, "dumpsys activity activities");
        }

        @Override public BlockReason avoidRecovery(Stage stage, int id, String pkg) {
            if (stage != Stage.TARGET_APP_FOREGROUND) return null;
            if (turn != null && turn.localOnly) return BlockReason.LOCAL_ONLY;
            if (id <= 0 || getAllocatedVirtualDisplayId() != id) return BlockReason.DISPLAY_BUSY;
            String report = activityReport();
            DisplayState main = readDisplayState(report, Display.DEFAULT_DISPLAY);
            if (!main.found || main.foreground.isEmpty() || pkg.equals(main.foreground)) {
                return BlockReason.MAIN_DISPLAY_BUSY;
            }
            DisplayState other = readDisplayState(report, id);
            if (!other.found || other.occupied) return BlockReason.DISPLAY_BUSY;
            return null;
        }

        @Override public boolean tryLaunchTargetOnVirtualDisplay(int id, String pkg) {
            if (Build.VERSION.SDK_INT < 29 || id <= 0 || !validPackage(pkg) || pkg.equals(app.getPackageName())
                    || (turn != null && turn.localOnly) || !isPermissionGranted()) return false;
            PackageManager pm = app.getPackageManager();
            ActivityManager am = app.getSystemService(ActivityManager.class);
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)
                    || am == null || launch == null || launch.getComponent() == null
                    || !pkg.equals(launch.getComponent().getPackageName())) return false;
            ActivityInfo info = launch.resolveActivityInfo(pm, 0);
            // 不迁移单实例任务，不覆盖其他副屏应用，不启动无法明确绑定副屏的目标。
            if (info == null || !info.enabled || !info.exported || info.launchMode != ActivityInfo.LAUNCH_MULTIPLE) {
                return false;
            }
            launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            if (!am.isActivityStartAllowedOnDisplay(app, id, launch)) return false;
            String report = activityReport();
            if (!mayLaunchOnVacantDisplay(report, id, pkg) || !focusedWindowPackage(id).isEmpty()) return false;
            ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(id);
            if (options.getLaunchDisplayId() != id || getAllocatedVirtualDisplayId() != id
                    || guard(this, Stage.TARGET_APP_FOREGROUND, id, pkg) != null) return false;
            app.startActivity(launch, options.toBundle());
            return true;
        }

        @Override public boolean tryWarmupFirstFrame(int id, String pkg) {
            if (id <= 0 || foregroundDisplay != id || !foregroundPkg.equals(pkg)) return false;
            // 只清理本地识别缓存并等待下一次自然渲染，绝不发送点按、唤醒或按键。
            UnifiedScreenEngine.invalidateOcrCache(id);
            return true;
        }

        @Override public boolean isFirstFrameValid(int id) {
            if (id <= 0 || id != foregroundDisplay || foregroundPkg.isEmpty()
                    || getAllocatedVirtualDisplayId() != id
                    || guard(this, Stage.FIRST_FRAME_VALID, id, foregroundPkg) != null) {
                frameEvidence.clear();
                return false;
            }
            String frame = PrivilegeExecutor.captureBgDisplayJpegBase64(320, 72);
            return decodeAndCheckFrame(frame, frameEvidence, id, foregroundPkg) && getAllocatedVirtualDisplayId() == id;
        }

        @Override public boolean isFrameFreshnessUnknown() {
            return frameEvidence.isFreshnessUnknown();
        }
    }

    // 消除 Display #1 与 Display #10 的前缀混淆。无对应分区时绝不借用主屏、历史记录或首个应用。
    private static final Pattern DISPLAY_HEADER = Pattern.compile(
            "(?i)^(?:Display\\s+#|DisplayContent\\{[^}]*?\\bdisplayId=)([0-9]+)\\b");
    private static final Pattern RESUMED = Pattern.compile(
            "(?i)\\b(?:topResumedActivity|mResumedActivity|ResumedActivity)\\s*[:=]\\s*.*?\\bu[0-9]+\\s+([A-Za-z0-9_.]+)/");

    static final class DisplayState {
        boolean found;
        boolean occupied;
        String foreground = "";
    }

    static DisplayState readDisplayState(String report, int id) {
        DisplayState state = new DisplayState();
        if (id < 0 || report == null || report.isEmpty()) return state;
        String expected = Integer.toString(id);
        boolean inside = false;
        for (String line : report.split("\\r?\\n")) {
            String trimmed = line.trim();
            Matcher header = DISPLAY_HEADER.matcher(trimmed);
            if (header.find()) {
                inside = expected.equals(header.group(1));
                if (inside) state.found = true;
                continue;
            }
            if (trimmed.startsWith("Display #") || trimmed.startsWith("DisplayContent{")) inside = false;
            if (!inside) continue;
            if (trimmed.contains("ActivityRecord{") || trimmed.contains("Task{")) state.occupied = true;
            Matcher match = RESUMED.matcher(trimmed);
            if (match.find()) {
                String pkg = match.group(1);
                if (!state.foreground.isEmpty() && !pkg.equals(state.foreground)) {
                    state.foreground = "";
                    return state;
                }
                state.foreground = pkg;
                state.occupied = true;
            }
        }
        return state;
    }

    static boolean mayLaunchOnVacantDisplay(String report, int id, String pkg) {
        if (id <= 0 || !validPackage(pkg)) return false;
        DisplayState main = readDisplayState(report, Display.DEFAULT_DISPLAY);
        DisplayState secondary = readDisplayState(report, id);
        return main.found && !main.foreground.isEmpty() && !pkg.equals(main.foreground)
                && secondary.found && !secondary.occupied;
    }

    private static boolean decodeAndCheckFrame(String base64, FrameEvidence evidence, int id, String pkg) {
        if (base64 == null || base64.length() < 32 || base64.length() > 1_048_576) {
            evidence.clear();
            return false;
        }
        boolean observed = false;
        Bitmap bitmap = null;
        try {
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (opts.outWidth < 8 || opts.outHeight < 8 || opts.outWidth > 2048 || opts.outHeight > 2048) return false;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 160) opts.inSampleSize *= 2;
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (bitmap == null) return false;
            int w = bitmap.getWidth();
            int h = bitmap.getHeight();
            if (w < 4 || h < 4 || w > 320 || h > 320) return false;
            int[] pixels = new int[w * h];
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
            observed = true;
            return evidence.observe(id, pkg, pixels, w, h);
        } catch (IllegalArgumentException malformed) {
            return false;
        } finally {
            if (!observed) evidence.clear();
            if (bitmap != null) bitmap.recycle();
        }
    }

    /**
     * 现有副屏服务可能重复交付历史 JPEG，且没有原始帧时间或序号。
     * 只在同一目标、同一副屏连续两次采样出现可见内容变化时认可画面。
     * 相同静态页宁可返回“无法确认”，不冒充新首帧。只留瞬时亮度格，不保存图像。
     */
    static final class FrameEvidence {
        private String target;
        private int display = -1;
        private int[] previous;
        private boolean freshnessUnknown;

        boolean isFreshnessUnknown() {
            return freshnessUnknown;
        }

        void clear() {
            previous = null;
            target = null;
            display = -1;
            freshnessUnknown = false;
        }

        boolean observe(int id, String pkg, int[] pixels, int width, int height) {
            if (id <= 0 || !validPackage(pkg) || pixels == null || width < 4 || height < 4
                    || width > 320 || height > 320 || pixels.length != width * height) {
                clear();
                return false;
            }
            int[] levels = new int[64];
            int[] count = new int[64];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int slot = (y * 8 / height) * 8 + x * 8 / width;
                    int color = pixels[y * width + x];
                    levels[slot] += (3 * ((color >>> 16) & 255) + 6 * ((color >>> 8) & 255) + (color & 255)) / 10;
                    count[slot]++;
                }
            }
            boolean sameTarget = display == id && pkg.equals(target) && previous != null;
            int changed = 0;
            for (int i = 0; i < levels.length; i++) {
                levels[i] /= Math.max(1, count[i]);
                if (sameTarget && Math.abs(levels[i] - previous[i]) >= 12) changed++;
            }
            target = pkg;
            display = id;
            previous = levels;
            boolean hasContent = hasFrameContent(pixels);
            freshnessUnknown = hasContent && changed < 2;
            return hasContent && !freshnessUnknown;
        }
    }

    /**
     * 校验单帧 Base64 JPEG 是否为非空、非纯黑、非单色空白的有效渲染画面。
     */
    static boolean hasValidNonBlackFrameBase64(String base64) {
        if (base64 == null || base64.length() < 32 || base64.length() > 2_097_152) {
            return false;
        }
        Bitmap bitmap = null;
        try {
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (opts.outWidth < 8 || opts.outHeight < 8 || opts.outWidth > 2048 || opts.outHeight > 2048) {
                return false;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 160) opts.inSampleSize *= 2;
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (bitmap == null) return false;
            int w = bitmap.getWidth();
            int h = bitmap.getHeight();
            if (w < 4 || h < 4 || w > 320 || h > 320) return false;
            int[] pixels = new int[w * h];
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
            return hasFrameContent(pixels);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    static boolean hasFrameContent(int[] pixels) {
        if (pixels == null || pixels.length < 16) return false;
        int bright = 0, low = 255, high = 0;
        for (int color : pixels) {
            if ((color >>> 24) < 128) continue;
            int level = Math.max((color >>> 16) & 255, Math.max((color >>> 8) & 255, color & 255));
            if (level >= 24) bright++;
            low = Math.min(low, level);
            high = Math.max(high, level);
        }
        return bright >= Math.max(2, pixels.length / 100) && high - low >= 16;
    }

    private static final int HISTORY_LIMIT = 8;
    private static final String HISTORY_FILE = "shellmind_bg_display_recovery";

    private static List<String> knownActions(RecoveryOutcome outcome) {
        List<String> names = new ArrayList<>();
        for (String raw : outcome.recoveryActionsAttempted) {
            if (raw == null) continue;
            switch (raw) {
                case "reconnect_daemon_service": case "refresh_permission_binding":
                case "recreate_virtual_display": case "launch_target_on_virtual_display":
                case "warmup_first_frame":
                    names.add(raw);
            }
        }
        return names;
    }

    private static String deviceFamily() {
        String maker = safe(Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        switch (maker) {
            case "google": case "samsung": case "xiaomi": case "oppo": case "vivo": case "oneplus":
            case "huawei": case "honor": case "motorola": case "realme": case "lenovo":
                return maker;
            default:
                return "other";
        }
    }

    /** 只从固定枚举生成诊断，绝不插入包名、原始异常、屏幕内容或适配器自由文本。 */
    public static String buildLocalFailureDiagnostic(RecoveryOutcome outcome) {
        if (outcome == null) return "后台副屏本地诊断：暂无可用诊断结果。";
        StringBuilder text = new StringBuilder("【后台副屏本地诊断】\n");
        text.append("状态：").append(outcome.status.name())
                .append("（就绪=").append(outcome.ready ? "是" : "否").append("）\n")
                .append("系统：Android SDK ").append(Build.VERSION.SDK_INT).append(" / ").append(deviceFamily())
                .append("\n主屏保护：未请求主屏操作（mainDisplayTouched=false）\n");
        Failure first = null;
        for (StageProbeResult item : outcome.stageResults) {
            if (item == null) continue;
            Failure error = item.passed ? null : failureOf(item);
            text.append(item.stage.order).append(". ").append(item.stage.label)
                    .append(" (").append(item.stage.name()).append(") ");
            if (error != null) {
                if (first == null) first = error;
                text.append("[").append(error.name()).append("] ").append(error.description);
            } else text.append("通过");
            text.append('\n');
        }
        List<String> actions = knownActions(outcome);
        if (!actions.isEmpty()) text.append("已尝试：").append(String.join(" → ", actions)).append('\n');
        if (first != null) text.append("建议操作：").append(hint(first));
        return text.toString().trim();
    }

    public static JSONObject buildLocalDiagnosticJson(RecoveryOutcome outcome) {
        JSONObject report = new JSONObject();
        if (outcome == null) return report;
        try {
            report.put("status", outcome.status.name());
            report.put("ready", outcome.ready);
            report.put("mainDisplayTouched", outcome.mainDisplayTouched);
            report.put("frameTimestampVerified", false);
            report.put("failedStage", outcome.failedStage == null ? "" : outcome.failedStage.name());
            report.put("sdk", Build.VERSION.SDK_INT);
            report.put("deviceFamily", deviceFamily());
            report.put("finishedAtMs", outcome.finishedAtMs);
            JSONArray stages = new JSONArray();
            for (StageProbeResult item : outcome.stageResults) {
                if (item == null) continue;
                stages.put(new JSONObject().put("stage", item.stage.name()).put("passed", item.passed)
                        .put("errorCode", item.passed ? "" : failureOf(item).name()));
            }
            report.put("stages", stages);
            report.put("actions", new JSONArray(knownActions(outcome)));
        } catch (JSONException malformed) {
            return new JSONObject();
        }
        return report;
    }

    static synchronized boolean saveLocalFailure(Context ctx, RecoveryOutcome outcome) {
        if (ctx == null || outcome == null || outcome.ready) return false;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(HISTORY_FILE, Context.MODE_PRIVATE);
            if (prefs == null) return false;
            int slot = Math.floorMod(prefs.getInt("next", 0), HISTORY_LIMIT);
            return prefs.edit().putString("failure_" + slot, buildLocalDiagnosticJson(outcome).toString())
                    .putInt("next", (slot + 1) % HISTORY_LIMIT).commit();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
