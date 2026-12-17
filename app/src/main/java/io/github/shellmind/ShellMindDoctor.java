package io.github.shellmind;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * ShellMind（随身外骨骼）6 缝全链路端到端体检引擎 (ShellMind Doctor)：
 * Seam 1 [overlay-window]   : 无抢焦悬浮窗权限与绘制通道
 * Seam 2 [ime-speech]       : 本机默认输入法语音直通 (默认输入法/系统识别服务) + 合规 RecognitionService
 * Seam 3 [privilege-seed]   : 永久过户火种权限 (WRITE_SECURE_SETTINGS/DUMP/USAGE_STATS) + 脉冲无障碍开合实测
 * Seam 4 [stock-assistant]  : 原厂语音助手识别 (动态探测/自学习) + 本机资产卡与硬件开关索引
 * Seam 5 [notif-listener]   : 实时通知感知与免解锁 RemoteInput 回复通道 + 双账本 SQLite FTS5
 * Seam 6 [exo-bridge]       : 桌面端 dsh-exoskeleton 协同通道网络可达性与契约状态
 */
public class ShellMindDoctor {

    public static class SeamResult {
        public final String id;
        public final String title;
        public final String status; // PASS | WARN | FAIL
        public final String detail;

        public SeamResult(String id, String title, String status, String detail) {
            this.id = id;
            this.title = title;
            this.status = status;
            this.detail = detail;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("status", status);
                o.put("detail", detail);
            } catch (Exception ignored) {}
            return o;
        }
    }

    public static class DoctorReport {
        public final List<SeamResult> seams;
        public final int passCount;
        public final int warnCount;
        public final String summaryLine;

        public DoctorReport(List<SeamResult> seams, int passCount, int warnCount, String summaryLine) {
            this.seams = seams;
            this.passCount = passCount;
            this.warnCount = warnCount;
            this.summaryLine = summaryLine;
        }

        public JSONObject toJson() {
            JSONObject out = new JSONObject();
            try {
                out.put("passCount", passCount);
                out.put("warnCount", warnCount);
                out.put("total", seams.size());
                out.put("summary", summaryLine);
                JSONArray arr = new JSONArray();
                for (SeamResult s : seams) arr.put(s.toJson());
                out.put("seams", arr);
            } catch (Exception ignored) {}
            return out;
        }

        public String toMarkdown() {
            StringBuilder sb = new StringBuilder();
            sb.append("### ShellMind 一键体检 (").append(passCount).append("/").append(seams.size()).append(" 项已就绪)\n");
            for (SeamResult s : seams) {
                String label = resolveSeamStatusLabel(s, true);
                sb.append("- **").append(s.title).append("**（").append(label).append("）：")
                        .append(s.detail).append('\n');
            }
            return sb.toString();
        }

        public String buildPlainReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("ShellMind 体检报告 (").append(passCount).append("/").append(seams.size()).append(" 项已就绪)\n");
            for (SeamResult s : seams) {
                String label = resolveSeamStatusLabel(s, false);
                String cleanTitle = s.title != null ? s.title.replace("桌面端协同通道", "电脑无线联动") : "";
                String cleanDetail = "seam-6:exo-bridge".equals(s.id)
                        ? humanizeExoBridgeDetail(s.detail)
                        : (s.detail != null
                        ? s.detail.replace("桌面外骨骼", "电脑无线联动").replace("桌面端", "电脑端")
                        : "");
                sb.append("- ").append(cleanTitle).append(" [").append(label).append("]：")
                        .append(cleanDetail).append('\n');
            }
            return sb.toString();
        }
    }

    static String resolveSeamStatusLabel(SeamResult s, boolean markdownStyle) {
        if (s == null) return "待开启";
        if ("PASS".equals(s.status)) return "已开启";
        if ("seam-6:exo-bridge".equals(s.id)) {
            String d = s.detail != null ? s.detail : "";
            if (d.contains("尚未配对") || d.contains("待配对") || d.contains("等待填写") || d.contains("等待更新配对")) {
                return "待配对";
            }
            return "未连接";
        }
        if ("seam-2:ime-speech".equals(s.id)) {
            String d = s.detail != null ? s.detail : "";
            if (d.contains("需允许麦克风权限")) {
                return "待开启（需允许麦克风权限）";
            }
        }
        if (markdownStyle && "WARN".equals(s.status)) {
            return "待完善";
        }
        return "待开启";
    }

    public static DoctorReport runAll(Context ctx) {
        List<SeamResult> list = new ArrayList<>();

        // 检查 1: 悬浮窗权限
        boolean canOverlay = PrivilegeSeedManager.canDrawOverlays(ctx);
        list.add(new SeamResult(
                "seam-1:overlay-window",
                "检查 1 · 悬浮球与语音小窗权限",
                canOverlay ? "PASS" : "FAIL",
                canOverlay
                        ? "悬浮窗权限已就绪，可在其他应用上方安全展示语音小窗"
                        : "尚未开启悬浮窗权限（请点上方按钮打开『显示在其他应用上层』开关）"
        ));

        // 检查 2: 输入法与语音识别（必须同时校验真实 RECORD_AUDIO 麦克风权限，杜绝未授权误报已开启）
        String defaultIme = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        List<ResolveInfo> recSvcs = ctx.getPackageManager().queryIntentServices(
                new Intent("android.speech.RecognitionService"), 0);
        boolean hasOwnRec = false;
        if (recSvcs != null) {
            for (ResolveInfo ri : recSvcs) {
                if (ri.serviceInfo != null && ctx.getPackageName().equals(ri.serviceInfo.packageName)) {
                    hasOwnRec = true;
                    break;
                }
            }
        }
        boolean hasMicPerm = hasRecordAudioPermission(ctx);
        list.add(buildImeSpeechSeam(defaultIme, hasOwnRec, hasMicPerm, ConfigManager.getTtsMode(ctx)));

        // 检查 3: 永久免连电脑权限 & 临时屏幕辅助
        boolean wsSec = PrivilegeSeedManager.hasWriteSecureSettings(ctx);
        boolean wsSys = PrivilegeSeedManager.hasWriteSettings(ctx);
        boolean dump = PrivilegeSeedManager.hasDump(ctx);
        boolean usage = PrivilegeSeedManager.hasUsageStats(ctx);
        String a11yBefore = Settings.Secure.getString(ctx.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean zeroRestBefore = (a11yBefore == null || !a11yBefore.contains(PrivilegeSeedManager.A11Y_COMPONENT));
        list.add(new SeamResult(
                "seam-3:privilege-seed",
                "检查 3 · 永久授权与临时无障碍",
                (wsSec && wsSys) ? "PASS" : "FAIL",
                "修改系统安全设置=" + (wsSec ? "已开启" : "待开启")
                        + "，修改系统设置=" + (wsSys ? "已开启" : "待开启")
                        + "，读取界面布局=" + (dump ? "已开启" : "待开启")
                        + "，识别当前应用=" + (usage ? "已开启" : "待开启")
                        + "，平时无障碍自动关闭=" + (zeroRestBefore ? "已开启" : "待开启")
        ));

        // 检查 4: 手机自带助手与功能清单
        JSONObject assets = DeviceAssetCard.ensureLoaded(ctx);
        JSONObject sa = assets.optJSONObject("stockAssistant");
        boolean saInstalled = sa != null && sa.optBoolean("installed", false);
        int hwCount = assets.optJSONArray("hardwareControls") != null
                ? assets.optJSONArray("hardwareControls").length() : 0;
        int appTotal = assets.optInt("installedAppsTotal", 0);
        list.add(new SeamResult(
                "seam-4:stock-assistant",
                "检查 4 · 手机自带助手与功能清单",
                (hwCount > 0 && appTotal > 0) ? "PASS" : "WARN",
                "原厂助手=" + (sa != null ? sa.optString("brandLabel") : "未知")
                        + "（" + (saInstalled ? "已开启" : "待开启") + "），系统快捷开关=" + hwCount + "项，已扫描应用=" + appTotal + "个"
        ));

        // 检查 5: 通知快捷回复与备忘搜索
        boolean notifAllowed = PrivilegeSeedManager.isNotificationListenerEnabled(ctx);
        boolean ftsOk = DualMemoryVault.isFts5Supported(ctx);
        list.add(new SeamResult(
                "seam-5:notif-memory",
                "检查 5 · 通知回复与本地搜索记忆",
                (notifAllowed && ftsOk) ? "PASS" : (ftsOk ? "WARN" : "FAIL"),
                "通知读取权限=" + (notifAllowed ? "已开启" : "待开启")
                        + "，本地搜索记忆=" + (ftsOk ? "已开启" : "待开启")
        ));

        // 检查 6: 电脑无线联动（必须同时具备有效配对凭据且探测连通才报已开启，仅局域网探测到未配对电脑诚实报待配对）
        String configuredHubUrl = ConfigManager.getHubUrl(ctx);
        boolean hasPairedCredentials = ConfigManager.isExoPaired(ctx);
        ExoRemoteClient.ProbeStatus exo = ExoRemoteClient.probeAndFetchState(ctx, false);
        list.add(buildExoBridgeSeam(configuredHubUrl, exo, hasPairedCredentials));

        int pass = 0;
        int warn = 0;
        for (SeamResult r : list) {
            if ("PASS".equals(r.status)) pass++;
            else if ("WARN".equals(r.status)) warn++;
        }
        String summary = pass + "/" + list.size() + " 项已就绪 · "
                + PrivilegeSeedManager.describeBestPrivilegeSummary(ctx);
        DoctorReport report = new DoctorReport(list, pass, warn, summary);
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(
                new java.io.File(ctx.getFilesDir(), "last-doctor-report.json"))) {
            fos.write(report.toJson().toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
        return report;
    }

    static boolean hasRecordAudioPermission(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static SeamResult buildImeSpeechSeam(
            String defaultIme, boolean hasOwnRec, boolean hasMicPerm, String ttsMode) {
        boolean imeOk = defaultIme != null && !defaultIme.trim().isEmpty();
        boolean ready = imeOk && hasOwnRec && hasMicPerm;
        return new SeamResult(
                "seam-2:ime-speech",
                "检查 2 · 语音输入与识别",
                ready ? "PASS" : "WARN",
                formatHumanImeDetail(defaultIme, hasOwnRec, hasMicPerm, ttsMode)
        );
    }

    static String formatExoSeamTitle(String configuredUrl) {
        String clean = configuredUrl != null ? configuredUrl.trim() : "";
        if (clean.isEmpty()) {
            return "检查 6 · 桌面端协同通道";
        }
        String label = ConfigManager.describeHubUrlLabel(clean, false);
        return "检查 6 · 桌面端协同通道 (" + label + ")";
    }

    static SeamResult buildExoBridgeSeam(String configuredUrl, ExoRemoteClient.ProbeStatus exo) {
        boolean hasConfigured = configuredUrl != null && !configuredUrl.trim().isEmpty();
        return buildExoBridgeSeam(configuredUrl, exo, hasConfigured);
    }

    static SeamResult buildExoBridgeSeam(
            String configuredUrl,
            ExoRemoteClient.ProbeStatus exo,
            boolean hasPairedCredentials
    ) {
        boolean onlineAuthorized = hasPairedCredentials && exo != null && exo.reachable && exo.authorized;
        String detail;
        if (!hasPairedCredentials) {
            if (exo != null && exo.reachable) {
                detail = (exo.message != null && !exo.message.trim().isEmpty() && !exo.authorized)
                        ? exo.message
                        : "待配对：已发现局域网电脑，但尚未完成配对（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）";
            } else {
                detail = (exo != null && exo.message != null && !exo.message.isEmpty())
                        ? exo.message
                        : "待配对：尚未配对电脑（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）";
            }
        } else {
            detail = (exo != null && exo.message != null && !exo.message.isEmpty())
                    ? exo.message
                    : "已配对电脑，当前暂未连上（请确认电脑工作台已打开并在同一网络下）";
        }
        return new SeamResult(
                "seam-6:exo-bridge",
                formatExoSeamTitle(configuredUrl),
                onlineAuthorized ? "PASS" : "WARN",
                detail
        );
    }

    static String humanizeImeName(String rawIme) {
        if (rawIme == null || rawIme.trim().isEmpty()) return "未检测到系统键盘";
        String low = rawIme.trim().toLowerCase(java.util.Locale.ROOT);
        if (low.contains("iflytek")) return "讯飞输入法";
        if (low.contains("sogou")) return "搜狗输入法";
        if (low.contains("baidu")) return "百度输入法";
        if (low.contains("wetype") || low.contains("tencent")) return "微信输入法";
        if (low.contains("google.android.inputmethod") || low.contains("latinime") || low.contains("gboard")) {
            return "系统键盘";
        }
        if (low.contains("samsung") || low.contains("honeyboard")) return "三星键盘";
        if (low.contains("huawei") || low.contains("celia")) return "华为键盘";
        if (low.contains("xiaomi") || low.contains("miui")) return "小米键盘";
        if (low.contains("oppo") || low.contains("coloros")) return "系统键盘";
        if (low.contains("vivo")) return "系统键盘";
        if (low.contains("nubia") || low.contains("zte")) return "系统键盘";
        return "系统键盘";
    }

    static String humanizeTtsMode(String ttsMode) {
        if (ttsMode == null || ttsMode.trim().isEmpty()) return "按需播报";
        String low = ttsMode.trim().toLowerCase(java.util.Locale.ROOT);
        if ("off".equals(low) || "mute".equals(low) || "silent".equals(low)) return "静音文字";
        if ("always".equals(low) || "on".equals(low) || "speak".equals(low)) return "开启语音播报";
        if ("headset".equals(low) || "headset_only".equals(low)) return "仅耳机播报";
        return "智能按需播报";
    }

    static String formatHumanImeDetail(String rawIme, boolean hasOwnRec, String ttsMode) {
        return formatHumanImeDetail(rawIme, hasOwnRec, true, ttsMode);
    }

    static String formatHumanImeDetail(
            String rawIme, boolean hasOwnRec, boolean hasMicPermission, String ttsMode) {
        boolean hasIme = rawIme != null && !rawIme.trim().isEmpty();
        String imePart = hasIme
                ? ("默认输入法正常（" + humanizeImeName(rawIme) + "）")
                : "暂未识别到默认输入法";
        String micPart = hasMicPermission ? "已开启" : "待开启（需允许麦克风权限）";
        return imePart
                + " · 麦克风权限：" + micPart
                + " · 内置语音识别：" + (hasOwnRec ? "已启用" : "待开启")
                + " · 语音播报：" + humanizeTtsMode(ttsMode);
    }

    static String humanizeExoBridgeDetail(String rawDetail) {
        if (rawDetail == null || rawDetail.trim().isEmpty()) {
            return "尚未配对电脑工作台（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）";
        }
        String s = rawDetail.trim();
        if (s.contains("在线已连接") || s.contains("(seq=")) {
            if (s.contains("反向通道")) {
                return "已连上电脑工作台（反向通道实时同步中）";
            }
            return "已连上电脑工作台（实时同步中）";
        }
        if (s.contains("等待填写或更新配对") || s.contains("等待更新配对")) {
            return "已发现电脑工作台，等待确认配对完成授权";
        }
        if (s.contains("未连上电脑工作台") || s.contains("未连上桌面外骨骼") || s.contains("当前仅使用移动网络")) {
            return "暂未连上电脑工作台（请确认电脑和手机在同一 Wi-Fi、手机热点或 USB 连接下）";
        }
        return s.replace("桌面端 dsh-exoskeleton", "电脑工作台")
                .replace("dsh-exoskeleton", "电脑工作台")
                .replace("桌面外骨骼", "电脑工作台")
                .replace("桌面端", "电脑工作台")
                .replaceAll("\\s*\\(seq=\\d+\\)", "")
                .replace("配对 Token", "配对授权")
                .replace("Token", "授权密钥")
                .trim();
    }
}
