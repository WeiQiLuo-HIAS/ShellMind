package io.github.shellmind;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;

import com.iflytek.inputmethod.depend.speech.entity.SpeechResult;
import com.iflytek.inputmethod.depend.speech.interfaces.ISpeechListener;
import com.iflytek.inputmethod.depend.speech.interfaces.ISpeechRecognizer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 全机型跨输入法 4 级自适应「唤起即直听」引擎 (UniversalVoiceEngine v2.2)：
 * 1. 全链路接入 SelfDiagnostics 遥测日志，任何错误码 100% 透明可查；
 * 2. 修复 Android 15 下讯飞后台 SpeechService 受限或返回非 20006 错误码时未降级的问题（1.1s 首帧看门狗 + 全错误码无条件瞬时降级）；
 * 3. 原生 AudioRecord VAD 直听支持蓝牙耳机麦克风自动路由 (SCO / BLE Headset)、自适应环境底噪阈值，
 *    以及 gemini-2.5-flash -> gemini-2.0-flash -> gemini-2.5-flash-lite 三模型无感容灾转写！
 */
public class UniversalVoiceEngine {

    public static final String MODE_AUTO = "AUTO";
    public static final String MODE_IFLYTEK = "IFLYTEK_BINDER";
    public static final String MODE_SYSTEM = "SYSTEM_RECOGNIZER";
    public static final String MODE_IME_PANEL = "IME_AUTO_VOICE";
    public static final String MODE_CLOUD_VAD = "CLOUD_MIC_VAD";

    public enum ImeVoiceOutcome {
        CLICKED,
        KEYBOARD_OPEN_MANUAL_VOICE,
        IME_WINDOW_NOT_VISIBLE,
        CANCELLED
    }

    public enum VoiceRouteAction {
        EXTERNAL_RECOGNIZER,
        IFLYTEK_BINDER,
        IME_VOICE_PANEL,
        CLOUD_VAD,
        NEED_RECORD_AUDIO_PERMISSION,
        ERROR_NO_LOCAL_SPEECH
    }

    /**
     * 语音路由输入快照（纯 Java 数据类，便于对纯文本模型、无麦克风权限与无输入框场景做全量单测）。
     */
    public static final class VoiceRouteInput {
        public final String configuredMode;
        public final boolean hasRecordAudioPermission;
        public final boolean hasIflytekSpeechService;
        public final boolean hasExternalRecognitionService;
        public final boolean hasApiKey;
        public final String effectiveAudioMode;
        public final boolean exoReady;
        public final boolean keyguardLocked;
        public final boolean screenOff;
        public final boolean headsetEyesFree;
        public final boolean supportsImeDictation;
        public final boolean preferExoRoute;

        public VoiceRouteInput(
                String configuredMode,
                boolean hasRecordAudioPermission,
                boolean hasIflytekSpeechService,
                boolean hasExternalRecognitionService,
                boolean hasApiKey,
                String effectiveAudioMode,
                boolean exoReady,
                boolean keyguardLocked,
                boolean screenOff,
                boolean headsetEyesFree,
                boolean supportsImeDictation,
                boolean preferExoRoute
        ) {
            this.configuredMode = configuredMode != null ? configuredMode : MODE_AUTO;
            this.hasRecordAudioPermission = hasRecordAudioPermission;
            this.hasIflytekSpeechService = hasIflytekSpeechService;
            this.hasExternalRecognitionService = hasExternalRecognitionService;
            this.hasApiKey = hasApiKey;
            this.effectiveAudioMode = effectiveAudioMode != null ? effectiveAudioMode : "unsupported";
            this.exoReady = exoReady;
            this.keyguardLocked = keyguardLocked;
            this.screenOff = screenOff;
            this.headsetEyesFree = headsetEyesFree;
            this.supportsImeDictation = supportsImeDictation;
            this.preferExoRoute = preferExoRoute;
        }
    }

    /**
     * 语音路由决策计划：有序动作链（主选 + 降级链），严禁在前台带输入框时因纯文本模型或缺少本应用麦克风权限而阻断输入法语音听写。
     */
    public static final class VoiceRoutePlan {
        public final VoiceRouteAction primary;
        public final VoiceRouteAction secondary;
        public final VoiceRouteAction tertiary;
        public final boolean requiresShellMindRecordAudio;

        public VoiceRoutePlan(
                VoiceRouteAction primary,
                VoiceRouteAction secondary,
                VoiceRouteAction tertiary,
                boolean requiresShellMindRecordAudio
        ) {
            this.primary = primary;
            this.secondary = secondary;
            this.tertiary = tertiary;
            this.requiresShellMindRecordAudio = requiresShellMindRecordAudio;
        }
    }

    public interface VoiceCallback {
        void onListeningStarted(String engineBadge);
        void onVolumeLevel(int level0To100);
        void onPartialTranscript(String partialText);
        void onFinalTranscript(String finalText, String engineBadge);
        default void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {}
        void onSwitchToImeAutoVoice();
        default boolean isImeTargetEditTextFocused() { return true; }
        default void onImeAutoVoiceResult(ImeVoiceOutcome outcome, String honestHint) {}
        void onVoiceError(String errorMsg);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final long IME_POLL_INTERVAL_MS = 80L;
    static final long IME_POLL_TIMEOUT_MS = 900L;

    private static volatile boolean listening = false;
    private static volatile boolean userCancelled = false;
    private static final AtomicLong imeTakeoverTokenSeq = new AtomicLong(0L);
    private static volatile long activeImeTakeoverToken = 0L;
    private static volatile ISpeechRecognizer iflyBoundService;
    private static volatile ServiceConnection iflyConn;
    private static volatile Context iflyBoundCtx;
    private static volatile SpeechRecognizer sysRecognizer;
    private static volatile Thread vadMicThread;
    private static volatile AtomicBoolean activeVadStopToken = new AtomicBoolean(true);
    private static final Object VAD_THREAD_LOCK = new Object();
    private static final StringBuilder iflySessionBuf = new StringBuilder();

    public static boolean isListening() {
        return listening;
    }

    public static String detectBestEngineSummary(Context ctx) {
        String pref = ConfigManager.prefs(ctx).getString("voice_engine_mode", MODE_AUTO);
        String defaultIme = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean iflySpeechAvailable = hasIflytekSpeechService(ctx);
        ComponentName extRec = findExternalRecognitionService(ctx, defaultIme);
        boolean hasApiKey = !ModelProfileManager.getApiKeyForSlot(ctx, "primary").isEmpty()
                || !ModelProfileManager.getApiKeyForSlot(ctx, "helper").isEmpty();
        boolean exoReady = ConfigManager.isExoPaired(ctx) || ConfigManager.hasUsableHubConfig(ctx);

        if (MODE_IFLYTEK.equals(pref) && iflySpeechAvailable) return "讯飞引擎直连 -> 输入法/VAD容灾";
        if (MODE_SYSTEM.equals(pref) && extRec != null) return "系统语音直连 (" + extRec.getPackageName() + ")";
        if (MODE_IME_PANEL.equals(pref)) return "输入法语音面板自点亮 (" + shortImeName(defaultIme) + ")";
        if (MODE_CLOUD_VAD.equals(pref)) return "原生麦克风/蓝牙耳机 VAD 直听";

        if (extRec != null) {
            return "系统语音静默直连 (" + shortPkgLabel(extRec.getPackageName()) + ")";
        }
        if (iflySpeechAvailable) {
            return "讯飞直连 + 系统/本地VAD兜底";
        }
        if (hasApiKey) {
            return "无抢焦原生直听 (VAD + 一步音频直调)";
        }
        if (exoReady) {
            return "无抢焦原生直听 (0-API 电脑联动语音直传)";
        }
        return "输入法语音面板 (" + shortImeName(defaultIme) + ")";
    }

    static final String NO_LOCAL_SPEECH_HINT =
            "当前手机未启用系统语音识别，请点输入框直接用输入法语音键说话";

    static final String RECORD_AUDIO_NEEDED_HINT =
            "还没开启麦克风权限，点下方「说话」即可授权";

    static final String IME_KEYBOARD_OPEN_HONEST_HINT =
            "已打开键盘，请直接点输入法上的语音键说话，说完点发送";

    static final String IME_VOICE_CLICKED_HONEST_HINT =
            "已打开输入法语音，说完确认文字后点发送";

    static boolean shouldAttemptOpenAiWhisper(
            String baseUrl,
            String model,
            String wireProtocol,
            String audioCapability,
            String asrModel
    ) {
        return ModelProfileManager.supportsWhisperTranscriptionEndpoint(
                baseUrl, model, wireProtocol, audioCapability, asrModel);
    }

    /**
     * 取消任何尚未完成的输入法语音键自动接管任务（例如用户切会话、手动打字、离页或点击取消）。
     */
    public static void cancelPendingImeVoiceTakeover(String reason) {
        long prev = activeImeTakeoverToken;
        if (prev != 0L) {
            activeImeTakeoverToken = 0L;
            SelfDiagnostics.log("VOICE", "Cancelled pending IME voice takeover token=" + prev + " reason=" + reason);
        }
    }

    static long beginImeVoiceTakeoverToken() {
        long token = imeTakeoverTokenSeq.incrementAndGet();
        activeImeTakeoverToken = token;
        return token;
    }

    static boolean isImeVoiceTakeoverTokenActive(long token) {
        return token != 0L && activeImeTakeoverToken == token && !userCancelled;
    }

    /**
     * 纯 Java 语音路由决策状态机：
     * 1. 前台且具备 EditText（foregroundForIme）时，纯文本模型（如 DeepSeek, effectiveAudioMode == "unsupported"）
     *    在无外部语音识别/讯飞直连时一律无缝降级到 IME_VOICE_PANEL（端侧输入法语音转文字填入输入框），绝不误报 NO_LOCAL_SPEECH_HINT；
     * 2. 绝不在委派输入法语音前要求 ShellMind 自身的麦克风权限：未授麦克风权限且前台可用输入法语音时，直接路由 IME_VOICE_PANEL；
     * 3. 仅在真正需要本应用直录麦克风或无法使用输入法（如 ShellMindRecognitionService 无输入框、锁屏、熄屏、纯耳机、显式强锁 VAD）
     *    且缺少麦克风权限时，才返回 NEED_RECORD_AUDIO_PERMISSION。
     */
    public static VoiceRoutePlan planVoiceRoute(VoiceRouteInput in) {
        if (in == null) {
            return new VoiceRoutePlan(VoiceRouteAction.ERROR_NO_LOCAL_SPEECH, null, null, false);
        }
        String mode = in.configuredMode;
        boolean canUseVad = in.exoReady || (in.hasApiKey && !"unsupported".equals(in.effectiveAudioMode));
        boolean foregroundForIme = in.supportsImeDictation && !in.keyguardLocked && !in.screenOff && !in.headsetEyesFree;

        if (MODE_IME_PANEL.equals(mode)) {
            if (in.supportsImeDictation) {
                return new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, null, null, false);
            }
            return new VoiceRoutePlan(VoiceRouteAction.ERROR_NO_LOCAL_SPEECH, null, null, false);
        }

        if (MODE_CLOUD_VAD.equals(mode)) {
            if (!canUseVad) {
                if (foregroundForIme) {
                    return new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, null, null, false);
                }
                return new VoiceRoutePlan(VoiceRouteAction.ERROR_NO_LOCAL_SPEECH, null, null, false);
            }
            if (!in.hasRecordAudioPermission) {
                return new VoiceRoutePlan(VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION, null, null, true);
            }
            return new VoiceRoutePlan(VoiceRouteAction.CLOUD_VAD, null, null, true);
        }

        VoiceRouteAction afterDirectFallback;
        if (foregroundForIme) {
            boolean preferImeOverVad = !in.hasRecordAudioPermission
                    || !canUseVad
                    || in.preferExoRoute
                    || !in.hasApiKey;
            if (preferImeOverVad) {
                afterDirectFallback = VoiceRouteAction.IME_VOICE_PANEL;
            } else {
                afterDirectFallback = VoiceRouteAction.CLOUD_VAD;
            }
        } else {
            if (canUseVad) {
                afterDirectFallback = in.hasRecordAudioPermission
                        ? VoiceRouteAction.CLOUD_VAD
                        : VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION;
            } else {
                afterDirectFallback = VoiceRouteAction.ERROR_NO_LOCAL_SPEECH;
            }
        }

        VoiceRouteAction secondaryAfterIme = (afterDirectFallback == VoiceRouteAction.IME_VOICE_PANEL
                && canUseVad && in.hasRecordAudioPermission)
                ? VoiceRouteAction.CLOUD_VAD
                : null;

        if (MODE_IFLYTEK.equals(mode)) {
            if (in.hasIflytekSpeechService && (in.hasRecordAudioPermission || !foregroundForIme)) {
                if (!in.hasRecordAudioPermission && !foregroundForIme) {
                    return new VoiceRoutePlan(VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION, null, null, true);
                }
                VoiceRouteAction fb = (canUseVad && in.hasRecordAudioPermission)
                        ? VoiceRouteAction.CLOUD_VAD : afterDirectFallback;
                return new VoiceRoutePlan(VoiceRouteAction.IFLYTEK_BINDER, fb,
                        fb == VoiceRouteAction.IME_VOICE_PANEL ? null : (foregroundForIme ? VoiceRouteAction.IME_VOICE_PANEL : null),
                        in.hasRecordAudioPermission);
            }
            if (foregroundForIme) {
                return new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, secondaryAfterIme, null, false);
            }
            return new VoiceRoutePlan(afterDirectFallback, null, null,
                    afterDirectFallback == VoiceRouteAction.CLOUD_VAD
                            || afterDirectFallback == VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION);
        }

        if (MODE_SYSTEM.equals(mode)) {
            if (in.hasExternalRecognitionService) {
                if (!in.hasRecordAudioPermission) {
                    return foregroundForIme
                            ? new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, null, null, false)
                            : new VoiceRoutePlan(VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION, null, null, true);
                }
                VoiceRouteAction fb = (canUseVad && in.hasRecordAudioPermission)
                        ? VoiceRouteAction.CLOUD_VAD : afterDirectFallback;
                return new VoiceRoutePlan(VoiceRouteAction.EXTERNAL_RECOGNIZER, fb,
                        foregroundForIme && fb != VoiceRouteAction.IME_VOICE_PANEL ? VoiceRouteAction.IME_VOICE_PANEL : null,
                        true);
            }
            if (foregroundForIme) {
                return new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, secondaryAfterIme, null, false);
            }
            return new VoiceRoutePlan(afterDirectFallback, null, null,
                    afterDirectFallback == VoiceRouteAction.CLOUD_VAD
                            || afterDirectFallback == VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION);
        }

        // AUTO 模式：
        // 若未授 ShellMind 自身麦克风权限：前台直接无缝委派 IME_VOICE_PANEL（绝不卡死在权限弹窗）；非前台才索要权限。
        if (!in.hasRecordAudioPermission) {
            if (foregroundForIme) {
                return new VoiceRoutePlan(VoiceRouteAction.IME_VOICE_PANEL, null, null, false);
            }
            return new VoiceRoutePlan(VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION, null, null, true);
        }

        if (in.hasExternalRecognitionService) {
            VoiceRouteAction second = in.hasIflytekSpeechService ? VoiceRouteAction.IFLYTEK_BINDER : afterDirectFallback;
            VoiceRouteAction third = in.hasIflytekSpeechService ? afterDirectFallback : secondaryAfterIme;
            return new VoiceRoutePlan(VoiceRouteAction.EXTERNAL_RECOGNIZER, second, third, true);
        }
        if (in.hasIflytekSpeechService) {
            return new VoiceRoutePlan(VoiceRouteAction.IFLYTEK_BINDER, afterDirectFallback, secondaryAfterIme, true);
        }
        return new VoiceRoutePlan(
                afterDirectFallback,
                secondaryAfterIme,
                null,
                afterDirectFallback == VoiceRouteAction.CLOUD_VAD
                        || afterDirectFallback == VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION);
    }

    private static VoiceRouteInput buildRouteInputFromContext(Context app, boolean supportsImeDictation) {
        String mode = ConfigManager.prefs(app).getString("voice_engine_mode", MODE_AUTO);
        boolean hasRecordPerm = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        String defaultIme = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean iflyAvailable = hasIflytekSpeechService(app);
        ComponentName extRec = findExternalRecognitionService(app, defaultIme);
        String primaryKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
        String helperKey = ModelProfileManager.getApiKeyForSlot(app, "helper");
        boolean hasApiKey = !primaryKey.isEmpty() || !helperKey.isEmpty();
        boolean exoReady = ConfigManager.isExoPaired(app) || ConfigManager.hasUsableHubConfig(app);
        String effectiveAudioMode = hasApiKey ? ModelProfileManager.getEffectiveAudioMode(app) : "unsupported";
        KeyguardManager km = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        boolean keyguardLocked = km != null && km.isKeyguardLocked();
        boolean screenOff = pm != null && !pm.isInteractive();
        boolean headsetEyesFree = findHeadsetInputDevice(app) != null;
        boolean preferExo = "prefer_exo".equals(ConfigManager.getExoRouteMode(app));

        return new VoiceRouteInput(
                mode,
                hasRecordPerm,
                iflyAvailable,
                extRec != null,
                hasApiKey,
                effectiveAudioMode,
                exoReady,
                keyguardLocked,
                screenOff,
                headsetEyesFree,
                supportsImeDictation,
                preferExo);
    }

    /**
     * 判断当前无麦克风权限时是否可直接委派给键盘输入法语音听写，无需提前向用户强制索要本应用麦克风权限。
     */
    public static boolean canUseImeWithoutRecordAudio(Context ctx, boolean supportsImeDictation) {
        if (ctx == null || !supportsImeDictation) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        VoiceRoutePlan plan = planVoiceRoute(buildRouteInputFromContext(app, true));
        return plan.primary == VoiceRouteAction.IME_VOICE_PANEL && !plan.requiresShellMindRecordAudio;
    }

    public static void startDirectListening(Context ctx, VoiceCallback cb) {
        startDirectListening(ctx, true, cb);
    }

    public static void startDirectListening(Context ctx, boolean supportsImeDictation, VoiceCallback cb) {
        if (ctx == null || cb == null) return;
        final Context app = ctx.getApplicationContext();
        stopListening(app);
        userCancelled = false;

        String defaultIme = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        ComponentName extRec = findExternalRecognitionService(app, defaultIme);
        VoiceRouteInput routeIn = buildRouteInputFromContext(app, supportsImeDictation);
        VoiceRoutePlan plan = planVoiceRoute(routeIn);

        SelfDiagnostics.log("VOICE", "startDirectListening mode=" + routeIn.configuredMode
                + " ime=" + defaultIme + " ifly=" + routeIn.hasIflytekSpeechService
                + " hasKey=" + routeIn.hasApiKey + " audioMode=" + routeIn.effectiveAudioMode
                + " exo=" + routeIn.exoReady + " micPerm=" + routeIn.hasRecordAudioPermission
                + " supportsIme=" + supportsImeDictation
                + " locked=" + routeIn.keyguardLocked + " screenOff=" + routeIn.screenOff
                + " headset=" + routeIn.headsetEyesFree
                + " extRec=" + (extRec != null ? extRec.flattenToShortString() : "none")
                + " plan=" + plan.primary + "->" + plan.secondary + "->" + plan.tertiary);

        executeVoiceAction(app, extRec, cb, plan.primary, plan.secondary, plan.tertiary);
    }

    private static void executeVoiceAction(
            Context app,
            ComponentName extRec,
            VoiceCallback cb,
            VoiceRouteAction action,
            VoiceRouteAction next1,
            VoiceRouteAction next2
    ) {
        if (action == null) {
            MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT));
            return;
        }
        Runnable nextRunnable = next1 != null
                ? () -> executeVoiceAction(app, extRec, cb, next1, next2, null)
                : null;

        switch (action) {
            case NEED_RECORD_AUDIO_PERMISSION:
                SelfDiagnostics.log("VOICE", "Microphone permission required for non-IME route");
                MAIN.post(() -> cb.onVoiceError(RECORD_AUDIO_NEEDED_HINT));
                return;
            case ERROR_NO_LOCAL_SPEECH:
                MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT));
                return;
            case IME_VOICE_PANEL:
                triggerImeAutoVoicePanel(app, cb, nextRunnable);
                return;
            case CLOUD_VAD:
                startCloudMicVad(app, cb);
                return;
            case IFLYTEK_BINDER:
                startIflytekDirectBinder(app, cb, nextRunnable != null
                        ? nextRunnable
                        : () -> MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT)));
                return;
            case EXTERNAL_RECOGNIZER:
                if (extRec != null) {
                    startExternalSystemRecognizer(app, extRec, cb, nextRunnable != null
                            ? nextRunnable
                            : () -> MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT)));
                } else if (nextRunnable != null) {
                    nextRunnable.run();
                } else {
                    MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT));
                }
                return;
        }
    }

    public static void finishAndCommitNow(Context ctx) {
        cancelPendingImeVoiceTakeover("finish_commit");
        activeVadStopToken.set(true);
        try {
            ISpeechRecognizer ifly = iflyBoundService;
            if (ifly != null) ifly.stopListening();
        } catch (Throwable ignored) {}
        MAIN.post(() -> {
            try {
                if (sysRecognizer != null) sysRecognizer.stopListening();
            } catch (Throwable ignored) {}
        });
    }

    public static void stopListening(Context ctx) {
        listening = false;
        userCancelled = true;
        cancelPendingImeVoiceTakeover("stop_listening");
        activeVadStopToken.set(true);
        try {
            ISpeechRecognizer ifly = iflyBoundService;
            if (ifly != null) ifly.cancel();
        } catch (Throwable ignored) {}
        unbindIflyQuietly();
        if (ctx != null) {
            HudForegroundService.demoteMicQuietly(ctx.getApplicationContext());
        }
        MAIN.post(() -> {
            if (sysRecognizer != null) {
                try {
                    sysRecognizer.cancel();
                    sysRecognizer.destroy();
                } catch (Throwable ignored) {}
                sysRecognizer = null;
            }
        });
    }

    private static void unbindIflyQuietly() {
        ServiceConnection conn = iflyConn;
        Context c = iflyBoundCtx;
        iflyConn = null;
        iflyBoundCtx = null;
        iflyBoundService = null;
        if (conn != null && c != null) {
            try { c.unbindService(conn); } catch (Throwable ignored) {}
        }
    }

    // ==================== Tier 1: 讯飞输入法原生 SpeechService AIDL 直连（带 1.1s 首帧看门狗无感降级） ====================

    public static boolean hasIflytekSpeechService(Context ctx) {
        try {
            Intent i = new Intent("com.iflytek.inputmethod.speech");
            i.setPackage("com.iflytek.inputmethod");
            List<ResolveInfo> res = ctx.getPackageManager().queryIntentServices(i, 0);
            return res != null && !res.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void startIflytekDirectBinder(Context app, VoiceCallback cb, Runnable onFallback) {
        userCancelled = false;
        iflySessionBuf.setLength(0);
        final AtomicBoolean fallbackFired = new AtomicBoolean(false);
        final AtomicBoolean gotLiveSignal = new AtomicBoolean(false);
        final AtomicBoolean sessionDone = new AtomicBoolean(false);

        final Runnable triggerSafeFallback = () -> {
            if (userCancelled || sessionDone.get()) return;
            if (fallbackFired.compareAndSet(false, true)) {
                listening = false;
                try {
                    if (iflyBoundService != null) iflyBoundService.cancel();
                } catch (Throwable ignored) {}
                unbindIflyQuietly();
                SelfDiagnostics.log("VOICE", "iFlytek background binder inactive/restricted -> seamless fallback");
                MAIN.post(onFallback);
            }
        };

        final ISpeechListener listener = new ISpeechListener.Stub() {
            @Override
            public void onVolumeChanged(int volume) {
                if (sessionDone.get() || fallbackFired.get()) return;
                gotLiveSignal.set(true);
                int scaled = Math.max(5, Math.min(100, volume * 4));
                MAIN.post(() -> cb.onVolumeLevel(scaled));
            }

            @Override
            public void onBeginOfSpeech() {
                if (sessionDone.get() || fallbackFired.get()) return;
                gotLiveSignal.set(true);
                listening = true;
                SelfDiagnostics.log("VOICE", "iFlytek onBeginOfSpeech OK");
                MAIN.post(() -> cb.onListeningStarted("讯飞直听"));
            }

            @Override
            public void onEndOfSpeech() {
            }

            @Override
            public void onResult(SpeechResult result) {
                gotLiveSignal.set(true);
                if (result == null || fallbackFired.get() || sessionDone.get()) return;
                String piece = parseIflyResultText(result.getResult());
                if (!piece.isEmpty()) {
                    iflySessionBuf.append(piece);
                }
                final String currentFull = iflySessionBuf.toString().trim();
                final boolean last = result.isLast();
                if (last) {
                    sessionDone.set(true);
                    unbindIflyQuietly();
                }
                MAIN.post(() -> {
                    if (!last) {
                        if (!currentFull.isEmpty()) cb.onPartialTranscript(currentFull);
                    } else {
                        listening = false;
                        if (!currentFull.isEmpty()) {
                            SelfDiagnostics.log("VOICE", "iFlytek final result len=" + currentFull.length());
                            cb.onFinalTranscript(currentFull, "讯飞直听");
                        } else {
                            cb.onVoiceError("未听清语音，点击声波可重说");
                        }
                    }
                });
            }

            @Override
            public void onError(int errorCode) {
                listening = false;
                if (userCancelled || sessionDone.get() || fallbackFired.get()) {
                    unbindIflyQuietly();
                    return;
                }
                SelfDiagnostics.log("VOICE", "iFlytek onError code=" + errorCode);
                String partial = iflySessionBuf.toString().trim();
                if (!partial.isEmpty()) {
                    sessionDone.set(true);
                    unbindIflyQuietly();
                    MAIN.post(() -> cb.onFinalTranscript(partial, "讯飞直听"));
                } else {
                    triggerSafeFallback.run();
                }
            }
        };

        try {
            unbindIflyQuietly();
            Intent bindIntent = new Intent("com.iflytek.inputmethod.speech");
            bindIntent.setPackage("com.iflytek.inputmethod");

            iflyConn = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    if (userCancelled || sessionDone.get() || fallbackFired.get()) {
                        unbindIflyQuietly();
                        return;
                    }
                    try {
                        iflyBoundService = ISpeechRecognizer.Stub.asInterface(service);
                        listening = true;
                        SelfDiagnostics.log("VOICE", "iFlytek SpeechService bound, calling startListening");
                        MAIN.post(() -> cb.onListeningStarted("讯飞直听"));
                        iflyBoundService.startListening(new Intent(), listener);
                    } catch (Throwable t) {
                        SelfDiagnostics.log("VOICE", "iFlytek startListening exception: " + t.getMessage());
                        triggerSafeFallback.run();
                    }
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    iflyBoundService = null;
                }
            };
            iflyBoundCtx = app;

            boolean bound = app.bindService(bindIntent, iflyConn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                SelfDiagnostics.log("VOICE", "bindService com.iflytek.inputmethod.speech returned false");
                triggerSafeFallback.run();
                return;
            }
            MAIN.postDelayed(() -> {
                if (!userCancelled && !sessionDone.get() && !gotLiveSignal.get() && !fallbackFired.get()) {
                    triggerSafeFallback.run();
                }
            }, 1150);
        } catch (Throwable t) {
            SelfDiagnostics.log("VOICE", "iFlytek bind error: " + t.getMessage());
            triggerSafeFallback.run();
        }
    }

    private static String parseIflyResultText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw.trim();
        if (t.startsWith("{") && t.contains("\"ws\"")) {
            try {
                JSONObject j = new JSONObject(t);
                JSONArray ws = j.optJSONArray("ws");
                if (ws != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < ws.length(); i++) {
                        JSONArray cw = ws.getJSONObject(i).optJSONArray("cw");
                        if (cw != null && cw.length() > 0) {
                            sb.append(cw.getJSONObject(0).optString("w", ""));
                        }
                    }
                    return sb.toString();
                }
            } catch (Exception ignored) {}
        }
        return raw;
    }

    // ==================== Tier 2: 跨品牌系统标准 RecognitionService 直连 ====================

    public static ComponentName findExternalRecognitionService(Context ctx, String preferredIme) {
        try {
            List<ResolveInfo> list = ctx.getPackageManager().queryIntentServices(
                    new Intent(RecognitionService.SERVICE_INTERFACE), 0);
            if (list == null || list.isEmpty()) return null;
            String imePkg = "";
            if (preferredIme != null && preferredIme.contains("/")) {
                imePkg = preferredIme.substring(0, preferredIme.indexOf('/'));
            }
            ComponentName fallback = null;
            for (ResolveInfo ri : list) {
                if (ri == null || ri.serviceInfo == null || !ri.serviceInfo.enabled || !ri.serviceInfo.exported) continue;
                String pkg = ri.serviceInfo.packageName;
                if (ctx.getPackageName().equals(pkg)) continue;
                ComponentName cn = new ComponentName(pkg, ri.serviceInfo.name);
                if (!imePkg.isEmpty() && pkg.equals(imePkg)) {
                    return cn;
                }
                if (fallback == null) fallback = cn;
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void startExternalSystemRecognizer(
            Context app,
            ComponentName serviceComp,
            VoiceCallback cb,
            Runnable onFallback
    ) {
        userCancelled = false;
        final AtomicBoolean readyOrFinished = new AtomicBoolean(false);
        final AtomicBoolean fallbackFired = new AtomicBoolean(false);
        final Runnable fireFallbackOnce = () -> {
            if (userCancelled) return;
            if (fallbackFired.compareAndSet(false, true)) {
                readyOrFinished.set(true);
                listening = false;
                MAIN.post(() -> {
                    if (sysRecognizer != null) {
                        try {
                            sysRecognizer.cancel();
                            sysRecognizer.destroy();
                        } catch (Throwable ignored) {}
                        sysRecognizer = null;
                    }
                    if (!userCancelled && onFallback != null) {
                        onFallback.run();
                    }
                });
            }
        };

        MAIN.post(() -> {
            try {
                if (sysRecognizer != null) {
                    try { sysRecognizer.destroy(); } catch (Throwable ignored) {}
                }
                sysRecognizer = SpeechRecognizer.createSpeechRecognizer(app, serviceComp);
                final String badge = shortPkgLabel(serviceComp.getPackageName()) + "直听";
                sysRecognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {
                        readyOrFinished.set(true);
                        listening = true;
                        SelfDiagnostics.log("VOICE", "External RecognitionService ready: " + serviceComp);
                        cb.onListeningStarted(badge);
                    }
                    @Override public void onBeginningOfSpeech() {
                        readyOrFinished.set(true);
                    }
                    @Override public void onRmsChanged(float rmsdB) {
                        int lvl = Math.max(5, Math.min(100, Math.round((rmsdB + 2f) * 8f)));
                        cb.onVolumeLevel(lvl);
                    }
                    @Override public void onBufferReceived(byte[] buffer) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onError(int error) {
                        readyOrFinished.set(true);
                        listening = false;
                        SelfDiagnostics.log("VOICE", "External RecognitionService err=" + error);
                        fireFallbackOnce.run();
                    }
                    @Override public void onResults(Bundle results) {
                        readyOrFinished.set(true);
                        listening = false;
                        ArrayList<String> matches = results != null
                                ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                        if (matches != null && !matches.isEmpty() && !matches.get(0).trim().isEmpty()) {
                            cb.onFinalTranscript(matches.get(0).trim(), badge);
                        } else {
                            cb.onVoiceError("未听清指令，点击声波可重说");
                        }
                    }
                    @Override public void onPartialResults(Bundle partialResults) {
                        readyOrFinished.set(true);
                        ArrayList<String> matches = partialResults != null
                                ? partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                        if (matches != null && !matches.isEmpty() && !matches.get(0).trim().isEmpty()) {
                            cb.onPartialTranscript(matches.get(0).trim());
                        }
                    }
                    @Override public void onEvent(int eventType, Bundle params) {}
                });

                Intent recIntent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                recIntent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
                sysRecognizer.startListening(recIntent);
                MAIN.postDelayed(() -> {
                    if (!userCancelled && !readyOrFinished.get()) {
                        SelfDiagnostics.log("VOICE", "External RecognitionService 1500ms ready-watchdog -> fallback");
                        fireFallbackOnce.run();
                    }
                }, 1500);
            } catch (Throwable t) {
                SelfDiagnostics.log("VOICE", "External RecognitionService exception: " + t.getMessage());
                fireFallbackOnce.run();
            }
        });
    }

    // ==================== Tier 3: 讯飞/搜狗/百度/微信/Gboard 软键盘语音面板安全动态接管 ====================

    interface SleepFn {
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * 纯 Java 可单测的动态轮询器（替代固定 Thread.sleep(360)）：
     * 每 80ms 轮询等待可见 TYPE_INPUT_METHOD 窗口，最多约 900ms；
     * 若期间令牌失效（取消/切会话/手动打字）或目标输入框失焦，立即中止返回 CANCELLED，绝不点击；
     * 若始终无可见 IME 窗口，返回 IME_WINDOW_NOT_VISIBLE，绝不盲点历史缓存坐标；
     * 若 IME 窗口已出现但未匹配到已验证语音按钮（多观察 2 轮防延迟渲染），返回 KEYBOARD_OPEN_MANUAL_VOICE。
     */
    static ImeVoiceOutcome runImeAutoVoicePollingLoop(
            BooleanSupplier isTokenAndFocusStillValid,
            Supplier<ShellMindAccessibilityService.ImeClickResult> attemptClickOnce,
            long pollIntervalMs,
            long maxWaitMs,
            SleepFn sleeper
    ) {
        long interval = Math.max(10L, pollIntervalMs);
        long timeout = Math.max(interval, maxWaitMs);
        int maxRounds = Math.max(1, (int) Math.ceil((double) timeout / interval));
        int visibleWithoutButtonStreak = 0;

        for (int round = 0; round < maxRounds; round++) {
            if (isTokenAndFocusStillValid == null || !isTokenAndFocusStillValid.getAsBoolean()) {
                return ImeVoiceOutcome.CANCELLED;
            }
            ShellMindAccessibilityService.ImeClickResult res =
                    attemptClickOnce != null ? attemptClickOnce.get() : ShellMindAccessibilityService.ImeClickResult.NO_IME_WINDOW;
            if (res == ShellMindAccessibilityService.ImeClickResult.CANCELLED) {
                return ImeVoiceOutcome.CANCELLED;
            }
            if (res == ShellMindAccessibilityService.ImeClickResult.CLICKED) {
                return ImeVoiceOutcome.CLICKED;
            }
            if (res == ShellMindAccessibilityService.ImeClickResult.NO_VOICE_BUTTON) {
                visibleWithoutButtonStreak++;
                if (visibleWithoutButtonStreak >= 3) {
                    return ImeVoiceOutcome.KEYBOARD_OPEN_MANUAL_VOICE;
                }
            } else {
                visibleWithoutButtonStreak = 0;
            }
            if (round + 1 < maxRounds) {
                try {
                    if (sleeper != null) {
                        sleeper.sleep(interval);
                    } else {
                        Thread.sleep(interval);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return ImeVoiceOutcome.CANCELLED;
                }
            }
        }
        if (isTokenAndFocusStillValid == null || !isTokenAndFocusStillValid.getAsBoolean()) {
            return ImeVoiceOutcome.CANCELLED;
        }
        return visibleWithoutButtonStreak > 0
                ? ImeVoiceOutcome.KEYBOARD_OPEN_MANUAL_VOICE
                : ImeVoiceOutcome.IME_WINDOW_NOT_VISIBLE;
    }

    private static void triggerImeAutoVoicePanel(Context app, VoiceCallback cb) {
        triggerImeAutoVoicePanel(app, cb, null);
    }

    private static void triggerImeAutoVoicePanel(Context app, VoiceCallback cb, Runnable onFallbackIfNoButton) {
        final long token = beginImeVoiceTakeoverToken();
        SelfDiagnostics.log("VOICE", "Activating IME_AUTO_VOICE panel (token=" + token + ")");
        MAIN.post(cb::onSwitchToImeAutoVoice);

        if (!PrivilegeSeedManager.hasWriteSecureSettings(app)
                || AutoStealthGuard.isAnyStealthActive(app)) {
            // 无自动点按条件时：诚实保持键盘打开，提示用户直接点输入法语音键，不发假成功提示
            MAIN.postDelayed(() -> {
                if (isImeVoiceTakeoverTokenActive(token)) {
                    cb.onImeAutoVoiceResult(ImeVoiceOutcome.KEYBOARD_OPEN_MANUAL_VOICE, IME_KEYBOARD_OPEN_HONEST_HINT);
                }
            }, 160L);
            return;
        }

        new Thread(() -> {
            final BooleanSupplier stillValid = () -> isImeVoiceTakeoverTokenActive(token)
                    && !AutoStealthGuard.isAnyStealthActive(app)
                    && cb.isImeTargetEditTextFocused();
            ImeVoiceOutcome outcome = ImeVoiceOutcome.IME_WINDOW_NOT_VISIBLE;
            try {
                outcome = PrivilegeSeedManager.withAccessibilityPulse(app, 1200, svc ->
                        runImeAutoVoicePollingLoop(
                                stillValid,
                                () -> svc.autoTriggerImeVoiceButtonWithStatus(stillValid),
                                IME_POLL_INTERVAL_MS,
                                IME_POLL_TIMEOUT_MS,
                                Thread::sleep));
            } catch (Throwable e) {
                SelfDiagnostics.log("VOICE", "IME auto-click err: " + e.getMessage());
                outcome = stillValid.getAsBoolean()
                        ? ImeVoiceOutcome.KEYBOARD_OPEN_MANUAL_VOICE
                        : ImeVoiceOutcome.CANCELLED;
            }
            final ImeVoiceOutcome finalOutcome = outcome;
            SelfDiagnostics.log("VOICE", "IME voice takeover token=" + token + " outcome=" + finalOutcome);
            if (finalOutcome == ImeVoiceOutcome.CANCELLED || !isImeVoiceTakeoverTokenActive(token)) {
                return;
            }
            if (activeImeTakeoverToken == token) {
                activeImeTakeoverToken = 0L;
            }
            if (finalOutcome == ImeVoiceOutcome.CLICKED) {
                MAIN.post(() -> cb.onImeAutoVoiceResult(ImeVoiceOutcome.CLICKED, IME_VOICE_CLICKED_HONEST_HINT));
                return;
            }
            if (onFallbackIfNoButton != null) {
                SelfDiagnostics.log("VOICE", "IME voice button unavailable -> fallback to next voice route");
                MAIN.post(onFallbackIfNoButton);
                return;
            }
            MAIN.post(() -> cb.onImeAutoVoiceResult(finalOutcome, IME_KEYBOARD_OPEN_HONEST_HINT));
        }, "sm-ime-voice-poll").start();
    }

    // ==================== Tier 4: 全机型原生麦克风 / 蓝牙耳机 VAD 直听 + 3 模型容灾秒转写 ====================

    private static AudioDeviceInfo findHeadsetInputDevice(Context app) {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return null;
            AudioDeviceInfo[] inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
            for (AudioDeviceInfo d : inputs) {
                int type = d.getType();
                if ((Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                    return d;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void startCloudMicVad(Context app, VoiceCallback cb) {
        final String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
        final String helperKey = ModelProfileManager.getApiKeyForSlot(app, "helper");
        final boolean exoReady = ConfigManager.isExoPaired(app) || ConfigManager.hasUsableHubConfig(app);
        if (apiKey.isEmpty() && helperKey.isEmpty() && !exoReady) {
            triggerImeAutoVoicePanel(app, cb);
            return;
        }
        userCancelled = false;
        final AtomicBoolean sessionStop = new AtomicBoolean(false);
        final Thread prevThread;
        synchronized (VAD_THREAD_LOCK) {
            activeVadStopToken.set(true);
            activeVadStopToken = sessionStop;
            prevThread = vadMicThread;
        }
        listening = true;
        AudioDeviceInfo headsetMic = findHeadsetInputDevice(app);
        final String badge = headsetMic != null ? "蓝牙/耳机直听" : "直接语音";
        SelfDiagnostics.log("VOICE", "Starting AudioRecord VAD, headsetMic=" + (headsetMic != null ? headsetMic.getProductName() : "builtin"));
        MAIN.post(() -> cb.onListeningStarted(badge));

        Thread newThread = new Thread(() -> {
            if (prevThread != null && prevThread.isAlive()) {
                try { prevThread.join(700); } catch (InterruptedException ignored) {}
            }
            if (sessionStop.get()) {
                listening = false;
                return;
            }
            final int sampleRate = 16000;
            int minBuf = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) minBuf = 3200;
            AudioRecord recorder = null;
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            boolean scoStarted = false;
            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            try {
                recorder = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minBuf * 2, 6400)
                );
                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    listening = false;
                    SelfDiagnostics.log("VOICE", "AudioRecord STATE_UNINITIALIZED -> fallback IME panel");
                    if (!sessionStop.get()) MAIN.post(() -> triggerImeAutoVoicePanel(app, cb));
                    return;
                }

                if (headsetMic != null) {
                    try {
                        recorder.setPreferredDevice(headsetMic);
                        if (am != null && headsetMic.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                            am.startBluetoothSco();
                            am.setBluetoothScoOn(true);
                            scoStarted = true;
                        }
                    } catch (Throwable ignored) {}
                }

                recorder.startRecording();

                short[] frame = new short[1600]; // 100ms per frame
                boolean speechDetected = false;
                int silentFramesAfterSpeech = 0;
                int totalFrames = 0;
                int zeroReads = 0;
                double ambientFloor = 160.0;
                double peakRms = 0.0;

                while (!sessionStop.get() && totalFrames < 120) {
                    int read = recorder.read(frame, 0, frame.length);
                    if (read < 0) {
                        SelfDiagnostics.log("VOICE", "AudioRecord read error=" + read);
                        break;
                    }
                    if (read == 0) {
                        if (++zeroReads >= 10) {
                            SelfDiagnostics.log("VOICE", "AudioRecord consecutive zero reads=" + zeroReads);
                            break;
                        }
                        try { Thread.sleep(10); } catch (InterruptedException ie) { break; }
                        continue;
                    }
                    zeroReads = 0;
                    totalFrames++;

                    double sumSq = 0;
                    byte[] rawBytes = new byte[read * 2];
                    for (int i = 0; i < read; i++) {
                        short s = frame[i];
                        sumSq += (double) s * s;
                        rawBytes[i * 2] = (byte) (s & 0xff);
                        rawBytes[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
                    }
                    pcmOut.write(rawBytes);

                    double rms = Math.sqrt(sumSq / read);
                    if (rms > peakRms) peakRms = rms;
                    if (totalFrames <= 2 && rms > 10 && rms < 600) {
                        ambientFloor = (ambientFloor + rms) * 0.5;
                    }
                    double triggerThreshold = Math.max(190.0, Math.min(520.0, ambientFloor * 1.9));

                    int level = Math.max(6, Math.min(100, (int) (rms / 26.0)));
                    MAIN.post(() -> cb.onVolumeLevel(level));

                    if (rms > triggerThreshold) {
                        if (!speechDetected) {
                            speechDetected = true;
                            MAIN.post(() -> cb.onPartialTranscript("正在听你说话…"));
                        }
                        silentFramesAfterSpeech = 0;
                    } else if (speechDetected) {
                        silentFramesAfterSpeech++;
                        if (silentFramesAfterSpeech >= 9) { // 说话后停顿 0.9s 自动完成
                            break;
                        }
                    } else if (totalFrames >= 55) { // 5.5s 未开口自动收起
                        break;
                    }
                }

                recorder.stop();
                listening = false;
                if (userCancelled) {
                    SelfDiagnostics.log("VOICE", "AudioRecord cancelled by user");
                    return;
                }
                SelfDiagnostics.log("VOICE", "AudioRecord done frames=" + totalFrames
                        + " peakRms=" + Math.round(peakRms) + " speechDetected=" + speechDetected);

                if (peakRms < 5.0) {
                    // 峰值接近 0 说明系统拦截了后台麦克风，自动无缝切换至输入法语音直拉面板！
                    SelfDiagnostics.log("VOICE", "Zero-amplitude mic stream -> auto-switching to IME voice panel");
                    MAIN.post(() -> triggerImeAutoVoicePanel(app, cb));
                    return;
                }

                if (!speechDetected || pcmOut.size() < 3200) {
                    MAIN.post(() -> cb.onVoiceError("未检测到说话声音，按住按钮可重说"));
                    return;
                }

                byte[] wavBytes = wrapPcm16MonoAsWav(pcmOut.toByteArray(), sampleRate);
                if (apiKey.isEmpty() && helperKey.isEmpty() && exoReady) {
                    SelfDiagnostics.log("VOICE", "0-API Exoskeleton voice route bytes=" + wavBytes.length);
                    MAIN.post(() -> cb.onRawAudioReadyForOnePass(wavBytes, "电脑端语音"));
                    return;
                }
                String audioMode = ModelProfileManager.getEffectiveAudioMode(app);
                if ("native_inline".equals(audioMode) || "native_input_audio".equals(audioMode)) {
                    SelfDiagnostics.log("VOICE", "One-pass audio direct route mode=" + audioMode + " bytes=" + wavBytes.length);
                    MAIN.post(() -> cb.onRawAudioReadyForOnePass(wavBytes, badge + "·一步直通"));
                    return;
                }
                if ("unsupported".equals(audioMode)) {
                    SelfDiagnostics.log("VOICE", "Audio unsupported on current profile");
                    MAIN.post(() -> cb.onVoiceError(NO_LOCAL_SPEECH_HINT));
                    return;
                }

                MAIN.post(() -> cb.onPartialTranscript("正在识别语音…"));
                String transcript = transcribeWavBytesBestEffort(app, wavBytes);
                if (transcript != null && !transcript.trim().isEmpty()) {
                    final String clean = transcript.trim();
                    SelfDiagnostics.log("VOICE", "VAD transcribed OK: " + clean);
                    MAIN.post(() -> cb.onFinalTranscript(clean, badge));
                } else {
                    String afterMode = ModelProfileManager.getEffectiveAudioMode(app);
                    String errMsg = "unsupported".equals(afterMode)
                            ? NO_LOCAL_SPEECH_HINT
                            : "未能识别到清晰语音，请按住重试，或点输入框直接用输入法语音键说话";
                    MAIN.post(() -> cb.onVoiceError(errMsg));
                }
            } catch (Throwable e) {
                listening = false;
                SelfDiagnostics.log("VOICE", "VAD exception: " + e.getMessage());
                MAIN.post(() -> cb.onVoiceError("语音识别异常: " + e.getMessage()));
            } finally {
                if (scoStarted && am != null) {
                    try {
                        am.setBluetoothScoOn(false);
                        am.stopBluetoothSco();
                    } catch (Throwable ignored) {}
                }
                if (recorder != null) {
                    try { recorder.release(); } catch (Throwable ignored) {}
                }
                HudForegroundService.demoteMicQuietly(app);
            }
        }, "sm_vad_mic");
        synchronized (VAD_THREAD_LOCK) {
            vadMicThread = newThread;
        }
        newThread.setDaemon(true);
        newThread.start();
    }

    private static byte[] wrapPcm16MonoAsWav(byte[] pcm, int sampleRate) {
        int totalDataLen = pcm.length + 36;
        int byteRate = sampleRate * 2;
        byte[] header = new byte[44];
        header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
        writeIntLE(header, 4, totalDataLen);
        header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
        header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
        writeIntLE(header, 16, 16);
        header[20] = 1; header[21] = 0;
        header[22] = 1; header[23] = 0;
        writeIntLE(header, 24, sampleRate);
        writeIntLE(header, 28, byteRate);
        header[32] = 2; header[33] = 0;
        header[34] = 16; header[35] = 0;
        header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
        writeIntLE(header, 40, pcm.length);

        byte[] wav = new byte[44 + pcm.length];
        System.arraycopy(header, 0, wav, 0, 44);
        System.arraycopy(pcm, 0, wav, 44, pcm.length);
        return wav;
    }

    public static byte[] buildSilenceWavBytes(int durationMs) {
        int clamped = Math.max(50, Math.min(2000, durationMs));
        int sampleCount = (16000 * clamped) / 1000;
        byte[] silencePcm = new byte[sampleCount * 2];
        return wrapPcm16MonoAsWav(silencePcm, 16000);
    }

    private static void writeIntLE(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xff);
        buf[off + 1] = (byte) ((val >> 8) & 0xff);
        buf[off + 2] = (byte) ((val >> 16) & 0xff);
        buf[off + 3] = (byte) ((val >> 24) & 0xff);
    }

    /**
     * 按 ModelProfileManager 档案执行多协议语音转写（支持辅助模型、OpenAI /audio/transcriptions 及 Gemini 原生级联）
     */
    public static String transcribeWavBytesBestEffort(Context app, byte[] wavBytes) throws Exception {
        if ("helper_audio".equals(ModelProfileManager.getEffectiveAudioMode(app))) {
            String h = AiRouterClient.transcribeAudioWithHelper(app, wavBytes);
            if (h != null && !h.trim().isEmpty()) return h.trim();
        }

        JSONObject primary = ModelProfileManager.getSlot(app, "primary");
        String baseUrl = primary.optString("baseUrl",
                ConfigManager.prefs(app).getString("base_url", "https://generativelanguage.googleapis.com/v1beta")).trim();
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        String proto = primary.optString("wireProtocol", ModelProfileManager.PROTO_GEMINI);
        String route = primary.optString("networkRoute", "auto");
        String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
        if (apiKey.isEmpty() || baseUrl.isEmpty()) return "";

        Proxy proxy = ModelProfileManager.resolveProxy(app, baseUrl, route);

        if (ModelProfileManager.PROTO_OPENAI.equals(proto)) {
            String modelName = primary.optString("model", "").trim();
            String audioCap = primary.optString("audioCapability", "unknown").trim();
            String asrModel = primary.optString("asrModel", "").trim();
            if (!shouldAttemptOpenAiWhisper(baseUrl, modelName, proto, audioCap, asrModel)) {
                SelfDiagnostics.log("VOICE", "Skip /audio/transcriptions for text-only endpoint: " + baseUrl + " model=" + modelName);
                ModelProfileManager.markCapabilityUnsupportedOn400(app, "primary", "audio");
                return "";
            }
            String boundary = "----ShellMindWav" + System.currentTimeMillis();
            if (asrModel.isEmpty()) {
                asrModel = baseUrl.contains("siliconflow") ? "FunAudioLLM/SenseVoiceSmall" : "whisper-1";
            }
            URL u = new URL(baseUrl + "/audio/transcriptions");
            HttpURLConnection c = (HttpURLConnection) (proxy == Proxy.NO_PROXY ? u.openConnection() : u.openConnection(proxy));
            try {
                c.setRequestMethod("POST");
                c.setConnectTimeout(5000);
                c.setReadTimeout(12000);
                c.setDoOutput(true);
                c.setRequestProperty("Authorization", "Bearer " + apiKey);
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

                try (OutputStream os = c.getOutputStream()) {
                    String p1 = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n" + asrModel + "\r\n"
                            + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"cmd.wav\"\r\n"
                            + "Content-Type: audio/wav\r\n\r\n";
                    os.write(p1.getBytes(StandardCharsets.UTF_8));
                    os.write(wavBytes);
                    os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                }
                int code = c.getResponseCode();
                if (code >= 200 && code < 300) {
                    JSONObject j = new JSONObject(readStream(c.getInputStream()));
                    return j.optString("text", "").trim();
                }
                SelfDiagnostics.log("VOICE", "OpenAI Whisper HTTP " + code + " on " + baseUrl);
                if (code == 404 || code == 405 || code == 501) {
                    ModelProfileManager.markCapabilityUnsupportedOn400(app, "primary", "audio");
                }
            } finally {
                c.disconnect();
            }
            return "";
        }

        String b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP);
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("text", "请将这段中文语音指令逐字准确转写为纯文本，只输出识别出的话本身，不要标点解释。"))
                .put(new JSONObject().put("inlineData", new JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", b64)));
        String payloadStr = new JSONObject().put("contents",
                new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts))).toString();

        List<String> models = ModelProfileManager.getFailoverCascade(app, primary.optString("model"));
        Exception lastErr = null;
        for (String m : models) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(baseUrl + "/models/" + m + ":generateContent");
                conn = (HttpURLConnection) (proxy == Proxy.NO_PROXY ? url.openConnection() : url.openConnection(proxy));
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(11000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("x-goog-api-key", apiKey);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payloadStr.getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    JSONObject resp = new JSONObject(readStream(conn.getInputStream()));
                    JSONArray cands = resp.optJSONArray("candidates");
                    if (cands != null && cands.length() > 0) {
                        JSONArray rParts = cands.getJSONObject(0).getJSONObject("content").optJSONArray("parts");
                        if (rParts != null && rParts.length() > 0) {
                            return rParts.getJSONObject(0).optString("text", "").trim();
                        }
                    }
                } else {
                    SelfDiagnostics.log("VOICE", "ASR HTTP " + code + " on " + m);
                }
            } catch (Exception e) {
                lastErr = e;
                SelfDiagnostics.log("VOICE", "ASR err on " + m + ": " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (lastErr != null) throw lastErr;
        return "";
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private static String shortImeName(String ime) {
        if (ime == null) return "未知输入法";
        String low = ime.toLowerCase();
        if (low.contains("iflytek")) return "讯飞输入法";
        if (low.contains("sogou")) return "搜狗输入法";
        if (low.contains("baidu")) return "百度输入法";
        if (low.contains("wetype") || low.contains("tencent")) return "微信输入法";
        if (low.contains("google") || low.contains("latin")) return "Gboard";
        return ime;
    }

    private static String shortPkgLabel(String pkg) {
        if (pkg == null) return "系统";
        String low = pkg.toLowerCase();
        if (low.contains("iflytek")) return "讯飞";
        if (low.contains("sogou")) return "搜狗";
        if (low.contains("baidu")) return "百度";
        if (low.contains("miui") || low.contains("xiaomi")) return "小米";
        if (low.contains("heytap") || low.contains("oppo")) return "小布";
        if (low.contains("vivo")) return "蓝心";
        if (low.contains("hihonor") || low.contains("huawei")) return "荣耀/华为";
        if (low.contains("google")) return "Google";
        return pkg;
    }
}
