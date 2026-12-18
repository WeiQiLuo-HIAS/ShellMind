package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ShellMind v4.1 精密磁吸按需装配状态机与能力目录 (DynamicSurfaceAssembler)：
 * 1. 定义 6 枚 100% 绑定真实本机能力的可装配模块（remote / stealth / pocket / connect / bg_display / memory）；
 * 2. 区分当前对话由 Agent / 场景自动装出的临时模块与用户手动「固定」的常驻模块，新建对话时自动清理未固定项、保留固定项；
 * 3. 与 ConnectionStateEngine 单一物理真值联动：4G 下电脑直连物理置灰锁禁并明示解锁条件，两级隐身如实区分 1 级随时可用与 2 级使用情况权限门控；
 * 4. 提供纯 Java 离线自然语言意图感应 inferLocalSurfaceRequest，零网络零密钥也能自然触发磁吸装配或打开装配台。
 */
public final class DynamicSurfaceAssembler {

    public static final String MODULE_REMOTE = "remote";
    public static final String MODULE_STEALTH = "stealth";
    public static final String MODULE_POCKET = "pocket";
    public static final String MODULE_CONNECT = "connect";
    public static final String MODULE_BG_DISPLAY = "bg_display";
    public static final String MODULE_MEMORY = "memory";

    public static final List<String> ALL_MODULE_IDS = Collections.unmodifiableList(Arrays.asList(
            MODULE_REMOTE,
            MODULE_STEALTH,
            MODULE_POCKET,
            MODULE_CONNECT,
            MODULE_BG_DISPLAY,
            MODULE_MEMORY
    ));

    private static final String PREF_ACTIVE_MODULES_JSON = "dynamic_surface_active_json";
    private static final String PREF_PINNED_MODULES_JSON = "dynamic_surface_pinned_json";

    public enum ModuleId {
        REMOTE(MODULE_REMOTE, "远程连接电脑", "出门用 4G/5G 免服务器直达电脑"),
        STEALTH(MODULE_STEALTH, "银行与游戏隐身", "1 级一键真隐身，2 级进银行和游戏自动隐身"),
        POCKET(MODULE_POCKET, "临时备忘", "取件码与临时待办，点圈即标完成"),
        CONNECT(MODULE_CONNECT, "电脑直连", "同 Wi-Fi / 热点 / USB 局域网直连家里电脑"),
        BG_DISPLAY(MODULE_BG_DISPLAY, "后台副屏", "不可见小屏静默查软件，不抢当前主屏"),
        MEMORY(MODULE_MEMORY, "我的记忆", "我记住的习惯与电脑同步记忆卡片");

        public final String id;
        public final String title;
        public final String subtitle;

        ModuleId(String id, String title, String subtitle) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
        }

        public static ModuleId fromId(String raw) {
            String norm = normalizeModuleId(raw);
            if (norm == null) return null;
            for (ModuleId m : values()) {
                if (m.id.equals(norm)) return m;
            }
            return null;
        }
    }

    /**
     * 主幕当前已装入的磁吸模块条目。
     */
    public static final class ActiveModule {
        public final String id;
        public final String reason;
        public final boolean pinned;
        public final long assembledAtMs;

        public ActiveModule(String id, String reason, boolean pinned, long assembledAtMs) {
            this.id = id != null ? id.trim() : "";
            this.reason = cleanCopy(reason);
            this.pinned = pinned;
            this.assembledAtMs = assembledAtMs;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", getTitle(id));
                o.put("reason", reason);
                o.put("pinned", pinned);
                o.put("assembledAtMs", assembledAtMs);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    /**
     * 「装配台」全景目录项：包含实线已装状态、固定状态、物理门控状态（READY / LOCKED_VISIBLE）与诚实解锁提示。
     */
    public static final class CatalogEntry {
        public final String id;
        public final String title;
        public final String subtitle;
        public final boolean active;
        public final boolean pinned;
        public final String reason;
        public final ConnectionStateEngine.CapabilityGate gate;
        public final ConnectionStateEngine.CapabilityGate secondaryGate;
        public final String statusSummary;
        public final String secondarySummary;

        public CatalogEntry(
                String id,
                String title,
                String subtitle,
                boolean active,
                boolean pinned,
                String reason,
                ConnectionStateEngine.CapabilityGate gate,
                ConnectionStateEngine.CapabilityGate secondaryGate,
                String statusSummary,
                String secondarySummary
        ) {
            this.id = id;
            this.title = cleanCopy(title);
            this.subtitle = cleanCopy(subtitle);
            this.active = active;
            this.pinned = pinned;
            this.reason = cleanCopy(reason);
            this.gate = gate != null ? gate : ConnectionStateEngine.CapabilityGate.ready("已就绪");
            this.secondaryGate = secondaryGate;
            this.statusSummary = cleanCopy(statusSummary);
            this.secondarySummary = cleanCopy(secondarySummary);
        }

        public boolean isReady() {
            return gate.isReady();
        }

        public boolean isLocked() {
            return gate.isLocked();
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("subtitle", subtitle);
                o.put("active", active);
                o.put("pinned", pinned);
                o.put("reason", reason);
                o.put("ready", isReady());
                o.put("gateReason", gate.reason);
                o.put("unlockActionLabel", gate.unlockActionLabel);
                o.put("statusSummary", statusSummary);
                if (secondaryGate != null) {
                    o.put("secondaryReady", secondaryGate.isReady());
                    o.put("secondaryReason", secondaryGate.reason);
                    o.put("secondaryUnlockActionLabel", secondaryGate.unlockActionLabel);
                    o.put("secondarySummary", secondarySummary);
                }
            } catch (Throwable ignored) {}
            return o;
        }
    }

    /**
     * 一次装配/收起变更回执。
     */
    public static final class SurfaceChange {
        public final List<String> addedIds;
        public final List<String> dismissedIds;
        public final List<String> activeIds;
        public final String reason;

        public SurfaceChange(
                List<String> addedIds,
                List<String> dismissedIds,
                List<String> activeIds,
                String reason
        ) {
            this.addedIds = addedIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(addedIds))
                    : Collections.emptyList();
            this.dismissedIds = dismissedIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(dismissedIds))
                    : Collections.emptyList();
            this.activeIds = activeIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(activeIds))
                    : Collections.emptyList();
            this.reason = cleanCopy(reason);
        }

        public boolean hasChanges() {
            return !addedIds.isEmpty() || !dismissedIds.isEmpty();
        }
    }

    /**
     * 离线自然语言意图感应结果（纯函数，零网络零密钥可单测）。
     */
    public static final class LocalSurfaceIntent {
        public final boolean matched;
        public final boolean openDeckDialog;
        public final List<String> assembleIds;
        public final List<String> dismissIds;
        public final String reason;
        public final String replySummary;

        public LocalSurfaceIntent(
                boolean matched,
                boolean openDeckDialog,
                List<String> assembleIds,
                List<String> dismissIds,
                String reason,
                String replySummary
        ) {
            this.matched = matched;
            this.openDeckDialog = openDeckDialog;
            this.assembleIds = assembleIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(assembleIds))
                    : Collections.emptyList();
            this.dismissIds = dismissIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(dismissIds))
                    : Collections.emptyList();
            this.reason = cleanCopy(reason);
            this.replySummary = cleanCopy(replySummary);
        }

        public static LocalSurfaceIntent none() {
            return new LocalSurfaceIntent(false, false, Collections.emptyList(), Collections.emptyList(), "", "");
        }
    }

    private DynamicSurfaceAssembler() {}

    /**
     * 规范化模块 ID（兼容模型传入的标准枚举值与常见中文别名）。
     */
    public static String normalizeModuleId(String raw) {
        if (raw == null) return null;
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return null;
        switch (clean) {
            case MODULE_REMOTE:
            case "remote_channel":
            case "remote_web":
            case "远程":
            case "远程通道":
            case "出门远程":
            case "出门远程通道":
            case "远程连接电脑":
            case "远程连接":
            case "远程页":
                return MODULE_REMOTE;
            case MODULE_STEALTH:
            case "shield":
            case "auto_stealth":
            case "隐身":
            case "隐身模式":
            case "隐身护盾":
            case "两级隐身":
            case "两级隐身护盾":
            case "银行与游戏隐身":
            case "防检测":
                return MODULE_STEALTH;
            case MODULE_POCKET:
            case "pocket_ledger":
            case "temp":
            case "memo":
            case "暂存":
            case "随手暂存":
            case "取件码":
            case "临时备忘":
                return MODULE_POCKET;
            case MODULE_CONNECT:
            case "lan":
            case "desktop":
            case "pair":
            case "直连":
            case "电脑直连":
            case "连接电脑":
            case "连电脑":
                return MODULE_CONNECT;
            case MODULE_BG_DISPLAY:
            case "bg":
            case "virtual_display":
            case "bgdisplay":
            case "副屏":
            case "后台副屏":
            case "后台小屏":
            case "无线调试":
                return MODULE_BG_DISPLAY;
            case MODULE_MEMORY:
            case "memories":
            case "vault":
            case "记忆":
            case "我的记忆":
            case "外置记忆":
            case "外置皮层":
            case "长期记忆":
            case "我记住的事":
                return MODULE_MEMORY;
            default:
                return null;
        }
    }

    public static String getTitle(String id) {
        ModuleId m = ModuleId.fromId(id);
        return m != null ? m.title : cleanCopy(id);
    }

    public static String getSubtitle(String id) {
        ModuleId m = ModuleId.fromId(id);
        return m != null ? m.subtitle : "";
    }

    /**
     * 磁吸装入 1~N 枚真实能力模块（自动去重并保留已有固定标记）。
     */
    public static synchronized SurfaceChange assemble(Context ctx, List<String> ids, String reason) {
        List<String> normalized = normalizeModuleIdList(ids);
        String cleanReason = cleanCopy(reason);
        if (cleanReason.isEmpty()) {
            cleanReason = "当前显示";
        }
        Map<String, ActiveModule> current = loadActiveMapLocked(ctx);
        Set<String> pinnedSet = loadPinnedSetLocked(ctx);
        List<String> added = new ArrayList<>();
        long now = System.currentTimeMillis();

        for (String modId : normalized) {
            boolean isPinned = pinnedSet.contains(modId)
                    || (current.containsKey(modId) && current.get(modId).pinned);
            if (!current.containsKey(modId)) {
                added.add(modId);
            }
            current.put(modId, new ActiveModule(modId, cleanReason, isPinned, now));
            if (isPinned) {
                pinnedSet.add(modId);
            }
        }
        saveStateLocked(ctx, current, pinnedSet);
        return new SurfaceChange(added, Collections.emptyList(), new ArrayList<>(current.keySet()), cleanReason);
    }

    /**
     * 收起/卸下指定模块（同时解除其固定标记，避免手动收起后又在下次自动弹回）。
     */
    public static synchronized SurfaceChange dismiss(Context ctx, List<String> ids) {
        List<String> normalized = normalizeModuleIdList(ids);
        Map<String, ActiveModule> current = loadActiveMapLocked(ctx);
        Set<String> pinnedSet = loadPinnedSetLocked(ctx);
        List<String> removed = new ArrayList<>();

        for (String modId : normalized) {
            boolean existed = current.remove(modId) != null;
            boolean unpinned = pinnedSet.remove(modId);
            if (existed || unpinned) {
                removed.add(modId);
            }
        }
        saveStateLocked(ctx, current, pinnedSet);
        return new SurfaceChange(Collections.emptyList(), removed, new ArrayList<>(current.keySet()), "");
    }

    /**
     * 切换模块「固定」状态：
     * - 固定时：若尚未装入则自动装入主幕并持久化至 pinnedModules；
     * - 取消固定时：从 pinnedModules 移除，当前对话中保持可见，新建对话时自动清理。
     */
    public static synchronized boolean togglePin(Context ctx, String id) {
        String norm = normalizeModuleId(id);
        if (norm == null) return false;
        Map<String, ActiveModule> current = loadActiveMapLocked(ctx);
        Set<String> pinnedSet = loadPinnedSetLocked(ctx);
        ActiveModule existing = current.get(norm);
        boolean wasPinned = pinnedSet.contains(norm) || (existing != null && existing.pinned);
        boolean nowPinned = !wasPinned;

        if (nowPinned) {
            pinnedSet.add(norm);
            String reason = existing != null && !existing.reason.isEmpty() ? existing.reason : "已手动固定";
            long ts = existing != null ? existing.assembledAtMs : System.currentTimeMillis();
            current.put(norm, new ActiveModule(norm, reason, true, ts));
        } else {
            pinnedSet.remove(norm);
            if (existing != null) {
                current.put(norm, new ActiveModule(norm, existing.reason, false, existing.assembledAtMs));
            }
        }
        saveStateLocked(ctx, current, pinnedSet);
        return nowPinned;
    }

    /**
     * 新建对话时自动清理未固定的临时模块，完整保留用户手动固定的常驻模块。
     */
    public static synchronized List<String> clearEphemeralOnNewSession(Context ctx) {
        Map<String, ActiveModule> current = loadActiveMapLocked(ctx);
        Set<String> pinnedSet = loadPinnedSetLocked(ctx);
        Map<String, ActiveModule> kept = new LinkedHashMap<>();
        List<String> cleared = new ArrayList<>();

        for (Map.Entry<String, ActiveModule> entry : current.entrySet()) {
            String modId = entry.getKey();
            ActiveModule am = entry.getValue();
            if (pinnedSet.contains(modId) || am.pinned) {
                pinnedSet.add(modId);
                kept.put(modId, new ActiveModule(modId, "已固定", true, am.assembledAtMs));
            } else {
                cleared.add(modId);
            }
        }
        for (String pinId : pinnedSet) {
            if (!kept.containsKey(pinId)) {
                kept.put(pinId, new ActiveModule(pinId, "已固定", true, System.currentTimeMillis()));
            }
        }
        saveStateLocked(ctx, kept, pinnedSet);
        return cleared;
    }

    /**
     * 获取当前在主幕呈现的活跃模块列表（保证所有已固定项均在线）。
     */
    public static synchronized List<ActiveModule> getActiveModules(Context ctx) {
        Map<String, ActiveModule> current = loadActiveMapLocked(ctx);
        Set<String> pinnedSet = loadPinnedSetLocked(ctx);
        boolean dirty = false;
        for (String pinId : pinnedSet) {
            ActiveModule existing = current.get(pinId);
            if (existing == null) {
                current.put(pinId, new ActiveModule(pinId, "已固定常驻", true, System.currentTimeMillis()));
                dirty = true;
            } else if (!existing.pinned) {
                current.put(pinId, new ActiveModule(pinId, existing.reason, true, existing.assembledAtMs));
                dirty = true;
            }
        }
        if (dirty) {
            saveStateLocked(ctx, current, pinnedSet);
        }
        return Collections.unmodifiableList(new ArrayList<>(current.values()));
    }

    public static synchronized Set<String> getPinnedModuleIds(Context ctx) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(loadPinnedSetLocked(ctx)));
    }

    /**
     * 纯函数全景目录生成（无需 Context，供纯 JVM 单测与「装配台」直接渲染实线已装 + 虚线待装/锁灰全景）。
     */
    public static List<CatalogEntry> listAllCatalog(ConnectionStateEngine.Snapshot snapshot) {
        return listAllCatalog(snapshot, Collections.emptyList(), Collections.emptySet(), false, false, 0, 0, false);
    }

    /**
     * 结合当前持久化状态与实时物理快照生成「装配台」6 枚全景目录。
     */
    public static List<CatalogEntry> listAllCatalog(Context ctx, ConnectionStateEngine.Snapshot snapshot) {
        List<ActiveModule> activeList = getActiveModules(ctx);
        Set<String> pinnedSet = getPinnedModuleIds(ctx);
        boolean level1Stealth = ctx != null && AutoStealthGuard.isLevel1ManualStealthActive(ctx);
        boolean level2Switch = ctx != null && AutoStealthGuard.isAutoStealthEnabled(ctx);
        boolean notifAccessEnabled = ctx != null && ShellMindNotificationService.isNotificationAccessEnabled(ctx);
        int activePocketCount = 0;
        int memoryCount = 0;
        if (ctx != null) {
            try {
                JSONArray pocket = DualMemoryVault.loadPocketItems(ctx, true);
                activePocketCount = pocket != null ? pocket.length() : 0;
            } catch (Throwable ignored) {}
            try {
                List<DualMemoryVault.MemoryCard> local = DualMemoryVault.loadHumanMemoryCards(ctx);
                List<DualMemoryVault.MemoryCard> remote = DualMemoryVault.loadCachedRemoteMemoryCards(ctx);
                List<DualMemoryVault.MemoryCard> merged = remote.isEmpty()
                        ? local
                        : DualMemoryVault.mergeLocalAndRemoteCards(local, remote);
                for (DualMemoryVault.MemoryCard c : merged) {
                    if (c != null && !c.stale && !c.text.isEmpty()) {
                        memoryCount++;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return listAllCatalog(snapshot, activeList, pinnedSet, level1Stealth, level2Switch,
                activePocketCount, memoryCount, notifAccessEnabled);
    }

    public static List<CatalogEntry> listAllCatalog(
            ConnectionStateEngine.Snapshot snapshot,
            List<ActiveModule> activeList,
            Set<String> pinnedIds,
            boolean level1StealthActive,
            boolean level2AutoSwitchEnabled,
            int activePocketCount,
            int activeMemoryCount
    ) {
        return listAllCatalog(snapshot, activeList, pinnedIds, level1StealthActive,
                level2AutoSwitchEnabled, activePocketCount, activeMemoryCount, false);
    }

    public static List<CatalogEntry> listAllCatalog(
            ConnectionStateEngine.Snapshot snapshot,
            List<ActiveModule> activeList,
            Set<String> pinnedIds,
            boolean level1StealthActive,
            boolean level2AutoSwitchEnabled,
            int activePocketCount,
            int activeMemoryCount,
            boolean notifAccessEnabled
    ) {
        ConnectionStateEngine.Snapshot snap = snapshot != null
                ? snapshot
                : ConnectionStateEngine.evaluate(ConnectionStateEngine.RawInputs.builder().build());
        Map<String, ActiveModule> activeById = new LinkedHashMap<>();
        if (activeList != null) {
            for (ActiveModule am : activeList) {
                if (am != null && !am.id.isEmpty()) {
                    activeById.put(am.id, am);
                }
            }
        }
        Set<String> pinned = pinnedIds != null ? pinnedIds : Collections.emptySet();
        List<CatalogEntry> out = new ArrayList<>(ALL_MODULE_IDS.size());

        for (ModuleId mod : ModuleId.values()) {
            ActiveModule am = activeById.get(mod.id);
            boolean isActive = am != null;
            boolean isPinned = pinned.contains(mod.id) || (am != null && am.pinned);
            String reason = am != null ? am.reason : "";

            ConnectionStateEngine.CapabilityGate gate;
            ConnectionStateEngine.CapabilityGate secondaryGate = null;
            String statusSummary;
            String secondarySummary = "";

            switch (mod) {
                case REMOTE:
                    gate = snap.remoteEngineGate;
                    statusSummary = snap.remoteEngineOnline
                            ? ("远程加密直连在线 · " + (!snap.activeHostName.isEmpty() ? snap.activeHostName : "我的电脑"))
                            : (snap.remoteEngineConfigured
                                    ? ("已配置远程引擎 · " + (!snap.activeHostName.isEmpty() ? snap.activeHostName : "点此连接"))
                                    : "支持 4G/5G 远程加密直连电脑，不依赖 Wi-Fi");
                    break;
                case STEALTH:
                    gate = ConnectionStateEngine.CapabilityGate.ready("1 级手动一键真隐身随时可用");
                    secondaryGate = snap.autoStealthGate;
                    statusSummary = level1StealthActive
                            ? "手动隐身：已开启 · 点此退出"
                            : "手动隐身：未开启 · 随时一键生效";
                    if (snap.autoStealthGate.isReady()) {
                        secondarySummary = level2AutoSwitchEnabled
                                ? "2 级银行与游戏自动隐身：已开启守护"
                                : "2 级使用情况权限已授权 · 可随时开启自动隐身";
                    } else {
                        secondarySummary = "2 级自动隐身未授权「使用情况访问」，点「去开启」后自动生效";
                    }
                    break;
                case POCKET:
                    gate = ConnectionStateEngine.CapabilityGate.ready("零网络本机随时可用");
                    statusSummary = activePocketCount > 0
                            ? ("当前有 " + activePocketCount + " 条未完成取件码或临时备忘")
                            : "当前暂无未完成备忘，随时可新记一条";
                    secondarySummary = notifAccessEnabled
                            ? "快递取件码自动收集已开启"
                            : "开启通知读取后可自动收集快递取件码";
                    break;
                case CONNECT:
                    gate = snap.lanDirectGate;
                    if (snap.lanDirectGate.isLocked()) {
                        statusSummary = "当前未连 Wi-Fi · 连上 Wi-Fi 自动亮起";
                    } else if (snap.usbTunnelReady && !snap.desktopOnline) {
                        statusSummary = "已检测到 USB 有线直连 · 点此一键连接";
                    } else if (snap.desktopOnline) {
                        String prefix = (snap.hotspotActive && !snap.wifiConnected) ? "热点已连上 " : "已连上 ";
                        statusSummary = !snap.desktopName.isEmpty()
                                ? (prefix + snap.desktopName)
                                : (snap.hotspotActive && !snap.wifiConnected ? "热点已连上电脑" : "已连上同网电脑");
                    } else if (!snap.discoveredLanUrl.isEmpty()) {
                        statusSummary = !snap.desktopName.isEmpty()
                                ? ("发现同网电脑 · 连上 " + snap.desktopName)
                                : "已发现同网电脑 · 点此一键直连";
                    } else if (snap.hotspotActive && !snap.wifiConnected) {
                        statusSummary = "个人热点局域网已就绪 · 6 位码：" + snap.precomputedPairCode;
                    } else {
                        statusSummary = "本机 6 位连接码：" + snap.precomputedPairCode;
                    }
                    break;
                case BG_DISPLAY:
                    gate = snap.bgRelayGate;
                    statusSummary = snap.bgDisplayReady
                            ? "后台副屏已就绪，可静默在后台查软件"
                            : ("尚未激活（前置就绪 " + snap.wirelessPairReadyStepsCount() + "/3 关）");
                    break;
                case MEMORY:
                default:
                    gate = ConnectionStateEngine.CapabilityGate.ready("本地缓存与偏好随时可读");
                    statusSummary = activeMemoryCount > 0
                            ? ("已记住 " + activeMemoryCount + " 条有效习惯与记忆")
                            : "聊得多了，常说的习惯会自动记在这里";
                    break;
            }

            out.add(new CatalogEntry(
                    mod.id,
                    mod.title,
                    mod.subtitle,
                    isActive,
                    isPinned,
                    reason,
                    gate,
                    secondaryGate,
                    statusSummary,
                    secondarySummary
            ));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 纯函数离线自然语言意图感应（零网络、零密钥、纯 JVM 可单测）：
     * - 支持明确打开装配台（如「打开装配台」「看看装配台」）；
     * - 支持自然组合摆出/装出/收起指定模块（如「把隐身和远程摆出来」「收起远程和隐身」）；
     * - 支持典型场景自动感应（如「我要出门用远程」「我要进银行打开隐身」）。
     */
    public static LocalSurfaceIntent inferLocalSurfaceRequest(String userText) {
        if (userText == null) return LocalSurfaceIntent.none();
        String trimmed = userText.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            return LocalSurfaceIntent.none();
        }
        String clean = trimmed.replaceAll("[。！!，,？?\\s]+$", "");
        if (clean.isEmpty()) return LocalSurfaceIntent.none();

        // 排除知识/教程询问类句子，避免误劫持正常问答
        boolean isQuestion = trimmed.contains("?") || trimmed.contains("？")
                || clean.contains("怎么") || clean.contains("如何") || clean.contains("为什么")
                || clean.contains("是什么") || clean.contains("原理") || clean.contains("教程")
                || clean.contains("能不能") || clean.contains("区别");
        if (isQuestion) {
            return LocalSurfaceIntent.none();
        }

        String low = clean.toLowerCase(Locale.ROOT);

        // 1. 打开「功能面板」全景弹窗（同时兼容用户说「功能面板」与旧词「装配台」）
        if (clean.equals("功能面板") || clean.equals("装配台") || clean.equals("能力装配台") || clean.equals("模块装配台")
                || clean.matches("^(?:请)?(?:帮我)?(?:打开|看看|看下|看一下|查看|进入|呼出|弹出|显示)(?:一下)?(?:我的)?(?:功能面板|能力面板|(?:能力|模块|磁吸)?装配台)$")) {
            return new LocalSurfaceIntent(
                    true,
                    true,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "打开功能面板查看全部功能卡片",
                    "已为你打开功能面板，可以随时手动显示、固定或收起功能卡片。"
            );
        }

        // 2. 识别句子中提及的所有真实模块
        List<String> mentioned = detectMentionedModules(clean, low);

        // 3. 显式收起 / 隐藏功能卡片
        boolean hasDismissVerb = clean.contains("收起") || clean.contains("卸下")
                || clean.contains("撤掉") || clean.contains("撤下") || clean.contains("藏起来")
                || clean.contains("隐藏模块") || clean.contains("隐藏卡片") || clean.contains("收掉");
        if (hasDismissVerb) {
            boolean allCue = clean.contains("全部") || clean.contains("所有")
                    || clean.contains("面板") || clean.contains("卡片") || clean.contains("模块") || clean.contains("装配");
            List<String> targets = !mentioned.isEmpty()
                    ? mentioned
                    : (allCue ? new ArrayList<>(ALL_MODULE_IDS) : Collections.emptyList());
            if (!targets.isEmpty()) {
                String labelList = targets.size() == ALL_MODULE_IDS.size()
                        ? "全部临时功能卡片"
                        : joinModuleTitles(targets);
                return new LocalSurfaceIntent(
                        true,
                        false,
                        Collections.emptyList(),
                        targets,
                        "收起 " + labelList,
                        "已收起" + labelList + "，主界面已恢复清爽。"
                );
            }
        }

        // 4. 显式摆出 / 显示 / 调出功能卡片（保留旧触发词兼容）
        boolean hasAssembleVerb = clean.contains("摆出来") || clean.contains("装出来")
                || clean.contains("放出来") || clean.contains("挂出来") || clean.contains("调出来")
                || clean.contains("磁吸") || clean.contains("装入") || clean.contains("装配")
                || clean.contains("面板") || clean.contains("卡片") || clean.contains("模块")
                || clean.contains("摆上") || clean.contains("挂上") || clean.contains("显示");
        if (hasAssembleVerb && !mentioned.isEmpty()) {
            String names = joinModuleTitles(mentioned);
            return new LocalSurfaceIntent(
                    true,
                    false,
                    mentioned,
                    Collections.emptyList(),
                    names,
                    "已为你打开「" + names + "」功能卡片，就在消息上方可直接操作；用完点右上角即可收起。"
            );
        }

        // 5. 高频生活场景自动感应（出门远程 / 进银行或打游戏隐身 / 连家里电脑）
        LinkedHashSet<String> sceneTargets = new LinkedHashSet<>();
        String sceneReason = "";
        boolean outboundRemoteScene = (clean.contains("出门") || clean.contains("在外") || clean.contains("4g") || low.contains("4g"))
                && (clean.contains("远程") || clean.contains("连电脑") || clean.contains("远程页"));
        if (outboundRemoteScene || clean.equals("我要用远程") || clean.equals("打开远程通道") || clean.equals("打开远程") || clean.equals("远程连接电脑")) {
            sceneTargets.add(MODULE_REMOTE);
            sceneReason = "远程连接电脑";
        }

        boolean sensitiveStealthScene = (clean.contains("银行") || clean.contains("转账")
                || clean.contains("打游戏") || clean.contains("玩游戏") || clean.contains("进游戏"))
                && (clean.contains("隐身") || clean.contains("护盾") || clean.contains("防检测")
                || clean.contains("保护") || clean.contains("准备进") || clean.contains("我要进"));
        if (sensitiveStealthScene) {
            sceneTargets.add(MODULE_STEALTH);
            sceneReason = sceneReason.isEmpty() ? "银行与游戏隐身" : (sceneReason + "、银行与游戏隐身");
        }

        boolean homeLanConnectScene = (clean.contains("在家") || clean.contains("回宿舍") || clean.contains("回办公室") || clean.contains("连家里"))
                && (clean.contains("连电脑") || clean.contains("电脑直连") || clean.contains("配对码") || clean.contains("6位码"));
        if (homeLanConnectScene || clean.equals("显示电脑直连") || clean.equals("我要连家里电脑")) {
            sceneTargets.add(MODULE_CONNECT);
            sceneReason = sceneReason.isEmpty() ? "电脑直连" : (sceneReason + "、电脑直连");
        }

        if (!sceneTargets.isEmpty()) {
            List<String> targetList = new ArrayList<>(sceneTargets);
            String names = joinModuleTitles(targetList);
            return new LocalSurfaceIntent(
                    true,
                    false,
                    targetList,
                    Collections.emptyList(),
                    names,
                    "已为你打开「" + names + "」功能卡片，直接在顶部即可操作，不需要时可随时收起。"
            );
        }

        return LocalSurfaceIntent.none();
    }

    private static List<String> detectMentionedModules(String clean, String low) {
        LinkedHashSet<String> hits = new LinkedHashSet<>();
        if (clean.contains("远程") || low.contains("remote")) {
            hits.add(MODULE_REMOTE);
        }
        if (clean.contains("隐身") || clean.contains("护盾") || clean.contains("防检测") || low.contains("stealth")) {
            hits.add(MODULE_STEALTH);
        }
        if (clean.contains("暂存") || clean.contains("临时备忘") || clean.contains("取件码") || clean.contains("跑腿") || low.contains("pocket")) {
            hits.add(MODULE_POCKET);
        }
        if (clean.contains("电脑直连") || clean.contains("连电脑") || clean.contains("连接电脑")
                || clean.contains("直连") || clean.contains("6位码") || clean.contains("配对码") || low.contains("connect")) {
            hits.add(MODULE_CONNECT);
        }
        if (clean.contains("副屏") || clean.contains("后台小屏") || clean.contains("无线调试") || low.contains("bg_display")) {
            hits.add(MODULE_BG_DISPLAY);
        }
        if (clean.contains("我的记忆") || clean.contains("外置记忆") || clean.contains("记忆") || clean.contains("我记住的事") || low.contains("memory")) {
            hits.add(MODULE_MEMORY);
        }
        return new ArrayList<>(hits);
    }

    public static String joinModuleTitles(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(getTitle(ids.get(i)));
        }
        return sb.toString();
    }

    public static List<String> normalizeModuleIdList(List<String> rawIds) {
        List<String> out = new ArrayList<>();
        if (rawIds == null) return out;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String raw : rawIds) {
            if (raw == null) continue;
            for (String part : raw.split("[,，、\\s]+")) {
                String norm = normalizeModuleId(part);
                if (norm != null && seen.add(norm)) {
                    out.add(norm);
                }
            }
        }
        return out;
    }

    private static Map<String, ActiveModule> loadActiveMapLocked(Context ctx) {
        Map<String, ActiveModule> map = new LinkedHashMap<>();
        if (ctx == null) return map;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return map;
        String raw = sp.getString(PREF_ACTIVE_MODULES_JSON, "");
        if (raw == null || raw.trim().isEmpty()) return map;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String norm = normalizeModuleId(o.optString("id", ""));
                if (norm == null) continue;
                String reason = o.optString("reason", "");
                boolean pinned = o.optBoolean("pinned", false);
                long ts = o.optLong("assembledAtMs", 0L);
                map.put(norm, new ActiveModule(norm, reason, pinned, ts));
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private static Set<String> loadPinnedSetLocked(Context ctx) {
        Set<String> set = new LinkedHashSet<>();
        if (ctx == null) return set;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return set;
        String raw = sp.getString(PREF_PINNED_MODULES_JSON, "");
        if (raw == null || raw.trim().isEmpty()) return set;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String norm = normalizeModuleId(arr.optString(i, ""));
                if (norm != null) {
                    set.add(norm);
                }
            }
        } catch (Throwable ignored) {}
        return set;
    }

    private static void saveStateLocked(
            Context ctx,
            Map<String, ActiveModule> activeMap,
            Set<String> pinnedSet
    ) {
        if (ctx == null) return;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return;
        JSONArray activeArr = new JSONArray();
        for (ActiveModule am : activeMap.values()) {
            activeArr.put(am.toJson());
        }
        JSONArray pinnedArr = new JSONArray();
        for (String p : pinnedSet) {
            pinnedArr.put(p);
        }
        sp.edit()
                .putString(PREF_ACTIVE_MODULES_JSON, activeArr.toString())
                .putString(PREF_PINNED_MODULES_JSON, pinnedArr.toString())
                .apply();
    }

    private static String cleanCopy(String raw) {
        if (raw == null) return "";
        return MonoIcons.stripColorEmoji(raw).trim();
    }
}
