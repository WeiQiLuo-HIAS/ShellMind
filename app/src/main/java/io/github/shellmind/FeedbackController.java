package io.github.shellmind;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 零打扰分段触觉反馈 + 四档受控流式分句 TTS 播报器：
 * 1. 默认 TTS_OFF 彻底静音不抢音频焦点，绝不打断游戏、音乐或语音通话；
 * 2. 取消 80/160 字硬截断，按中英文句末标点（。！？；\n 及英文句号/问号/感叹号）自然切句，
 *    通过 TextToSpeech.QUEUE_ADD 连续流式抢跑播报；
 * 3. 播报期支持挂入 VoiceBargeInController 实时回声消除人声打断：检测到用户开口说话
 *    立刻停止 TTS 并回调上层无缝切入收音。
 */
public class FeedbackController {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, Runnable> UTTERANCE_CALLBACKS = new ConcurrentHashMap<>();
    private static final AtomicLong UTTERANCE_SEQ = new AtomicLong(1L);
    private static final AtomicInteger ACTIVE_UTTERANCES = new AtomicInteger(0);
    private static final Object QUEUE_LOCK = new Object();
    private static final Queue<QueuedSpeech> INIT_PENDING_QUEUE = new ArrayDeque<>();
    private static final StreamingSentenceSplitter STREAM_SPLITTER = new StreamingSentenceSplitter();

    private static volatile TextToSpeech ttsInstance;
    private static volatile boolean ttsReady = false;
    private static volatile Context lastAppCtx;
    private static volatile boolean streamingFromVoiceWake = true;
    private static volatile boolean streamingAllowed = false;
    private static volatile boolean streamingFirstSentenceDispatched = false;
    private static volatile Runnable streamingDoneCallback;
    private static volatile Runnable activeBargeInCallback;
    private static volatile Runnable oneShotBargeInCallback;

    private static final class QueuedSpeech {
        final String text;
        final int queueMode;
        final String utteranceId;

        QueuedSpeech(String text, int queueMode, String utteranceId) {
            this.text = text;
            this.queueMode = queueMode;
            this.utteranceId = utteranceId;
        }
    }

    /**
     * 纯 Java 流式分句器（零 Android 依赖，可独立单测）：
     * - 按中文句末标点（。！？；\n）及英文句末标点（. ! ? ; 后跟空白或结尾，保护小数点/版本号/网址）切句；
     * - 单句无句末标点且长度超过软切阈值时，在逗号/顿号处平滑软切以降低首句播报延迟；
     * - 播报前剥离 Markdown 标记与网址，仅保留自然口语文本。
     */
    public static final class StreamingSentenceSplitter {

        public static final int SOFT_SPLIT_THRESHOLD = 72;
        private static final Pattern MD_LINK_PATTERN = Pattern.compile("\\[([^\\]]+)\\]\\(([^)]+)\\)");
        private static final Pattern RAW_URL_PATTERN = Pattern.compile("https?://\\S+");
        private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("```[a-zA-Z0-9_+-]*");

        private final StringBuilder buffer = new StringBuilder();

        public synchronized List<String> append(String rawChunk) {
            if (rawChunk == null || rawChunk.isEmpty()) {
                return Collections.emptyList();
            }
            buffer.append(rawChunk.replace("\r\n", "\n").replace('\r', '\n'));
            List<String> ready = new ArrayList<>();

            while (true) {
                int splitEnd = findNextSentenceBreak(buffer);
                if (splitEnd <= 0) {
                    break;
                }
                String piece = buffer.substring(0, splitEnd);
                buffer.delete(0, splitEnd);
                String spoken = sanitizeForSpeech(piece);
                if (!spoken.isEmpty()) {
                    ready.add(spoken);
                }
            }
            return ready;
        }

        public synchronized String flush() {
            if (buffer.length() == 0) return "";
            String tail = buffer.toString();
            buffer.setLength(0);
            return sanitizeForSpeech(tail);
        }

        public synchronized void reset() {
            buffer.setLength(0);
        }

        public static List<String> splitSentences(String fullText) {
            if (fullText == null || fullText.trim().isEmpty()) {
                return Collections.emptyList();
            }
            StreamingSentenceSplitter splitter = new StreamingSentenceSplitter();
            List<String> out = new ArrayList<>(splitter.append(fullText));
            String tail = splitter.flush();
            if (!tail.isEmpty()) {
                out.add(tail);
            }
            return out;
        }

        public static String sanitizeForSpeech(String raw) {
            if (raw == null || raw.isEmpty()) return "";
            String s = CODE_FENCE_PATTERN.matcher(raw).replaceAll(" ");
            s = MD_LINK_PATTERN.matcher(s).replaceAll("$1");
            s = RAW_URL_PATTERN.matcher(s).replaceAll(" ");
            s = s.replaceAll("[#*`~>_]+", " ");
            s = s.replaceAll("\\s+", " ").trim();
            return s;
        }

        private static int findNextSentenceBreak(StringBuilder sb) {
            int len = sb.length();
            boolean inMarkdownLinkTarget = false;
            int lastSoftBreak = -1;

            for (int i = 0; i < len; i++) {
                char c = sb.charAt(i);
                if (c == ']' && i + 1 < len && sb.charAt(i + 1) == '(') {
                    inMarkdownLinkTarget = true;
                    continue;
                }
                if (inMarkdownLinkTarget) {
                    if (c == ')' || c == '\n') {
                        inMarkdownLinkTarget = false;
                    }
                    continue;
                }

                if (isHardChineseOrNewlineDelimiter(c)) {
                    return includeTrailingClosers(sb, i + 1);
                }
                if (isHardAsciiDelimiter(c)) {
                    boolean followedByBoundary = (i + 1 < len) && isAsciiSentenceBoundary(sb.charAt(i + 1));
                    if (followedByBoundary && !isDecimalPoint(sb, i)) {
                        return includeTrailingClosers(sb, i + 1);
                    }
                }
                if (i >= SOFT_SPLIT_THRESHOLD && isSoftPauseDelimiter(c)) {
                    lastSoftBreak = i + 1;
                    break;
                }
            }
            return lastSoftBreak;
        }

        private static int includeTrailingClosers(StringBuilder sb, int idx) {
            int pos = idx;
            while (pos < sb.length()) {
                char next = sb.charAt(pos);
                if (next == '”' || next == '’' || next == '」' || next == '』'
                        || next == '"' || next == '\'' || next == ')' || next == '）') {
                    pos++;
                } else {
                    break;
                }
            }
            return pos;
        }

        private static boolean isHardChineseOrNewlineDelimiter(char c) {
            return c == '。' || c == '！' || c == '？' || c == '；' || c == '\n';
        }

        private static boolean isHardAsciiDelimiter(char c) {
            return c == '.' || c == '!' || c == '?' || c == ';';
        }

        private static boolean isSoftPauseDelimiter(char c) {
            return c == '，' || c == '、' || c == ',';
        }

        private static boolean isAsciiSentenceBoundary(char next) {
            return Character.isWhitespace(next)
                    || next == '"' || next == '\'' || next == '”' || next == '’'
                    || next == ')' || next == '）' || next == '」';
        }

        private static boolean isDecimalPoint(StringBuilder sb, int dotIndex) {
            if (sb.charAt(dotIndex) != '.') return false;
            boolean prevDigit = dotIndex > 0 && Character.isDigit(sb.charAt(dotIndex - 1));
            boolean nextDigit = dotIndex + 1 < sb.length() && Character.isDigit(sb.charAt(dotIndex + 1));
            return prevDigit && nextDigit;
        }
    }

    public static void pulseListen(Context ctx) {
        vibratePattern(ctx, new long[]{0, 16}, -1);
    }

    public static void pulseSuccess(Context ctx) {
        vibratePattern(ctx, new long[]{0, 14, 42, 22}, -1);
    }

    public static void pulseSuccessInteractiveOnly(Context ctx) {
        if (ctx == null) return;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isInteractive()) {
                pulseSuccess(ctx);
            }
        } catch (Throwable ignored) {}
    }

    public static void pulseWarn(Context ctx) {
        vibratePattern(ctx, new long[]{0, 28, 38, 28, 38, 36}, -1);
    }

    private static void vibratePattern(Context ctx, long[] timings, int repeat) {
        if (ctx == null || !ConfigManager.isHapticEnabled(ctx)) return;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return;
            Vibrator vib;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vib = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createWaveform(timings, repeat));
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isHeadsetConnected(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            AudioDeviceInfo[] outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : outs) {
                int type = d.getType();
                if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || type == AudioDeviceInfo.TYPE_USB_HEADSET
                        || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 注册全局播报期打断回调（检测到持续人声时先停 TTS，再回调此方法无缝切入收音）。 */
    public static void setBargeInCallback(Runnable onBargeIn) {
        activeBargeInCallback = onBargeIn;
    }

    public static void stopSpeaking() {
        VoiceBargeInController.stopMonitoring();
        UTTERANCE_CALLBACKS.clear();
        ACTIVE_UTTERANCES.set(0);
        STREAM_SPLITTER.reset();
        streamingAllowed = false;
        streamingFirstSentenceDispatched = false;
        streamingDoneCallback = null;
        oneShotBargeInCallback = null;
        synchronized (QUEUE_LOCK) {
            INIT_PENDING_QUEUE.clear();
        }
        try {
            TextToSpeech tts = ttsInstance;
            if (tts != null) {
                tts.stop();
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isSpeechAllowed(Context ctx, boolean fromVoiceWake) {
        if (ctx == null) return false;
        boolean continuous = ConfigManager.isContinuousVoiceMode(ctx);
        String mode = ConfigManager.getTtsMode(ctx);
        if (!continuous) {
            if (ConfigManager.TTS_OFF.equalsIgnoreCase(mode)) {
                return false;
            }
            if (ConfigManager.TTS_HEADSET_ONLY.equalsIgnoreCase(mode) && !isHeadsetConnected(ctx)) {
                return false;
            }
            if (ConfigManager.TTS_VOICE_WAKE_ONLY.equalsIgnoreCase(mode) && !fromVoiceWake) {
                return false;
            }
            return true;
        }
        return !(ConfigManager.TTS_HEADSET_ONLY.equalsIgnoreCase(mode) && !isHeadsetConnected(ctx));
    }

    /**
     * 启动一轮 SSE 流式抢跑播报会话，并可挂入本次专属打断回调与播完回调。
     */
    public static void beginStreamingSpeech(
            Context ctx,
            boolean fromVoiceWake,
            Runnable onBargeIn,
            Runnable onAllDone
    ) {
        stopSpeaking();
        if (ctx != null) {
            lastAppCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        }
        streamingFromVoiceWake = fromVoiceWake;
        oneShotBargeInCallback = onBargeIn;
        streamingDoneCallback = onAllDone;
        streamingFirstSentenceDispatched = false;
        streamingAllowed = isSpeechAllowed(lastAppCtx, fromVoiceWake);
        if (!streamingAllowed) {
            streamingDoneCallback = null;
        }
    }

    /** 喂入 SSE 文本增量片段，命中句末标点即以 QUEUE_ADD 立即抢跑播报。 */
    public static void speakStreaming(String chunk) {
        speakStreaming(lastAppCtx, chunk);
    }

    public static void speakStreaming(Context ctx, String chunk) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            if (lastAppCtx == null) {
                lastAppCtx = app;
                streamingAllowed = isSpeechAllowed(app, streamingFromVoiceWake);
            }
        }
        if (!streamingAllowed || chunk == null || chunk.isEmpty()) {
            return;
        }
        List<String> sentences = STREAM_SPLITTER.append(chunk);
        for (String sentence : sentences) {
            int queueMode = streamingFirstSentenceDispatched
                    ? TextToSpeech.QUEUE_ADD
                    : TextToSpeech.QUEUE_FLUSH;
            streamingFirstSentenceDispatched = true;
            enqueueUtterance(lastAppCtx, sentence, queueMode, null);
        }
    }

    /** 结束流式文本输入，立即补播尾句并在全部播完后收尾。 */
    public static void flushStreamingSpeech() {
        flushStreamingSpeech(null);
    }

    public static void flushStreamingSpeech(Runnable onAllDone) {
        Runnable effectiveDone = onAllDone != null ? onAllDone : streamingDoneCallback;
        streamingDoneCallback = null;

        if (!streamingAllowed || lastAppCtx == null) {
            STREAM_SPLITTER.reset();
            postDone(effectiveDone);
            return;
        }
        String tail = STREAM_SPLITTER.flush();
        if (!tail.isEmpty()) {
            int queueMode = streamingFirstSentenceDispatched
                    ? TextToSpeech.QUEUE_ADD
                    : TextToSpeech.QUEUE_FLUSH;
            streamingFirstSentenceDispatched = true;
            enqueueUtterance(lastAppCtx, tail, queueMode, effectiveDone);
            return;
        }
        if (ACTIVE_UTTERANCES.get() <= 0) {
            VoiceBargeInController.stopMonitoring();
            postDone(effectiveDone);
        } else if (effectiveDone != null) {
            // 仍在播报前面的句子时，挂一个空标记在最后一个活跃句后兜底触发
            String markerId = "sm_tts_tail_" + UTTERANCE_SEQ.getAndIncrement();
            UTTERANCE_CALLBACKS.put(markerId, effectiveDone);
            enqueueSilentMarker(markerId);
        }
    }

    public static void speakIfAllowed(Context ctx, String text, boolean fromVoiceWake) {
        speakAndThen(ctx, text, fromVoiceWake, null);
    }

    public static void speakAndThen(Context ctx, String text, Runnable onDone) {
        speakAndThen(ctx, text, true, onDone);
    }

    public static void speakAndThen(Context ctx, String text, boolean fromVoiceWake, Runnable onDone) {
        if (ctx == null || text == null || text.trim().isEmpty()) {
            postDone(onDone);
            return;
        }
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        lastAppCtx = appCtx;
        if (!isSpeechAllowed(appCtx, fromVoiceWake)) {
            postDone(onDone);
            return;
        }

        List<String> sentences = StreamingSentenceSplitter.splitSentences(text);
        if (sentences.isEmpty()) {
            postDone(onDone);
            return;
        }

        // 全文按自然句切分连续播报，彻底取消 80/160 字硬截断
        for (int i = 0; i < sentences.size(); i++) {
            String sentence = sentences.get(i);
            int mode = (i == 0) ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            Runnable cb = (i == sentences.size() - 1) ? onDone : null;
            enqueueUtterance(appCtx, sentence, mode, cb);
        }
    }

    private static void enqueueUtterance(Context appCtx, String cleanSentence, int queueMode, Runnable onDone) {
        if (appCtx == null || cleanSentence == null || cleanSentence.isEmpty()) {
            postDone(onDone);
            return;
        }
        final String uttId = "sm_tts_" + UTTERANCE_SEQ.getAndIncrement();
        if (onDone != null) {
            UTTERANCE_CALLBACKS.put(uttId, onDone);
        }
        ACTIVE_UTTERANCES.incrementAndGet();
        ensureBargeInMonitorIfNeeded(appCtx);

        try {
            if (ttsInstance == null) {
                synchronized (FeedbackController.class) {
                    if (ttsInstance == null) {
                        synchronized (QUEUE_LOCK) {
                            INIT_PENDING_QUEUE.add(new QueuedSpeech(cleanSentence, queueMode, uttId));
                        }
                        ttsInstance = new TextToSpeech(appCtx, status -> {
                            TextToSpeech cur = ttsInstance;
                            if (status == TextToSpeech.SUCCESS && cur != null) {
                                configureTtsInstance(cur);
                                ttsReady = true;
                                drainInitPendingQueue(cur);
                            } else {
                                ttsReady = false;
                                failInitPendingQueue();
                            }
                        });
                        return;
                    }
                }
            }
            TextToSpeech cur = ttsInstance;
            if (ttsReady && cur != null) {
                int rc = cur.speak(cleanSentence, queueMode, null, uttId);
                if (rc != TextToSpeech.SUCCESS) {
                    onUtteranceFinished(uttId);
                }
            } else {
                synchronized (QUEUE_LOCK) {
                    INIT_PENDING_QUEUE.add(new QueuedSpeech(cleanSentence, queueMode, uttId));
                }
            }
        } catch (Throwable ignored) {
            onUtteranceFinished(uttId);
        }
    }

    private static void enqueueSilentMarker(String uttId) {
        try {
            TextToSpeech cur = ttsInstance;
            if (ttsReady && cur != null) {
                ACTIVE_UTTERANCES.incrementAndGet();
                int rc = cur.playSilentUtterance(1L, TextToSpeech.QUEUE_ADD, uttId);
                if (rc != TextToSpeech.SUCCESS) {
                    onUtteranceFinished(uttId);
                }
            } else {
                Runnable cb = UTTERANCE_CALLBACKS.remove(uttId);
                postDone(cb);
            }
        } catch (Throwable ignored) {
            Runnable cb = UTTERANCE_CALLBACKS.remove(uttId);
            postDone(cb);
        }
    }

    private static void drainInitPendingQueue(TextToSpeech tts) {
        List<QueuedSpeech> batch = new ArrayList<>();
        synchronized (QUEUE_LOCK) {
            while (!INIT_PENDING_QUEUE.isEmpty()) {
                batch.add(INIT_PENDING_QUEUE.poll());
            }
        }
        for (int i = 0; i < batch.size(); i++) {
            QueuedSpeech item = batch.get(i);
            int mode = (i == 0) ? item.queueMode : TextToSpeech.QUEUE_ADD;
            int rc = tts.speak(item.text, mode, null, item.utteranceId);
            if (rc != TextToSpeech.SUCCESS) {
                onUtteranceFinished(item.utteranceId);
            }
        }
    }

    private static void failInitPendingQueue() {
        List<QueuedSpeech> batch = new ArrayList<>();
        synchronized (QUEUE_LOCK) {
            while (!INIT_PENDING_QUEUE.isEmpty()) {
                batch.add(INIT_PENDING_QUEUE.poll());
            }
        }
        for (QueuedSpeech item : batch) {
            onUtteranceFinished(item.utteranceId);
        }
    }

    private static void ensureBargeInMonitorIfNeeded(Context appCtx) {
        Runnable bargeIn = oneShotBargeInCallback != null ? oneShotBargeInCallback : activeBargeInCallback;
        if (bargeIn == null || appCtx == null || VoiceBargeInController.isMonitoring()) {
            return;
        }
        VoiceBargeInController.startMonitoring(appCtx, () -> {
            Runnable cb = oneShotBargeInCallback != null ? oneShotBargeInCallback : activeBargeInCallback;
            stopSpeaking();
            if (cb != null) {
                MAIN.post(cb);
            }
        });
    }

    private static void configureTtsInstance(TextToSpeech tts) {
        try {
            tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {}

                @Override
                public void onDone(String utteranceId) {
                    onUtteranceFinished(utteranceId);
                }

                @Override
                public void onError(String utteranceId) {
                    onUtteranceFinished(utteranceId);
                }

                @Override
                public void onStop(String utteranceId, boolean interrupted) {
                    if (utteranceId != null) {
                        UTTERANCE_CALLBACKS.remove(utteranceId);
                    }
                    if (ACTIVE_UTTERANCES.decrementAndGet() <= 0) {
                        ACTIVE_UTTERANCES.set(0);
                        VoiceBargeInController.stopMonitoring();
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void onUtteranceFinished(String utteranceId) {
        if (ACTIVE_UTTERANCES.decrementAndGet() <= 0) {
            ACTIVE_UTTERANCES.set(0);
            VoiceBargeInController.stopMonitoring();
        }
        if (utteranceId == null) return;
        Runnable cb = UTTERANCE_CALLBACKS.remove(utteranceId);
        postDone(cb);
    }

    private static void postDone(Runnable cb) {
        if (cb != null) {
            MAIN.post(cb);
        }
    }
}
