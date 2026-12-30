package io.github.shellmind;

import android.app.NotificationManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests for ShellMind Batch 3 polish fixes:
 * 1. Android 14 DND zen_mode write-then-3ms-rollback must be honestly rejected (never claim "🌙 勿扰已开");
 * 2. Cellular-only (no Wi-Fi / no hotspot / no USB) probe fast-skips RFC1918 LAN IPs and finishes within <2s,
 *    while preserving 127.0.0.1 USB tunnel and Tailscale 100.64.0.0/10 fast probing;
 * 3. Strict requestId idempotency across sync HTTP, /companion/reply push, and /remote/replies polling;
 * 4. Pending approval summary hides contradictory "no pending approvals" copy when live approvalId exists;
 * 5. Doctor tab seam-2 (IME) and seam-6 (exo-bridge) human-friendly wording with zero raw package/seq jargon.
 */
public class ShellMindBatch3Test {

    @Test
    public void android14ZenModeRollbackAfterWriteIsHonestlyRejected() {
        final AtomicInteger currentZen = new AtomicInteger(0);
        final AtomicInteger currentFilter = new AtomicInteger(NotificationManager.INTERRUPTION_FILTER_ALL);

        FastNluEngine.DndControlPort android14RollbackPort = new FastNluEngine.DndControlPort() {
            @Override public boolean isNotificationPolicyAccessGranted() { return false; }
            @Override public boolean hasWriteSecureSettings() { return true; }
            @Override public int getZenModeInt() { return currentZen.get(); }
            @Override public int getCurrentInterruptionFilter() { return currentFilter.get(); }
            @Override public boolean setInterruptionFilter(int filter) { return false; }
            @Override public boolean putGlobalZenMode(String value) {
                // Simulate Settings.Global.putString returning true, then Android 14 ZenModeHelper rolling back in 3ms
                currentZen.set("1".equals(value) ? 1 : 0);
                Thread rollback = new Thread(() -> {
                    try {
                        Thread.sleep(3L);
                    } catch (InterruptedException ignored) {}
                    currentZen.set(0);
                    currentFilter.set(NotificationManager.INTERRUPTION_FILTER_ALL);
                }, "sim-android14-zen-rollback");
                rollback.setDaemon(true);
                rollback.start();
                return true;
            }
        };

        long t0 = System.currentTimeMillis();
        FastNluEngine.DndToggleOutcome res =
                FastNluEngine.executeDndToggle(false, android14RollbackPort, FastNluEngine.DND_VERIFY_DELAY_MS);
        long elapsedMs = System.currentTimeMillis() - t0;

        assertFalse("Must honestly reject when Android 14 rolls back zen_mode to 0", res.ok);
        assertTrue("Must flag rolledBackBySystem", res.rolledBackBySystem);
        assertTrue("Must wait ~80ms before re-reading zen_mode, elapsed=" + elapsedMs, elapsedMs >= 65L);
        assertFalse("Must NEVER claim DND enabled on rollback", res.badge.contains("勿扰已开"));
        assertEquals("需开启勿扰控制权限", res.badge);
        assertTrue("Must guide user to system DND policy access", res.summary.contains("勿扰访问权限"));
    }

    @Test
    public void dndWithPolicyAccessOrStickyWriteSucceeds() {
        final AtomicInteger filterState = new AtomicInteger(NotificationManager.INTERRUPTION_FILTER_ALL);
        final AtomicInteger zenState = new AtomicInteger(0);

        FastNluEngine.DndControlPort grantedPort = new FastNluEngine.DndControlPort() {
            @Override public boolean isNotificationPolicyAccessGranted() { return true; }
            @Override public boolean hasWriteSecureSettings() { return false; }
            @Override public int getZenModeInt() { return zenState.get(); }
            @Override public int getCurrentInterruptionFilter() { return filterState.get(); }
            @Override public boolean setInterruptionFilter(int filter) {
                filterState.set(filter);
                zenState.set(filter == NotificationManager.INTERRUPTION_FILTER_ALL ? 0 : 1);
                return true;
            }
            @Override public boolean putGlobalZenMode(String value) { return false; }
        };

        FastNluEngine.DndToggleOutcome onRes = FastNluEngine.executeDndToggle(false, grantedPort, 10L);
        assertTrue(onRes.ok);
        assertTrue(onRes.usedPolicyApi);
        assertEquals("勿扰已开", onRes.badge);

        FastNluEngine.DndToggleOutcome offRes = FastNluEngine.executeDndToggle(true, grantedPort, 10L);
        assertTrue(offRes.ok);
        assertEquals("勿扰已关", offRes.badge);
    }

    @Test
    public void cellularOnlyProbeFastSkipsPrivateLanAndSettlesWithinTwoSeconds() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        // Save unroutable RFC1918 LAN candidates that would normally stall on 4G blackhole
        ConfigManager.saveHubConfig(ctx, "http://192.168.199.77:8952/api/workbench-v2",
                "0123456789abcdef0123456789abcdef", "", "Office-PC");
        ConfigManager.mergeHubCandidatesSeparated(ctx, Arrays.asList(
                "http://192.168.43.88:8952/api/workbench-v2",
                "http://10.22.33.44:8952/api/workbench-v2",
                "http://172.16.8.9:8952/api/workbench-v2"
        ));

        // Verify host classification: RFC1918 skipped on cellular-only, but 127.0.0.1 and Tailscale 100.64.0.0/10 preserved
        assertTrue(ExoRemoteClient.shouldFastSkipLanProbe(true, "http://192.168.1.5:8952/api/workbench-v2"));
        assertTrue(ExoRemoteClient.shouldFastSkipLanProbe(true, "http://10.0.0.8:8952/api/workbench-v2"));
        assertTrue(ExoRemoteClient.shouldFastSkipLanProbe(true, "http://172.20.10.2:8952/api/workbench-v2"));
        assertFalse("USB adb reverse 127.0.0.1 must NOT be skipped on 4G",
                ExoRemoteClient.shouldFastSkipLanProbe(true, "http://127.0.0.1:8952/api/workbench-v2"));
        assertFalse("Tailscale 100.64.0.0/10 must NOT be skipped on 4G",
                ExoRemoteClient.shouldFastSkipLanProbe(true, "http://100.101.20.30:8952/api/workbench-v2"));
        assertFalse("Tailscale .ts.net must NOT be skipped on 4G",
                ExoRemoteClient.shouldFastSkipLanProbe(true, "http://my-pc.tail1234.ts.net:8952/api/workbench-v2"));
        assertFalse("When on Wi-Fi/hotspot, RFC1918 must NOT be skipped",
                ExoRemoteClient.shouldFastSkipLanProbe(false, "http://192.168.1.5:8952/api/workbench-v2"));

        ExoRemoteClient.testCellularOnlyOverride = Boolean.TRUE;
        ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
        try {
            long t0 = System.currentTimeMillis();
            ExoRemoteClient.LiveConnectionProbe live = ExoRemoteClient.probeLiveConnectionWithAutoHeal(ctx);
            long elapsedMs = System.currentTimeMillis() - t0;

            assertEquals("OFFLINE", live.status);
            assertTrue("Pure 4G offline probe must settle within 2000ms, actual=" + elapsedMs + "ms",
                    elapsedMs < 2000L);

            // Also verify 127.0.0.1 USB tunnel still works immediately while on pure 4G!
            try (ServerSocket usbTunnel = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
                int port = usbTunnel.getLocalPort();
                Thread usbSrv = new Thread(() -> {
                    while (!usbTunnel.isClosed()) {
                        try (Socket s = usbTunnel.accept()) {
                            s.setSoTimeout(1500);
                            java.io.BufferedReader br = new java.io.BufferedReader(
                                    new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                            String line;
                            while ((line = br.readLine()) != null && !line.isEmpty()) {
                                // drain HTTP request headers cleanly before replying
                            }
                            byte[] body = new JSONObject()
                                    .put("ok", true)
                                    .put("latestSeq", 42)
                                    .put("desktopName", "USB-Tunnel-PC")
                                    .toString()
                                    .getBytes(StandardCharsets.UTF_8);
                            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n";
                            OutputStream os = s.getOutputStream();
                            os.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            os.write(body);
                            os.flush();
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                });
                usbSrv.setDaemon(true);
                usbSrv.start();

                ConfigManager.mergeHubCandidatesSeparated(ctx,
                        Collections.singletonList("http://127.0.0.1:" + port + "/api/workbench-v2"));
                ExoRemoteClient.LiveConnectionProbe usbLive = ExoRemoteClient.probeLiveConnectionWithAutoHeal(ctx);
                assertEquals("ONLINE", usbLive.status);
                assertEquals("USB-Tunnel-PC", usbLive.desktopName);
            }
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
        }
    }

    @Test
    public void requestIdDeliveryClaimIsStrictlyIdempotentAcrossSyncPushAndPoll() {
        CommandCoordinator.resetDeliveredRequestIdsForTest();
        try {
            String reqId = "req-card1-dedup-001";
            assertFalse(CommandCoordinator.isDesktopRequestDelivered(reqId));
            // 1st arrival (e.g., sync HTTP direct response) claims delivery
            assertTrue(CommandCoordinator.tryClaimDesktopRequestDelivery(reqId));
            assertTrue(CommandCoordinator.isDesktopRequestDelivered(reqId));
            // 2nd arrival (e.g., /companion/reply push) must be rejected
            assertFalse(CommandCoordinator.tryClaimDesktopRequestDelivery(reqId));
            // 3rd arrival (e.g., /remote/replies polling) must also be rejected
            assertFalse(CommandCoordinator.tryClaimDesktopRequestDelivery(reqId));
        } finally {
            CommandCoordinator.resetDeliveredRequestIdsForTest();
        }
    }

    @Test
    public void pendingApprovalSummaryHidesContradictoryEmptyNoticeWhenApprovalActive() throws Exception {
        CommandCoordinator.RealtimeApprovalRequest liveReq = new CommandCoordinator.RealtimeApprovalRequest(
                "apr-live-777", "删除旧缓存目录", "需要你确认是否删除", "HIGH", "等待审批", "req-777", "sess-1", "");
        int merged = MainActivity.countMergedPendingApprovals(
                Collections.emptyList(), Collections.singletonList(liveReq));
        assertEquals(1, merged);

        String lineWithLive = MainActivity.formatPendingActionLine(merged, 0);
        assertTrue(lineWithLive.contains("1 项安全审批"));
        assertFalse("Must hide contradictory 'no pending approvals' copy",
                lineWithLive.contains("当前没有需要你审批或确认的卡点"));

        // Duplicate same approvalId in both state and live push must count as 1, not 2
        JSONObject stateApr = new JSONObject().put("approvalId", "apr-live-777").put("summary", "删除旧缓存目录");
        int deduped = MainActivity.countMergedPendingApprovals(
                Collections.singletonList(stateApr), Collections.singletonList(liveReq));
        assertEquals(1, deduped);

        // When truly 0 approvals and 0 questions, normal ready message appears
        String emptyLine = MainActivity.formatPendingActionLine(0, 0);
        assertTrue(emptyLine.contains("当前没有需要你审批或确认的卡点"));
    }

    @Test
    public void doctorSeam2AndSeam6UsePlainChineseWithoutRawPackageOrSeqJargon() {
        String imeDetail = ShellMindDoctor.formatHumanImeDetail(
                "com.google.android.inputmethod.latin/com.google.android.inputmethod.latin.LatinIME",
                true, "auto");
        assertTrue("Expected plain Chinese IME label, got: " + imeDetail,
                imeDetail.contains("默认输入法正常（系统键盘）"));
        assertFalse("Must not leak raw package name", imeDetail.contains("com.google.android.inputmethod"));
        assertFalse("Must not leak raw class name", imeDetail.contains("LatinIME"));

        String iflyDetail = ShellMindDoctor.formatHumanImeDetail(
                "com.iflytek.inputmethod/.FlyIME", true, "off");
        assertTrue(iflyDetail.contains("默认输入法正常（讯飞输入法）"));
        assertFalse(iflyDetail.contains("com.iflytek"));

        String exoDetail = ShellMindDoctor.humanizeExoBridgeDetail(
                "桌面端 dsh-exoskeleton 在线已连接 (seq=88)");
        assertEquals("已连上电脑工作台（实时同步中）", exoDetail);
        assertFalse(exoDetail.contains("dsh-exoskeleton"));
        assertFalse(exoDetail.contains("seq="));
    }

    private static Context createInMemoryPrefsContext() {
        final Map<String, Object> store = new ConcurrentHashMap<>();
        final SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getString".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof String ? (String) v : (String) args[1];
                    } else if ("getBoolean".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Boolean ? (Boolean) v : (Boolean) args[1];
                    } else if ("getInt".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Integer ? (Integer) v : (Integer) args[1];
                    } else if ("getLong".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Long ? (Long) v : (Long) args[1];
                    } else if ("getFloat".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Float ? (Float) v : (Float) args[1];
                    } else if ("getStringSet".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Set ? (Set<?>) v : (Set<?>) args[1];
                    } else if ("contains".equals(name)) {
                        return store.containsKey(args[0]);
                    } else if ("getAll".equals(name)) {
                        return new HashMap<>(store);
                    } else if ("edit".equals(name)) {
                        final Map<String, Object> pending = new HashMap<>();
                        final Set<String> removals = new HashSet<>();
                        final boolean[] clearAll = {false};
                        return Proxy.newProxyInstance(
                                SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class},
                                (edProxy, edMethod, edArgs) -> {
                                    String en = edMethod.getName();
                                    if (en.startsWith("put") && edArgs != null && edArgs.length == 2) {
                                        if (edArgs[1] == null) {
                                            removals.add((String) edArgs[0]);
                                            pending.remove(edArgs[0]);
                                        } else {
                                            pending.put((String) edArgs[0], edArgs[1]);
                                            removals.remove(edArgs[0]);
                                        }
                                        return edProxy;
                                    } else if ("remove".equals(en) && edArgs != null && edArgs.length == 1) {
                                        removals.add((String) edArgs[0]);
                                        pending.remove(edArgs[0]);
                                        return edProxy;
                                    } else if ("clear".equals(en)) {
                                        clearAll[0] = true;
                                        pending.clear();
                                        removals.clear();
                                        return edProxy;
                                    } else if ("apply".equals(en) || "commit".equals(en)) {
                                        if (clearAll[0]) store.clear();
                                        for (String k : removals) store.remove(k);
                                        store.putAll(pending);
                                        return "commit".equals(en) ? Boolean.TRUE : null;
                                    }
                                    return edProxy;
                                });
                    }
                    return null;
                });

        return new ContextWrapper(null) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                return sp;
            }
            @Override
            public Context getApplicationContext() {
                return this;
            }
            @Override
            public Object getSystemService(String name) {
                return null;
            }
        };
    }
}
