package io.github.shellmind;

import android.content.Context;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** An explicitly scoped WAN conversation. Lookup routes are stored apart from conversation text. */
final class RemoteCodexChat {
    static final String LIST = "/api/exoskeleton/mobile/sessions?hostId=codex";
    static final String CATALOG = "/api/exoskeleton/mobile/sessions";
    static final String CREATE = "/api/exoskeleton/mobile/sessions/create";
    static final String CHAT = "/api/exoskeleton/mobile/chat";
    static final String SESSION_MEDIA = "/api/exoskeleton/mobile/session-media";
    private static final Pattern RAW_UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern RAW_HEX_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{24,}$");
    private static final Pattern LEGACY_ATTACH_LINE = Pattern.compile(
            "^\\s*\\d+\\.\\s*\"([^\"]+)\"\\s*[（(](\\d+)\\s*字节[）)](?:\\s*→\\s*(.+))?\\s*$");
    private static final Pattern ABSOLUTE_DISK_PATH_LINE = Pattern.compile(
            "^\\s*(?:[A-Za-z]:[\\\\/]|\\\\\\\\|/(?:Users|home|var|tmp|mnt|opt)/).+$");
    private static final Pattern RELAY_HEADER_LINE = Pattern.compile(
            "^【(?:外骨骼来信|本会话发出)(?:\\s*·\\s*[^】]+)?】\\s*\\r?\\n");
    private static final Pattern MOBILE_TIME_PREFIX = Pattern.compile(
            "^来自手机\\s*[·•]\\s*\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}\\s+\\d{1,2}:\\d{2}(?::\\d{2})?\\s*");
    private static final Pattern RELAY_ENVELOPE_SENDER = Pattern.compile(
            "收到来自\\s*([^\\s，,。：:的\\r\\n]{1,48})\\s*的(?:协作消息|协作转达|转达|来信)");
    private static final Pattern RELAY_BRACKET_SENDER = Pattern.compile(
            "^【外骨骼来信\\s*[·•]\\s*([^】]{1,48})】");
    private static final Pattern RELAY_DELIVERY_ID = Pattern.compile(
            "(?i)deliveryId\\s*[=：:]\\s*([A-Za-z0-9_.:-]{3,80})");
    private static final Pattern RELAY_ACK_TAIL_LINE = Pattern.compile(
            "(?i)^\\s*(?:请按\\s*deliveryId|请使用\\s*deliveryId|请核对并签收|核对并签收|签收后|收到后请按|deliveryId\\s*[=：:]|ack\\s*[=：:]|roomId\\s*[=：:]|sessionId\\s*[=：:]|workspaceDir\\s*[=：:]|requestId\\s*[=：:]|请调用\\s*exo_bus|请通过\\s*exo_bus).*$");
    private static final Pattern RELAY_PROJECT_HEADER_LINE = Pattern.compile(
            "^\\s*外骨骼项目[^\\r\\n]*收到来自[^\\r\\n]*的(?:协作消息|协作转达|转达|来信)[^\\r\\n]*$");
    private static final Pattern RELAY_BODY_MARKER = Pattern.compile(
            "^\\s*(?:消息内容|协作内容|转达内容|正文|内容)\\s*[：:]\\s*");
    private static final DateTimeFormatter FMT_HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter FMT_MD = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT);
    private static final DateTimeFormatter FMT_YMD = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    static final class Target {
        final String session, workspace, title, hostId;
        final String runState, updatedAt, projectName, summary;
        final long updatedAtMs;
        final boolean fallbackTitle;

        Target(String session, String workspace, String title) {
            this("codex", session, workspace, title, "", "", "", "");
        }
        Target(String hostId, String session, String workspace, String title) {
            this(hostId, session, workspace, title, "", "", "", "");
        }
        Target(String hostId, String session, String workspace, String title,
               String runState, String updatedAt, String projectName, String summary) {
            this.hostId = cleanText(hostId);
            this.session = cleanText(session);
            this.workspace = cleanText(workspace);
            this.runState = cleanText(runState);
            this.updatedAt = cleanText(updatedAt);
            this.projectName = cleanText(projectName);
            this.summary = cleanText(summary);
            this.updatedAtMs = parseEpochMs(this.updatedAt);

            String cleanTitle = cleanText(title);
            if (isBlankOrRawId(cleanTitle, this.session)) {
                String fromSummary = compactSummaryTitle(this.summary);
                if (!fromSummary.isEmpty()) {
                    this.title = fromSummary;
                    this.fallbackTitle = false;
                } else {
                    String suffix = shortCodeSuffix(this.session);
                    this.title = hostName() + " 对话" + (suffix.isEmpty() ? "" : " " + suffix);
                    this.fallbackTitle = true;
                }
            } else {
                this.title = cleanTitle;
                this.fallbackTitle = false;
            }
        }
        String hostName() {
            return "codex".equals(hostId) ? "Codex" : "antigravity".equals(hostId) ? "反重力" : "dsh".equals(hostId) ? "DSH" : hostId;
        }
        boolean isRunning() {
            return isRunningState(runState);
        }
        boolean isWaiting() {
            return isWaitingState(runState);
        }
        String stateLabel() {
            return formatStateLabel(runState);
        }
        String scopeName() {
            return resolveScopeName(projectName, workspace);
        }
        String relativeTime() {
            return formatRelativeTime(updatedAt);
        }
        String relativeTime(long nowMs) {
            return formatRelativeTime(updatedAt, nowMs);
        }
        String subtitle() {
            return subtitle(System.currentTimeMillis());
        }
        String subtitle(long nowMs) {
            return buildHumanSubtitle(runState, projectName, workspace, updatedAt, nowMs);
        }
        String label() {
            return subtitle();
        }
        boolean matchesQuery(String rawQuery) {
            String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) return true;
            return (title + " " + projectName + " " + scopeName() + " " + workspace + " "
                    + summary + " " + session + " " + stateLabel() + " " + hostName())
                    .toLowerCase(Locale.ROOT).contains(q);
        }
        boolean ready() {
            return supported(hostId) && !session.trim().isEmpty()
                    && !session.startsWith("ws:") && !session.startsWith("strm_");
        }
        String key() { return hostId + "\n" + workspace + "\n" + session; }
        String index(ExoHostProfileStore.HostProfile host) {
            String route = host.hostId + "\n" + host.keyId + "\n"
                    + ("codex".equals(hostId) ? "" : hostId + "\n") + workspace + "\n" + session;
            return UUID.nameUUIDFromBytes(route.getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    static String cleanText(String s) {
        return s == null ? "" : s.trim();
    }

    static boolean isBlankOrRawId(String title, String sessionId) {
        String t = cleanText(title);
        if (t.isEmpty()) return true;
        String sid = cleanText(sessionId);
        if (!sid.isEmpty() && t.equalsIgnoreCase(sid)) return true;
        return RAW_UUID_PATTERN.matcher(t).matches() || RAW_HEX_ID_PATTERN.matcher(t).matches();
    }

    static String compactSummaryTitle(String summary) {
        String cleaned = MarkdownRenderer.toPlainSummary(cleanText(summary));
        String s = cleaned.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || RAW_UUID_PATTERN.matcher(s).matches() || RAW_HEX_ID_PATTERN.matcher(s).matches()) {
            return "";
        }
        return s.length() > 48 ? s.substring(0, 48) + "…" : s;
    }

    static String shortCodeSuffix(String sessionId) {
        String sid = cleanText(sessionId);
        if (sid.isEmpty()) return "";
        String alnum = sid.replaceAll("[^A-Za-z0-9]", "");
        if (alnum.isEmpty()) return "";
        String tail = alnum.length() <= 4 ? alnum : alnum.substring(alnum.length() - 4);
        return "#" + tail.toLowerCase(Locale.ROOT);
    }

    static boolean isRunningState(String rawState) {
        String s = cleanText(rawState).toUpperCase(Locale.ROOT);
        return s.contains("RUNNING") || s.contains("ACTIVE") || s.contains("BUSY") || s.contains("IN_PROGRESS");
    }

    static boolean isWaitingState(String rawState) {
        String s = cleanText(rawState).toUpperCase(Locale.ROOT);
        return s.contains("WAITING") || s.contains("PENDING");
    }

    static boolean isUnknownState(String rawState) {
        String s = cleanText(rawState).toUpperCase(Locale.ROOT);
        return s.contains("UNKNOWN");
    }

    static String formatStateLabel(String rawState) {
        if (isRunningState(rawState)) return "运行中";
        if (isWaitingState(rawState)) return "待确认";
        if (isUnknownState(rawState)) return "待核实";
        String s = cleanText(rawState).toUpperCase(Locale.ROOT);
        if (s.contains("ERROR") || s.contains("FAIL")) return "异常";
        return "空闲";
    }

    static String resolveScopeName(String projectName, String workspace) {
        String explicit = cleanText(projectName);
        if (!explicit.isEmpty()) return explicit;
        String ws = cleanText(workspace).replace('\\', '/');
        while (ws.endsWith("/") && ws.length() > 1) {
            ws = ws.substring(0, ws.length() - 1);
        }
        if (ws.isEmpty()) return "独立对话";
        int idx = ws.lastIndexOf('/');
        String leaf = idx >= 0 ? ws.substring(idx + 1) : ws;
        return leaf.isEmpty() ? ws : leaf;
    }

    static long parseEpochMs(String rawTs) {
        String s = cleanText(rawTs);
        if (s.isEmpty()) return 0L;
        if (s.matches("^\\d{10,16}$")) {
            try {
                long v = Long.parseLong(s);
                return s.length() <= 10 ? v * 1000L : v;
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        try {
            return Instant.parse(s).toEpochMilli();
        } catch (Throwable ignored) {}
        try {
            return OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Throwable ignored) {}
        return 0L;
    }

    static String formatRelativeTime(String rawTs) {
        return formatRelativeTime(rawTs, System.currentTimeMillis());
    }

    static String formatRelativeTime(String rawTs, long nowMs) {
        long epochMs = parseEpochMs(rawTs);
        if (epochMs <= 0L) return "";
        long diffMs = nowMs - epochMs;
        if (diffMs < 60_000L && diffMs > -300_000L) {
            return "刚刚";
        }
        if (diffMs >= 60_000L && diffMs < 3_600_000L) {
            return (diffMs / 60_000L) + " 分钟前";
        }
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime thenDt = Instant.ofEpochMilli(epochMs).atZone(zone);
        ZonedDateTime nowDt = Instant.ofEpochMilli(nowMs).atZone(zone);
        LocalDate thenDate = thenDt.toLocalDate();
        LocalDate today = nowDt.toLocalDate();
        if (thenDate.equals(today)) {
            return "今天 " + FMT_HM.format(thenDt);
        }
        if (thenDate.equals(today.minusDays(1))) {
            return "昨天";
        }
        long days = ChronoUnit.DAYS.between(thenDate, today);
        if (days > 1 && days < 7) {
            return days + " 天前";
        }
        if (thenDate.getYear() == today.getYear()) {
            return FMT_MD.format(thenDt);
        }
        return FMT_YMD.format(thenDt);
    }

    static String buildHumanSubtitle(String runState, String projectName, String workspace, String updatedAt, long nowMs) {
        String state = formatStateLabel(runState);
        String scope = resolveScopeName(projectName, workspace);
        String time = formatRelativeTime(updatedAt, nowMs);
        StringBuilder sb = new StringBuilder();
        if (!state.isEmpty()) sb.append(state);
        if (!scope.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(scope);
        }
        if (!time.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(time);
        }
        return sb.toString();
    }

    static int stateSortPriority(String runState) {
        if (isRunningState(runState)) return 0;
        if (isWaitingState(runState)) return 1;
        return 2;
    }

    static List<Target> sortTargets(List<Target> input) {
        List<Target> out = input == null ? new ArrayList<>() : new ArrayList<>(input);
        out.sort((a, b) -> {
            if (a == b) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            int pa = stateSortPriority(a.runState);
            int pb = stateSortPriority(b.runState);
            if (pa != pb) return Integer.compare(pa, pb);
            if (a.updatedAtMs != b.updatedAtMs) {
                return Long.compare(b.updatedAtMs, a.updatedAtMs);
            }
            return 0;
        });
        return out;
    }

    private static String optTimeString(JSONObject o) {
        if (o == null) return "";
        for (String key : new String[]{"updatedAt", "lastModifiedAt", "modifiedAt", "lastActiveAt"}) {
            if (!o.has(key) || o.isNull(key)) continue;
            Object raw = o.opt(key);
            if (raw instanceof Number) {
                long v = ((Number) raw).longValue();
                if (v > 0L) return String.valueOf(v);
            } else if (raw instanceof String) {
                String s = ((String) raw).trim();
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    static final class ModelOption {
        final String id, label, provider;

        ModelOption(String id, String label, String provider) {
            String cleanId = cleanText(id);
            String cleanLabel = cleanText(label);
            this.id = !cleanId.isEmpty() ? cleanId : cleanLabel;
            this.label = !cleanLabel.isEmpty() ? cleanLabel : this.id;
            this.provider = cleanText(provider);
        }
    }

    static final class WorkspaceOption {
        final String workspaceDir, name;
        final boolean active;

        WorkspaceOption(String workspaceDir, String name, boolean active) {
            this.workspaceDir = cleanText(workspaceDir);
            String cleanName = cleanText(name);
            this.name = !cleanName.isEmpty() ? cleanName : extractWorkspaceLeafName(this.workspaceDir);
            this.active = active;
        }
    }

    static final class CreatableHost {
        final String hostId, hostName, createUnavailableReason;
        final boolean online, supportsCreateLive;
        final List<ModelOption> models;

        CreatableHost(
                String hostId,
                String hostName,
                boolean online,
                boolean supportsCreateLive,
                String createUnavailableReason,
                List<ModelOption> models
        ) {
            this.hostId = cleanText(hostId).toLowerCase(Locale.ROOT);
            this.hostName = cleanText(hostName);
            this.online = online;
            this.supportsCreateLive = supportsCreateLive;
            this.createUnavailableReason = cleanText(createUnavailableReason);
            this.models = models == null || models.isEmpty()
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(models));
        }

        String displayName() {
            if ("antigravity".equalsIgnoreCase(hostId)) return "反重力";
            if ("codex".equalsIgnoreCase(hostId)) return "Codex";
            if ("dsh".equalsIgnoreCase(hostId)) return "DSH";
            return !hostName.isEmpty() ? hostName : hostId;
        }
    }

    static final class DesktopCatalogSnapshot {
        final List<CreatableHost> hosts;
        final List<WorkspaceOption> workspaces;
        final boolean legacyServer;

        DesktopCatalogSnapshot(
                List<CreatableHost> hosts,
                List<WorkspaceOption> workspaces,
                boolean legacyServer
        ) {
            this.hosts = hosts == null || hosts.isEmpty()
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(hosts));
            this.workspaces = workspaces == null || workspaces.isEmpty()
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(workspaces));
            this.legacyServer = legacyServer;
        }

        boolean hasAnyCreatableHost() {
            for (CreatableHost h : hosts) {
                if (h != null && h.supportsCreateLive) return true;
            }
            return false;
        }
    }

    static final class CreatedDesktopSession {
        final Target target;
        final String deliveryId, requestId, reply, notice;
        final boolean completed, idempotent, receiptSupported;

        CreatedDesktopSession(
                Target target,
                String deliveryId,
                String requestId,
                String reply,
                String notice,
                boolean completed,
                boolean idempotent
        ) {
            this(target, deliveryId, requestId, reply, notice, completed, idempotent, false);
        }

        CreatedDesktopSession(
                Target target,
                String deliveryId,
                String requestId,
                String reply,
                String notice,
                boolean completed,
                boolean idempotent,
                boolean receiptSupported
        ) {
            this.target = target;
            this.deliveryId = cleanText(deliveryId);
            this.requestId = cleanText(requestId);
            this.reply = reply == null ? "" : reply.trim();
            this.notice = cleanText(notice);
            this.completed = completed;
            this.idempotent = idempotent;
            this.receiptSupported = receiptSupported;
        }
    }

    private static String extractWorkspaceLeafName(String workspaceDir) {
        String ws = cleanText(workspaceDir).replace('\\', '/');
        while (ws.endsWith("/") && ws.length() > 1) {
            ws = ws.substring(0, ws.length() - 1);
        }
        if (ws.isEmpty()) return "";
        int idx = ws.lastIndexOf('/');
        String leaf = idx >= 0 ? ws.substring(idx + 1) : ws;
        return leaf.isEmpty() ? ws : leaf;
    }

    private static int creatableHostSortRank(String hostId) {
        if ("antigravity".equalsIgnoreCase(hostId)) return 0;
        if ("dsh".equalsIgnoreCase(hostId)) return 1;
        if ("codex".equalsIgnoreCase(hostId)) return 2;
        return 3;
    }

    static DesktopCatalogSnapshot parseCreateCatalog(JSONObject data) {
        if (data == null) {
            return new DesktopCatalogSnapshot(
                    java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(),
                    false);
        }
        List<CreatableHost> hosts = new ArrayList<>();
        Set<String> seenHostIds = new HashSet<>();
        boolean anyGroupHasCreateFlag = false;
        JSONArray groups = data.optJSONArray("groups");
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                JSONObject g = groups.optJSONObject(i);
                if (g == null) continue;
                String hostId = cleanText(g.optString("hostId", g.optString("id", ""))).toLowerCase(Locale.ROOT);
                if (hostId.isEmpty() || !seenHostIds.add(hostId)) continue;
                if (g.has("supportsCreateLive") && !g.isNull("supportsCreateLive")) {
                    anyGroupHasCreateFlag = true;
                }
                String hostName = cleanText(g.optString("hostName", g.optString("name", "")));
                boolean online = g.optBoolean("callable", g.optBoolean("online", false));
                boolean supportsCreateLive = g.optBoolean("supportsCreateLive", false);
                String reason = cleanText(g.optString("createUnavailableReason", ""));
                List<ModelOption> models = new ArrayList<>();
                Set<String> seenModels = new HashSet<>();
                JSONArray modelsArr = g.optJSONArray("models");
                if (modelsArr != null) {
                    for (int j = 0; j < modelsArr.length(); j++) {
                        JSONObject mo = modelsArr.optJSONObject(j);
                        if (mo == null) continue;
                        String mid = cleanText(mo.optString("id", ""));
                        String mlabel = cleanText(mo.optString("label", mo.optString("name", "")));
                        String mprovider = cleanText(mo.optString("provider", ""));
                        if (mid.isEmpty() && mlabel.isEmpty()) continue;
                        ModelOption opt = new ModelOption(mid, mlabel, mprovider);
                        String mkey = opt.id.toLowerCase(Locale.ROOT) + "\n" + opt.provider.toLowerCase(Locale.ROOT);
                        if (seenModels.add(mkey)) {
                            models.add(opt);
                        }
                    }
                }
                hosts.add(new CreatableHost(hostId, hostName, online, supportsCreateLive, reason, models));
            }
        }
        boolean legacyServer = !hosts.isEmpty() && !anyGroupHasCreateFlag;
        hosts.sort((a, b) -> Integer.compare(
                creatableHostSortRank(a != null ? a.hostId : ""),
                creatableHostSortRank(b != null ? b.hostId : "")));

        List<WorkspaceOption> workspaces = new ArrayList<>();
        Set<String> seenWorkspaces = new HashSet<>();
        JSONArray wsArr = data.optJSONArray("workspaces");
        if (wsArr != null) {
            for (int i = 0; i < wsArr.length(); i++) {
                JSONObject w = wsArr.optJSONObject(i);
                if (w == null) continue;
                String dir = cleanText(w.optString("workspaceDir",
                        w.optString("dir", w.optString("path", ""))));
                if (dir.isEmpty()) continue;
                String normKey = ProjectRoomClient.normalizeWorkspaceDir(dir);
                if (normKey.isEmpty() || !seenWorkspaces.add(normKey)) continue;
                String name = cleanText(w.optString("name", w.optString("title", "")));
                boolean active = w.optBoolean("active", false);
                workspaces.add(new WorkspaceOption(dir, name, active));
            }
        }
        return new DesktopCatalogSnapshot(hosts, workspaces, legacyServer);
    }

    static JSONObject buildCreateRequestBody(
            String hostId,
            String text,
            String title,
            String workspaceDir,
            String model,
            String provider,
            String requestId
    ) {
        String cleanHostId = cleanText(hostId).toLowerCase(Locale.ROOT);
        String cleanTextVal = text == null ? "" : text.trim();
        if (cleanHostId.isEmpty()) {
            throw new IllegalArgumentException("请先选择要开启的电脑 AI。");
        }
        if (cleanTextVal.isEmpty()) {
            throw new IllegalArgumentException("请输入第一句话。");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("hostId", cleanHostId);
            body.put("text", cleanTextVal);
            String cleanTitle = cleanText(title);
            if (!cleanTitle.isEmpty()) body.put("title", cleanTitle);
            String cleanWorkspace = cleanText(workspaceDir);
            if (!cleanWorkspace.isEmpty()) body.put("workspaceDir", cleanWorkspace);
            String cleanModel = cleanText(model);
            if (!cleanModel.isEmpty()) body.put("model", cleanModel);
            String cleanProvider = cleanText(provider);
            if (!cleanProvider.isEmpty()) body.put("provider", cleanProvider);
            String cleanReqId = cleanText(requestId);
            if (!cleanReqId.isEmpty()) body.put("requestId", cleanReqId);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException("构造新建对话请求失败。", e);
        }
        return body;
    }

    static CreatedDesktopSession parseCreatedDesktopSession(
            JSONObject data,
            String expectedHostId,
            String expectedRequestId
    ) {
        if (data == null || !data.optBoolean("ok", false)) {
            String serverErr = data != null
                    ? cleanText(data.optString("error", data.optString("message", "")))
                    : "";
            throw new IllegalStateException(!serverErr.isEmpty()
                    ? serverErr
                    : "电脑未能确认新建对话，请稍后重试。");
        }
        String respHostId = cleanText(data.optString("hostId", "")).toLowerCase(Locale.ROOT);
        String expHost = cleanText(expectedHostId).toLowerCase(Locale.ROOT);
        if (respHostId.isEmpty() || (!expHost.isEmpty() && !respHostId.equalsIgnoreCase(expHost))) {
            throw new IllegalStateException("电脑返回的软件类型与所选不一致，已取消打开。");
        }
        String sid = cleanText(data.optString("sessionId", ""));
        if (sid.isEmpty()) {
            sid = cleanText(data.optString("conversationId", ""));
        }
        if (sid.isEmpty() || sid.startsWith("ws:") || sid.startsWith("strm_") || sid.length() > 120) {
            throw new IllegalStateException("电脑未返回有效的对话标识，请刷新后核对。");
        }
        String expReq = cleanText(expectedRequestId);
        String respReq = cleanText(data.optString("requestId", ""));
        if (!expReq.isEmpty() && !respReq.isEmpty() && !expReq.equals(respReq)) {
            throw new IllegalStateException("电脑回包与本次请求编号不一致，已取消打开。");
        }
        String finalReqId = !respReq.isEmpty() ? respReq : expReq;
        String workspaceDir = cleanText(data.optString("workspaceDir", data.optString("workspace", "")));
        String title = cleanText(data.optString("title", data.optString("name", "")));
        String rawReply = data.optString("reply", "");
        String reply = rawReply == null ? "" : rawReply.trim();
        boolean completed = data.optBoolean("completed", false);
        boolean idempotent = data.optBoolean("idempotent", false);
        String runState = cleanText(data.optString("runState",
                data.optString("status", completed ? "idle" : "running")));
        String nowIso = optTimeString(data);
        if (nowIso.isEmpty()) {
            nowIso = cleanText(data.optString("createdAt", ""));
        }
        if (nowIso.isEmpty()) {
            nowIso = Instant.now().toString();
        }
        String projectName = cleanText(data.optString("projectName", data.optString("project", "")));
        String summary = !reply.isEmpty() ? reply : "";
        String deliveryId = cleanText(data.optString("deliveryId", ""));
        String notice = cleanText(data.optString("notice", ""));
        boolean receiptSupported = Boolean.TRUE.equals(data.opt("receiptSupported"));
        Target target = new Target(respHostId, sid, workspaceDir, title, runState, nowIso, projectName, summary);
        return new CreatedDesktopSession(target, deliveryId, finalReqId, reply, notice, completed, idempotent, receiptSupported);
    }

    static List<Target> prependTargetToBucket(List<Target> existing, Target created) {
        List<Target> merged = new ArrayList<>();
        if (created != null && !created.session.isEmpty()) {
            merged.add(created);
        }
        if (existing != null) {
            for (Target t : existing) {
                if (t == null || t.session.isEmpty()) continue;
                if (created != null && created.hostId.equals(t.hostId) && created.session.equals(t.session)) {
                    continue;
                }
                merged.add(t);
            }
        }
        return merged;
    }

    static boolean supported(String hostId) {
        return "codex".equals(hostId) || "antigravity".equals(hostId) || "dsh".equals(hostId);
    }

    static List<Target> targets(JSONObject payload) {
        List<Target> result = targets(payload,"codex");
        result.removeIf(t -> !t.ready());
        return result;
    }
    static List<Target> targets(JSONObject payload, String hostId) {
        if (!supported(hostId) || !hostId.equals(payload.optString("hostId",hostId))) {
            throw new IllegalStateException("软件列表不一致，请刷新。");
        }
        List<Target> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JSONArray sessions = payload.optJSONArray("sessions");
        if (sessions == null) return items;
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject o = sessions.optJSONObject(i);
            if (o == null || "host_state".equals(o.optString("source")) || !hostId.equals(o.optString("hostId"))) continue;
            String rawSid = cleanText(o.optString("sessionId", ""));
            String rawId = cleanText(o.optString("id", ""));
            if (!rawSid.isEmpty() && !rawId.isEmpty() && !rawSid.equals(rawId)) continue;
            String id = !rawSid.isEmpty() ? rawSid : rawId;
            String dir = cleanText(o.optString("workspaceDir", o.optString("workspace", "")));
            if (id.isEmpty() || id.startsWith("ws:") || id.startsWith("strm_") || id.length() > 120 || dir.length() > 400
                    || !seen.add(ProjectRoomClient.normalizeWorkspaceDir(dir) + "\n" + id)) continue;
            String title = cleanText(o.optString("title", o.optString("name", "")));
            String runState = cleanText(o.optString("runState", o.optString("status", "")));
            String updatedAt = optTimeString(o);
            String projectName = cleanText(o.optString("projectName", o.optString("project", "")));
            String summary = cleanText(o.optString("lastMessagePreview",
                    o.optString("summary", o.optString("preview", ""))));
            items.add(new Target(hostId, id, dir, title, runState, updatedAt, projectName, summary));
        }
        return sortTargets(items);
    }

    static String sanitizeStatusText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) continue;
            sb.append(c);
        }
        String cleaned = sb.toString().trim();
        if (cleaned.length() > 80) {
            cleaned = cleaned.substring(0, 80).trim();
        }
        return cleaned;
    }

    static final class Receipt {
        final String requestId, deliveryId, state, reply;
        final boolean completed, terminal, readConfirmed, replyUnavailable;
        final String wake;
        final String statusText;
        Receipt(String requestId, String deliveryId, String state, String reply, boolean completed, boolean terminal) {
            this(requestId, deliveryId, state, reply, completed, terminal, false, "", false, "");
        }
        Receipt(String requestId, String deliveryId, String state, String reply, boolean completed, boolean terminal,
                boolean readConfirmed, String wake) {
            this(requestId, deliveryId, state, reply, completed, terminal, readConfirmed, wake, false, "");
        }
        Receipt(String requestId, String deliveryId, String state, String reply, boolean completed, boolean terminal,
                boolean readConfirmed, String wake, boolean replyUnavailable) {
            this(requestId, deliveryId, state, reply, completed, terminal, readConfirmed, wake, replyUnavailable, "");
        }
        Receipt(String requestId, String deliveryId, String state, String reply, boolean completed, boolean terminal,
                boolean readConfirmed, String wake, boolean replyUnavailable, String statusText) {
            this.wake = wake;
            this.readConfirmed = readConfirmed;
            this.requestId = requestId;
            this.deliveryId = deliveryId;
            this.state = state;
            this.reply = reply;
            this.completed = completed;
            this.terminal = terminal;
            this.replyUnavailable = replyUnavailable;
            this.statusText = sanitizeStatusText(statusText);
        }
        static Receipt pending(String requestId, String deliveryId) {
            return new Receipt(requestId, deliveryId, "pending", "", false, false);
        }
        boolean waitingForId() {return deliveryId.isEmpty();}
        boolean unconfirmed() {
            return !terminal && (waitingForId() || "unknown".equals(state) || "unavailable".equals(state));
        }
        boolean accepted() {
            return !waitingForId() && !unconfirmed() && !"failed".equals(state) && !"rejected".equals(state);
        }
        String title() {
            if ("completed_no_reply".equals(state)) return "本轮已结束";
            if (completed) return reply.isEmpty() ? "本轮已结束" : "原对话已回复";
            switch(state) {
                case "queued": return "已排队，待签收";
                case "accepted": return "宿主已受理，待签收";
                case "delivered": return readConfirmed ? "原会话已签收" : "已交给宿主，待签收";
                case "acknowledged": return readConfirmed ? "原会话已签收，等候回复" : "签收待核实";
                case "in_progress": return "原会话正在处理";
                case "done": return "已办结，未另附回复";
                case "unknown": return "尚未核实这次投递";
            }
            if ("failed".equals(state) || "rejected".equals(state)) {
                return !statusText.isEmpty() ? statusText : "原对话未能完成这次处理";
            }
            if ("unavailable".equals(state)) return "暂时无法核对原对话";
            if (!reply.isEmpty()) return "原对话正在回复";
            return deliveryId.isEmpty() ? "等待电脑确认投递" : "已投递，等待原对话回复";
        }
    }

    static JSONObject body(Target target, Receipt previous, String text) throws Exception {
        return body(target,previous,text,"");
    }
    static JSONObject body(Target target, Receipt previous, String text, String scope) throws Exception {
        if (!target.ready() || previous.requestId.isEmpty()) throw new IllegalStateException("对话信息不完整，请刷新。");
        if (text == null && !"codex".equals(target.hostId) && scope.isEmpty())
            throw new IllegalStateException("这台电脑只支持回看原会话记录。");
        JSONObject body = new JSONObject().put("targetHostId", target.hostId).put("sessionId", target.session)
                .put("workspaceDir", target.workspace).put("requestId", previous.requestId);
        if (text == null) {
            body.put("action", "receipt");
            if (!previous.deliveryId.isEmpty()) body.put("deliveryId", previous.deliveryId);
        } else {
            if (text.trim().isEmpty() || text.length() > 6000) throw new IllegalArgumentException("请输入 1 到 6000 个字符。");
            body.put("mode", "existing").put("idempotencyKey", previous.requestId)
                    .put("autoActivateIdle", true).put("text", text.trim()).put("timeoutMs", 13000);
        }
        return scoped(target,body,scope);
    }

    static JSONObject scoped(Target t, JSONObject request, String scope) throws Exception {
        if(request.has("receiptScope"))throw new IllegalStateException("不能重复指定查收标记。");
        if(scope.isEmpty())return request;
        Object reqWs = request.opt("workspaceDir");
        boolean wsOk = (t.workspace.isEmpty() && (reqWs == null || JSONObject.NULL.equals(reqWs) || "".equals(reqWs)))
                || (reqWs instanceof String && ProjectRoomClient.sameWorkspaceDir(t.workspace, (String) reqWs));
        if(!t.ready() || "codex".equals(t.hostId) || !scope.matches("[0-9a-f]{64}")
                || (!request.has("targetHostId") && !request.has("hostId"))
                || (request.has("targetHostId") && !t.hostId.equals(request.opt("targetHostId")))
                || (request.has("hostId") && !t.hostId.equals(request.opt("hostId")))
                || !wsOk || !t.session.equals(request.opt("sessionId")))
            throw new IllegalStateException("查收标记与目标不一致，已停止发送。");
        return request.put("receiptScope",scope);
    }
    static boolean workspaceMatches(String expected, JSONObject data) {
        if (data == null) return false;
        Object raw = data.opt("workspaceDir");
        if (expected == null || expected.isEmpty()) {
            return raw == null || JSONObject.NULL.equals(raw) || "".equals(raw);
        }
        return (raw instanceof String) && ProjectRoomClient.sameWorkspaceDir(expected, (String) raw);
    }

    private static Receipt readRelay(Target target,Receipt previous,JSONObject data) {
        String status=data.optString("deliveryStatus",""), state=data.optString("state","");
        String delivery=data.optString("deliveryId","");
        if(!target.ready() || !Boolean.TRUE.equals(data.opt("ok")) || !Boolean.TRUE.equals(data.opt("receiptSupported"))
                || !target.hostId.equals(data.opt("hostId")) || !target.session.equals(data.opt("sessionId"))
                || !target.session.equals(data.opt("conversationId")) || !workspaceMatches(target.workspace,data)
                || previous.requestId.isEmpty() || !previous.requestId.equals(data.opt("requestId"))
                || !(data.opt("deliveryId") instanceof String) || delivery.trim().isEmpty() || !delivery.equals(delivery.trim())
                || !previous.deliveryId.isEmpty() && !previous.deliveryId.equals(delivery)
                || !(data.opt("deliveryStatus") instanceof String) || status.trim().isEmpty()
                || status.startsWith("created_") || status.equals("queued_timeline")
                || !state.matches("queued|accepted|delivered|acknowledged|in_progress|done|replied|failed|unknown"))
            throw new IllegalStateException("电脑没有确认同一目标和投递号，已保留原记录。");
        boolean signed=Boolean.TRUE.equals(data.opt("readConfirmed"));
        boolean reply="replied".equals(state) && Boolean.TRUE.equals(data.opt("completed"))
                && !data.optBoolean("partial",false) && data.opt("reply") instanceof String
                && !data.optString("reply").trim().isEmpty() && !status.startsWith("failed");
        if("replied".equals(state) && !reply)state="unknown";
        JSONObject w=data.optJSONObject("wake");
        String wake=w==null ? "" : w.optString("state","");
        if(!wake.matches("accepted|failed|queued|not_requested|unavailable|pending|rejected"))wake="";
        return new Receipt(previous.requestId,delivery,state,reply ? data.optString("reply") : "",reply,
                reply || "failed".equals(state) || "done".equals(state),signed,wake);
    }

    static Receipt read(Target target, Receipt previous, JSONObject data) {
        if(!"codex".equals(target.hostId))return readRelay(target,previous,data);
        String sid = data.optString("sessionId", data.optString("conversationId", ""));
        String delivery = data.optString("deliveryId", "").trim();
        if (!data.optBoolean("ok", false) || !"codex".equals(data.optString("hostId"))
                || !target.session.equals(sid) || !target.session.equals(data.optString("conversationId", sid))
                || !ProjectRoomClient.sameWorkspaceDir(target.workspace, data.optString("workspaceDir", target.workspace))
                || !previous.requestId.equals(data.optString("requestId", previous.requestId))
                || delivery.isEmpty() || (!previous.deliveryId.isEmpty() && !previous.deliveryId.equals(delivery))
                || data.optString("deliveryStatus", "").startsWith("created_")) {
            throw new IllegalStateException("电脑回执与所选对话不一致，已停止显示和发送。");
        }
        String state = data.optString("state", "");
        String deliveryStatus = data.optString("deliveryStatus", "");
        String reply = data.optString("reply", "");
        if(reply.trim().isEmpty())reply="";
        boolean partial = data.optBoolean("partial", false);
        boolean failed = "failed".equals(state) || "rejected".equals(state);
        boolean noReply = !failed && ("completed_no_reply".equals(state)
                || "completed_no_reply".equals(deliveryStatus)
                || data.optBoolean("noReply", false));
        boolean replyUnavailable = !failed && data.optBoolean("replyUnavailable", false);
        boolean confirmedCompleted = !failed && !partial && (data.optBoolean("completed", false) || "replied".equals(state) || noReply);
        boolean complete = confirmedCompleted && (!reply.isEmpty() || noReply || replyUnavailable);
        String resolvedState = !failed && noReply && reply.isEmpty() ? "completed_no_reply" : state;
        boolean missingReply = complete && reply.isEmpty() && !noReply && replyUnavailable;
        String resolvedStatusText = "";
        if (failed) {
            Object rawStatusText = data.opt("statusText");
            String parsedStatusText = rawStatusText instanceof String ? sanitizeStatusText((String) rawStatusText) : "";
            if (parsedStatusText.isEmpty()) {
                Object rawReason = data.opt("reason");
                String reason = rawReason instanceof String ? cleanText((String) rawReason) : "";
                if ("turn_interrupted".equals(reason)) {
                    parsedStatusText = "原对话已停止本次处理";
                } else if ("turn_failed".equals(reason)) {
                    parsedStatusText = "原对话执行失败";
                }
            }
            resolvedStatusText = parsedStatusText;
        }
        return new Receipt(previous.requestId, delivery, resolvedState,
                !failed && (complete || partial) && !reply.isEmpty() ? reply : "", complete, complete || failed,
                false, "", missingReply, resolvedStatusText);
    }

    static final class Attachment {
        final String attachmentId;
        final String name;
        final String kind;
        final String mimeType;
        final long sizeBytes;
        final String mediaToken;
        final String sha256;
        final String localPath;
        final String remoteUrl;

        Attachment(String name, String kind, String mimeType, long sizeBytes,
                   String mediaToken, String sha256, String localPath) {
            this("", name, kind, mimeType, sizeBytes, mediaToken, sha256, localPath, "");
        }

        Attachment(String attachmentId, String name, String kind, String mimeType, long sizeBytes,
                   String mediaToken, String sha256, String localPath, String remoteUrl) {
            this.attachmentId = cleanText(attachmentId);
            this.name = cleanText(name);
            this.mimeType = inferMimeType(mimeType, kind, this.name);
            this.kind = inferKind(kind, this.mimeType, this.name);
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.mediaToken = cleanText(mediaToken);
            this.sha256 = cleanText(sha256);
            this.localPath = cleanText(localPath);
            this.remoteUrl = cleanText(remoteUrl);
        }

        boolean isImage() {
            return "image".equals(kind) || mimeType.startsWith("image/");
        }

        String badgeLabel() {
            return badgeFor(kind, mimeType, name);
        }

        Attachment withLocalPath(String path) {
            String p = cleanText(path);
            if (p.isEmpty() || p.equals(localPath)) return this;
            return new Attachment(attachmentId, name, kind, mimeType, sizeBytes, mediaToken, sha256, p, remoteUrl);
        }

        String dedupKey() {
            if (!sha256.isEmpty()) return "sha:" + sha256.toLowerCase(Locale.ROOT);
            if (!attachmentId.isEmpty()) return "id:" + attachmentId;
            if (!mediaToken.isEmpty()) return "tok:" + mediaToken;
            if (!remoteUrl.isEmpty()) return "url:" + remoteUrl;
            if (!name.isEmpty()) return "name:" + name.toLowerCase(Locale.ROOT) + ":" + sizeBytes;
            if (!localPath.isEmpty()) return "path:" + localPath;
            return "";
        }

        static boolean isGenericAttachmentName(String rawName) {
            String n = cleanText(rawName).toLowerCase(Locale.ROOT);
            if (n.isEmpty()) return true;
            return "图片".equals(n) || "附件".equals(n) || "文件".equals(n)
                    || "image".equals(n) || "img".equals(n) || "photo".equals(n)
                    || "picture".equals(n) || "attachment".equals(n) || "file".equals(n);
        }

        boolean sameLogicalAttachment(Attachment other) {
            if (other == null) return false;
            if (!sha256.isEmpty() && !other.sha256.isEmpty()) {
                return sha256.equalsIgnoreCase(other.sha256);
            }
            if (!attachmentId.isEmpty() && !other.attachmentId.isEmpty()) {
                return attachmentId.equals(other.attachmentId);
            }
            if (!remoteUrl.isEmpty() && !other.remoteUrl.isEmpty()) {
                return remoteUrl.equals(other.remoteUrl);
            }
            if (!mediaToken.isEmpty() && !other.mediaToken.isEmpty() && mediaToken.equals(other.mediaToken)) {
                return true;
            }
            if (!localPath.isEmpty() && localPath.equals(other.localPath)) {
                return true;
            }
            // 电脑重启后同一张图的 mediaToken 会变化：当无冲突 sha256 / attachmentId / remoteUrl 时，
            // 若非泛称真实文件名一致且大小兼容，判定为同一逻辑附件（由 mergeWith 保留新 mediaToken 并继承旧 localPath）。
            boolean conflictingMediaToken = !mediaToken.isEmpty() && !other.mediaToken.isEmpty()
                    && !mediaToken.equals(other.mediaToken);
            if (!name.isEmpty() && name.equalsIgnoreCase(other.name)) {
                boolean sizeCompatible = sizeBytes <= 0L || other.sizeBytes <= 0L || sizeBytes == other.sizeBytes;
                if (sizeCompatible && (!conflictingMediaToken || !isGenericAttachmentName(name))) {
                    return true;
                }
            }
            return false;
        }

        Attachment mergeWith(Attachment fallback) {
            if (fallback == null) return this;
            String mergedId = !attachmentId.isEmpty() ? attachmentId : fallback.attachmentId;
            String mergedName = (!name.isEmpty() && !isGenericAttachmentName(name))
                    ? name
                    : (!fallback.name.isEmpty() && !isGenericAttachmentName(fallback.name)
                            ? fallback.name
                            : (!name.isEmpty() ? name : fallback.name));
            String mergedMime = !mimeType.isEmpty() ? mimeType : fallback.mimeType;
            String mergedKind = !kind.isEmpty() ? kind : fallback.kind;
            long mergedSize = sizeBytes > 0 ? sizeBytes : fallback.sizeBytes;
            String mergedToken = !mediaToken.isEmpty() ? mediaToken : fallback.mediaToken;
            String mergedSha = !sha256.isEmpty() ? sha256 : fallback.sha256;
            String mergedLocal = !localPath.isEmpty() ? localPath : fallback.localPath;
            String mergedUrl = !remoteUrl.isEmpty() ? remoteUrl : fallback.remoteUrl;
            return new Attachment(mergedId, mergedName, mergedKind, mergedMime, mergedSize,
                    mergedToken, mergedSha, mergedLocal, mergedUrl);
        }

        static String inferKind(String rawKind, String mimeType, String name) {
            String k = cleanText(rawKind).toLowerCase(Locale.ROOT);
            if ("image".equals(k) || "img".equals(k) || "photo".equals(k)) return "image";
            if ("pdf".equals(k)) return "pdf";
            if ("text".equals(k) || "markdown".equals(k) || "code".equals(k)) return "text";
            String m = cleanText(mimeType).toLowerCase(Locale.ROOT);
            if (m.startsWith("image/")) return "image";
            if ("application/pdf".equals(m)) return "pdf";
            if (m.startsWith("text/") || "application/json".equals(m)) return "text";
            String n = cleanText(name).toLowerCase(Locale.ROOT);
            if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                    || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp")) {
                return "image";
            }
            if (n.endsWith(".pdf")) return "pdf";
            if (n.matches(".*\\.(txt|md|csv|json|log|js|ts|py|yml|yaml|css|html|xml|java|kt)$")) {
                return "text";
            }
            return "file";
        }

        static String inferMimeType(String rawMime, String kind, String name) {
            String m = cleanText(rawMime).toLowerCase(Locale.ROOT);
            if (!m.isEmpty()) return m;
            String n = cleanText(name).toLowerCase(Locale.ROOT);
            if (n.endsWith(".png")) return "image/png";
            if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
            if (n.endsWith(".webp")) return "image/webp";
            if (n.endsWith(".pdf")) return "application/pdf";
            if (n.endsWith(".md")) return "text/markdown";
            if (n.endsWith(".csv")) return "text/csv";
            if (n.endsWith(".json")) return "application/json";
            if (n.endsWith(".txt") || n.endsWith(".log")) return "text/plain";
            String k = cleanText(kind).toLowerCase(Locale.ROOT);
            if ("image".equals(k)) return "image/jpeg";
            if ("pdf".equals(k)) return "application/pdf";
            if ("text".equals(k)) return "text/plain";
            return "application/octet-stream";
        }

        static String badgeFor(String kind, String mimeType, String name) {
            if ("image".equals(kind)) return "IMG";
            if ("pdf".equals(kind)) return "PDF";
            String n = cleanText(name).toLowerCase(Locale.ROOT);
            if (n.endsWith(".md")) return "MD";
            if (n.endsWith(".csv")) return "CSV";
            if (n.endsWith(".json")) return "JSON";
            if ("text".equals(kind) || (mimeType != null && mimeType.startsWith("text/"))) return "TXT";
            return "FILE";
        }

        static Attachment fromJson(JSONObject obj) {
            if (obj == null) return null;
            String attId = cleanText(obj.optString("attachmentId", obj.optString("id", "")));
            String name = cleanText(obj.optString("name", obj.optString("fileName", "")));
            String kind = cleanText(obj.optString("kind", obj.optString("type", "")));
            String mime = cleanText(obj.optString("mimeType", obj.optString("mime", obj.optString("contentType", ""))));
            long size = obj.optLong("sizeBytes", obj.optLong("size", obj.optLong("bytes", 0L)));
            String token = cleanText(obj.optString("mediaToken", obj.optString("token", "")));
            String sha = cleanText(obj.optString("sha256", ""));
            String local = cleanText(obj.optString("localPath", ""));
            String url = cleanText(obj.optString("url", obj.optString("remoteUrl", "")));
            if (name.isEmpty() && token.isEmpty() && local.isEmpty() && url.isEmpty() && attId.isEmpty()) return null;
            if (name.isEmpty()) {
                name = "image".equals(inferKind(kind, mime, "")) ? "图片" : "附件";
            }
            return new Attachment(attId, name, kind, mime, size, token, sha, local, url);
        }
    }

    static final class MediaPayload {
        final String name;
        final String mimeType;
        final String sha256;
        final long sizeBytes;
        final byte[] bytes;

        MediaPayload(String name, String mimeType, String sha256, long sizeBytes, byte[] bytes) {
            this.name = cleanText(name);
            this.mimeType = Attachment.inferMimeType(mimeType, "image", this.name);
            this.sha256 = cleanText(sha256);
            this.sizeBytes = sizeBytes > 0 ? sizeBytes : (bytes != null ? bytes.length : 0L);
            this.bytes = bytes != null ? bytes : new byte[0];
        }
    }

    static final class ParsedBody {
        final String text;
        final List<Attachment> attachments;
        final boolean strippedLegacyBlock;

        ParsedBody(String text, List<Attachment> attachments, boolean strippedLegacyBlock) {
            this.text = text == null ? "" : text;
            this.attachments = attachments == null
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(attachments));
            this.strippedLegacyBlock = strippedLegacyBlock;
        }
    }

    /**
     * 自动抽离旧版会话历史中附加的「【机主提供的附件...】」与本机绝对路径文本块，
     * 绝不把满屏 `C:\Users\...\.exoskeleton\tape\...` 原始路径糊在用户气泡里。
     */
    static ParsedBody stripLegacyAttachmentBlock(String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return new ParsedBody("", java.util.Collections.emptyList(), false);
        }
        String normalized = rawText.replace("\r\n", "\n");
        int markerIdx = normalized.indexOf("【机主提供的附件");
        if (markerIdx < 0) {
            // 兜底：若历史文本里残留直接落盘的 .exoskeleton/tape/mobile-attachments 路径行，剔除路径行
            if (normalized.contains(".exoskeleton\\tape\\mobile-attachments")
                    || normalized.contains(".exoskeleton/tape/mobile-attachments")) {
                String[] lines = normalized.split("\n", -1);
                StringBuilder kept = new StringBuilder();
                List<Attachment> extracted = new ArrayList<>();
                for (String line : lines) {
                    String trim = line.trim();
                    if (trim.contains(".exoskeleton\\tape\\mobile-attachments")
                            || trim.contains(".exoskeleton/tape/mobile-attachments")) {
                        String leaf = leafNameFromPath(trim);
                        if (!leaf.isEmpty()) {
                            extracted.add(new Attachment(leaf, "", "", 0L, "", "", ""));
                        }
                        continue;
                    }
                    if (kept.length() > 0) kept.append('\n');
                    kept.append(line);
                }
                return new ParsedBody(kept.toString().trim(), extracted, true);
            }
            return new ParsedBody(rawText, java.util.Collections.emptyList(), false);
        }

        String before = normalized.substring(0, markerIdx).trim();
        String block = normalized.substring(markerIdx);
        String[] blockLines = block.split("\n", -1);
        List<Attachment> extracted = new ArrayList<>();
        for (int i = 1; i < blockLines.length; i++) {
            String line = blockLines[i].trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("请从本机目录 ") && line.contains("sent.json")) {
                continue;
            }
            java.util.regex.Matcher m = LEGACY_ATTACH_LINE.matcher(line);
            if (m.matches()) {
                String fileName = cleanText(m.group(1));
                long size = 0L;
                try {
                    size = Long.parseLong(m.group(2));
                } catch (NumberFormatException ignored) {}
                if (!fileName.isEmpty()) {
                    extracted.add(new Attachment(fileName, "", "", size, "", "", ""));
                }
                continue;
            }
            if (ABSOLUTE_DISK_PATH_LINE.matcher(line).matches()
                    || line.contains(".exoskeleton\\tape\\")
                    || line.contains(".exoskeleton/tape/")) {
                continue;
            }
        }
        return new ParsedBody(before, extracted, true);
    }

    static String stripRelayHeaderPrefix(String text) {
        if (text == null || text.isEmpty()) return "";
        return RELAY_HEADER_LINE.matcher(text).replaceFirst("").trim();
    }

    /** 剥离电脑/中继注入的「来自手机 · yyyy-MM-dd HH:mm(:ss)」时间前缀。 */
    static String stripMobileTimePrefix(String text) {
        if (text == null || text.isEmpty()) return "";
        String normalized = text.replace("\r\n", "\n").trim();
        return MOBILE_TIME_PREFIX.matcher(normalized).replaceFirst("").trim();
    }

    /** 统一归一化用户消息文本，供 pendingSync / 乐观气泡 / 服务端历史去重比对。 */
    static String normalizeUserTextForDedup(String text) {
        if (text == null || text.isEmpty()) return "";
        String s = text.replace("\r\n", "\n").trim();
        for (int i = 0; i < 3; i++) {
            String next = stripMobileTimePrefix(stripRelayHeaderPrefix(s));
            if (next.equals(s)) break;
            s = next;
        }
        return s.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    /** 内部协作转达信封脱壳元数据（纯 JVM 可测）。 */
    static final class RelayMeta {
        final boolean isInternalRelay;
        final String senderName;
        final String projectName;
        final String deliveryId;
        final String cleanBody;

        RelayMeta(boolean isInternalRelay, String senderName, String projectName, String deliveryId, String cleanBody) {
            this.isInternalRelay = isInternalRelay;
            this.senderName = cleanText(senderName);
            this.projectName = cleanText(projectName);
            this.deliveryId = cleanText(deliveryId);
            this.cleanBody = cleanBody == null ? "" : cleanBody.trim();
        }

        String displayHeader() {
            String who = !senderName.isEmpty() ? senderName : "协作伙伴";
            return "来自 " + who + " 的协作转达";
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("isInternalRelay", isInternalRelay);
                if (!senderName.isEmpty()) o.put("senderName", senderName);
                if (!projectName.isEmpty()) o.put("projectName", projectName);
                if (!deliveryId.isEmpty()) o.put("deliveryId", deliveryId);
                if (!cleanBody.isEmpty()) o.put("cleanBody", cleanBody);
            } catch (Throwable ignored) {}
            return o;
        }

        static RelayMeta fromJson(JSONObject o) {
            if (o == null) return null;
            boolean internal = o.optBoolean("isInternalRelay", o.optBoolean("internalRelay", false));
            if (!internal) return null;
            String sender = prettifyRelaySenderName(o.optString("senderName",
                    o.optString("fromLabel", o.optString("fromHost", o.optString("sender", "")))));
            String project = cleanText(o.optString("projectName", o.optString("project", "")));
            String delId = cleanText(o.optString("deliveryId", ""));
            String body = o.optString("cleanBody", o.optString("body", ""));
            return new RelayMeta(true, sender, project, delId, body);
        }
    }

    static String prettifyRelaySenderName(String raw) {
        String s = cleanText(raw);
        if (s.isEmpty()) return "";
        s = DualSpeedGroupTimelineView.cleanHumanParticipantName(s);
        if (s.isEmpty()) s = cleanText(raw);
        String low = s.toLowerCase(Locale.ROOT);
        if ("antigravity".equals(low) || "反重力".equals(s)) return "Antigravity";
        if ("codex".equals(low)) return "Codex";
        if ("dsh".equals(low)) return "DSH";
        if ("claude".equals(low)) return "Claude";
        return s;
    }

    /**
     * 识别并脱壳内部协作转达信封（同时支持后端显式 relayMeta 与原始协议信封文本自动识别）。
     * 返回 null 表示普通人类消息，不触发脱壳。
     */
    static RelayMeta parseInternalRelayEnvelope(String rawText, JSONObject rawItemJson) {
        JSONObject metaObj = rawItemJson != null ? rawItemJson.optJSONObject("relayMeta") : null;
        RelayMeta explicit = RelayMeta.fromJson(metaObj);
        String text = rawText == null ? "" : rawText.replace("\r\n", "\n").trim();

        boolean looksLikeEnvelope = explicit != null;
        if (!looksLikeEnvelope && !text.isEmpty()) {
            boolean hasProjectRelay = text.contains("外骨骼项目")
                    && (text.contains("收到来自") || text.contains("协作消息") || text.contains("协作转达"));
            boolean hasDeliveryAck = (text.contains("deliveryId=") || text.contains("deliveryId：") || text.contains("deliveryId:"))
                    && (text.contains("核对并签收") || text.contains("签收") || text.contains("协作消息") || text.contains("外骨骼"));
            boolean hasRelayHeader = RELAY_BRACKET_SENDER.matcher(text).find()
                    && (text.contains("deliveryId") || text.contains("签收") || text.contains("协作"));
            looksLikeEnvelope = hasProjectRelay || hasDeliveryAck || hasRelayHeader;
        }
        if (!looksLikeEnvelope) {
            return null;
        }

        String sender = explicit != null ? explicit.senderName : "";
        String project = explicit != null ? explicit.projectName : "";
        String deliveryId = explicit != null ? explicit.deliveryId : "";
        String cleanBody = explicit != null ? explicit.cleanBody : "";

        if (sender.isEmpty()) {
            java.util.regex.Matcher m1 = RELAY_ENVELOPE_SENDER.matcher(text);
            if (m1.find()) {
                sender = prettifyRelaySenderName(m1.group(1));
            } else {
                java.util.regex.Matcher m2 = RELAY_BRACKET_SENDER.matcher(text);
                if (m2.find()) {
                    sender = prettifyRelaySenderName(m2.group(1));
                }
            }
        }
        if (deliveryId.isEmpty()) {
            java.util.regex.Matcher dm = RELAY_DELIVERY_ID.matcher(text);
            if (dm.find()) {
                deliveryId = cleanText(dm.group(1));
            }
        }
        if (cleanBody.isEmpty() && !text.isEmpty()) {
            cleanBody = extractCleanRelayBody(text);
        }
        if (cleanBody.isEmpty()) {
            cleanBody = stripRelayHeaderPrefix(text);
        }
        return new RelayMeta(true, sender, project, deliveryId, cleanBody);
    }

    private static String extractCleanRelayBody(String normalizedText) {
        if (normalizedText == null || normalizedText.isEmpty()) return "";
        String s = RELAY_HEADER_LINE.matcher(normalizedText).replaceFirst("").trim();
        String[] lines = s.split("\n", -1);
        List<String> kept = new ArrayList<>();
        boolean inFooterNoise = false;
        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine;
            String trim = line.trim();
            if (trim.isEmpty()) {
                if (!kept.isEmpty() && !inFooterNoise) {
                    kept.add("");
                }
                continue;
            }
            if (RELAY_PROJECT_HEADER_LINE.matcher(trim).matches()) {
                continue;
            }
            if (RELAY_ACK_TAIL_LINE.matcher(trim).matches()) {
                inFooterNoise = true;
                continue;
            }
            if (trim.contains("deliveryId=") && (trim.contains("签收") || trim.contains("核对"))) {
                inFooterNoise = true;
                continue;
            }
            if (inFooterNoise && (trim.startsWith("请") || trim.startsWith("-") || trim.startsWith("•"))
                    && (trim.contains("签收") || trim.contains("deliveryId") || trim.contains("回执") || trim.contains("exo_bus"))) {
                continue;
            }
            inFooterNoise = false;
            String strippedMarker = RELAY_BODY_MARKER.matcher(trim).replaceFirst("");
            if (kept.isEmpty() && !strippedMarker.equals(trim)) {
                if (!strippedMarker.trim().isEmpty()) {
                    kept.add(strippedMarker.trim());
                }
                continue;
            }
            kept.add(line);
        }
        while (!kept.isEmpty() && kept.get(kept.size() - 1).trim().isEmpty()) {
            kept.remove(kept.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(kept.get(i));
        }
        String result = sb.toString().trim();
        // 剥离单行末尾附带的「请按 deliveryId=... 核对并签收...」尾巴
        result = result.replaceAll("(?i)[\\s。；;]*请按\\s*deliveryId\\s*[=：:][^\\n]*$", "").trim();
        return result;
    }

    private static String leafNameFromPath(String pathLine) {
        String s = cleanText(pathLine).replace('\\', '/');
        int idx = s.lastIndexOf('/');
        String leaf = idx >= 0 ? s.substring(idx + 1) : s;
        return leaf.replaceAll("[\"'<>]", "").trim();
    }

    /**
     * 按 sha256 > mediaToken > name+sizeBytes 幂等去重附件列表，合并同图元数据（localPath / mediaToken / sha256），
     * 确保切网续拉或多次刷新时同一张图片/附件只落地一次、不重复渲染、不丢本地副本或云端令牌。
     */
    static List<Attachment> dedupeAttachments(List<Attachment> raw) {
        if (raw == null || raw.isEmpty()) return java.util.Collections.emptyList();
        List<Attachment> out = new ArrayList<>(raw.size());
        for (Attachment att : raw) {
            if (att == null) continue;
            int matchedIdx = -1;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).sameLogicalAttachment(att)) {
                    matchedIdx = i;
                    break;
                }
            }
            if (matchedIdx >= 0) {
                out.set(matchedIdx, out.get(matchedIdx).mergeWith(att));
            } else {
                out.add(att);
            }
        }
        return java.util.Collections.unmodifiableList(out);
    }

    static List<Attachment> mergeAttachmentLists(List<Attachment> primary, List<Attachment> secondary) {
        if ((primary == null || primary.isEmpty()) && (secondary == null || secondary.isEmpty())) {
            return java.util.Collections.emptyList();
        }
        if (primary == null || primary.isEmpty()) {
            return dedupeAttachments(secondary);
        }
        if (secondary == null || secondary.isEmpty()) {
            return dedupeAttachments(primary);
        }
        List<Attachment> cleanPrimary = dedupeAttachments(primary);
        List<Attachment> cleanSecondary = dedupeAttachments(secondary);
        List<Attachment> out = new ArrayList<>(cleanPrimary.size() + cleanSecondary.size());
        boolean[] used = new boolean[cleanSecondary.size()];
        for (int i = 0; i < cleanPrimary.size(); i++) {
            Attachment base = cleanPrimary.get(i);
            Attachment matched = null;
            int matchedIdx = -1;
            for (int j = 0; j < cleanSecondary.size(); j++) {
                if (used[j]) continue;
                Attachment cand = cleanSecondary.get(j);
                if (base.sameLogicalAttachment(cand)) {
                    matched = cand;
                    matchedIdx = j;
                    break;
                }
            }
            if (matched == null && i < cleanSecondary.size() && !used[i]
                    && base.kind.equals(cleanSecondary.get(i).kind)
                    && (base.sha256.isEmpty() || cleanSecondary.get(i).sha256.isEmpty())
                    && (base.attachmentId.isEmpty() || cleanSecondary.get(i).attachmentId.isEmpty())
                    && (base.mediaToken.isEmpty() || cleanSecondary.get(i).mediaToken.isEmpty())
                    && (base.remoteUrl.isEmpty() || cleanSecondary.get(i).remoteUrl.isEmpty())) {
                matched = cleanSecondary.get(i);
                matchedIdx = i;
            }
            if (matched != null) {
                used[matchedIdx] = true;
                out.add(base.mergeWith(matched));
            } else {
                out.add(base);
            }
        }
        // 保留 secondary 中未重复的附件，避免局部修正回包漏带旧附件导致丢图
        for (int j = 0; j < cleanSecondary.size(); j++) {
            if (!used[j]) {
                out.add(cleanSecondary.get(j));
            }
        }
        return dedupeAttachments(out);
    }

    /**
     * 以最新服务端权威附件列表为基准合并旧缓存附件：
     * 仅从 previous 为同逻辑附件补全 localPath / sha256 等字段，绝不将旧列表中失效 mediaToken 的幽灵项额外追加造成裂变。
     */
    static List<Attachment> mergeAuthoritativeAttachments(List<Attachment> authoritative, List<Attachment> previous) {
        List<Attachment> cleanAuth = dedupeAttachments(authoritative);
        if (cleanAuth.isEmpty()) {
            return dedupeAttachments(previous);
        }
        List<Attachment> cleanPrev = dedupeAttachments(previous);
        if (cleanPrev.isEmpty()) {
            return cleanAuth;
        }
        List<Attachment> out = new ArrayList<>(cleanAuth.size());
        boolean[] used = new boolean[cleanPrev.size()];
        for (int i = 0; i < cleanAuth.size(); i++) {
            Attachment base = cleanAuth.get(i);
            Attachment matched = null;
            int matchedIdx = -1;
            for (int j = 0; j < cleanPrev.size(); j++) {
                if (used[j]) continue;
                Attachment cand = cleanPrev.get(j);
                if (base.sameLogicalAttachment(cand)) {
                    matched = cand;
                    matchedIdx = j;
                    break;
                }
            }
            if (matched == null && cleanAuth.size() == cleanPrev.size() && !used[i]) {
                Attachment cand = cleanPrev.get(i);
                boolean noIdentityConflict =
                        (base.sha256.isEmpty() || cand.sha256.isEmpty() || base.sha256.equalsIgnoreCase(cand.sha256))
                        && (base.attachmentId.isEmpty() || cand.attachmentId.isEmpty() || base.attachmentId.equals(cand.attachmentId))
                        && (base.remoteUrl.isEmpty() || cand.remoteUrl.isEmpty() || base.remoteUrl.equals(cand.remoteUrl));
                boolean namesCompatible = base.name.isEmpty() || cand.name.isEmpty()
                        || Attachment.isGenericAttachmentName(base.name)
                        || Attachment.isGenericAttachmentName(cand.name)
                        || base.name.equalsIgnoreCase(cand.name);
                if (base.kind.equals(cand.kind) && noIdentityConflict && namesCompatible) {
                    matched = cand;
                    matchedIdx = i;
                }
            }
            if (matched != null) {
                used[matchedIdx] = true;
                out.add(base.mergeWith(matched));
            } else {
                out.add(base);
            }
        }
        return dedupeAttachments(out);
    }

    static final class Message {
        final String id, role, phase, text, hostName, requestId, deliveryId;
        final List<Attachment> attachments;
        final boolean pendingSync;
        final RelayMeta relayMeta;
        Message(String id, String role, String phase, String text, String hostName) {
            this(id,role,phase,text,hostName,"","",java.util.Collections.emptyList(),false,null);
        }
        Message(String id,String role,String phase,String text,String hostName,String requestId,String deliveryId) {
            this(id,role,phase,text,hostName,requestId,deliveryId,java.util.Collections.emptyList(),false,null);
        }
        Message(String id,String role,String phase,String text,String hostName,String requestId,String deliveryId,
                List<Attachment> attachments) {
            this(id,role,phase,text,hostName,requestId,deliveryId,attachments,false,null);
        }
        Message(String id,String role,String phase,String text,String hostName,String requestId,String deliveryId,
                List<Attachment> attachments, boolean pendingSync) {
            this(id,role,phase,text,hostName,requestId,deliveryId,attachments,pendingSync,null);
        }
        Message(String id,String role,String phase,String text,String hostName,String requestId,String deliveryId,
                List<Attachment> attachments, boolean pendingSync, RelayMeta relayMeta) {
            this.requestId=requestId == null ? "" : requestId;
            this.deliveryId=deliveryId == null ? "" : deliveryId;
            this.hostName = hostName == null ? "" : hostName;
            this.id = id == null ? "" : id;
            this.role = role == null ? "" : role;
            this.phase = phase == null ? "" : phase;
            this.text = text == null ? "" : text;
            this.attachments = dedupeAttachments(attachments);
            this.pendingSync = pendingSync;
            this.relayMeta = relayMeta != null
                    ? relayMeta
                    : ("user".equals(this.role) ? parseInternalRelayEnvelope(this.text, null) : null);
        }
        boolean isInternalRelay() {
            return relayMeta != null && relayMeta.isInternalRelay;
        }
        String relaySenderLabel() {
            return relayMeta != null ? relayMeta.displayHeader() : "来自协作伙伴的协作转达";
        }
        String relayDisplayBody() {
            if (relayMeta != null && !relayMeta.cleanBody.isEmpty()) {
                return relayMeta.cleanBody;
            }
            return text;
        }
        Message withAttachments(List<Attachment> extra) {
            if (extra == null || extra.isEmpty()) return this;
            List<Attachment> merged = this.attachments.isEmpty()
                    ? dedupeAttachments(extra)
                    : mergeAttachmentLists(this.attachments, extra);
            return new Message(id, role, phase, text, hostName, requestId, deliveryId, merged, pendingSync, relayMeta);
        }
        Message withInheritedReceipt(String inheritedRequestId, String inheritedDeliveryId, List<Attachment> extra) {
            String nextReq = !this.requestId.isEmpty()
                    ? this.requestId
                    : (inheritedRequestId != null ? inheritedRequestId : "");
            String nextDel = !this.deliveryId.isEmpty()
                    ? this.deliveryId
                    : (inheritedDeliveryId != null ? inheritedDeliveryId : "");
            List<Attachment> merged = (extra == null || extra.isEmpty())
                    ? this.attachments
                    : (this.attachments.isEmpty() ? dedupeAttachments(extra) : mergeAttachmentLists(this.attachments, extra));
            if (nextReq.equals(this.requestId) && nextDel.equals(this.deliveryId) && merged == this.attachments) {
                return this;
            }
            return new Message(id, role, phase, text, hostName, nextReq, nextDel, merged, pendingSync, relayMeta);
        }
        /**
         * 切网续拉/刷新收到同一 messageId 的修订版时原地合并：
         * 当 incoming 为最新页且自带权威附件列表时，以 incoming.attachments 为唯一真值并从旧缓存补全 localPath/sha256，
         * 绝不把旧缓存中已失效 mediaToken 的附件额外追加回列表造成翻倍裂变。
         */
        Message mergeRevision(Message incoming, boolean incomingIsOlderPage) {
            if (incoming == null) return this;
            if (incomingIsOlderPage) {
                List<Attachment> mergedAtt = !this.attachments.isEmpty()
                        ? mergeAuthoritativeAttachments(this.attachments, incoming.attachments)
                        : dedupeAttachments(incoming.attachments);
                String req = !this.requestId.isEmpty() ? this.requestId : incoming.requestId;
                String del = !this.deliveryId.isEmpty() ? this.deliveryId : incoming.deliveryId;
                RelayMeta nextRelay = this.relayMeta != null ? this.relayMeta : incoming.relayMeta;
                return new Message(this.id, this.role, this.phase, this.text, this.hostName, req, del, mergedAtt, this.pendingSync, nextRelay);
            }
            String nextText = !incoming.text.isEmpty() ? incoming.text : this.text;
            String nextPhase = !incoming.phase.isEmpty() ? incoming.phase : this.phase;
            String nextHost = !incoming.hostName.isEmpty() ? incoming.hostName : this.hostName;
            String nextReq = !incoming.requestId.isEmpty() ? incoming.requestId : this.requestId;
            String nextDel = !incoming.deliveryId.isEmpty() ? incoming.deliveryId : this.deliveryId;
            List<Attachment> mergedAtt = !incoming.attachments.isEmpty()
                    ? mergeAuthoritativeAttachments(incoming.attachments, this.attachments)
                    : dedupeAttachments(this.attachments);
            RelayMeta nextRelay = incoming.relayMeta != null ? incoming.relayMeta : this.relayMeta;
            return new Message(incoming.id, incoming.role, nextPhase, nextText, nextHost, nextReq, nextDel, mergedAtt, incoming.pendingSync, nextRelay);
        }
        Message retainVerified(Message previous) {
            // A quiet refresh intentionally omits receipt metadata. Keep it only for
            // exactly the same user row on this target, never by matching text alone.
            if(previous==null || previous.deliveryId.isEmpty() || !deliveryId.isEmpty() || !requestId.isEmpty()
                    || !"user".equals(role) || !role.equals(previous.role)
                    || id.isEmpty() || !id.equals(previous.id) || !phase.equals(previous.phase)
                    || !text.equals(previous.text) || !hostName.equals(previous.hostName))return this;
            if ((!attachments.isEmpty() && previous.attachments.isEmpty()) || previous.pendingSync != pendingSync) {
                return new Message(previous.id, previous.role, previous.phase, previous.text,
                        previous.hostName, previous.requestId, previous.deliveryId,
                        attachments.isEmpty() ? previous.attachments : attachments, pendingSync,
                        relayMeta != null ? relayMeta : previous.relayMeta);
            }
            return previous;
        }
        JSONObject toCacheJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("role", role);
                o.put("phase", phase);
                o.put("text", text);
                if (!hostName.isEmpty()) o.put("hostName", hostName);
                if (!requestId.isEmpty()) o.put("requestId", requestId);
                if (!deliveryId.isEmpty()) o.put("deliveryId", deliveryId);
                if (pendingSync) o.put("pendingSync", true);
                if (relayMeta != null && relayMeta.isInternalRelay) {
                    o.put("relayMeta", relayMeta.toJson());
                }
                if (!attachments.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (Attachment a : attachments) {
                        if (a == null) continue;
                        JSONObject ao = new JSONObject();
                        if (!a.attachmentId.isEmpty()) ao.put("attachmentId", a.attachmentId);
                        if (!a.name.isEmpty()) ao.put("name", a.name);
                        if (!a.kind.isEmpty()) ao.put("kind", a.kind);
                        if (!a.mimeType.isEmpty()) ao.put("mimeType", a.mimeType);
                        if (a.sizeBytes > 0L) ao.put("sizeBytes", a.sizeBytes);
                        if (!a.mediaToken.isEmpty()) ao.put("mediaToken", a.mediaToken);
                        if (!a.sha256.isEmpty()) ao.put("sha256", a.sha256);
                        if (!a.localPath.isEmpty()) ao.put("localPath", a.localPath);
                        if (!a.remoteUrl.isEmpty()) ao.put("remoteUrl", a.remoteUrl);
                        arr.put(ao);
                    }
                    o.put("attachments", arr);
                }
            } catch (Throwable ignored) {}
            return o;
        }
        static Message fromCacheJson(JSONObject o) {
            if (o == null) return null;
            String id = cleanText(o.optString("id", ""));
            String role = cleanText(o.optString("role", ""));
            String phase = cleanText(o.optString("phase", ""));
            String text = o.optString("text", "");
            if (id.isEmpty() || role.isEmpty()) return null;
            List<Attachment> atts = new ArrayList<>();
            JSONArray arr = o.optJSONArray("attachments");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                Attachment a = Attachment.fromJson(arr.optJSONObject(i));
                if (a != null) atts.add(a);
            }
            RelayMeta rm = RelayMeta.fromJson(o.optJSONObject("relayMeta"));
            return new Message(
                    id,
                    role,
                    phase,
                    text,
                    o.optString("hostName", ""),
                    o.optString("requestId", ""),
                    o.optString("deliveryId", ""),
                    atts,
                    o.optBoolean("pendingSync", false),
                    rm
            );
        }
        String label() {
            if (isInternalRelay()) return relaySenderLabel();
            if ("user".equals(role)) return "你";
            return hostName + ("commentary".equals(phase) ? " · 工作进展" : " · 回复");
        }
    }

    static final class Page {
        final List<Message> messages = new ArrayList<>();
        final String nextCursor, notice, runState, statusText;
        final boolean receiptSupported;
        Page(Target target, JSONObject response) {
            if (!response.optBoolean("ok", false) || !target.hostId.equals(response.optString("hostId"))
                    || !target.session.equals(response.optString("sessionId"))
                    || !ProjectRoomClient.sameWorkspaceDir(target.workspace, response.optString("workspaceDir", ""))) {
                throw new IllegalStateException("返回的历史不属于所选对话，已停止显示。");
            }
            receiptSupported="codex".equals(target.hostId) || Boolean.TRUE.equals(response.opt("receiptSupported"));
            notice = response.optString("notice", "").isEmpty() && "relay".equals(response.optString("scope"))
                    ? "本页只显示与这条会话有关的外骨骼交流。" : response.optString("notice", "");
            runState = cleanText(response.optString("runState", ""));
            statusText = cleanText(response.optString("statusText", ""));
            JSONArray entries = response.optJSONArray("messages");
            if (entries == null) throw new IllegalStateException("电脑没有提供可识别的对话记录。");
            nextCursor = response.isNull("nextCursor") ? "" : response.optString("nextCursor", "");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "");
                String role = item.optString("role", "");
                String phase = item.optString("phase", "");
                String rawText = item.optString("text", "");
                List<Attachment> structured = parseAttachmentsArray(item.optJSONArray("attachments"));
                boolean user = "user".equals(role) && "user".equals(phase);
                boolean assistant = "assistant".equals(role) && ("commentary".equals(phase) || "final_answer".equals(phase));
                if (id.isEmpty() || (!user && !assistant)) continue;

                String visibleText = rawText;
                List<Attachment> mergedAttachments = structured;
                if (user) {
                    ParsedBody parsed = stripLegacyAttachmentBlock(rawText);
                    if (parsed.strippedLegacyBlock) {
                        visibleText = parsed.text;
                        if (mergedAttachments.isEmpty()) {
                            mergedAttachments = parsed.attachments;
                        } else if (!parsed.attachments.isEmpty()) {
                            mergedAttachments = mergeAttachmentLists(mergedAttachments, parsed.attachments);
                        }
                    }
                    if (!mergedAttachments.isEmpty() && "[发送了图片/附件]".equals(visibleText.trim())) {
                        visibleText = "";
                    }
                }
                if (!visibleText.trim().isEmpty() || !mergedAttachments.isEmpty()) {
                    RelayMeta relayMeta = user
                            ? parseInternalRelayEnvelope(visibleText, item)
                            : RelayMeta.fromJson(item.optJSONObject("relayMeta"));
                    messages.add(new Message(id, role, phase, visibleText, target.hostName(),
                            item.optString("requestId", ""), item.optString("deliveryId", ""),
                            mergedAttachments, item.optBoolean("pendingSync", false), relayMeta));
                }
            }
        }

        private static List<Attachment> parseAttachmentsArray(JSONArray arr) {
            if (arr == null || arr.length() == 0) return java.util.Collections.emptyList();
            List<Attachment> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Attachment att = Attachment.fromJson(arr.optJSONObject(i));
                if (att != null) out.add(att);
            }
            return out.isEmpty() ? java.util.Collections.emptyList() : java.util.Collections.unmodifiableList(out);
        }
    }

    static final int MAX_MEDIA_DOWNLOAD_BYTES = 25 * 1024 * 1024;

    static JSONObject sessionMediaBody(Target target, String mediaToken) throws Exception {
        String token = cleanText(mediaToken);
        if (target == null || !target.ready() || token.isEmpty()) {
            throw new IllegalStateException("媒体令牌或会话目标无效。");
        }
        return new JSONObject().put("mediaToken", token).put("maxBytes", MAX_MEDIA_DOWNLOAD_BYTES);
    }

    static MediaPayload parseSessionMedia(JSONObject data) {
        if (data == null || !data.optBoolean("ok", false)) {
            throw new IllegalStateException("电脑未返回有效媒体内容。");
        }
        String b64 = cleanText(data.optString("dataB64",
                data.optString("dataBase64", data.optString("base64", data.optString("contentB64", "")))));
        if (b64.isEmpty()) {
            throw new IllegalStateException("媒体内容为空。");
        }
        byte[] decoded;
        try {
            decoded = java.util.Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException bad) {
            throw new IllegalStateException("媒体编码格式无效。");
        }
        if (decoded.length == 0 || decoded.length > MAX_MEDIA_DOWNLOAD_BYTES) {
            throw new IllegalStateException("媒体大小超出安全范围。");
        }
        String mime = cleanText(data.optString("mimeType",
                data.optString("mime", data.optString("contentType", ""))));
        String name = cleanText(data.optString("name", data.optString("fileName", "")));
        String sha = cleanText(data.optString("sha256", ""));
        long size = data.optLong("sizeBytes", data.optLong("size", data.optLong("bytes", decoded.length)));
        return new MediaPayload(name, mime, sha, size, decoded);
    }

    MediaPayload fetchSessionMedia(Target target, String mediaToken) throws Exception {
        JSONObject req = sessionMediaBody(target, mediaToken);
        JSONObject resp = call(req, SESSION_MEDIA);
        return parseSessionMedia(resp);
    }

    static JSONObject historyBody(Target target, String cursor) throws Exception {
        if (!target.ready()) throw new IllegalStateException("请先选定目标会话。");
        JSONObject body = new JSONObject().put("action", "history").put("targetHostId", target.hostId)
                .put("sessionId", target.session).put("workspaceDir", target.workspace);
        if (cursor != null && !cursor.isEmpty()) body.put("cursor", cursor);
        return body;
    }

    static JSONObject historyBody(Target target,String cursor,String binding,List<RemoteTurnStore.Entry> rows) throws Exception {
        JSONObject request=historyBody(target,cursor);
        if(binding.isEmpty() || "codex".equals(target.hostId) || rows.isEmpty())return request;
        JSONArray ids=new JSONArray();
        for(RemoteTurnStore.Entry row:rows) {
            if(ids.length()>=20)break;
            ids.put(row.route.requestId);
        }
        return scoped(target,request.put("requestIds",ids),binding);
    }
    Page history(Target target, String cursor, boolean verifyReceipts) throws Exception {
        // Only entering, manually refreshing or submitting needs a batch receipt lookup.
        String binding=verifyReceipts ? scopes.getOrDefault(target.key(),"") : "";
        JSONObject request=binding.isEmpty() ? historyBody(target,cursor) :
                historyBody(target,cursor,binding,entries(target));
        Page page=new Page(target,call(request));
        markCapability(target,page.receiptSupported);
        return page;
    }

    private final Context app;
    private final ExoHostProfileStore.HostProfile host;
    private final java.util.function.Supplier<ExoHostProfileStore.HostProfile> activeHostSupplier;
    private final RemoteTurnStore receipts;
    // Capabilities are local to the current pane and its authenticated computer.
    private final ConcurrentHashMap<String,String> scopes=new ConcurrentHashMap<>();
    void markCapability(Target t,boolean supported) {
        if(t != null && t.ready() && !"codex".equals(t.hostId))scopes.put(t.key(),supported ? receipts.scope() : "");
    }
    boolean known(Target t) {return "codex".equals(t.hostId) || scopes.containsKey(t.key());}
    boolean canLookup(Target t) {return "codex".equals(t.hostId) || !scopes.getOrDefault(t.key(),"").isEmpty();}
    String scope(Target t) {
        if(!known(t))throw new IllegalStateException("请先刷新这条原会话，核对电脑支持的查收方式。");
        return scopes.getOrDefault(t.key(),"");
    }

    RemoteCodexChat(Context context, ExoHostProfileStore.HostProfile host) {
        this(context, host, null, null);
    }

    RemoteCodexChat(
            Context context,
            ExoHostProfileStore.HostProfile pinnedHost,
            java.util.function.Supplier<ExoHostProfileStore.HostProfile> activeHostSupplier,
            RemoteTurnStore turnStore
    ) {
        this.app = context != null ? context.getApplicationContext() : null;
        this.host = pinnedHost;
        this.activeHostSupplier = activeHostSupplier != null
                ? activeHostSupplier
                : () -> ExoHostProfileStore.getActiveHost(this.app);
        this.receipts = turnStore != null
                ? turnStore
                : (this.app != null
                        ? new RemoteTurnStore(this.app.getSharedPreferences("remote_codex_receipts", Context.MODE_PRIVATE), pinnedHost)
                        : null);
    }

    private JSONObject call(JSONObject body) { return call(body, CHAT); }

    private JSONObject call(JSONObject body, String path) {
        ExoHostProfileStore.HostProfile freshHost = pairedComputer();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("这台电脑还没有可用的已配对加密通道。请先检查我的电脑。");
        }
        boolean idempotent = body == null
                || SESSION_MEDIA.equals(path)
                || "history".equals(body.optString("action"))
                || "receipt".equals(body.optString("action"));
        int readTimeoutMs = CREATE.equals(path) ? 42000 : (idempotent ? 24000 : 0);
        ExoRemoteClient.EngineJsonResponse response = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, body == null ? "GET" : "POST", path, body, readTimeoutMs, idempotent);
        if (!response.ok || !response.encrypted || response.data == null || !response.data.optBoolean("ok", false)) {
            int status = response.status;
            if ("stealth_active".equals(response.error)) throw new IllegalStateException("隐身期间不会连接电脑。");
            if (!idempotent && response.outcomeUnknown) {
                if (CREATE.equals(path)) {
                    throw new IllegalStateException("本次新建请求已发出但回包未能确认，未自动重发。请刷新会话列表核对。");
                }
                throw new IllegalStateException("本次消息已发出但回包未能确认，未自动重发。请刷新核对原会话。");
            }
            if (status == 401 || status == 403) throw new IllegalStateException("电脑未确认现有配对。请核对所选电脑。");
            if (CREATE.equals(path)) {
                if (status == 404) {
                    throw new IllegalStateException("电脑端暂未升级到支持手机新建会话的版本，请先更新电脑版外骨骼。");
                }
                String serverErr = response.data != null
                        ? cleanText(response.data.optString("error", response.data.optString("message", "")))
                        : "";
                if ((status == 400 || status == 422 || status == 503) && !serverErr.isEmpty()) {
                    throw new IllegalStateException(serverErr);
                }
                if (!serverErr.isEmpty() && response.encrypted) {
                    throw new IllegalStateException(serverErr);
                }
                if (status == 503) {
                    throw new IllegalStateException("所选电脑 AI 当前暂不可用，请先在电脑端确认它已打开并在线。");
                }
                if (status == 400 || status == 422) {
                    throw new IllegalStateException("电脑未能接受本次新建参数，请核对所选 AI 与输入内容。");
                }
                throw new IllegalStateException("暂时没收到电脑回包。请检查电脑中转与手机网络。");
            }
            if (SESSION_MEDIA.equals(path)) {
                if (status == 404) throw new IllegalStateException("电脑尚未支持原图回看或该媒体已过期。");
                throw new IllegalStateException("暂时无法读取原图，请稍后重试。");
            }
            if(ConversationMaterials.PATH.equals(path)) {
                if(status==404)throw new IllegalStateException("电脑尚未支持分片资料，请更新电脑版。");
                if(status==400 || status==409 || status==413)throw new IllegalStateException("电脑没有确认这份资料，请核对格式、大小和目标。");
                throw new IllegalStateException("分片传输中断，已保留确认进度，点发送可继续。");
            }
            if (status == 404 || status == 409) throw new IllegalStateException("暂未核对到这条原对话或投递，请稍后刷新。");
            throw new IllegalStateException("暂时没收到电脑回包。请检查电脑中转与手机网络。");
        }
        pairedComputer();
        String respKeyId = cleanText(response.data.optString("keyId", ""));
        if (!respKeyId.isEmpty() && !freshHost.keyId.equalsIgnoreCase(respKeyId)) {
            throw new IllegalStateException("回包电脑身份与当前配对不一致，已拦截。");
        }
        return response.data;
    }

    DesktopCatalogSnapshot fetchCreateCatalog() {
        JSONObject data = call(null, CATALOG);
        return parseCreateCatalog(data);
    }

    CreatedDesktopSession createDesktopSession(
            String hostId,
            String text,
            String title,
            String workspaceDir,
            String model,
            String provider,
            String requestId
    ) {
        String cleanHostId = cleanText(hostId).toLowerCase(Locale.ROOT);
        String cleanPrompt = text == null ? "" : text.trim();
        if (cleanHostId.isEmpty()) {
            throw new IllegalArgumentException("请先选择要开启的电脑 AI。");
        }
        if (cleanPrompt.isEmpty()) {
            throw new IllegalArgumentException("请输入第一句话。");
        }
        String reqId = cleanText(requestId);
        if (reqId.isEmpty()) {
            reqId = UUID.randomUUID().toString();
        }
        JSONObject body = buildCreateRequestBody(
                cleanHostId, cleanPrompt, title, workspaceDir, model, provider, reqId);
        JSONObject data = call(body, CREATE);
        CreatedDesktopSession created = parseCreatedDesktopSession(data, cleanHostId, reqId);
        if (created.receiptSupported) {
            markCapability(created.target, true);
        }
        return created;
    }

    List<Target> list(String hostId) {
        if (!supported(hostId)) throw new IllegalStateException("请选择支持列出会话的软件。");
        JSONObject data=call(null,"codex".equals(hostId) ? LIST : "/api/exoskeleton/mobile/sessions?hostId="+hostId);
        List<Target> items=targets(data,hostId);
        boolean enabled=Boolean.TRUE.equals(data.opt("receiptSupported"));
        for(Target t:items)markCapability(t,enabled);
        return items;
    }

    static String relayReceipt(Target target, Receipt request, JSONObject response) {
        if ("codex".equals(target.hostId) || !target.ready() || !response.optBoolean("ok")
                || !workspaceMatches(target.workspace, response)
                || !request.requestId.equals(response.optString("requestId"))) {
            throw new IllegalStateException("返回的回执与本次会话不一致，请重新核对。");
        }
        MobileDeliveryReceipt receipt = new MobileDeliveryReceipt(response,target.hostId,target.session);
        if (!receipt.validationError.isEmpty() || receipt.deliveryStatus.isEmpty()) {
            throw new IllegalStateException("该会话暂时没有可确认的投递，未自动重发。");
        }
        String display = receipt.displayText(response.optString("reply"));
        if (receipt.queued) return display;
        return (receipt.deliveryId.isEmpty() ? "已提交到原会话" : "投递号 " + receipt.deliveryId)
                + (display.isEmpty() ? "，可刷新查收。" : "\n" + display);
    }

    String relay(Target target, Receipt request, String text) throws Exception {
        if ("codex".equals(target.hostId) || text == null) throw new IllegalStateException("请选择支持的原会话。");
        if(!known(target) || canLookup(target))throw new IllegalStateException("查收能力已改变，未发送。请刷新。");
        return relayReceipt(target,request,call(body(target,request,text)))+"\n旧版电脑仅支持查看原会话记录。";
    }

    private ExoHostProfileStore.HostProfile pairedComputer() {
        ExoHostProfileStore.HostProfile active = activeHostSupplier.get();
        ExoHostProfileStore.HostProfile fresh = ExoHostProfileStore.resolveFreshSamePairHost(host, active);
        ConversationMaterials.check(fresh != null,
                "所选电脑已变化，本次传送已停止。");
        return fresh;
    }

    ExoHostProfileStore.HostProfile resolveFreshPairedHost() {
        return pairedComputer();
    }

    private ExoHostProfileStore.HostProfile sameScope(Target t,String binding) {
        ExoHostProfileStore.HostProfile fresh = pairedComputer();
        if(!binding.equals(scope(t)))throw new IllegalStateException("这条会话的查收方式已变化，已保留资料。");
        return fresh;
    }
    String materials(Target target,ConversationMaterials.Attempt attempt,java.util.function.Consumer<String> progress) throws Exception {
        attempt.upload(target,chunk->{
            sameScope(target,attempt.scope);
            return call(scoped(target,chunk,attempt.scope),ConversationMaterials.PATH);
        },progress);
        ExoHostProfileStore.HostProfile freshHost = sameScope(target,attempt.scope);
        JSONObject message=scoped(target,attempt.message(target),attempt.scope);
        boolean tracked=canLookup(target);
        Receipt route=tracked ? receipts.reserve(target,attempt.requestId,attempt.text,attempt.count()) : null;
        if(route!=null && !route.deliveryId.isEmpty())
            throw new IllegalStateException("这批资料已有投递号，请在回执里查收。");
        attempt.posted=true;
        if(tracked)TurnReplyAlerts.track(app,freshHost,target,route,attempt.scope);
        JSONObject data=call(message);
        String result=attempt.delivery(target,data);
        if(tracked) {
            Receipt receipt=storeAnswer(target,route,data);
            if(!receipt.reply.isEmpty())result+="\n"+receipt.reply;
            if(!"codex".equals(target.hostId))result+="\n"+receipt.title();
        } else result+="\n旧版电脑仅支持查看原会话记录。";
        return result;
    }

    // A background or notification lookup can only use the matching saved route.
    // Never call scope() here: a missing scope after re-pairing must not be minted again.
    Receipt lookupAnswer(TurnReplyIndex.Ref ref) throws Exception {
        ExoHostProfileStore.HostProfile freshHost = pairedComputer();
        if(!TurnReplyAlerts.allowed(app,freshHost))throw new IllegalStateException("当前不可查收。");
        Target target=ref.target;
        String binding="codex".equals(target.hostId)?"":receipts.existingScope();
        ref.verify(target,binding,RemoteTurnStore.pairKey(freshHost));
        Receipt route=ref.original(entries(target)).route;
        JSONObject request=body(target,route,null,binding);
        JSONObject data=call(request);
        ExoHostProfileStore.HostProfile afterHost = pairedComputer();
        if(!TurnReplyAlerts.allowed(app,afterHost))throw new IllegalStateException("已退出原配对。");
        Receipt result=read(target,route,data);
        if(!proof(target,route,data,result))throw new IllegalStateException("原请求尚未核实，未记录结果。");
        return receipts.update(target,result);
    }

    static boolean proof(Target target,Receipt request,JSONObject data,Receipt r) {
        return Boolean.TRUE.equals(data.opt("ok"))
                && target.hostId.equals(data.opt("hostId")) && target.session.equals(data.opt("conversationId"))
                && target.session.equals(data.opt("sessionId")) && workspaceMatches(target.workspace,data)
                && request.requestId.equals(data.opt("requestId")) && r.requestId.equals(request.requestId)
                && (request.deliveryId.isEmpty() || request.deliveryId.equals(r.deliveryId))
                && !r.deliveryId.trim().isEmpty() && r.deliveryId.equals(data.opt("deliveryId"))
                && data.opt("state") instanceof String && r.state.equals(data.opt("state"))
                && data.opt("deliveryStatus") instanceof String && !data.optString("deliveryStatus").isEmpty()
                && (!("failed".equals(r.state) || "rejected".equals(r.state))
                    || (r.terminal && !r.completed && !r.replyUnavailable && r.reply.isEmpty()))
                && (!r.replyUnavailable || (r.completed && Boolean.TRUE.equals(data.opt("replyUnavailable"))
                    && "replied".equals(r.state) && r.reply.trim().isEmpty()))
                && (!r.completed || (Boolean.TRUE.equals(data.opt("completed"))
                    && Boolean.FALSE.equals(data.opt("partial")) && !data.optString("deliveryStatus").startsWith("failed")
                    && (
                        ("replied".equals(r.state) && !r.replyUnavailable
                            && data.opt("reply") instanceof String && !r.reply.trim().isEmpty())
                        || ("completed_no_reply".equals(r.state) && !r.replyUnavailable && r.reply.trim().isEmpty()
                            && (Boolean.TRUE.equals(data.opt("noReply"))
                                || "completed_no_reply".equals(data.optString("deliveryStatus"))
                                || "completed_no_reply".equals(data.optString("state"))))
                        || ("replied".equals(r.state) && r.replyUnavailable && r.reply.trim().isEmpty()
                            && Boolean.TRUE.equals(data.opt("replyUnavailable")))
                    )));
    }
    private Receipt storeAnswer(Target t,Receipt route,JSONObject data) {
        ExoHostProfileStore.HostProfile freshHost = pairedComputer();
        Receipt r=read(t,route,data);
        boolean verified=proof(t,route,data,r);
        if(r.terminal && !verified)
            throw new IllegalStateException("原请求尚未核实，已保留原编号，请查回执，不要重发。");
        Receipt result=receipts.update(t,r);
        boolean hasVisibleReply = r.completed && !r.replyUnavailable && !r.reply.trim().isEmpty()
                && !"completed_no_reply".equals(r.state)
                && !Boolean.TRUE.equals(data.opt("replyUnavailable"));
        boolean shouldSettleIndex = hasVisibleReply
                || ("completed_no_reply".equals(r.state) && !r.replyUnavailable
                    && !Boolean.TRUE.equals(data.opt("replyUnavailable")))
                || ("failed".equals(r.state) || "rejected".equals(r.state));
        if(result==r && verified && shouldSettleIndex)TurnReplyAlerts.record(app,freshHost,t,r,false);
        return result;
    }

    List<RemoteTurnStore.Entry> entries(Target t) {return receipts.list(t);}
    Receipt saved(Target t) {
        List<RemoteTurnStore.Entry> rows=entries(t);
        return rows.isEmpty() ? null : rows.get(0).route;
    }
    Receipt begin(Target t,String body) {
        return begin(t, body, UUID.randomUUID().toString());
    }
    Receipt begin(Target t, String body, String preferredRequestId) {
        pairedComputer();
        if(!known(t))throw new IllegalStateException("请刷新原会话后发送。");
        String requestId = cleanText(preferredRequestId);
        if (requestId.isEmpty()) requestId = UUID.randomUUID().toString();
        return canLookup(t) ? receipts.reserve(t,requestId,body,0) : Receipt.pending(requestId,"");
    }

    static String extractDeliveryId(String materialResult) {
        if (materialResult == null || materialResult.isEmpty()) return "";
        int idx = materialResult.indexOf("投递号 ");
        if (idx < 0) return "";
        String tail = materialResult.substring(idx + 4).trim();
        int nl = tail.indexOf('\n');
        if (nl >= 0) tail = tail.substring(0, nl).trim();
        int sp = tail.indexOf(' ');
        if (sp >= 0) tail = tail.substring(0, sp).trim();
        return tail;
    }

    Receipt exchange(Target target, Receipt route, String text) throws Exception {
        if(!canLookup(target))throw new IllegalStateException("这台电脑只支持查看原会话记录。");
        if(text==null && route.waitingForId()) {
            for(RemoteTurnStore.Entry row:entries(target))
                if(row.route.requestId.equals(route.requestId)){route=row.route;break;}
        }
        String binding=scope(target);
        ExoHostProfileStore.HostProfile freshHost = sameScope(target,binding);
        JSONObject message=body(target,route,text,binding);
        if(text!=null)TurnReplyAlerts.track(app,freshHost,target,route,binding);
        return storeAnswer(target,route,call(message));
    }
}
