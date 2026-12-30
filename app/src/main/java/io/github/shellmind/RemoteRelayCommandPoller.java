package io.github.shellmind;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 公网 frp / 远程加密双向反向指令监听与安全执行引擎 (RemoteRelayCommandPoller)：
 * 1. 仅在手机已配对且处于远程公网（或已连接）非隐身态时运行，通过 exo-e2ee-v1 加密网关长轮询拉取电脑反向指令：
 *    - 拉取：GET /api/exoskeleton/mobile/relay/pull?deviceId=<deviceId>&waitMs=25000
 *    - 回执：POST /api/exoskeleton/mobile/relay/result
 *      请求体：{ deviceId, commandId, ok, result?, error?, blockedBySafetyGuard? }
 * 2. 指令分发：
 *    - "ping" / "status"：毫秒级回报在线态、电量、真实网络通路与后台副屏就绪态；
 *    - "decision_push"：实时刷新/弹出待拍板卡片并通知提醒，出门在外 3 秒放行电脑卡住的任务；
 *    - "ocr" / "background_task" / "mobile_action"：严格经过支付/密码/银行/隐身物理红线守卫后
 *      再转发至 ShellMind 离线中文 OCR / 后台副屏 / 本机执行器，触发红线必拦截并上报 blockedBySafetyGuard: true；
 * 3. 省电与断网容错纪律：
 *    - 严格指数退避：2s -> 5s -> 15s -> 30s；
 *    - 无网络时阻塞挂起绝不死循环刷电，网络恢复瞬间唤醒；
 *    - 断开/取消配对/进入隐身模式立即中断线程清理资源。
 */
public final class RemoteRelayCommandPoller {

    public static final String PATH_RELAY_PULL = "/api/exoskeleton/mobile/relay/pull";
    public static final String PATH_RELAY_ACK = "/api/exoskeleton/mobile/relay/ack";
    public static final String PATH_RELAY_RESULT = "/api/exoskeleton/mobile/relay/result";
    public static final String STATUS_UNKNOWN_INTERRUPTED = "unknown_interrupted";
    public static final String JOURNAL_STATE_IN_PROGRESS = "in_progress";
    public static final String JOURNAL_STATE_TERMINAL_PENDING = "terminal_pending_report";
    public static final String JOURNAL_STATE_REPORTED = "reported";
    private static final String JOURNAL_FILE_NAME = "exo_relay_command_journal_v1.json";
    public static final int DEFAULT_WAIT_MS = 25_000;
    public static final int DEFAULT_READ_TIMEOUT_BUFFER_MS = 8_000;
    public static final long[] BACKOFF_STEPS_MS = { 2_000L, 5_000L, 15_000L, 30_000L };
    private static final int MAX_PROCESSED_COMMAND_CACHE = 256;

    public static final class RelayCommand {
        public final String commandId;
        public final String commandType;
        public final JSONObject payload;
        public final String createdAt;

        public RelayCommand(String commandId, String commandType, JSONObject payload, String createdAt) {
            this.commandId = commandId != null ? commandId.trim() : "";
            this.commandType = commandType != null ? commandType.trim().toLowerCase(Locale.ROOT) : "";
            this.payload = payload != null ? payload : new JSONObject();
            this.createdAt = createdAt != null ? createdAt.trim() : "";
        }
    }

    public static final class SafetyGuardVerdict {
        public final boolean blocked;
        public final String reason;

        public SafetyGuardVerdict(boolean blocked, String reason) {
            this.blocked = blocked;
            this.reason = reason != null ? reason.trim() : "";
        }

        public static SafetyGuardVerdict allow() {
            return new SafetyGuardVerdict(false, "");
        }

        public static SafetyGuardVerdict block(String reason) {
            return new SafetyGuardVerdict(true,
                    (reason != null && !reason.trim().isEmpty())
                            ? reason.trim()
                            : "检测到支付/密码或敏感保护页面，安全守卫已自动拦截");
        }
    }

    public static final class ExecutionOutcome {
        public final boolean ok;
        public final JSONObject result;
        public final String error;
        public final boolean blockedBySafetyGuard;
        public final String status;
        public final long completedAtMs;

        public ExecutionOutcome(boolean ok, JSONObject result, String error, boolean blockedBySafetyGuard) {
            this(ok, result, error, blockedBySafetyGuard, "", System.currentTimeMillis());
        }

        public ExecutionOutcome(
                boolean ok,
                JSONObject result,
                String error,
                boolean blockedBySafetyGuard,
                String status,
                long completedAtMs
        ) {
            this.ok = ok;
            this.result = result;
            this.error = error != null ? error.trim() : "";
            this.blockedBySafetyGuard = blockedBySafetyGuard;
            this.status = status != null ? status.trim() : "";
            this.completedAtMs = completedAtMs > 0L ? completedAtMs : System.currentTimeMillis();
        }

        public static ExecutionOutcome success(JSONObject result) {
            return new ExecutionOutcome(true, result != null ? result : new JSONObject(), "", false, "", System.currentTimeMillis());
        }

        public static ExecutionOutcome failure(String error) {
            return new ExecutionOutcome(false, null,
                    (error != null && !error.trim().isEmpty()) ? error.trim() : "command_failed",
                    false, "", System.currentTimeMillis());
        }

        public static ExecutionOutcome blocked(String reason) {
            return new ExecutionOutcome(false, null,
                    (reason != null && !reason.trim().isEmpty())
                            ? reason.trim()
                            : "检测到敏感支付/密码页面，已由安全守卫物理拦截",
                    true, "", System.currentTimeMillis());
        }

        public static ExecutionOutcome unknownInterrupted(String reason) {
            return new ExecutionOutcome(false, null,
                    (reason != null && !reason.trim().isEmpty())
                            ? reason.trim()
                            : "上次执行该指令途中手机进程中断，执行结果未知，已阻止自动重跑以免重复副作用，请核对后决定",
                    false, STATUS_UNKNOWN_INTERRUPTED, System.currentTimeMillis());
        }
    }

    /**
     * 持久化指令执行账本记录（跨进程重启不丢，杜绝切网丢回执与重复执行副作用）。
     */
    public static final class CommandJournalEntry {
        public final String commandId;
        public final String commandType;
        public final String state; // in_progress | terminal_pending_report | reported
        public final boolean ok;
        public final JSONObject result;
        public final String error;
        public final boolean blockedBySafetyGuard;
        public final String resultStatus;
        public final long updatedAtMs;
        public final long completedAtMs;

        public CommandJournalEntry(
                String commandId,
                String commandType,
                String state,
                boolean ok,
                JSONObject result,
                String error,
                boolean blockedBySafetyGuard,
                String resultStatus,
                long updatedAtMs,
                long completedAtMs
        ) {
            this.commandId = commandId != null ? commandId.trim() : "";
            this.commandType = commandType != null ? commandType.trim().toLowerCase(Locale.ROOT) : "";
            this.state = state != null ? state.trim() : JOURNAL_STATE_IN_PROGRESS;
            this.ok = ok;
            this.result = result;
            this.error = error != null ? error.trim() : "";
            this.blockedBySafetyGuard = blockedBySafetyGuard;
            this.resultStatus = resultStatus != null ? resultStatus.trim() : "";
            this.updatedAtMs = updatedAtMs > 0L ? updatedAtMs : System.currentTimeMillis();
            this.completedAtMs = Math.max(0L, completedAtMs);
        }

        public boolean isTerminal() {
            return JOURNAL_STATE_TERMINAL_PENDING.equals(state) || JOURNAL_STATE_REPORTED.equals(state);
        }

        public ExecutionOutcome toExecutionOutcome() {
            return new ExecutionOutcome(ok, result, error, blockedBySafetyGuard, resultStatus, completedAtMs);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("commandId", commandId);
                o.put("commandType", commandType);
                o.put("state", state);
                o.put("ok", ok);
                if (result != null && !blockedBySafetyGuard) o.put("result", result);
                if (!error.isEmpty()) o.put("error", error);
                if (blockedBySafetyGuard) o.put("blockedBySafetyGuard", true);
                if (!resultStatus.isEmpty()) o.put("resultStatus", resultStatus);
                o.put("updatedAtMs", updatedAtMs);
                if (completedAtMs > 0L) o.put("completedAtMs", completedAtMs);
            } catch (Throwable ignored) {}
            return o;
        }

        public static CommandJournalEntry fromJson(JSONObject o) {
            if (o == null) return null;
            String cid = o.optString("commandId", "").trim();
            if (cid.isEmpty()) return null;
            return new CommandJournalEntry(
                    cid,
                    o.optString("commandType", ""),
                    o.optString("state", JOURNAL_STATE_IN_PROGRESS),
                    o.optBoolean("ok", false),
                    o.optJSONObject("result"),
                    o.optString("error", ""),
                    o.optBoolean("blockedBySafetyGuard", false),
                    o.optString("resultStatus", ""),
                    o.optLong("updatedAtMs", 0L),
                    o.optLong("completedAtMs", 0L));
        }
    }

    /**
     * 指令持久化状态与待回传队列接口（线上落地文件原子写入，单测可直测跨重启文件持久化）。
     */
    public interface CommandJournalStore {
        CommandJournalEntry get(String commandId);
        void put(CommandJournalEntry entry);
        List<CommandJournalEntry> listPendingReports();

        /**
         * 原子 Check-Then-Act 认领接口：若 commandId 尚不存在，原子写入 entry 并返回 null；
         * 若已存在，保持原记录不变并返回已有条目。
         */
        default CommandJournalEntry putIfAbsent(CommandJournalEntry entry) {
            synchronized (this) {
                if (entry == null || entry.commandId.isEmpty()) return null;
                CommandJournalEntry prev = get(entry.commandId);
                if (prev != null) return prev;
                put(entry);
                return null;
            }
        }

        /**
         * 用于进程内在途并发去重锁的账本作用域标识（共享同一底层文件的包装器返回相同 key）。
         */
        default String journalScopeKey() {
            return "mem@" + System.identityHashCode(this);
        }
    }

    /**
     * 基于文件原子重命名的轻量持久化账本（进程被杀重启后 100% 保留 in_progress 与待重发终态结果）。
     */
    static final class PairedJournal implements CommandJournalStore {
        private final CommandJournalStore local,legacy;
        PairedJournal(CommandJournalStore local,CommandJournalStore legacy) {
            this.local=local;this.legacy=legacy;
        }
        static String fileName(ExoHostProfileStore.HostProfile pair) {
            String scope=pair.hostId+"\n"+pair.keyId;
            return "exo_relay_pair_"+java.util.UUID.nameUUIDFromBytes(
                    scope.getBytes(java.nio.charset.StandardCharsets.UTF_8))+".json";
        }
        @Override public synchronized CommandJournalEntry get(String id) {
            CommandJournalEntry entry=local.get(id);
            if(entry!=null)return entry;
            CommandJournalEntry old=legacy.get(id);
            // Reports are idempotently stored in each computer's own inbox. Legacy
            // command results carry no computer identity and must not be forwarded.
            if(old==null || DesktopReports.TYPE.equals(old.commandType))return null;
            return new CommandJournalEntry(id,"legacy",JOURNAL_STATE_IN_PROGRESS,
                    false,null,"",false,"",0,0);
        }
        @Override public synchronized void put(CommandJournalEntry entry){local.put(entry);}
        @Override public synchronized CommandJournalEntry putIfAbsent(CommandJournalEntry entry) {
            if (entry == null || entry.commandId.isEmpty()) return null;
            CommandJournalEntry existing = get(entry.commandId);
            if (existing != null) return existing;
            return local.putIfAbsent(entry);
        }
        @Override public List<CommandJournalEntry> listPendingReports(){return local.listPendingReports();}
        @Override public String journalScopeKey() { return local.journalScopeKey(); }
    }

    public static final class FileCommandJournalStore implements CommandJournalStore {
        private static final java.util.concurrent.ConcurrentHashMap<String, FileCommandJournalStore> SHARED_STORES =
                new java.util.concurrent.ConcurrentHashMap<>();

        private final File file;
        private final String canonicalScopeKey;
        private final LinkedHashMap<String, CommandJournalEntry> entries = new LinkedHashMap<>();

        public FileCommandJournalStore(File file) {
            this.file = file;
            String key;
            try {
                key = file != null ? file.getCanonicalPath() : ("file@" + System.identityHashCode(this));
            } catch (Throwable ignored) {
                key = file != null ? file.getAbsolutePath() : ("file@" + System.identityHashCode(this));
            }
            this.canonicalScopeKey = "file:" + key;
            loadFromDiskLocked();
        }

        public static FileCommandJournalStore forContext(Context ctx) {
            File base = (ctx != null && ctx.getFilesDir() != null)
                    ? ctx.getFilesDir()
                    : new File(System.getProperty("java.io.tmpdir", "."));
            return new FileCommandJournalStore(new File(base, JOURNAL_FILE_NAME));
        }

        /**
         * 进程内按规范化路径共享同一份持久化账本实例（HTTP 轮询与全双工 WS 实时流共用同一把锁与文件，
         * 彻底杜绝通道切换瞬间重复执行同一 commandId）。
         */
        public static FileCommandJournalStore sharedForContext(Context ctx) {
            return sharedFile(ctx,JOURNAL_FILE_NAME);
        }

        static CommandJournalStore forPair(Context ctx,ExoHostProfileStore.HostProfile pair) {
            if(pair==null)return new InMemoryCommandJournalStore();
            return new PairedJournal(sharedFile(ctx,PairedJournal.fileName(pair)),sharedForContext(ctx));
        }

        private static FileCommandJournalStore sharedFile(Context ctx,String filename) {
            File base = (ctx != null && ctx.getFilesDir() != null)
                    ? ctx.getFilesDir()
                    : new File(System.getProperty("java.io.tmpdir", "."));
            File target = new File(base, filename);
            String key;
            try {
                key = target.getCanonicalPath();
            } catch (Throwable ignored) {
                key = target.getAbsolutePath();
            }
            return SHARED_STORES.computeIfAbsent(key, k -> new FileCommandJournalStore(target));
        }

        @Override
        public synchronized CommandJournalEntry get(String commandId) {
            if (commandId == null || commandId.trim().isEmpty()) return null;
            return entries.get(commandId.trim());
        }

        @Override
        public synchronized void put(CommandJournalEntry entry) {
            if (entry == null || entry.commandId.isEmpty()) return;
            entries.put(entry.commandId, entry);
            pruneReportedLocked();
            saveToDiskLocked();
        }

        @Override
        public synchronized CommandJournalEntry putIfAbsent(CommandJournalEntry entry) {
            if (entry == null || entry.commandId.isEmpty()) return null;
            CommandJournalEntry prev = entries.get(entry.commandId);
            if (prev != null) return prev;
            entries.put(entry.commandId, entry);
            pruneReportedLocked();
            saveToDiskLocked();
            return null;
        }

        @Override
        public String journalScopeKey() {
            return canonicalScopeKey;
        }

        @Override
        public synchronized List<CommandJournalEntry> listPendingReports() {
            List<CommandJournalEntry> out = new ArrayList<>();
            for (CommandJournalEntry e : entries.values()) {
                if (e != null && JOURNAL_STATE_TERMINAL_PENDING.equals(e.state)) {
                    out.add(e);
                }
            }
            return out;
        }

        private void pruneReportedLocked() {
            // 绝不淘汰尚未成功回传的 terminal_pending_report；仅当总量超限时清理最旧的已确认 reported 条目
            if (entries.size() <= MAX_PROCESSED_COMMAND_CACHE) return;
            Iterator<Map.Entry<String, CommandJournalEntry>> it = entries.entrySet().iterator();
            while (entries.size() > MAX_PROCESSED_COMMAND_CACHE && it.hasNext()) {
                Map.Entry<String, CommandJournalEntry> cur = it.next();
                if (cur.getValue() != null && JOURNAL_STATE_REPORTED.equals(cur.getValue().state)) {
                    it.remove();
                }
            }
        }

        private void loadFromDiskLocked() {
            if (file == null || !file.exists()) return;
            try {
                String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                if (raw.isEmpty()) return;
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    CommandJournalEntry e = CommandJournalEntry.fromJson(arr.optJSONObject(i));
                    if (e != null) entries.put(e.commandId, e);
                }
            } catch (Throwable ignored) {}
        }

        private void saveToDiskLocked() {
            if (file == null) return;
            try {
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                }
                JSONArray arr = new JSONArray();
                for (CommandJournalEntry e : entries.values()) {
                    if (e != null) arr.put(e.toJson());
                }
                byte[] bytes = arr.toString().getBytes(StandardCharsets.UTF_8);
                File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(bytes);
                    fos.flush();
                }
                if (!tmp.renameTo(file)) {
                    try (FileOutputStream fos = new FileOutputStream(file)) {
                        fos.write(bytes);
                        fos.flush();
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 内存型账本（用于未提供持久化目录时的轻量单测）。
     */
    public static final class InMemoryCommandJournalStore implements CommandJournalStore {
        private final LinkedHashMap<String, CommandJournalEntry> entries = new LinkedHashMap<>();

        @Override
        public synchronized CommandJournalEntry get(String commandId) {
            if (commandId == null || commandId.trim().isEmpty()) return null;
            return entries.get(commandId.trim());
        }

        @Override
        public synchronized void put(CommandJournalEntry entry) {
            if (entry == null || entry.commandId.isEmpty()) return;
            entries.put(entry.commandId, entry);
        }

        @Override
        public synchronized CommandJournalEntry putIfAbsent(CommandJournalEntry entry) {
            if (entry == null || entry.commandId.isEmpty()) return null;
            CommandJournalEntry prev = entries.get(entry.commandId);
            if (prev != null) return prev;
            entries.put(entry.commandId, entry);
            return null;
        }

        @Override
        public synchronized List<CommandJournalEntry> listPendingReports() {
            List<CommandJournalEntry> out = new ArrayList<>();
            for (CommandJournalEntry e : entries.values()) {
                if (e != null && JOURNAL_STATE_TERMINAL_PENDING.equals(e.state)) {
                    out.add(e);
                }
            }
            return out;
        }
    }

    /**
     * 反向通道传输接口（默认走 ExoRemoteClient E2EE 网关，单测可直连回环 ServerSocket）。
     */
    public interface RelayTransport {
        ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs);
        ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody);

        default ExoRemoteClient.EngineJsonResponse ackCommand(JSONObject ackBody) {
            return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "NONE", "", true, "");
        }

        /**
         * 进入隐身模式、锁屏 Doze 或主动停机时立刻中止在途阻塞读，防止后台偷跑耗电。
         */
        default void abortInFlight() {}
    }

    /**
     * 反向指令本地能力执行器（默认接 ShellMind 离线 OCR / 后台副屏 / 状态采集 / 决策推送）。
     */
    public interface CommandExecutor {
        ExecutionOutcome execute(RelayCommand cmd);
    }

    /**
     * 网络可达状态、省电 Doze 状态与设备/配对前置条件提供器。
     */
    public interface RuntimeConditionProvider {
        boolean isPairedAndEnabled();
        boolean isNetworkAvailable();
        String getDeviceId();

        default boolean isDeviceInDozeOrIdle() {
            return false;
        }
    }

    /**
     * 可注入休眠器（单测中无需真实等待 30 秒即可精确校验 2s -> 5s -> 15s -> 30s 退避序列）。
     */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public interface AckSender {
        void sendAck(String deviceId, String commandId, long receivedAtMs);
    }

    public interface ResultSender {
        boolean sendResult(String deviceId, String commandId, ExecutionOutcome outcome);
    }

    @FunctionalInterface
    interface MobileOpInvoker {
        JSONObject invoke(Context app, String normalizedOp, JSONObject args);
    }

    private static volatile MobileOpInvoker sMobileOpInvoker = BgVirtualDisplayManager::executeMobileOp;

    static void setMobileOpInvokerForTest(MobileOpInvoker invoker) {
        sMobileOpInvoker = invoker != null ? invoker : BgVirtualDisplayManager::executeMobileOp;
    }

    static void resetMobileOpInvokerForTest() {
        sMobileOpInvoker = BgVirtualDisplayManager::executeMobileOp;
    }

    private static volatile RemoteRelayCommandPoller sActivePoller;
    private static volatile boolean sSuppressedByFullDuplexStream = false;
    private static final Object SINGLETON_LOCK = new Object();
    private static final Set<String> ACTIVE_IN_FLIGHT_COMMANDS =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    private final RuntimeConditionProvider conditionProvider;
    private final RelayTransport transport;
    private final CommandExecutor executor;
    private final Sleeper sleeper;
    private final int waitMs;
    private final CommandJournalStore journalStore;
    private ExoHostProfileStore.HostProfile pairedHost;
    private Runnable replyPulse;
    private Context powerReceiverContext;
    private BroadcastReceiver powerStateReceiver;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean waitingForNetwork = new AtomicBoolean(false);
    private final AtomicBoolean waitingForDoze = new AtomicBoolean(false);
    private final Object networkWaitLock = new Object();

    private volatile Thread workerThread;
    private volatile int consecutiveFailures = 0;
    private volatile long lastPullSuccessAtMs = 0L;
    private volatile String lastPullError = "";
    private volatile boolean lastPullReplaced = false;
    private volatile boolean lastPullClosed = false;

    public RemoteRelayCommandPoller(
            RuntimeConditionProvider conditionProvider,
            RelayTransport transport,
            CommandExecutor executor,
            Sleeper sleeper,
            int waitMs
    ) {
        this(conditionProvider, transport, executor, sleeper, waitMs, new InMemoryCommandJournalStore());
    }

    public RemoteRelayCommandPoller(
            RuntimeConditionProvider conditionProvider,
            RelayTransport transport,
            CommandExecutor executor,
            Sleeper sleeper,
            int waitMs,
            CommandJournalStore journalStore
    ) {
        if (conditionProvider == null) throw new IllegalArgumentException("conditionProvider required");
        if (transport == null) throw new IllegalArgumentException("transport required");
        if (executor == null) throw new IllegalArgumentException("executor required");
        this.conditionProvider = conditionProvider;
        this.transport = transport;
        this.executor = executor;
        this.sleeper = sleeper != null ? sleeper : Thread::sleep;
        this.waitMs = clampWaitMs(waitMs);
        this.journalStore = journalStore != null ? journalStore : new InMemoryCommandJournalStore();
    }

    public static int clampWaitMs(int rawWaitMs) {
        if (rawWaitMs <= 0) return DEFAULT_WAIT_MS;
        return Math.max(1_000, Math.min(30_000, rawWaitMs));
    }

    /**
     * 计算指数退避毫秒数：2s -> 5s -> 15s -> 30s（上限封顶 30s）。
     */
    public static long computeBackoffMs(int consecutiveFailureCount) {
        if (consecutiveFailureCount <= 0) return BACKOFF_STEPS_MS[0];
        int idx = Math.min(consecutiveFailureCount - 1, BACKOFF_STEPS_MS.length - 1);
        return BACKOFF_STEPS_MS[idx];
    }

    /**
     * 构造标准的反向拉取内层路径：/api/exoskeleton/mobile/relay/pull?deviceId=<deviceId>&waitMs=<waitMs>
     */
    public static String buildPullPath(String deviceId, int waitMs) {
        return buildPullPath(deviceId, waitMs, "", "");
    }

    /**
     * 构造带设备名与版本号的反向拉取路径（与电脑端 daemon/mobile-relay.mjs 参数 100% 对齐）。
     */
    public static String buildPullPath(String deviceId, int waitMs, String deviceName, String appVersion) {
        String cleanDev = sanitizeRelayDeviceId(deviceId);
        StringBuilder sb = new StringBuilder();
        sb.append(PATH_RELAY_PULL)
                .append("?deviceId=").append(urlEncodeSafe(cleanDev))
                .append("&waitMs=").append(clampWaitMs(waitMs));
        String cleanName = deviceName != null ? MonoIcons.stripColorEmoji(deviceName).trim() : "";
        if (cleanName.length() > 80) cleanName = cleanName.substring(0, 80);
        if (!cleanName.isEmpty()) {
            sb.append("&deviceName=").append(urlEncodeSafe(cleanName));
        }
        String cleanVer = appVersion != null ? appVersion.trim() : "";
        if (cleanVer.length() > 32) cleanVer = cleanVer.substring(0, 32);
        if (!cleanVer.isEmpty()) {
            sb.append("&appVersion=").append(urlEncodeSafe(cleanVer));
        }
        return sb.toString();
    }

    /**
     * 清洗设备 ID 以 100% 匹配电脑端 SAFE_ID_RE (/^[a-zA-Z0-9._:@-]{1,80}$/)。
     */
    public static String sanitizeRelayDeviceId(String rawDeviceId) {
        String s = rawDeviceId != null ? rawDeviceId.trim() : "";
        s = s.replaceAll("[^a-zA-Z0-9._:@-]", "");
        if (s.length() > 80) s = s.substring(0, 80);
        return s.isEmpty() ? "shellmind-mobile" : s;
    }

    private static String urlEncodeSafe(String raw) {
        try {
            return URLEncoder.encode(raw, StandardCharsets.UTF_8.name());
        } catch (Throwable ignored) {
            return raw;
        }
    }

    /**
     * 构造严格符合双向协议契约的结果回执 JSON 体：
     * { deviceId, commandId, ok, status?, result?, error?, blockedBySafetyGuard?, completedAt? }
     */
    public static JSONObject buildResultRequestBody(String deviceId, String commandId, ExecutionOutcome outcome) {
        JSONObject body = new JSONObject();
        ExecutionOutcome safeOutcome = outcome != null ? outcome : ExecutionOutcome.failure("empty_outcome");
        try {
            body.put("deviceId", deviceId != null ? deviceId.trim() : "");
            body.put("commandId", commandId != null ? commandId.trim() : "");
            body.put("ok", safeOutcome.ok);
            if (!safeOutcome.status.isEmpty()) {
                body.put("status", safeOutcome.status);
            }
            if (safeOutcome.result != null && !safeOutcome.blockedBySafetyGuard) {
                body.put("result", safeOutcome.result);
            }
            if (!safeOutcome.error.isEmpty()) {
                body.put("error", safeOutcome.error);
            }
            if (safeOutcome.blockedBySafetyGuard) {
                body.put("blockedBySafetyGuard", true);
            }
            if (safeOutcome.completedAtMs > 0L) {
                body.put("completedAt", safeOutcome.completedAtMs);
            }
        } catch (Throwable ignored) {}
        return body;
    }

    public static JSONObject buildAckRequestBody(String deviceId, String commandId, long receivedAtMs) {
        JSONObject body = new JSONObject();
        try {
            body.put("deviceId", sanitizeRelayDeviceId(deviceId));
            body.put("commandId", commandId != null ? commandId.trim() : "");
            body.put("receivedAt", receivedAtMs > 0L ? receivedAtMs : System.currentTimeMillis());
        } catch (Throwable ignored) {}
        return body;
    }

    /**
     * 解析拉取接口返回的命令列表：{ ok: true, commands: [{ commandId, commandType, payload, createdAt }] }
     */
    public static List<RelayCommand> parsePullCommands(JSONObject data) {
        if (data == null) return Collections.emptyList();
        JSONArray arr = data.optJSONArray("commands");
        if (arr == null) return Collections.emptyList();
        List<RelayCommand> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String cmdId = firstNonEmpty(item.optString("commandId", ""), item.optString("id", ""));
            String cmdType = firstNonEmpty(
                    item.optString("commandType", ""),
                    item.optString("type", ""),
                    item.optString("command", ""),
                    item.optString("op", ""));
            if (cmdId.isEmpty() || cmdType.isEmpty()) continue;
            JSONObject payload = item.optJSONObject("payload");
            if (payload == null) {
                Object rawPayload = item.opt("payload");
                if (rawPayload instanceof String) {
                    String s = ((String) rawPayload).trim();
                    if (s.startsWith("{") && s.endsWith("}")) {
                        try {
                            payload = new JSONObject(s);
                        } catch (Throwable ignored) {}
                    }
                }
            }
            if (payload == null) {
                payload = extractFallbackPayloadFromEnvelope(item);
            }
            Object rawCreated = item.opt("createdAt");
            String createdAt = rawCreated != null && rawCreated != JSONObject.NULL
                    ? String.valueOf(rawCreated).trim() : "";
            out.add(new RelayCommand(cmdId, cmdType, payload, createdAt));
        }
        return out;
    }

    static JSONObject extractFallbackPayloadFromEnvelope(JSONObject envelope) {
        JSONObject out = new JSONObject();
        if (envelope == null) return out;
        Iterator<String> it = envelope.keys();
        while (it.hasNext()) {
            String k = it.next();
            if ("type".equals(k) || "commandId".equals(k) || "id".equals(k)
                    || "commandType".equals(k) || "command".equals(k)
                    || "createdAt".equals(k) || "deviceId".equals(k)
                    || "s".equals(k) || "seq".equals(k) || "payload".equals(k)) {
                continue;
            }
            try {
                out.put(k, envelope.opt(k));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    // ==================== 生命周期控制 ====================

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        registerPowerReceiverIfNeeded();
        Thread t = new Thread(this::runLoop, "sm-remote-relay-poller");
        t.setDaemon(true);
        workerThread = t;
        t.start();
    }

    public void stop() {
        running.set(false);
        waitingForNetwork.set(false);
        waitingForDoze.set(false);
        unregisterPowerReceiverQuietly();
        try {
            transport.abortInFlight();
        } catch (Throwable ignored) {}
        synchronized (networkWaitLock) {
            networkWaitLock.notifyAll();
        }
        Thread t = workerThread;
        workerThread = null;
        if (t != null) {
            try {
                t.interrupt();
            } catch (Throwable ignored) {}
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isWaitingForNetwork() {
        return waitingForNetwork.get();
    }

    public boolean isWaitingForDoze() {
        return waitingForDoze.get();
    }

    private void registerPowerReceiverIfNeeded() {
        Context app = powerReceiverContext;
        if (app == null || powerStateReceiver != null) return;
        try {
            IntentFilter filter = new IntentFilter();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
            }
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (!running.get()) return;
                    if (conditionProvider.isDeviceInDozeOrIdle() || !conditionProvider.isPairedAndEnabled()) {
                        try { transport.abortInFlight(); } catch (Throwable ignored) {}
                    }
                    notifyNetworkAvailable();
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(rx, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(rx, filter);
            }
            powerStateReceiver = rx;
        } catch (Throwable ignored) {
            powerStateReceiver = null;
        }
    }

    private void unregisterPowerReceiverQuietly() {
        Context app = powerReceiverContext;
        BroadcastReceiver rx = powerStateReceiver;
        powerStateReceiver = null;
        if (app != null && rx != null) {
            try {
                app.unregisterReceiver(rx);
            } catch (Throwable ignored) {}
        }
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures;
    }

    public long getLastPullSuccessAtMs() {
        return lastPullSuccessAtMs;
    }

    public String getLastPullError() {
        return lastPullError;
    }

    public void notifyNetworkAvailable() {
        synchronized (networkWaitLock) {
            networkWaitLock.notifyAll();
        }
    }

    /**
     * 将持久化待回传队列中上次切网/失败未确认的终态结果重发给电脑，直至电脑返回成功确认才标记为 reported。
     * 返回：true 表示全部待回传均成功确认（或队列为空），false 表示仍有未确认回执需要退避重试。
     */
    boolean flushPendingReports(String deviceId) {
        List<CommandJournalEntry> pending = journalStore.listPendingReports();
        if (pending.isEmpty()) return true;
        boolean allConfirmed = true;
        for (CommandJournalEntry entry : pending) {
            if (!reportEntryAndPersistConfirmation(deviceId, entry)) {
                allConfirmed = false;
            }
        }
        return allConfirmed;
    }

    private boolean reportEntryAndPersistConfirmation(String deviceId, CommandJournalEntry entry) {
        if (entry == null || entry.commandId.isEmpty()) return true;
        JSONObject reportBody = buildResultRequestBody(deviceId, entry.commandId, entry.toExecutionOutcome());
        try {
            ExoRemoteClient.EngineJsonResponse resp = transport.reportResult(reportBody);
            if (resp != null && resp.ok) {
                journalStore.put(new CommandJournalEntry(
                        entry.commandId, entry.commandType, JOURNAL_STATE_REPORTED,
                        entry.ok, entry.result, entry.error, entry.blockedBySafetyGuard,
                        entry.resultStatus, System.currentTimeMillis(), entry.completedAtMs));
                return true;
            }
            if (resp != null && !resp.error.isEmpty()) {
                lastPullError = "report_result_failed:" + resp.error;
            } else {
                lastPullError = "report_result_failed:http_" + (resp != null ? resp.status : 0);
            }
            return false;
        } catch (Throwable t) {
            lastPullError = "report_result_error:" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 共享 A4 持久化幂等安全执行编排（供 HTTP 长轮询与全双工 WS 实时流共同调用）：
     * - 已终态：0 副作用直接重发原终态结果；
     * - 磁盘停留 in_progress（上次执行中途进程被杀）：绝不盲目重跑，落盘并回传 unknown_interrupted；
     * - 全新指令：先秒回 ack -> 落盘 in_progress -> 走安全红线 executor 执行 -> 落盘 terminal_pending_report -> 回传并确认成功才标 reported。
     * 返回：true 表示最终回执已确认送达；false 表示发送失败已留存在持久化待回传队列待补发。
     */
    public static boolean executeRelayCommandWithJournal(
            String rawDeviceId,
            RelayCommand cmd,
            CommandJournalStore journal,
            CommandExecutor executor,
            AckSender ackSender,
            ResultSender resultSender
    ) {
        if (cmd == null || cmd.commandId.isEmpty()) return true;
        String deviceId = sanitizeRelayDeviceId(rawDeviceId);
        CommandJournalStore store = journal != null ? journal : new InMemoryCommandJournalStore();
        String inFlightKey = store.journalScopeKey() + "#" + cmd.commandId;

        // 进程内原子在途去重：WS 实时流与 HTTP 轮询切换瞬间若同时收到同一 commandId，
        // 仅允许率先抢占到的唯一线程执行，另一线程立即让出，杜绝双执行也绝不误覆盖为 unknown_interrupted。
        if (!ACTIVE_IN_FLIGHT_COMMANDS.add(inFlightKey)) {
            return true;
        }

        try {
            long nowMs = System.currentTimeMillis();
            CommandJournalEntry inProgressEntry = new CommandJournalEntry(
                    cmd.commandId, cmd.commandType, JOURNAL_STATE_IN_PROGRESS,
                    false, null, "", false, "", nowMs, 0L);

            // 原子 Check-Then-Act：只有 commandId 在账本中不存在时才会写入 in_progress 并获得唯一执行权
            CommandJournalEntry existing = store.putIfAbsent(inProgressEntry);
            if (existing != null) {
                if (existing.isTerminal()) {
                    return deliverEntryAndMarkReported(deviceId, existing, store, resultSender);
                }
                if (JOURNAL_STATE_IN_PROGRESS.equals(existing.state)) {
                    ExecutionOutcome interrupted = ExecutionOutcome.unknownInterrupted(
                            "上次执行该指令途中手机进程中断，执行结果未知，已阻止自动重跑以免重复操作，请核对后决定");
                    CommandJournalEntry terminalEntry = new CommandJournalEntry(
                            cmd.commandId, cmd.commandType, JOURNAL_STATE_TERMINAL_PENDING,
                            interrupted.ok, interrupted.result, interrupted.error,
                            interrupted.blockedBySafetyGuard, interrupted.status,
                            System.currentTimeMillis(), interrupted.completedAtMs);
                    store.put(terminalEntry);
                    return deliverEntryAndMarkReported(deviceId, terminalEntry, store, resultSender);
                }
            }

            // 1. 先确认收件 ack
            if (ackSender != null) {
                try {
                    ackSender.sendAck(deviceId, cmd.commandId, System.currentTimeMillis());
                } catch (Throwable ignored) {}
            }

            // 2. 安全分发执行
            ExecutionOutcome outcome;
            try {
                outcome = executor != null ? executor.execute(cmd) : ExecutionOutcome.failure("no_executor");
                if (outcome == null) {
                    outcome = ExecutionOutcome.failure("null_executor_outcome");
                }
            } catch (Throwable ex) {
                outcome = ExecutionOutcome.failure(
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            }

            // 3. 先持久化终态到待回传队列，再回传并严格校验确认
            CommandJournalEntry terminalEntry = new CommandJournalEntry(
                    cmd.commandId, cmd.commandType, JOURNAL_STATE_TERMINAL_PENDING,
                    outcome.ok, outcome.result, outcome.error, outcome.blockedBySafetyGuard,
                    outcome.status, System.currentTimeMillis(), outcome.completedAtMs);
            store.put(terminalEntry);
            return deliverEntryAndMarkReported(deviceId, terminalEntry, store, resultSender);
        } finally {
            ACTIVE_IN_FLIGHT_COMMANDS.remove(inFlightKey);
        }
    }

    /**
     * 补发持久化待回传队列中尚未确认的终态结果（WS 重连成功或降级到 HTTP 轮询时共用）。
     */
    public static boolean flushPendingReportsWithSender(
            String rawDeviceId,
            CommandJournalStore journal,
            ResultSender resultSender
    ) {
        if (journal == null) return true;
        String deviceId = sanitizeRelayDeviceId(rawDeviceId);
        List<CommandJournalEntry> pending = journal.listPendingReports();
        if (pending.isEmpty()) return true;
        boolean allConfirmed = true;
        for (CommandJournalEntry entry : pending) {
            if (!deliverEntryAndMarkReported(deviceId, entry, journal, resultSender)) {
                allConfirmed = false;
            }
        }
        return allConfirmed;
    }

    private static boolean deliverEntryAndMarkReported(
            String deviceId,
            CommandJournalEntry entry,
            CommandJournalStore store,
            ResultSender resultSender
    ) {
        if (entry == null || entry.commandId.isEmpty()) return true;
        boolean delivered = false;
        if (resultSender != null) {
            try {
                delivered = resultSender.sendResult(deviceId, entry.commandId, entry.toExecutionOutcome());
            } catch (Throwable ignored) {
                delivered = false;
            }
        }
        if (delivered && store != null) {
            store.put(new CommandJournalEntry(
                    entry.commandId, entry.commandType, JOURNAL_STATE_REPORTED,
                    entry.ok, entry.result, entry.error, entry.blockedBySafetyGuard,
                    entry.resultStatus, System.currentTimeMillis(), entry.completedAtMs));
        }
        return delivered;
    }

    /**
     * 单次拉取并分发执行（暴露为包级可见，方便确定性单元测试）：
     * 1. 先补发持久化账本中上次切网失败尚未确认的终态回执；
     * 2. 拉取新指令，对每条指令委托 executeRelayCommandWithJournal 完成 A4 持久化防重做与确认闭环。
     * 返回：true 表示拉取与全部回执确认均成功；false 表示拉取失败或有回执未确认需触发退避重发。
     */
    boolean pollAndProcessOnce() {
        if (!conditionProvider.isPairedAndEnabled()) {
            lastPullError = "not_paired_or_disabled";
            return false;
        }
        if (conditionProvider.isDeviceInDozeOrIdle()) {
            lastPullError = "device_doze_idle";
            return false;
        }
        String deviceId = sanitizeRelayDeviceId(conditionProvider.getDeviceId());
        boolean pendingFlushedOk = flushPendingReports(deviceId);

        ExoRemoteClient.EngineJsonResponse pullResp = transport.pull(deviceId, waitMs);
        // 拉取阻塞返回瞬间再次复核隐身/Doze/停机态：绝不在隐身或 Doze 状态下消费并执行任何指令
        if (!conditionProvider.isPairedAndEnabled() || conditionProvider.isDeviceInDozeOrIdle()) {
            lastPullError = !conditionProvider.isPairedAndEnabled() ? "not_paired_or_disabled" : "device_doze_idle";
            return false;
        }
        if (pullResp == null || !pullResp.ok) {
            int st = pullResp != null ? pullResp.status : 0;
            String err = pullResp != null && !pullResp.error.isEmpty() ? pullResp.error : ("http_" + st);
            lastPullError = err;
            return false;
        }
        lastPullSuccessAtMs = System.currentTimeMillis();
        lastPullError = "";
        lastPullReplaced = pullResp.data != null && pullResp.data.optBoolean("replaced", false);
        lastPullClosed = pullResp.data != null && pullResp.data.optBoolean("closed", false);
        List<RelayCommand> commands = parsePullCommands(pullResp.data);
        boolean allReportsConfirmed = pendingFlushedOk;

        AckSender ackSender = (devId, cmdId, recvMs) ->
                transport.ackCommand(buildAckRequestBody(devId, cmdId, recvMs));
        ResultSender resultSender = (devId, cmdId, outcome) -> {
            JSONObject reportBody = buildResultRequestBody(devId, cmdId, outcome);
            try {
                ExoRemoteClient.EngineJsonResponse resp = transport.reportResult(reportBody);
                if (resp != null && resp.ok) {
                    return true;
                }
                if (resp != null && !resp.error.isEmpty()) {
                    lastPullError = "report_result_failed:" + resp.error;
                } else {
                    lastPullError = "report_result_failed:http_" + (resp != null ? resp.status : 0);
                }
                return false;
            } catch (Throwable t) {
                lastPullError = "report_result_error:" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                return false;
            }
        };

        for (RelayCommand cmd : commands) {
            if (!conditionProvider.isPairedAndEnabled() || conditionProvider.isDeviceInDozeOrIdle()) break;
            if (!running.get() && Thread.currentThread().isInterrupted()) break;
            if (cmd == null || cmd.commandId.isEmpty()) continue;
            if (!executeRelayCommandWithJournal(deviceId, cmd, journalStore, executor, ackSender, resultSender)) {
                allReportsConfirmed = false;
            }
        }
        return allReportsConfirmed;
    }

    private void runLoop() {
        try {
            while (running.get() && !Thread.currentThread().isInterrupted()) {
                // 1. 取消配对 / 隐身模式 / 零件关闭 -> 立即停机清理资源
                if (!conditionProvider.isPairedAndEnabled()) {
                    break;
                }
                // 2. 锁屏 Doze 深度休眠退让：安静挂起零网络轮询，绝不后台偷跑耗电
                if (conditionProvider.isDeviceInDozeOrIdle()) {
                    waitingForDoze.set(true);
                    synchronized (networkWaitLock) {
                        while (running.get()
                                && conditionProvider.isPairedAndEnabled()
                                && conditionProvider.isDeviceInDozeOrIdle()) {
                            networkWaitLock.wait(60_000L);
                        }
                    }
                    waitingForDoze.set(false);
                    if (!running.get() || !conditionProvider.isPairedAndEnabled()) {
                        break;
                    }
                    continue;
                }
                // 3. 断网挂起：无网络时安静阻塞等待，绝不空转刷电
                if (!conditionProvider.isNetworkAvailable()) {
                    waitingForNetwork.set(true);
                    synchronized (networkWaitLock) {
                        while (running.get()
                                && conditionProvider.isPairedAndEnabled()
                                && !conditionProvider.isDeviceInDozeOrIdle()
                                && !conditionProvider.isNetworkAvailable()) {
                            networkWaitLock.wait(60_000L);
                        }
                    }
                    waitingForNetwork.set(false);
                    if (!running.get() || !conditionProvider.isPairedAndEnabled()) {
                        break;
                    }
                    continue;
                }

                // 4. 拉取并执行指令
                boolean ok;
                try {
                    ok = pollAndProcessOnce();
                } catch (Throwable t) {
                    lastPullError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    ok = false;
                }

                if (!running.get() || !conditionProvider.isPairedAndEnabled()) {
                    break;
                }
                if (conditionProvider.isDeviceInDozeOrIdle()) {
                    continue;
                }

                if (ok) {
                    if(replyPulse!=null)replyPulse.run();
                    consecutiveFailures = 0;
                    if (lastPullClosed) {
                        // 电脑端主动关闭中转通道：柔和退避 5s，避免空刷
                        sleeper.sleep(BACKOFF_STEPS_MS[1]);
                    } else if (lastPullReplaced) {
                        // 同设备新拉取连接接管了旧挂起连接：退让 1s 防双连互踢
                        sleeper.sleep(1_000L);
                    } else {
                        // 长轮询正常返回后轻微让步（150ms），避免极端服务端空秒回打满 CPU
                        sleeper.sleep(150L);
                    }
                } else {
                    consecutiveFailures++;
                    long delayMs;
                    if ("http_401".equals(lastPullError)
                            || "http_403".equals(lastPullError)
                            || "http_404".equals(lastPullError)
                            || lastPullError.contains("unauthorized")
                            || lastPullError.contains("e2ee_required")) {
                        delayMs = BACKOFF_STEPS_MS[BACKOFF_STEPS_MS.length - 1];
                    } else {
                        delayMs = computeBackoffMs(consecutiveFailures);
                    }
                    sleeper.sleep(delayMs);
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            waitingForNetwork.set(false);
            waitingForDoze.set(false);
            running.set(false);
            unregisterPowerReceiverQuietly();
            if (workerThread == Thread.currentThread()) {
                workerThread = null;
            }
        }
    }

    // ==================== 全局单例（Android 运行态同步） ====================

    public static boolean shouldRunForContext(Context ctx) {
        if (ctx == null) return false;
        if (sSuppressedByFullDuplexStream) return false;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!ConfigManager.isPartEnabled(app, "exo-remote")) return false;
        if (AutoStealthGuard.isTrueStealthActive(app) || ConfigManager.isCleanShieldStealthActive(app)) {
            return false;
        }
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
        if (host == null) return false;
        String token = !host.token.isEmpty() ? host.token : ConfigManager.getHubToken(app);
        if (token.isEmpty()) return false;
        // 已配对且具备 E2EE 远程通道（公网 frp / 远程隧道），或当前已连上电脑主机
        if (host.hasRemoteEngine() && host.hasE2ee()) {
            return true;
        }
        return host.hasAnyEndpoint() && !ExoHostProfileStore.CHANNEL_OFFLINE.equals(host.lastActiveChannel);
    }

    /**
     * 当全双工加密实时流（ExoE2eeStreamClient）在线时暂停 HTTP 长轮询以避免重复拉取、节省电量；
     * 一旦实时流断开或降级，立即解除抑制并无缝恢复 HTTP 长轮询。
     */
    public static void setSuppressedByFullDuplexStream(Context ctx, boolean suppressed) {
        synchronized (SINGLETON_LOCK) {
            sSuppressedByFullDuplexStream = suppressed;
            if (suppressed) {
                stopLocked();
                SelfDiagnostics.log("RELAY_POLLER", "Paused HTTP long-poll while full-duplex E2EE stream is active");
                return;
            }
        }
        if (ctx != null) {
            ensureSyncedWithHostState(ctx);
        }
    }

    public static boolean isSuppressedByFullDuplexStream() {
        return sSuppressedByFullDuplexStream;
    }

    public static void ensureSyncedWithHostState(Context ctx) {
        if (ctx == null) {
            stopQuietly();
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (SINGLETON_LOCK) {
            if (!shouldRunForContext(app)) {
                stopLocked();
                return;
            }
            if (sActivePoller != null && sActivePoller.isRunning()) {
                ExoHostProfileStore.HostProfile current=ExoHostProfileStore.getActiveHost(app);
                if(current!=null && current.samePair(sActivePoller.pairedHost)) {
                    sActivePoller.notifyNetworkAvailable();
                    return;
                }
                stopLocked();
            }
            RemoteRelayCommandPoller poller = createAndroidPoller(app);
            sActivePoller = poller;
            poller.start();
            SelfDiagnostics.log("RELAY_POLLER", "RemoteRelayCommandPoller started");
        }
    }

    public static void notifyNetworkChanged(Context ctx) {
        synchronized (SINGLETON_LOCK) {
            if (ctx != null && !shouldRunForContext(ctx)) {
                stopLocked();
                return;
            }
            if (sActivePoller != null && sActivePoller.isRunning()) {
                sActivePoller.notifyNetworkAvailable();
            } else if (ctx != null) {
                ensureSyncedWithHostState(ctx);
            }
        }
    }

    public static void stopQuietly() {
        synchronized (SINGLETON_LOCK) {
            stopLocked();
        }
    }

    public static boolean isActiveRunning() {
        RemoteRelayCommandPoller p = sActivePoller;
        return p != null && p.isRunning();
    }

    private static void stopLocked() {
        RemoteRelayCommandPoller p = sActivePoller;
        sActivePoller = null;
        if (p != null) {
            p.stop();
            SelfDiagnostics.log("RELAY_POLLER", "RemoteRelayCommandPoller stopped");
        }
    }

    public static boolean isDeviceIdleDoze(Context app) {
        if (app == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false;
        try {
            PowerManager pm = (PowerManager) app.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isDeviceIdleMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static RemoteRelayCommandPoller createAndroidPoller(Context ctx) {
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final ExoHostProfileStore.HostProfile paired=ExoHostProfileStore.getActiveHost(app);
        RuntimeConditionProvider cond = new RuntimeConditionProvider() {
            @Override
            public boolean isPairedAndEnabled() {
                return paired!=null && paired.samePair(ExoHostProfileStore.getActiveHost(app)) && shouldRunForContext(app);
            }

            @Override
            public boolean isNetworkAvailable() {
                return isAnyNetworkAvailable(app);
            }

            @Override
            public String getDeviceId() {
                return resolveStableDeviceId(app);
            }

            @Override
            public boolean isDeviceInDozeOrIdle() {
                return isDeviceIdleDoze(app);
            }
        };
        final AtomicReference<String> pairedPullKey = new AtomicReference<>("");
        final AtomicReference<CountDownLatch> inFlightPullLatch = new AtomicReference<>(null);
        final AtomicBoolean inFlightAborted = new AtomicBoolean(false);
        RelayTransport transport = new RelayTransport() {
            @Override
            public void abortInFlight() {
                inFlightAborted.set(true);
                CountDownLatch latch = inFlightPullLatch.getAndSet(null);
                if (latch != null) {
                    latch.countDown();
                }
            }

            @Override
            public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
                if (paired==null || !paired.samePair(host)) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "no_host_profile");
                }
                if (!cond.isPairedAndEnabled() || cond.isDeviceInDozeOrIdle()) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "paused_for_stealth_or_doze");
                }
                String devName = Build.MODEL != null && !Build.MODEL.trim().isEmpty()
                        ? Build.MODEL.trim() : "Android";
                String appVer = BuildConfig.VERSION_NAME != null ? BuildConfig.VERSION_NAME : "";
                String path = buildPullPath(deviceId, waitMs, devName, appVer);
                int readTimeoutMs = clampWaitMs(waitMs) + DEFAULT_READ_TIMEOUT_BUFFER_MS;

                inFlightAborted.set(false);
                CountDownLatch latch = new CountDownLatch(1);
                inFlightPullLatch.set(latch);
                AtomicReference<ExoRemoteClient.EngineJsonResponse> respHolder = new AtomicReference<>(null);
                AppExecutors.runIo(() -> {
                    try {
                        ExoRemoteClient.EngineJsonResponse res = ExoRemoteClient.requestEngineJsonForRelay(
                                app, host, "GET", path, null, readTimeoutMs);
                        respHolder.set(res);
                    } catch (Throwable t) {
                        respHolder.set(new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                                "NONE", "", false, t.getMessage() != null ? t.getMessage() : "relay_pull_error"));
                    } finally {
                        latch.countDown();
                    }
                });
                try {
                    latch.await(readTimeoutMs + 2_000L, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    inFlightAborted.set(true);
                } finally {
                    inFlightPullLatch.compareAndSet(latch, null);
                }
                if (inFlightAborted.get() || !cond.isPairedAndEnabled() || cond.isDeviceInDozeOrIdle()) {
                    pairedPullKey.set("");
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "aborted_for_stealth_or_doze");
                }
                ExoRemoteClient.EngineJsonResponse result = respHolder.get();
                pairedPullKey.set(result != null && result.encrypted && result.ok ? host.keyId : "");
                return result;
            }

            @Override
            public ExoRemoteClient.EngineJsonResponse ackCommand(JSONObject ackBody) {
                ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
                if (paired==null || !paired.samePair(host)) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "no_host_profile");
                }
                return ExoRemoteClient.requestEngineJsonForRelay(
                        app, host, "POST", PATH_RELAY_ACK, ackBody, 10_000);
            }

            @Override
            public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
                if (paired==null || !paired.samePair(host)) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "no_host_profile");
                }
                return ExoRemoteClient.requestEngineJsonForRelay(
                        app, host, "POST", PATH_RELAY_RESULT, resultBody, 15_000);
            }
        };
        CommandExecutor exec = cmd -> paired==null || !paired.samePair(ExoHostProfileStore.getActiveHost(app))
                ? ExecutionOutcome.failure("computer_switched")
                : DesktopReports.TYPE.equals(cmd.commandType)
                ? DesktopReports.receive(app,pairedPullKey.get(),cmd.payload)
                : dispatchAndroidCommand(app, cmd);
        CommandJournalStore journal = FileCommandJournalStore.forPair(app,paired);
        RemoteRelayCommandPoller poller=new RemoteRelayCommandPoller(cond, transport, exec, Thread::sleep, DEFAULT_WAIT_MS, journal);
        poller.pairedHost=paired;
        poller.powerReceiverContext=app;
        poller.replyPulse=()->{
            TurnReplyAlerts.pulse(app,()->poller.running.get()
                    && cond.isPairedAndEnabled() && !cond.isDeviceInDozeOrIdle() && cond.isNetworkAvailable() ? paired : null);
            PhoneEdgeWorkerEngine.pollPendingEdgeTasksIfDueAsync(app);
        };
        return poller;
    }

    // ==================== 指令安全分发与红线守卫 ====================

    /**
     * 前置安全与支付/密码物理红线守卫（纯 JVM 可单测）：
     * 拦截任何试图触碰支付、密码、银行黑名单、高危 Shell 或处于隐身保护态的远程操控请求。
     */
    public static SafetyGuardVerdict evaluateSafetyGuard(
            boolean stealthActive,
            boolean lastScreenSensitive,
            String foregroundPkg,
            String targetPkg,
            Set<String> blacklistPkgs,
            String commandType,
            JSONObject payload
    ) {
        if (stealthActive) {
            return SafetyGuardVerdict.block("手机当前处于隐私隐身保护模式，已拦截远程操作");
        }
        if (lastScreenSensitive) {
            return SafetyGuardVerdict.block("当前屏幕处于支付或密码敏感界面，安全守卫已物理冻结");
        }
        String fg = foregroundPkg != null ? foregroundPkg.trim() : "";
        String tgt = targetPkg != null ? targetPkg.trim() : "";
        Set<String> customSet = blacklistPkgs != null ? blacklistPkgs : Collections.emptySet();

        for (String pkg : new String[]{fg, tgt}) {
            if (pkg.isEmpty()) continue;
            for (String b : customSet) {
                if (b != null && !b.trim().isEmpty() && pkg.equalsIgnoreCase(b.trim())) {
                    return SafetyGuardVerdict.block("目标或前台应用属于隐私/金融黑名单，已拦截操作");
                }
            }
            AutoStealthGuard.Decision d = AutoStealthGuard.evaluate(
                    pkg, AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "", customSet);
            if (d.shouldStealth && ("custom".equals(d.category) || "sensitive_control".equals(d.category))) {
                return SafetyGuardVerdict.block("目标或前台应用属于隐私黑名单或敏感保护场景，安全守卫已拦截");
            }
        }

        if (payload != null) {
            // 扫描载荷中的文本参数、点击目标、命令与步骤列表，拦截支付确认/密码输入/毁机级高危 Shell
            List<String> inspectedTexts = collectInspectableTextsFromPayload(payload);
            for (String text : inspectedTexts) {
                if (text == null || text.trim().isEmpty()) continue;
                if (ShellMindAccessibilityService.isPaymentConfirmText(text)) {
                    return SafetyGuardVerdict.block("检测到支付确认或扣款敏感操作，已由安全守卫物理拦截");
                }
                if ("payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, text))) {
                    return SafetyGuardVerdict.block("检测到支付密码或敏感验证画面，已由安全守卫物理拦截");
                }
            }
            // 仅拦截毁机/清数据高危红线命令（如 rm -rf、mkfs、dd、分区刷写、pm uninstall/clear），放行 am force-stop、settings put 等日常运维命令
            String rawShell = firstNonEmpty(
                    payload.optString("shell", ""),
                    payload.optString("command", ""),
                    payload.optString("cmd", ""));
            if (!rawShell.isEmpty() && PrivilegeExecutor.isRiskyShellCommand(rawShell)) {
                return SafetyGuardVerdict.block("远程毁机/清数据高危系统命令已由安全守卫拦截");
            }
            if (payload.optBoolean("isPassword", false) || payload.optBoolean("passwordField", false)) {
                return SafetyGuardVerdict.block("禁止远程读取或操作密码输入框");
            }
            String guardHint = payload.optString("guardState", "").trim().toLowerCase(Locale.ROOT);
            if ("payment_blocked".equals(guardHint)) {
                return SafetyGuardVerdict.block("当前页面处于支付保护冻结态，已拦截操作");
            }
        }
        return SafetyGuardVerdict.allow();
    }

    /**
     * 规范化电脑经 mobileRelay 下发的全部后台副屏动作名与别名：
     * 覆盖 bg_* / mobile_* / mobile_bg_* 与简写形式，未命中时返回空串。
     */
    public static String normalizeBgMobileOp(String rawOp) {
        if (rawOp == null) return "";
        String low = rawOp.trim().toLowerCase(Locale.ROOT);
        switch (low) {
            case "bg_catalog":
            case "mobile_catalog":
            case "mobile_bg_catalog":
            case "catalog":
                return "bg_catalog";
            case "bg_open":
            case "mobile_open":
            case "mobile_bg_open":
            case "open":
                return "bg_open";
            case "bg_search":
            case "mobile_search":
            case "mobile_bg_search":
            case "search":
                return "bg_search";
            case "bg_snapshot":
            case "mobile_snapshot":
            case "mobile_bg_snapshot":
            case "snapshot":
                return "bg_snapshot";
            case "bg_scroll_collect":
            case "mobile_scroll_collect":
            case "mobile_bg_scroll_collect":
            case "scroll_collect":
                return "bg_scroll_collect";
            case "bg_action":
            case "bg_act":
            case "bg_act_batch":
            case "mobile_act":
            case "mobile_bg_act":
            case "mobile_bg_act_batch":
            case "act":
            case "act_batch":
                return "bg_act_batch";
            case "bg_close":
            case "mobile_close":
            case "mobile_bg_close":
            case "close":
                return "bg_close";
            case "bg_recipe":
            case "mobile_recipe":
            case "mobile_bg_recipe":
            case "recipe":
                return "bg_recipe";
            case "bg_handoff":
            case "bg_handoff_human":
            case "mobile_handoff":
            case "mobile_handoff_human":
            case "mobile_bg_handoff":
            case "mobile_bg_handoff_human":
            case "handoff":
            case "handoff_human":
                return "bg_handoff_human";
            default:
                return "";
        }
    }

    /**
     * 判断指令类型是否应由后台副屏操控链路执行（包括直接下发 bg_* / mobile_* 与通用封装 mobile_op / background_task / mobile_action）。
     */
    public static boolean isMobileBgDispatchType(String commandType) {
        if (commandType == null) return false;
        String low = commandType.trim().toLowerCase(Locale.ROOT);
        if (low.isEmpty()) return false;
        if ("background_task".equals(low) || "mobile_action".equals(low) || "mobile_op".equals(low)) {
            return true;
        }
        return !normalizeBgMobileOp(low).isEmpty();
    }

    /**
     * 从 RelayCommand 的 commandType 与 payload 解析出最终送往 BgVirtualDisplayManager.executeMobileOp 的标准动作名。
     */
    public static String resolveMobileOpFromCommand(String commandType, JSONObject payload) {
        String cleanType = commandType != null ? commandType.trim().toLowerCase(Locale.ROOT) : "";
        String direct = normalizeBgMobileOp(cleanType);
        if (!direct.isEmpty()) {
            return direct;
        }
        JSONObject p = payload != null ? payload : new JSONObject();
        JSONObject params = p.optJSONObject("params");
        JSONObject args = p.optJSONObject("args");
        String rawInner = firstNonEmpty(
                p.optString("op", ""),
                p.optString("tool", ""),
                p.optString("operation", ""),
                p.optString("command", ""),
                params != null ? params.optString("op", "") : "",
                args != null ? args.optString("op", "") : "",
                params != null ? params.optString("tool", "") : "",
                args != null ? args.optString("tool", "") : "",
                p.optString("action", ""),
                params != null ? params.optString("action", "") : "",
                args != null ? args.optString("action", "") : "");
        if (!rawInner.isEmpty()) {
            String normalizedInner = normalizeBgMobileOp(rawInner);
            return !normalizedInner.isEmpty() ? normalizedInner : rawInner.trim().toLowerCase(Locale.ROOT);
        }
        if ("mobile_op".equals(cleanType)) {
            return "";
        }
        return "bg_snapshot";
    }

    /**
     * 合并 payload 顶层参数与嵌套 args / params，确保 app、query、goal、steps、maxPages、includeScreenshot、packageName 等全量透传不丢失。
     */
    public static JSONObject buildMobileOpArgs(JSONObject payload, String normalizedOp) {
        JSONObject merged = new JSONObject();
        if (payload != null) {
            Iterator<String> it = payload.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("params".equals(k) || "args".equals(k)) continue;
                try {
                    merged.put(k, payload.opt(k));
                } catch (Throwable ignored) {}
            }
            JSONObject nestedArgs = payload.optJSONObject("args");
            if (nestedArgs != null) {
                copyJsonKeys(nestedArgs, merged);
            }
            JSONObject nestedParams = payload.optJSONObject("params");
            if (nestedParams != null) {
                copyJsonKeys(nestedParams, merged);
            }
        }
        try {
            if (!merged.has("packageName")) {
                String snakePkg = merged.optString("package_name", "").trim();
                if (!snakePkg.isEmpty()) {
                    merged.put("packageName", snakePkg);
                }
            }
            if (!merged.has("maxPages") && merged.has("max_pages")) {
                merged.put("maxPages", merged.opt("max_pages"));
            }
            if (!merged.has("stopKeywords") && merged.has("stop_keywords")) {
                merged.put("stopKeywords", merged.opt("stop_keywords"));
            }
            if (!merged.has("includeScreenshot")) {
                if (merged.has("include_screenshot")) {
                    merged.put("includeScreenshot", merged.optBoolean("include_screenshot", false));
                } else if (merged.has("includeImage")) {
                    merged.put("includeScreenshot", merged.optBoolean("includeImage", false));
                } else if (merged.has("include_image")) {
                    merged.put("includeScreenshot", merged.optBoolean("include_image", false));
                } else if (merged.has("screenshot")) {
                    merged.put("includeScreenshot", merged.optBoolean("screenshot", false));
                }
            }
            if ("bg_search".equals(normalizedOp)) {
                String existingQuery = firstNonEmpty(
                        merged.optString("query", ""),
                        merged.optString("keyword", ""),
                        merged.optString("text", ""),
                        merged.optString("q", ""));
                String goal = merged.optString("goal", "").trim();
                if (existingQuery.isEmpty() && !goal.isEmpty()) {
                    merged.put("query", goal);
                }
            }
        } catch (Throwable ignored) {}
        return merged;
    }

    /**
     * 执行后结果红线复核：仅认结构化安全拦截状态（如 guardState=payment_blocked / blockedBySafetyGuard=true），
     * 绝不因普通文案或错误信息中包含“支付/付款/密码”子串而整条抹除结果。
     */
    public static ExecutionOutcome normalizeMobileOpOutcome(JSONObject opResult) {
        return normalizeMobileOpOutcome(opResult, "");
    }

    public static ExecutionOutcome normalizeMobileOpOutcome(JSONObject opResult, String normalizedOp) {
        if (opResult == null) {
            return ExecutionOutcome.failure("empty_mobile_op_result");
        }
        String guardState = opResult.optString("guardState", "").trim().toLowerCase(Locale.ROOT);
        String errText = firstNonEmpty(
                opResult.optString("error", ""),
                opResult.optString("guardReason", ""),
                opResult.optString("message", ""));
        boolean hitGuard = "payment_blocked".equals(guardState)
                || "password_blocked".equals(guardState)
                || "safety_blocked".equals(guardState)
                || opResult.optBoolean("blockedBySafetyGuard", false)
                || opResult.optBoolean("safetyBlocked", false);
        if (hitGuard) {
            return ExecutionOutcome.blocked(!errText.isEmpty() ? errText : "检测到支付或密码敏感界面，已由安全守卫拦截");
        }
        boolean ok = opResult.optBoolean("ok", false);
        if (!ok) {
            return ExecutionOutcome.failure(!errText.isEmpty() ? errText : "mobile_op_failed");
        }
        JSONObject normalized = new JSONObject();
        try {
            Iterator<String> it = opResult.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("imageJpegB64".equals(k) || "screenshotJpegB64".equals(k)
                        || "jpegBase64".equals(k) || "screenshotBase64".equals(k)) {
                    continue;
                }
                normalized.put(k, opResult.opt(k));
            }
            String imageB64 = firstNonEmpty(
                    opResult.optString("imageJpegB64", ""),
                    opResult.optString("screenshotJpegB64", ""),
                    opResult.optString("jpegBase64", ""),
                    opResult.optString("screenshotBase64", ""));
            if (!imageB64.isEmpty()) {
                normalized.put("imageJpegB64", imageB64);
                normalized.put("screenshotAttached", true);
            }
            String cleanOp = normalizedOp != null ? normalizedOp.trim() : "";
            if (!cleanOp.isEmpty() && normalized.optString("op", "").trim().isEmpty()) {
                normalized.put("op", cleanOp);
            }
            if (normalized.optString("currentApp", "").trim().isEmpty()) {
                String currentApp = firstNonEmpty(
                        normalized.optString("packageName", ""),
                        normalized.optString("pkg", ""),
                        normalized.optString("app", ""));
                if (!currentApp.isEmpty()) {
                    normalized.put("currentApp", currentApp);
                }
            }
            if (normalized.optString("summary", "").trim().isEmpty()) {
                String summary = buildMobileOpTextSummary(normalized, cleanOp);
                if (!summary.isEmpty()) {
                    normalized.put("summary", summary);
                }
            }
        } catch (Throwable ignored) {}
        return ExecutionOutcome.success(normalized);
    }

    private static String buildMobileOpTextSummary(JSONObject res, String normalizedOp) {
        if (res == null) return "";
        String collected = res.optString("collectedText", "").trim();
        if (!collected.isEmpty()) {
            return truncateText(collected, 1200);
        }
        String ocrText = res.optString("ocrText", "").trim();
        if (!ocrText.isEmpty()) {
            return truncateText(ocrText, 1200);
        }
        JSONArray digest = res.optJSONArray("pageDigest");
        if (digest != null && digest.length() > 0) {
            StringBuilder sb = new StringBuilder();
            int limit = Math.min(20, digest.length());
            for (int i = 0; i < limit; i++) {
                Object elem = digest.opt(i);
                String piece = "";
                if (elem instanceof JSONObject) {
                    JSONObject obj = (JSONObject) elem;
                    piece = firstNonEmpty(obj.optString("text", ""), obj.optString("desc", ""), obj.optString("label", ""));
                } else if (elem != null && elem != JSONObject.NULL) {
                    piece = String.valueOf(elem).trim();
                }
                if (piece.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(piece);
                if (sb.length() >= 1200) break;
            }
            if (sb.length() > 0) {
                return truncateText(sb.toString(), 1200);
            }
        }
        JSONArray apps = res.optJSONArray("installedApps");
        JSONArray savedRecipes = res.optJSONArray("savedRecipes");
        if (apps != null || savedRecipes != null) {
            int appCount = apps != null ? apps.length() : 0;
            int recipeCount = savedRecipes != null ? savedRecipes.length() : 0;
            StringBuilder sb = new StringBuilder();
            sb.append("已安装应用 ").append(appCount).append(" 个，已保存配方 ").append(recipeCount).append(" 个");
            if (apps != null && appCount > 0) {
                sb.append("：");
                int show = Math.min(6, appCount);
                for (int i = 0; i < show; i++) {
                    JSONObject a = apps.optJSONObject(i);
                    if (a == null) continue;
                    String name = firstNonEmpty(a.optString("app", ""), a.optString("packageName", ""));
                    if (name.isEmpty()) continue;
                    if (i > 0) sb.append("、");
                    sb.append(name);
                }
            }
            return sb.toString();
        }
        JSONArray recipes = res.optJSONArray("recipes");
        if (recipes != null) {
            return "已保存应用配方 " + recipes.length() + " 个";
        }
        if (res.optJSONObject("recipe") != null) {
            JSONObject r = res.optJSONObject("recipe");
            String name = firstNonEmpty(r.optString("displayName", ""), r.optString("appName", ""), r.optString("pkg", ""));
            return name.isEmpty() ? "应用配方操作成功" : ("应用配方就绪：" + name);
        }
        String directText = firstNonEmpty(
                res.optString("message", ""),
                res.optString("log", ""),
                res.optString("reason", ""));
        if (!directText.isEmpty()) {
            return truncateText(directText, 1200);
        }
        if ("bg_close".equals(normalizedOp)) {
            return "后台副屏已关闭";
        }
        String curApp = res.optString("currentApp", "").trim();
        if (!normalizedOp.isEmpty() && !curApp.isEmpty()) {
            return normalizedOp + " 完成 (" + curApp + ")";
        }
        return !normalizedOp.isEmpty() ? (normalizedOp + " 完成") : "";
    }

    private static String truncateText(String raw, int maxLen) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.length() <= maxLen) return trimmed;
        return trimmed.substring(0, Math.max(0, maxLen)).trim();
    }

    /**
     * 解析 decision_push 载荷为标准的 EngineQuestion 列表，供主页实时弹出待拍板卡片。
     * 注意：若载荷为空或仅包含 resolvedIds 撤销列表，严禁凭空造假待办，必须返回空列表。
     */
    public static List<ExoRemoteClient.EngineQuestion> parseDecisionPushQuestions(RelayCommand cmd) {
        if (cmd == null) return Collections.emptyList();
        JSONObject p = cmd.payload != null ? cmd.payload : new JSONObject();
        List<ExoRemoteClient.EngineQuestion> out = new ArrayList<>();

        JSONArray arr = p.optJSONArray("questions");
        if (arr == null) arr = p.optJSONArray("decisions");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                ExoRemoteClient.EngineQuestion q = parseSingleDecisionItem(item, cmd.commandId + "-" + i);
                if (q != null) out.add(q);
            }
            return out;
        }
        boolean hasExplicitQuestionPayload = !firstNonEmpty(
                p.optString("questionId", ""),
                p.optString("approvalId", ""),
                p.optString("decisionId", ""),
                p.optString("id", ""),
                p.optString("title", ""),
                p.optString("summary", ""),
                p.optString("question", ""),
                p.optString("prompt", "")).isEmpty();
        if (hasExplicitQuestionPayload) {
            ExoRemoteClient.EngineQuestion single = parseSingleDecisionItem(p, cmd.commandId);
            if (single != null) out.add(single);
        }
        return out;
    }

    private static ExoRemoteClient.EngineQuestion parseSingleDecisionItem(JSONObject item, String fallbackId) {
        if (item == null) return null;
        String qid = firstNonEmpty(
                item.optString("questionId", ""),
                item.optString("approvalId", ""),
                item.optString("decisionId", ""),
                item.optString("id", ""),
                fallbackId);
        if (qid.isEmpty()) return null;
        String title = firstNonEmpty(
                item.optString("title", ""),
                item.optString("summary", ""),
                item.optString("question", ""),
                item.optString("prompt", ""),
                "电脑端任务等待你拍板");
        String detail = firstNonEmpty(
                item.optString("detail", ""),
                item.optString("reason", ""),
                item.optString("humanReason", ""),
                item.optString("context", ""));
        String hostName = firstNonEmpty(
                item.optString("hostName", ""),
                item.optString("displayName", ""),
                item.optString("sourceHost", ""),
                item.optString("actor", ""),
                "电脑端");
        List<String> options = new ArrayList<>();
        JSONArray oa = item.optJSONArray("options");
        if (oa == null) oa = item.optJSONArray("choices");
        if (oa != null) {
            for (int j = 0; j < oa.length(); j++) {
                Object rawOpt = oa.opt(j);
                if (rawOpt instanceof JSONObject) {
                    String lbl = firstNonEmpty(
                            ((JSONObject) rawOpt).optString("label", ""),
                            ((JSONObject) rawOpt).optString("value", ""));
                    if (!lbl.isEmpty()) options.add(lbl);
                } else if (rawOpt != null && rawOpt != JSONObject.NULL) {
                    String lbl = String.valueOf(rawOpt).trim();
                    if (!lbl.isEmpty()) options.add(lbl);
                }
            }
        }
        if (options.isEmpty()) {
            options.add("同意继续");
            options.add("暂不执行");
        }
        return new ExoRemoteClient.EngineQuestion(qid, title, detail, hostName, options,
                item.optString("artifactVersion", ""), item.optString("sourceHostId", ""), item.optString("workspaceDir", ""));
    }

    /**
     * Android 真实运行态指令分发主入口。
     */
    public static ExecutionOutcome dispatchAndroidCommand(Context ctx, RelayCommand cmd) {
        if (ctx == null || cmd == null) {
            return ExecutionOutcome.failure("invalid_command");
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        String type = cmd.commandType;

        if ("ping".equals(type) || "status".equals(type)
                || "mobile_status".equals(type) || "mobile_bg_status".equals(type)) {
            return ExecutionOutcome.success(collectPhoneStatusJson(app));
        }

        if ("decision_push".equals(type)) {
            List<ExoRemoteClient.EngineQuestion> questions = parseDecisionPushQuestions(cmd);
            List<String> resolvedIds = parseResolvedIdsFromPayload(cmd.payload);
            CommandCoordinator.DecisionPushReport report =
                    CommandCoordinator.notifyRemoteDecisionPushDetailed(app, questions, resolvedIds);
            return ExecutionOutcome.success(report.toResultJson());
        }

        if ("edge_task".equals(type) || "edge_tasks".equals(type)) {
            return PhoneEdgeWorkerEngine.handleRealtimeEdgeTaskEvent(app, cmd.payload);
        }

        if ("app_update_available".equals(type) || "self_update".equals(type) || "update_available".equals(type)) {
            SelfUpdateOrchestrator.onDesktopUpdateNotification(app, cmd.payload);
            JSONObject ack = new JSONObject();
            try {
                ack.put("accepted", true);
                ack.put("autoUpdateEnabled", SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(app));
            } catch (Throwable ignored) {}
            return ExecutionOutcome.success(ack);
        }

        if ("ocr".equals(type) || isMobileBgDispatchType(type)) {
            String resolvedOp = "ocr".equals(type) ? "bg_snapshot" : resolveMobileOpFromCommand(type, cmd.payload);
            JSONObject mergedArgs = buildMobileOpArgs(cmd.payload, resolvedOp);
            String targetPkg = firstNonEmpty(
                    mergedArgs.optString("packageName", ""),
                    mergedArgs.optString("package_name", ""),
                    mergedArgs.optString("pkg", ""),
                    mergedArgs.optString("package", ""),
                    mergedArgs.optString("app", ""));
            Set<String> blacklist = AutoStealthGuard.parseCustomProtectedSet(
                    ConfigManager.getPrivacyBlacklist(app));
            SafetyGuardVerdict verdict = evaluateSafetyGuard(
                    AutoStealthGuard.isTrueStealthActive(app) || ConfigManager.isCleanShieldStealthActive(app),
                    ShellMindAccessibilityService.isLastScreenSensitive(),
                    ShellMindAccessibilityService.getLastForegroundPackage(),
                    targetPkg,
                    blacklist,
                    type,
                    cmd.payload);
            if (verdict.blocked) {
                return ExecutionOutcome.blocked(verdict.reason);
            }

            if ("ocr".equals(type)) {
                return executeOcrRelayCommand(app, cmd.payload);
            }
            return executeBackgroundOrMobileActionCommand(app, type, cmd.payload);
        }

        return ExecutionOutcome.failure("unsupported_command_type:" + type);
    }

    private static ExecutionOutcome executeOcrRelayCommand(Context app, JSONObject payload) {
        String imageB64 = firstNonEmpty(
                payload.optString("imageBase64", ""),
                payload.optString("jpegBase64", ""),
                payload.optString("base64", ""));
        if (!imageB64.isEmpty()) {
            long timeoutMs = payload.optLong("timeoutMs", LocalOcrEngine.recommendedFallbackTimeoutMs());
            int targetW = payload.optInt("width", 0);
            int targetH = payload.optInt("height", 0);
            LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeJpegBase64Sync(
                    app, imageB64, targetW, targetH, timeoutMs);
            if (BgVirtualDisplayManager.isOcrResultSensitive(ocr)) {
                return ExecutionOutcome.blocked("离线识字检测到支付或密码敏感内容，已由安全守卫拦截");
            }
            if (ocr == null || !ocr.ok) {
                return ExecutionOutcome.failure(ocr != null && !ocr.error.isEmpty() ? ocr.error : "local_ocr_failed");
            }
            JSONObject out = new JSONObject();
            try {
                out.put("engine", ocr.engineName);
                out.put("lineCount", ocr.lineCount());
                out.put("compactText", ocr.compactText);
                out.put("elapsedMs", ocr.elapsedMs);
                JSONObject compact = LocalOcrEngine.toCompactNodesJson(ocr);
                out.put("nodes", compact.optJSONArray("nodes"));
            } catch (Throwable ignored) {}
            return ExecutionOutcome.success(out);
        }
        JSONObject args = buildMobileOpArgs(payload, "bg_snapshot");
        try {
            args.put("forceOcr", true);
        } catch (Throwable ignored) {}
        JSONObject opRes = sMobileOpInvoker.invoke(app, "bg_snapshot", args);
        return normalizeMobileOpOutcome(opRes, "bg_snapshot");
    }

    private static ExecutionOutcome executeBackgroundOrMobileActionCommand(
            Context app,
            String commandType,
            JSONObject payload
    ) {
        String normalizedOp = resolveMobileOpFromCommand(commandType, payload);
        if (normalizedOp.isEmpty()) {
            return ExecutionOutcome.failure("missing_mobile_op");
        }
        JSONObject args = buildMobileOpArgs(payload, normalizedOp);
        JSONObject opRes = sMobileOpInvoker.invoke(app, normalizedOp, args);
        return normalizeMobileOpOutcome(opRes, normalizedOp);
    }

    public static JSONObject collectPhoneStatusJson(Context app) {
        JSONObject out = new JSONObject();
        try {
            out.put("online", true);
            out.put("deviceId", resolveStableDeviceId(app));
            String model = Build.MODEL != null && !Build.MODEL.trim().isEmpty() ? Build.MODEL.trim() : "Android";
            out.put("deviceName", model);
            int[] battery = readBatteryStatus(app);
            out.put("batteryPercent", battery[0]);
            out.put("charging", battery[1] == 1);
            String activeCh = ExoRemoteClient.getLastActiveEngineChannel();
            String activeEp = ExoRemoteClient.getLastActiveEngineEndpoint();
            boolean isFrp = ExoE2eeCrypto.isFrpPublicEndpoint(activeEp);
            String route;
            if (ExoHostProfileStore.CHANNEL_USB.equals(activeCh)) {
                route = "USB";
            } else if (ExoHostProfileStore.CHANNEL_LAN.equals(activeCh)) {
                route = "LAN_WIFI";
            } else if (ExoHostProfileStore.CHANNEL_REMOTE.equals(activeCh)) {
                route = isFrp ? "REMOTE_FRP_E2EE" : "REMOTE_E2EE";
            } else if (WirelessAdbPairer.isWifiConnected(app)) {
                route = "WIFI";
            } else if (isAnyNetworkAvailable(app)) {
                route = "CELLULAR";
            } else {
                route = "OFFLINE";
            }
            out.put("networkRoute", route);
            out.put("activeChannel", activeCh);
            out.put("bgDisplayReady", BgBrowserRelayController.isBgDisplayReady(app));
            out.put("localOcrReady", LocalOcrEngine.isAvailable(app));
            out.put("stealthActive", AutoStealthGuard.isTrueStealthActive(app));
            out.put("timestamp", System.currentTimeMillis());
        } catch (Throwable ignored) {}
        return out;
    }

    public static String resolveStableDeviceId(Context app) {
        if (app != null) {
            try {
                String aid = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ANDROID_ID);
                if (aid != null && !aid.trim().isEmpty()) {
                    return sanitizeRelayDeviceId("shellmind-" + aid.trim());
                }
            } catch (Throwable ignored) {}
        }
        String model = Build.MODEL != null && !Build.MODEL.trim().isEmpty() ? Build.MODEL.trim() : "mobile";
        return sanitizeRelayDeviceId("shellmind-" + Math.abs(model.hashCode()));
    }

    public static boolean isAnyNetworkAvailable(Context app) {
        if (app == null) return false;
        if (ExoRemoteClient.isUsbDirectDetected()) return true;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    app.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) return false;
                NetworkCapabilities nc = cm.getNetworkCapabilities(active);
                if (nc == null) return false;
                return nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB);
            }
            @SuppressWarnings("deprecation")
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static int[] readBatteryStatus(Context app) {
        int pct = -1;
        int charging = 0;
        if (app == null) return new int[]{pct, charging};
        try {
            Intent intent = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (intent != null) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) {
                    pct = Math.max(0, Math.min(100, (level * 100) / scale));
                }
                int st = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                if (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL) {
                    charging = 1;
                }
            }
        } catch (Throwable ignored) {}
        return new int[]{pct, charging};
    }

    private static List<String> collectInspectableTextsFromPayload(JSONObject payload) {
        List<String> out = new ArrayList<>();
        if (payload == null) return out;
        String[] keys = {"text", "target", "click_text", "input_text", "query", "keyword",
                "goal", "prompt", "screenText", "ocrText", "label", "app", "reason"};
        for (String k : keys) {
            String v = payload.optString(k, "").trim();
            if (!v.isEmpty()) out.add(v);
        }
        for (String nestedKey : new String[]{"params", "args"}) {
            JSONObject nested = payload.optJSONObject(nestedKey);
            if (nested != null) {
                for (String k : keys) {
                    String v = nested.optString(k, "").trim();
                    if (!v.isEmpty()) out.add(v);
                }
                collectStepTexts(nested.optJSONArray("steps"), out);
            }
        }
        collectStepTexts(payload.optJSONArray("steps"), out);
        return out;
    }

    private static void collectStepTexts(JSONArray steps, List<String> out) {
        if (steps == null) return;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject s = steps.optJSONObject(i);
            if (s == null) continue;
            for (String k : new String[]{"target", "text", "click_text", "input_text"}) {
                String v = s.optString(k, "").trim();
                if (!v.isEmpty()) out.add(v);
            }
        }
    }

    private static List<String> parseResolvedIdsFromPayload(JSONObject payload) {
        if (payload == null) return Collections.emptyList();
        JSONArray arr = payload.optJSONArray("resolvedIds");
        if (arr == null) arr = payload.optJSONArray("recentlyResolvedApprovals");
        if (arr == null) arr = payload.optJSONArray("resolvedQuestionIds");
        return ExoRemoteClient.parseResolvedApprovalIds(arr);
    }

    private static void copyJsonKeys(JSONObject src, JSONObject dst) {
        if (src == null || dst == null) return;
        Iterator<String> it = src.keys();
        while (it.hasNext()) {
            String k = it.next();
            try {
                dst.put(k, src.opt(k));
            } catch (Throwable ignored) {}
        }
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
