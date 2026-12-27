package io.github.shellmind;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 播报期语音打断控制器 (VoiceBargeInController)：
 * 在 TTS 播报期间后台开启低延迟 AudioRecord，优先走 VOICE_COMMUNICATION 并挂载系统
 * AcousticEchoCanceler (AEC) 抑制扬声器回声；结合纯 Java 短时能量 + 过零率 + 自适应底噪门限
 * VAD 检测持续人声，命中后立即停止监听并回调 onBargeInDetected() 停掉 TTS 无缝切入收音。
 */
public final class VoiceBargeInController {

    public static final int SAMPLE_RATE_HZ = 16_000;
    public static final int FRAME_SAMPLES = 320; // 20ms @ 16kHz

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final AtomicBoolean MONITORING = new AtomicBoolean(false);

    private static volatile Thread monitorThread;
    private static volatile AudioRecord activeRecord;
    private static volatile AcousticEchoCanceler activeAec;

    private VoiceBargeInController() {}

    public interface BargeInListener {
        void onBargeInDetected();

        default void onMonitorError(String reason) {}
    }

    /** 单帧 VAD 检测输出，供纯 JVM 单元测试断言。 */
    public static final class VadFrameResult {
        public final boolean speechDetected;
        public final boolean bargeInTriggered;
        public final double frameRms;
        public final double zeroCrossingRate;
        public final double noiseFloorRms;
        public final double thresholdRms;
        public final int consecutiveSpeechFrames;

        public VadFrameResult(
                boolean speechDetected,
                boolean bargeInTriggered,
                double frameRms,
                double zeroCrossingRate,
                double noiseFloorRms,
                double thresholdRms,
                int consecutiveSpeechFrames
        ) {
            this.speechDetected = speechDetected;
            this.bargeInTriggered = bargeInTriggered;
            this.frameRms = frameRms;
            this.zeroCrossingRate = zeroCrossingRate;
            this.noiseFloorRms = noiseFloorRms;
            this.thresholdRms = thresholdRms;
            this.consecutiveSpeechFrames = consecutiveSpeechFrames;
        }
    }

    /**
     * 纯 Java 短时能量 + 过零率 + 自适应底噪门限 VAD 检测器（零 Android 依赖，可独立单测）。
     */
    public static final class AdaptiveVadDetector {

        public static final double DEFAULT_INITIAL_NOISE_FLOOR_RMS = 180.0;
        public static final double DEFAULT_MIN_SPEECH_RMS = 650.0;
        public static final double DEFAULT_SNR_MULTIPLIER = 2.6;
        public static final double DEFAULT_MIN_ZCR = 0.015;
        public static final double DEFAULT_MAX_ZCR = 0.55;
        public static final int DEFAULT_TRIGGER_FRAMES = 4;
        public static final int DEFAULT_WARMUP_FRAMES = 5;
        public static final double DEFAULT_NOISE_EMA_ALPHA = 0.12;

        private static final double MIN_NOISE_FLOOR_RMS = 40.0;
        private static final double MAX_NOISE_FLOOR_RMS = 6000.0;

        private final double initialNoiseFloorRms;
        private final double minSpeechRms;
        private final double snrMultiplier;
        private final double minZcr;
        private final double maxZcr;
        private final int triggerFrames;
        private final int warmupFrames;
        private final double noiseEmaAlpha;

        private double noiseFloorRms;
        private int consecutiveSpeechFrames;
        private int processedFrames;

        public AdaptiveVadDetector() {
            this(
                    DEFAULT_INITIAL_NOISE_FLOOR_RMS,
                    DEFAULT_MIN_SPEECH_RMS,
                    DEFAULT_SNR_MULTIPLIER,
                    DEFAULT_MIN_ZCR,
                    DEFAULT_MAX_ZCR,
                    DEFAULT_TRIGGER_FRAMES,
                    DEFAULT_WARMUP_FRAMES,
                    DEFAULT_NOISE_EMA_ALPHA
            );
        }

        public AdaptiveVadDetector(
                double initialNoiseFloorRms,
                double minSpeechRms,
                double snrMultiplier,
                double minZcr,
                double maxZcr,
                int triggerFrames,
                int warmupFrames,
                double noiseEmaAlpha
        ) {
            this.initialNoiseFloorRms = clampDouble(initialNoiseFloorRms, MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS);
            this.minSpeechRms = Math.max(100.0, minSpeechRms);
            this.snrMultiplier = Math.max(1.2, snrMultiplier);
            this.minZcr = Math.max(0.0, minZcr);
            this.maxZcr = Math.min(1.0, Math.max(this.minZcr, maxZcr));
            this.triggerFrames = Math.max(1, triggerFrames);
            this.warmupFrames = Math.max(0, warmupFrames);
            this.noiseEmaAlpha = clampDouble(noiseEmaAlpha, 0.01, 0.5);
            reset();
        }

        public synchronized void reset() {
            this.noiseFloorRms = this.initialNoiseFloorRms;
            this.consecutiveSpeechFrames = 0;
            this.processedFrames = 0;
        }

        public synchronized double getNoiseFloorRms() {
            return noiseFloorRms;
        }

        public synchronized int getConsecutiveSpeechFrames() {
            return consecutiveSpeechFrames;
        }

        public synchronized int getProcessedFrames() {
            return processedFrames;
        }

        public synchronized VadFrameResult processFrame(short[] pcm) {
            return processFrame(pcm, pcm == null ? 0 : pcm.length);
        }

        public synchronized VadFrameResult processFrame(short[] pcm, int length) {
            int n = pcm == null ? 0 : Math.min(pcm.length, Math.max(0, length));
            double rms = computeRms(pcm, n);
            double zcr = computeZeroCrossingRate(pcm, n);
            processedFrames++;

            if (processedFrames <= warmupFrames) {
                // 起播保护窗：快速校准当前环境与扬声器残余回声底噪，避免 TTS 首音节误打断自己
                double warmupAlpha = processedFrames == 1 ? 0.5 : 0.32;
                noiseFloorRms = clampDouble(
                        noiseFloorRms * (1.0 - warmupAlpha) + rms * warmupAlpha,
                        MIN_NOISE_FLOOR_RMS,
                        MAX_NOISE_FLOOR_RMS
                );
                consecutiveSpeechFrames = 0;
                double threshold = Math.max(minSpeechRms, noiseFloorRms * snrMultiplier);
                return new VadFrameResult(false, false, rms, zcr, noiseFloorRms, threshold, 0);
            }

            double threshold = Math.max(minSpeechRms, noiseFloorRms * snrMultiplier);
            boolean zcrInVoiceBand = zcr >= minZcr && zcr <= maxZcr;
            boolean speech = n > 0 && rms >= threshold && zcrInVoiceBand;

            if (speech) {
                consecutiveSpeechFrames++;
            } else {
                consecutiveSpeechFrames = 0;
                // 仅在非人声帧缓慢跟踪底噪变化，防止人声或短促峰值抬高门限
                double target = Math.min(rms, threshold * 0.9);
                noiseFloorRms = clampDouble(
                        noiseFloorRms * (1.0 - noiseEmaAlpha) + target * noiseEmaAlpha,
                        MIN_NOISE_FLOOR_RMS,
                        MAX_NOISE_FLOOR_RMS
                );
            }

            boolean triggered = consecutiveSpeechFrames >= triggerFrames;
            return new VadFrameResult(
                    speech,
                    triggered,
                    rms,
                    zcr,
                    noiseFloorRms,
                    threshold,
                    consecutiveSpeechFrames
            );
        }

        public static double computeRms(short[] pcm, int length) {
            if (pcm == null || length <= 0) return 0.0;
            int n = Math.min(pcm.length, length);
            if (n <= 0) return 0.0;
            double sumSq = 0.0;
            for (int i = 0; i < n; i++) {
                double s = pcm[i];
                sumSq += s * s;
            }
            return Math.sqrt(sumSq / n);
        }

        public static double computeZeroCrossingRate(short[] pcm, int length) {
            if (pcm == null || length <= 1) return 0.0;
            int n = Math.min(pcm.length, length);
            if (n <= 1) return 0.0;
            int crossings = 0;
            for (int i = 1; i < n; i++) {
                if ((pcm[i - 1] >= 0 && pcm[i] < 0) || (pcm[i - 1] < 0 && pcm[i] >= 0)) {
                    crossings++;
                }
            }
            return (double) crossings / (n - 1);
        }

        private static double clampDouble(double v, double min, double max) {
            return Math.max(min, Math.min(max, v));
        }
    }

    public static boolean hasRecordAudioPermission(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isMonitoring() {
        return MONITORING.get();
    }

    public static boolean startMonitoring(Context ctx, BargeInListener listener) {
        return startMonitoring(ctx, new AdaptiveVadDetector(), listener);
    }

    public static boolean startMonitoring(
            Context ctx,
            AdaptiveVadDetector detector,
            BargeInListener listener
    ) {
        if (ctx == null || listener == null) return false;
        if (!hasRecordAudioPermission(ctx)) {
            postError(listener, "未授予麦克风权限，跳过播报期打断监听");
            return false;
        }
        stopMonitoring();

        final AdaptiveVadDetector vad = detector != null ? detector : new AdaptiveVadDetector();
        vad.reset();
        final AudioRecord record = createBestAudioRecord();
        if (record == null) {
            postError(listener, "麦克风音频通道初始化失败");
            return false;
        }

        AcousticEchoCanceler aec = null;
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(record.getAudioSessionId());
                if (aec != null) {
                    aec.setEnabled(true);
                }
            }
        } catch (Throwable ignored) {
            aec = null;
        }

        final AtomicBoolean fired = new AtomicBoolean(false);
        final AcousticEchoCanceler boundAec = aec;

        synchronized (LOCK) {
            activeRecord = record;
            activeAec = boundAec;
            MONITORING.set(true);

            Thread t = new Thread(() -> {
                short[] frame = new short[FRAME_SAMPLES];
                try {
                    record.startRecording();
                    while (MONITORING.get() && !Thread.currentThread().isInterrupted()) {
                        int read = record.read(frame, 0, frame.length);
                        if (read <= 0) {
                            if (read == AudioRecord.ERROR_INVALID_OPERATION
                                    || read == AudioRecord.ERROR_BAD_VALUE
                                    || read == AudioRecord.ERROR_DEAD_OBJECT) {
                                break;
                            }
                            continue;
                        }
                        VadFrameResult res = vad.processFrame(frame, read);
                        if (res.bargeInTriggered && fired.compareAndSet(false, true)) {
                            MONITORING.set(false);
                            MAIN.post(listener::onBargeInDetected);
                            break;
                        }
                    }
                } catch (Throwable err) {
                    if (MONITORING.get()) {
                        postError(listener, err.getMessage() != null ? err.getMessage() : "打断监听异常");
                    }
                } finally {
                    releaseAudioResources(record, boundAec);
                }
            }, "sm-voice-barge-in");
            t.setDaemon(true);
            monitorThread = t;
            t.start();
        }
        return true;
    }

    public static void stopMonitoring() {
        AudioRecord rec;
        AcousticEchoCanceler aec;
        Thread t;
        synchronized (LOCK) {
            MONITORING.set(false);
            rec = activeRecord;
            aec = activeAec;
            t = monitorThread;
            activeRecord = null;
            activeAec = null;
            monitorThread = null;
        }
        if (t != null) {
            try {
                t.interrupt();
            } catch (Throwable ignored) {}
        }
        releaseAudioResources(rec, aec);
    }

    private static AudioRecord createBestAudioRecord() {
        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBuf <= 0) {
            minBuf = FRAME_SAMPLES * 4;
        }
        int bufSize = Math.max(minBuf * 2, FRAME_SAMPLES * 8);
        int[] sources = {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
        };
        for (int src : sources) {
            AudioRecord candidate = null;
            try {
                candidate = new AudioRecord(
                        src,
                        SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                );
                if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
                    return candidate;
                }
            } catch (Throwable ignored) {}
            if (candidate != null) {
                try {
                    candidate.release();
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static void releaseAudioResources(AudioRecord rec, AcousticEchoCanceler aec) {
        synchronized (LOCK) {
            if (activeRecord == rec) activeRecord = null;
            if (activeAec == aec) activeAec = null;
        }
        if (aec != null) {
            try {
                aec.setEnabled(false);
            } catch (Throwable ignored) {}
            try {
                aec.release();
            } catch (Throwable ignored) {}
        }
        if (rec != null) {
            try {
                if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop();
                }
            } catch (Throwable ignored) {}
            try {
                rec.release();
            } catch (Throwable ignored) {}
        }
    }

    private static void postError(BargeInListener listener, String reason) {
        if (listener == null) return;
        MAIN.post(() -> listener.onMonitorError(reason != null ? reason : ""));
    }
}
