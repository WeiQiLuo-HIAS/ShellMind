package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.SocketFactory;

import static io.github.shellmind.ExoConnectionResilienceEngine.*;
import static org.junit.Assert.*;

/**
 * ShellMind 手机端连接韧性与极端工况全量回归测试 (ConnectionResilienceExtremeTest)：
 * 1. 配对验签级探活严拒假在线：Captive Portal 200 HTML / 302 重定向 / 通用明文 200 JSON / 同 IP 错电脑 / 401 keyId / 400 clock skew；
 * 2. 受控 Happy Eyeballs 并发竞速（死链 LAN 不卡 18 秒，领先窗口后立刻并发切远程并取消其余在途探测）；
 * 3. attemptGeneration 乱序防回跳 + 诚实三段状态（已配置 / 最近可达 / 已连到配对电脑）；
 * 4. 同 Wi-Fi 短周期 LAN 熔断（连续 2 次失败熔断 3 分钟，回前台保留活跃端点直走中转，切网或过期自动恢复）；
 * 5. ExoHostProfileStore 僵尸 lanUrls 截断上限、拒收 127.0.0.1:18956、成功置顶与失败淘汰；
 * 6. ExoE2eeStreamClient 绕过 TRANSPORT_VPN 选物理网卡 SocketFactory + 30 秒退避中途同端点切网毫秒级唤醒且单流 <= 1；
 * 7. 10 秒诊断提示计时器（仅在有网时计时）与 4 跳精准人话诊断；
 * 8. 群聊/单聊外层 502 / 200 非 JSON / 写后断链绝不切路重复 POST（对比未出站 ConnectException 允许切路成功）+
 *    断网丢回执 -> 切网按原 ID 续拉同图与修正仅落地一次（按 messageId / sha256 去重不丢附件）。
 */
public class ConnectionResilienceExtremeTest {

    private static final byte[] KEY_32 = makeKey32(0x21);
    private static final String KEY_B64 = Base64.getEncoder().encodeToString(KEY_32);
    private static final String KEY_ID = "a1b2c3d4";
    private static final String TOKEN = "tok-paired-resilience";

    private static byte[] makeKey32(int seed) {
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) b[i] = (byte) (seed + i);
        return b;
    }

    private static ExoHostProfileStore.HostProfile pairedHost(
            String hostId,
            List<String> lanUrls,
            List<String> remoteUrls
    ) {
        return new ExoHostProfileStore.HostProfile(
                hostId,
                "Lab-Workstation",
                "",
                lanUrls,
                remoteUrls,
                TOKEN,
                KEY_B64,
                KEY_ID,
                "codex",
                "Codex",
                ExoHostProfileStore.CHANNEL_OFFLINE,
                0L,
                remoteUrls.isEmpty() ? "" : remoteUrls.get(0)
        );
    }

    @After
    public void tearDown() {
        ExoConnectionResilienceEngine.global().getLanBreaker().resetAll();
        ExoConnectionResilienceEngine.global().clearForStealthOrUnpaired();
        ExoRemoteClient.clearActiveEngineChannelCache();
        ExoRemoteClient.clearUsbDirectCache();
        ExoHostProfileStore.resetLanUrlFailCountsForTest();
    }

    // ==================== 1. 真实本地回环：拒绝 Captive Portal / 通用 200 JSON / 同 IP 错电脑 / 401 / 400 clock skew ====================

    @Test
    public void pairedProbeRejectsCaptivePortalGenericJsonWrongHostAndAuthErrors() throws Exception {
        final AtomicReference<HttpFixtureMode> mode = new AtomicReference<>(HttpFixtureMode.CAPTIVE_HTML_200);
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            Thread srv = startFlexibleE2eeHttpServer(server, mode, null);
            String baseUrl = "http://127.0.0.1:" + port;
            ExoHostProfileStore.HostProfile host = pairedHost("pc-target-01", Collections.emptyList(), Collections.emptyList());
            CandidateEndpoint cand = new CandidateEndpoint(baseUrl, ExoHostProfileStore.CHANNEL_LAN, true, false);

            // 1a. 校园网 Captive Portal 200 HTML -> 必须硬拒并识别为 CAPTIVE_PORTAL
            mode.set(HttpFixtureMode.CAPTIVE_HTML_200);
            ProbeOutcome portalHtml = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse("Captive Portal 200 HTML MUST be rejected", portalHtml.verifiedOnline);
            assertEquals(ProbeFailureKind.CAPTIVE_PORTAL, portalHtml.failureKind);

            // 1b. 校园网 302 重定向门户 -> 必须硬拒且不跟随重定向
            mode.set(HttpFixtureMode.PORTAL_REDIRECT_302);
            ProbeOutcome portal302 = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse("302 portal redirect MUST be rejected", portal302.verifiedOnline);
            assertEquals(ProbeFailureKind.CAPTIVE_PORTAL, portal302.failureKind);

            // 1c. 通用明文 200 JSON (如 {"ok":true,"status":"ok"} 或无配对验签 /ping) -> 必须硬拒
            mode.set(HttpFixtureMode.GENERIC_PLAIN_JSON_200);
            ProbeOutcome genericJson = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse("Unverified plain 200 JSON MUST be rejected", genericJson.verifiedOnline);
            assertEquals(ProbeFailureKind.UNVERIFIED_PLAIN_RESPONSE, genericJson.failureKind);

            // 1d. 同 IP 另一台电脑（合法 E2EE 信封但 hostId 不同）-> 必须硬拒
            mode.set(HttpFixtureMode.E2EE_WRONG_HOST_ID);
            ProbeOutcome wrongHost = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse("Different computer hostId MUST be rejected", wrongHost.verifiedOnline);
            assertEquals(ProbeFailureKind.WRONG_HOST_IDENTITY, wrongHost.failureKind);

            // 1e. 401 keyId 不匹配 -> AUTH_KEY_MISMATCH
            mode.set(HttpFixtureMode.AUTH_401_KEY_MISMATCH);
            ProbeOutcome auth401 = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse(auth401.verifiedOnline);
            assertEquals(ProbeFailureKind.AUTH_KEY_MISMATCH, auth401.failureKind);

            // 1f. 400 clock skew -> CLOCK_SKEW
            mode.set(HttpFixtureMode.CLOCK_SKEW_400);
            ProbeOutcome skew400 = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertFalse(skew400.verifiedOnline);
            assertEquals(ProbeFailureKind.CLOCK_SKEW, skew400.failureKind);

            // 1g. 合法 E2EE 加密验签 + 正确 hostId & keyId -> 唯一放行
            mode.set(HttpFixtureMode.E2EE_VALID_TARGET_HOST);
            ProbeOutcome valid = ExoRemoteClient.executeVerifiedStatusProbeOnce(null, host, cand, TOKEN, new AtomicBoolean(false));
            assertTrue("Verified E2EE paired computer MUST succeed", valid.verifiedOnline);
            assertTrue(valid.encrypted);
            assertEquals("pc-target-01", valid.verifiedHostId);
            assertEquals(KEY_ID, valid.verifiedKeyId);
            assertEquals(ProbeFailureKind.NONE, valid.failureKind);

            server.close();
            srv.join(2000);
        }
    }

    // ==================== 2. 受控 Happy Eyeballs 并发竞速（死链 LAN 不卡 18 秒 + 取消在途探测） ====================

    @Test
    public void happyEyeballsFallsOverFromBlackholeLanToRemoteFastAndCancelsInFlight() throws Exception {
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        Coordinator coord = new Coordinator(
                new LanCircuitBreaker(2, 180_000L),
                new DisconnectNoticeTimer(10_000L),
                fakeClock::get,
                250L, // LAN 极短领先窗口 250ms
                5_000L
        );
        ExoHostProfileStore.HostProfile host = pairedHost(
                "pc-happy-1",
                Collections.singletonList("http://192.168.50.10:18956"),
                Collections.singletonList("http://203.0.113.20:18957")
        );

        AtomicBoolean lanWasCancelled = new AtomicBoolean(false);
        AtomicInteger lanStarts = new AtomicInteger(0);
        AtomicInteger remoteStarts = new AtomicInteger(0);

        long t0 = System.nanoTime();
        RaceResult res = coord.raceConnect(
                host, true, true, false, "", "wifi:meeting-ap-1",
                (h, cand, cancelled) -> {
                    if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                        lanStarts.incrementAndGet();
                        // 模拟校园网 AP 隔离黑洞（死等 6 秒）
                        for (int i = 0; i < 120; i++) {
                            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                                lanWasCancelled.set(true);
                                return ProbeOutcome.failed(cand, 0, true, ProbeFailureKind.CANCELLED, "cancelled", i * 50L);
                            }
                            try { Thread.sleep(50L); } catch (InterruptedException ie) {
                                lanWasCancelled.set(true);
                                return ProbeOutcome.failed(cand, 0, true, ProbeFailureKind.CANCELLED, "interrupted", i * 50L);
                            }
                        }
                        return ProbeOutcome.failed(cand, 0, true, ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED, "timeout", 6000L);
                    }
                    remoteStarts.incrementAndGet();
                    try { Thread.sleep(40L); } catch (InterruptedException ignored) {}
                    return ProbeOutcome.verified(cand, 200, true, h.hostId, h.keyId, new JSONObject(), 40L);
                });
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertTrue("Remote MUST win quickly when LAN is blackholed", res.connected);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, res.winner.candidate.channel);
        assertEquals(1, lanStarts.get());
        assertEquals(1, remoteStarts.get());
        assertTrue("Total failover latency MUST be far below 18s (actual=" + elapsedMs + "ms)", elapsedMs < 2_000L);
        Thread.sleep(100L);
        assertTrue("Losing blackholed LAN probe MUST be cancelled immediately", lanWasCancelled.get());

        // 反向对照：LAN 在领先窗口内快速通过 E2EE 验签 -> 直接胜出且绝不惊动远程
        Coordinator fastLanCoord = new Coordinator(
                new LanCircuitBreaker(2, 180_000L),
                new DisconnectNoticeTimer(10_000L),
                fakeClock::get,
                300L,
                5_000L
        );
        AtomicInteger remoteCallsOnFastLan = new AtomicInteger(0);
        RaceResult fastLanRes = fastLanCoord.raceConnect(
                host, true, true, false, "", "wifi:home-fast-ap",
                (h, cand, cancelled) -> {
                    if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                        return ProbeOutcome.verified(cand, 200, true, h.hostId, h.keyId, new JSONObject(), 15L);
                    }
                    remoteCallsOnFastLan.incrementAndGet();
                    return ProbeOutcome.verified(cand, 200, true, h.hostId, h.keyId, new JSONObject(), 80L);
                });
        assertTrue(fastLanRes.connected);
        assertEquals(ExoHostProfileStore.CHANNEL_LAN, fastLanRes.winner.candidate.channel);
        assertEquals("Fast verified LAN inside head-start window should not even trigger remote", 0, remoteCallsOnFastLan.get());
    }

    // ==================== 3. 乱序防回跳（过期 generation 不覆写新状态）+ 诚实三段状态 ====================

    @Test
    public void staleGenerationResultIsDroppedAndThreeStageHonestStateIsPreserved() {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        Coordinator coord = new Coordinator(
                new LanCircuitBreaker(), new DisconnectNoticeTimer(), clock::get, 250L, 5_000L);
        ExoHostProfileStore.HostProfile host = pairedHost(
                "pc-gen-01",
                Collections.singletonList("http://192.168.1.9:18956"),
                Collections.singletonList("http://203.0.113.9:18957")
        );

        // 阶段 1：已配置（未曾验签连上）
        coord.onHostSwitched(host);
        ConnectionTruthSnapshot s1 = coord.getTruthState();
        assertEquals(ConnectionStage.CONFIGURED, s1.stage);
        assertFalse(s1.isVerifiedPairedOnline());
        assertEquals(0L, s1.verifiedOnlineAtMs);
        assertEquals(0L, s1.lastRecentlyReachableAtMs);

        // 切网并发起 gen1，随后再次切网到 gen2 且 gen2 率先经远程中转验签在线
        long gen1 = coord.advanceGeneration();
        long gen2 = coord.advanceGeneration();
        CandidateEndpoint remoteCand = new CandidateEndpoint("http://203.0.113.9:18957", ExoHostProfileStore.CHANNEL_REMOTE, true, true);
        clock.addAndGet(500L);
        assertTrue(coord.commitProbeResult(gen2, host,
                ProbeOutcome.verified(remoteCand, 200, true, host.hostId, host.keyId, new JSONObject(), 45L),
                DiagnosticReport.none()));

        ConnectionTruthSnapshot s2 = coord.getTruthState();
        assertEquals(ConnectionStage.VERIFIED_PAIRED_ONLINE, s2.stage);
        assertTrue(s2.isVerifiedPairedOnline());
        assertEquals(gen2, s2.generation);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, s2.channel);
        assertTrue(s2.verifiedOnlineAtMs > 0L);

        // 过期 gen1 迟到回包（失败或旧 LAN 成功）必须一律被丢弃，绝不顶翻 gen2 的状态！
        CandidateEndpoint staleLanCand = new CandidateEndpoint("http://192.168.1.9:18956", ExoHostProfileStore.CHANNEL_LAN, true, false);
        boolean appliedStaleFail = coord.commitProbeResult(gen1, host,
                ProbeOutcome.failed(staleLanCand, 0, true, ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED, "late_timeout", 3000L),
                diagnoseFailure(true, true, true, false, Collections.emptyList()));
        assertFalse("Stale generation failure MUST be ignored", appliedStaleFail);
        boolean appliedStaleWin = coord.commitProbeResult(gen1, host,
                ProbeOutcome.verified(staleLanCand, 200, true, host.hostId, host.keyId, new JSONObject(), 2000L),
                DiagnosticReport.none());
        assertFalse("Stale generation late win MUST also be ignored", appliedStaleWin);

        assertEquals(ConnectionStage.VERIFIED_PAIRED_ONLINE, coord.getTruthState().stage);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, coord.getTruthState().channel);
        assertEquals("http://203.0.113.9:18957", coord.getTruthState().endpoint);

        // 阶段 3 -> 降回「最近可达」（非在线！绝不拿旧缓存假装在线）
        long gen3 = coord.advanceGeneration();
        clock.addAndGet(5_000L);
        assertTrue(coord.commitProbeResult(gen3, host, null,
                diagnoseFailure(true, false, true, false, Collections.emptyList())));
        ConnectionTruthSnapshot s3 = coord.getTruthState();
        assertEquals(ConnectionStage.RECENTLY_REACHABLE, s3.stage);
        assertFalse("RECENTLY_REACHABLE must NEVER claim verified online", s3.isVerifiedPairedOnline());
        assertEquals(0L, s3.verifiedOnlineAtMs);
        assertTrue("Must retain honest lastRecentlyReachableAtMs timestamp", s3.lastRecentlyReachableAtMs > 0L);
        assertEquals("Must retain last valid remote endpoint across transient drop",
                "http://203.0.113.9:18957", coord.getLastVerifiedEndpointForHost(host.hostId));

        // 同步校验 ConnectionStateEngine.Snapshot 同样反映诚实三段状态
        ConnectionStateEngine.Snapshot uiSnap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .desktopPaired(true)
                        .remoteEngineConfigured(true)
                        .desktopOnline(false)
                        .remoteEngineOnline(false)
                        .lastRecentlyReachableAtMs(s3.lastRecentlyReachableAtMs)
                        .verifiedOnlineAtMs(0L)
                        .build());
        assertEquals(ConnectionStage.RECENTLY_REACHABLE, uiSnap.connectionStage);
        assertFalse(uiSnap.isEngineConnected());
        assertEquals(0L, uiSnap.verifiedOnlineAtMs);
        assertEquals(s3.lastRecentlyReachableAtMs, uiSnap.lastRecentlyReachableAtMs);
    }

    // ==================== 4. 同 Wi-Fi 短周期 LAN 熔断 + 回前台直走中转 + 切网/超时自愈 ====================

    @Test
    public void lanCircuitBreakerOpensAfterTwoFailuresSkipsLanOnResumeAndResetsOnWifiChange() {
        AtomicLong clock = new AtomicLong(2_000_000L);
        LanCircuitBreaker breaker = new LanCircuitBreaker(2, 180_000L);
        Coordinator coord = new Coordinator(breaker, new DisconnectNoticeTimer(), clock::get, 60L, 2_000L);
        ExoHostProfileStore.HostProfile host = pairedHost(
                "pc-meeting-01",
                Collections.singletonList("http://10.12.34.56:18956"),
                Collections.singletonList("http://203.0.113.88:18957")
        );
        String campusWifi = "lan:1001|wlan0|10.12.34.99/24|bssid=aa:bb:cc:dd:ee:01";
        AtomicInteger lanProbes = new AtomicInteger(0);
        AtomicInteger remoteProbes = new AtomicInteger(0);

        EndpointProbeExecutor campusIsolatedProber = (h, cand, cancelled) -> {
            if (ExoHostProfileStore.CHANNEL_LAN.equals(cand.channel)) {
                lanProbes.incrementAndGet();
                return ProbeOutcome.failed(cand, 0, true, ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED, "ap_isolated", 15L);
            }
            remoteProbes.incrementAndGet();
            try { Thread.sleep(45L); } catch (InterruptedException ignored) {}
            return ProbeOutcome.verified(cand, 200, true, h.hostId, h.keyId, new JSONObject(), 45L);
        };

        // 第 1 次探活：LAN 失败 1 次，REMOTE 接管成功（尚未熔断）
        RaceResult r1 = coord.raceConnect(host, true, true, false, "", campusWifi, campusIsolatedProber);
        assertTrue(r1.connected);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, r1.winner.candidate.channel);
        assertFalse(r1.lanSkippedByCircuitBreaker);
        assertFalse(r1.lanCircuitTrippedNow);
        assertEquals(1, lanProbes.get());

        // 第 2 次探活（仍在校园会议室 Wi-Fi）：LAN 连续失败第 2 次 -> 触发 3 分钟熔断！
        clock.addAndGet(10_000L);
        RaceResult r2 = coord.raceConnect(host, true, true, false, "", campusWifi, campusIsolatedProber);
        assertTrue(r2.connected);
        assertTrue("Second consecutive LAN failure MUST trip circuit breaker", r2.lanCircuitTrippedNow);
        assertTrue(breaker.isOpen(campusWifi, clock.get()));
        assertEquals(2, lanProbes.get());

        // 模拟退后台 30 秒再切回前台（同一会议室 Wi-Fi）：必须 0ms 跳过死链 LAN，直走中转！
        clock.addAndGet(30_000L);
        RaceResult r3Resume = coord.raceConnect(host, true, true, false, "", campusWifi, campusIsolatedProber);
        assertTrue(r3Resume.connected);
        assertTrue("Foreground resume on tripped Wi-Fi MUST skip dead LAN", r3Resume.lanSkippedByCircuitBreaker);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, r3Resume.winner.candidate.channel);
        assertEquals("LAN must NOT be probed again during circuit-open window", 2, lanProbes.get());

        // 同步校验 ExoStreamHub 选路在 LAN 熔断态下同样直接跳过 LAN 选 REMOTE
        ExoStreamHub.StreamEndpointSelection streamSel = ExoStreamHub.selectBestStreamEndpoint(
                host, true, false, "", "http://10.12.34.56:18956", TOKEN, "dev-1", true);
        assertNotNull(streamSel);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, streamSel.channel);
        assertEquals("http://203.0.113.88:18957", streamSel.baseUrl);

        // 切换到新 Wi-Fi（如宿舍/回家）-> 熔断自动失效，恢复允许探测 LAN
        String homeWifi = "lan:2002|wlan0|192.168.1.44/24|bssid=11:22:33:44:55:66";
        coord.onNetworkChanged(homeWifi);
        assertFalse("New Wi-Fi must start with closed LAN circuit breaker", breaker.isOpen(homeWifi, clock.get()));

        // 超过 3 分钟后即使原 Wi-Fi 也自动恢复闭合
        LanCircuitBreaker expiryBreaker = new LanCircuitBreaker(2, 180_000L);
        expiryBreaker.recordLanFailure(campusWifi, 1000L, "timeout");
        expiryBreaker.recordLanFailure(campusWifi, 2000L, "timeout");
        assertTrue(expiryBreaker.isOpen(campusWifi, 100_000L));
        assertFalse("Circuit breaker must auto-close after 3 min window", expiryBreaker.isOpen(campusWifi, 182_001L));
    }

    // ==================== 5. ExoHostProfileStore 僵尸 lanUrls 截断淘汰 & 拒收 127.0.0.1:18956 ====================

    @Test
    public void hostProfileStoreCapsZombieLanUrlsRejectsLoopbackAndSupportsPromoteAndPrune() {
        List<String> dirtyLan = Arrays.asList(
                "http://127.0.0.1:18956",
                "http://localhost:18956",
                "http://0.0.0.0:18956",
                "http://192.168.1.10:18956",
                "http://192.168.1.10:18956/", // 重复
                "http://10.20.30.1:18956",
                "http://10.20.30.2:18956",
                "http://172.16.8.1:18956",
                "http://192.168.99.5:18956",
                "http://192.168.88.6:18956",
                "http://203.0.113.99:18956" // 公网地址不得混入 lanUrls
        );
        ExoHostProfileStore.HostProfile p = pairedHost("pc-clean-1", dirtyLan,
                Collections.singletonList("http://203.0.113.50:18957"));

        assertEquals("lanUrls must be capped to MAX_LAN_URLS", ExoHostProfileStore.MAX_LAN_URLS, p.lanUrls.size());
        for (String u : p.lanUrls) {
            assertFalse("127.0.0.1 must NEVER pollute lanUrls", u.contains("127.0.0.1"));
            assertFalse("localhost must NEVER pollute lanUrls", u.contains("localhost"));
            assertFalse("0.0.0.0 must NEVER pollute lanUrls", u.contains("0.0.0.0"));
            assertTrue("Only private LAN hosts allowed in lanUrls: " + u, ExoRemoteClient.isRfc1918PrivateLanHost(u));
        }
        assertEquals(Arrays.asList(
                "http://192.168.1.10:18956",
                "http://10.20.30.1:18956",
                "http://10.20.30.2:18956",
                "http://172.16.8.1:18956"
        ), p.lanUrls);

        // 新网段合并：最新上报优先排前，旧僵尸自然被挤出截断
        ExoHostProfileStore.HostProfile incoming = pairedHost("pc-clean-1",
                Arrays.asList("http://192.168.200.8:18956", "http://127.0.0.1:18956"),
                Collections.emptyList());
        ExoHostProfileStore.HostProfile merged = p.mergeWith(incoming);
        assertEquals(ExoHostProfileStore.MAX_LAN_URLS, merged.lanUrls.size());
        assertEquals("http://192.168.200.8:18956", merged.lanUrls.get(0));
        assertFalse("Oldest zombie IP should be evicted past cap", merged.lanUrls.contains("http://172.16.8.1:18956"));

        // 成功置顶与主动淘汰不可达旧 IP
        ExoHostProfileStore.HostProfile promoted = merged.withPromotedLanUrl("http://10.20.30.2:18956");
        assertEquals("http://10.20.30.2:18956", promoted.lanUrls.get(0));
        ExoHostProfileStore.HostProfile pruned = promoted.withPrunedLanUrls(
                Arrays.asList("http://192.168.1.10:18956", "http://10.20.30.1:18956"));
        assertEquals(2, pruned.lanUrls.size());
        assertFalse(pruned.lanUrls.contains("http://192.168.1.10:18956"));
        assertFalse(pruned.lanUrls.contains("http://10.20.30.1:18956"));
    }

    // ==================== 6. VPN 绕过选择 + 30 秒退避中途同端点切网立即唤醒且单流 <= 1（增补隐患 1） ====================

    @Test
    public void lanSocketSelectsNonVpnPhysicalNetworkAndSameEndpointNetworkChangeWakes30sBackoffImmediately() throws Exception {
        // 6a. 物理非 VPN 网络选择：有 VPN 和 Wi-Fi 同时存在时，局域网目标必须跳过 VPN 选物理 Wi-Fi
        SocketFactory vpnFactory = SocketFactory.getDefault();
        SocketFactory wifiFactory = new SocketFactory() {
            @Override public Socket createSocket() { return new Socket(); }
            @Override public Socket createSocket(String h, int p) { return new Socket(); }
            @Override public Socket createSocket(String h, int p, InetAddress lh, int lp) { return new Socket(); }
            @Override public Socket createSocket(InetAddress h, int p) { return new Socket(); }
            @Override public Socket createSocket(InetAddress a, int p, InetAddress la, int lp) { return new Socket(); }
        };
        List<ExoRemoteClient.PhysicalLanNetworkDesc> nets = Arrays.asList(
                new ExoRemoteClient.PhysicalLanNetworkDesc("tun0-vpn", true, true,
                        Collections.singletonList("192.168.31.1/24"), vpnFactory),
                new ExoRemoteClient.PhysicalLanNetworkDesc("wlan0-phys", false, true,
                        Collections.singletonList("192.168.31.42/24"), wifiFactory)
        );
        ExoRemoteClient.PhysicalLanNetworkDesc pickedLan =
                ExoRemoteClient.selectPhysicalLanNetworkDesc("192.168.31.88", nets);
        assertNotNull("LAN target must pick physical non-VPN network", pickedLan);
        assertEquals("wlan0-phys", pickedLan.id);
        assertSame(wifiFactory, pickedLan.socketFactory);

        // 公网目标不绑定物理局域网（交给默认路由/系统网络）
        assertNull("Public IP must NOT be forced onto LAN socket factory",
                ExoRemoteClient.selectPhysicalLanNetworkDesc("203.0.113.10", nets));

        // 6b. 增补隐患 1：同一公网端点经历 5 次失败进入 30s 退避睡眠，中途触发 notifyNetworkChanged() 必须在 <1.5s 内唤醒重连且活跃流始终 <= 1
        final AtomicInteger attempts = new AtomicInteger(0);
        final AtomicBoolean allowHandshake = new AtomicBoolean(false);
        final CountDownLatch reachedFifthFailure = new CountDownLatch(1);
        final CountDownLatch connectedAfterWake = new CountDownLatch(1);
        final AtomicBoolean customConnectorUsed = new AtomicBoolean(false);

        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket sock = ss.accept();
                        int n = attempts.incrementAndGet();
                        if (!allowHandshake.get()) {
                            // 返回 426 Upgrade Required -> 立刻触发最长 30_000ms 退避（RECONNECT_BACKOFF_MS[4]）
                            try (Socket s = sock) {
                                s.setSoTimeout(2000);
                                readHttpHeaders(new BufferedInputStream(s.getInputStream()));
                                s.getOutputStream().write(
                                        "HTTP/1.1 426 Upgrade Required\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
                                                .getBytes(StandardCharsets.US_ASCII));
                                s.getOutputStream().flush();
                            }
                            reachedFifthFailure.countDown();
                        } else {
                            // 切网唤醒后：完成真实 RFC6455 + HKDF-SHA256 握手并保持打开
                            Thread connHandler = new Thread(() -> {
                                try (Socket s = sock) {
                                    s.setSoTimeout(5000);
                                    BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                                    OutputStream out = s.getOutputStream();
                                    completeWsServerHandshake(in, out);
                                    Thread.sleep(600L);
                                } catch (Throwable ignored) {}
                            });
                            connHandler.setDaemon(true);
                            connHandler.start();
                        }
                    } catch (Throwable ignored) {
                        break;
                    }
                }
            }, "sm-test-30s-backoff-wake-srv");
            srv.setDaemon(true);
            srv.start();

            ExoE2eeStreamClient.Config cfg = ExoE2eeStreamClient.Config.builder()
                    .baseUrl("http://127.0.0.1:" + port)
                    .deviceId("shellmind-backoff-wake")
                    .keyId(KEY_ID)
                    .e2eeKeyB64(KEY_B64)
                    .bearerToken(TOKEN)
                    .autoReconnect(true)
                    .pingIntervalMs(60_000L)
                    .build();

            // 传 sleeper=null 使用真实 reconnectLock.wait 退避机制，并注入自定义 SocketConnector 验证绕过插槽生效
            ExoE2eeStreamClient client = new ExoE2eeStreamClient(
                    cfg,
                    new ExoE2eeStreamClient.StreamListener() {
                        @Override
                        public void onConnected(ExoE2eeStreamClient.HandshakeInfo info) {
                            connectedAfterWake.countDown();
                        }
                    },
                    null,
                    () -> true,
                    null,
                    null,
                    (h, p, timeoutMs) -> {
                        customConnectorUsed.set(true);
                        Socket s = new Socket();
                        s.setTcpNoDelay(true);
                        s.connect(new InetSocketAddress(h, p), timeoutMs);
                        return s;
                    }
            );

            client.start();
            try {
                assertTrue("Client must hit 426 and enter 30s backoff wait",
                        reachedFifthFailure.await(4, TimeUnit.SECONDS));
                // 留 150ms 确保循环线程已进入 reconnectLock.wait(30_000L)
                Thread.sleep(150L);
                assertFalse("Client should still be sleeping in 30s backoff before network switch",
                        client.isConnected());

                // 模拟 Wi-Fi -> 5G 切网（公网 URL 完全未变），唤醒 30s 退避！
                allowHandshake.set(true);
                long wakeStartNs = System.nanoTime();
                client.notifyNetworkChanged();

                assertTrue("Client MUST wake from 30s backoff immediately on notifyNetworkChanged",
                        connectedAfterWake.await(2, TimeUnit.SECONDS));
                long wakeLatencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - wakeStartNs);
                assertTrue("Wake & reconnect latency must be far below 30s (actual=" + wakeLatencyMs + "ms)",
                        wakeLatencyMs < 1_500L);
                assertTrue(customConnectorUsed.get());
                assertTrue("Peak concurrent active stream sockets MUST stay <= 1",
                        client.getPeakStreamSocketCount() <= 1);
                assertEquals(1, client.getActiveStreamSocketCount());
            } finally {
                client.close();
            }
        }
    }

    // ==================== 7. 10 秒诊断计时器（仅在有网时计时）与 4 跳精准人话诊断 ====================

    @Test
    public void tenSecondTimerOnlyCountsWithNetworkAndDiagnosesAllFourHopsInPlainChinese() {
        DisconnectNoticeTimer timer = new DisconnectNoticeTimer(10_000L);
        DiagnosticReport relayDown = diagnoseFailure(true, false, true, false,
                Collections.singletonList(ProbeOutcome.failed(
                        new CandidateEndpoint("http://203.0.113.10:18957", ExoHostProfileStore.CHANNEL_REMOTE, true, true),
                        0, true, ProbeFailureKind.REMOTE_UNREACHABLE, "timeout", 2000L)));

        // 无网 30 秒：不累计 10 秒连不上计时，直接给出第 1 跳“无可用网络”
        DiagnosticReport offline1 = timer.evaluate(true, false, false, 10_000L, relayDown);
        assertEquals(DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL, offline1.hop);
        assertTrue(offline1.detail.contains("无可用网络") || offline1.detail.contains("飞行模式"));
        DiagnosticReport offline2 = timer.evaluate(true, false, false, 40_000L, relayDown);
        assertEquals(DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL, offline2.hop);
        assertEquals(0L, timer.getElapsedWithNetworkMs(40_000L));

        // 恢复有网从 t=50_000ms 重新开始计时：5 秒时不触发超时提示，满 10 秒精确触发第 3 跳中转诊断
        DiagnosticReport at0 = timer.evaluate(true, true, false, 50_000L, relayDown);
        assertFalse(at0.hasIssue());
        DiagnosticReport at5s = timer.evaluate(true, true, false, 55_000L, relayDown);
        assertFalse(at5s.hasIssue());
        DiagnosticReport at10s = timer.evaluate(true, true, false, 60_000L, relayDown);
        assertTrue(at10s.hasIssue());
        assertEquals(DiagnosticHop.HOP_3_REMOTE_RELAY_UNREACHABLE, at10s.hop);
        assertTrue(at10s.detail.contains("远程") || at10s.detail.contains("中转"));

        // 连上后立即清零
        DiagnosticReport recovered = timer.evaluate(true, true, true, 61_000L, DiagnosticReport.none());
        assertFalse(recovered.hasIssue());
        assertEquals(0L, timer.getElapsedWithNetworkMs(61_000L));

        // 4 跳精准诊断全覆盖验证：
        // Hop 1: 校园网认证页
        DiagnosticReport hop1Portal = diagnoseFailure(true, true, true, false,
                Collections.singletonList(ProbeOutcome.failed(
                        new CandidateEndpoint("http://192.168.1.8:18956", ExoHostProfileStore.CHANNEL_LAN, true, false),
                        200, false, ProbeFailureKind.CAPTIVE_PORTAL, "portal", 50L)));
        assertEquals(DiagnosticHop.HOP_1_NO_NETWORK_OR_PORTAL, hop1Portal.hop);
        assertTrue(hop1Portal.detail.contains("认证"));

        // Hop 2: Wi-Fi 隔离局域网（自动切远程 / 无远程提示配置远程）
        DiagnosticReport hop2AutoRemote = diagnoseFailure(true, true, true, true,
                Collections.singletonList(ProbeOutcome.verified(
                        new CandidateEndpoint("http://203.0.113.10:18957", ExoHostProfileStore.CHANNEL_REMOTE, true, true),
                        200, true, "pc-1", KEY_ID, new JSONObject(), 40L)));
        assertEquals(DiagnosticHop.HOP_2_LAN_ISOLATED_OR_PORT_CLOSED, hop2AutoRemote.hop);
        assertTrue(hop2AutoRemote.autoSwitchedToRemote);
        assertTrue(hop2AutoRemote.detail.contains("远程"));

        DiagnosticReport hop2NoRemote = diagnoseFailure(true, true, false, false,
                Collections.singletonList(ProbeOutcome.failed(
                        new CandidateEndpoint("http://192.168.1.8:18956", ExoHostProfileStore.CHANNEL_LAN, true, false),
                        0, true, ProbeFailureKind.LAN_TIMEOUT_OR_REFUSED, "refused", 120L)));
        assertEquals(DiagnosticHop.HOP_2_LAN_ISOLATED_OR_PORT_CLOSED, hop2NoRemote.hop);
        assertTrue(hop2NoRemote.detail.contains("无法直连电脑") || hop2NoRemote.detail.contains("远程"));

        // Hop 4: keyId 失效（不暴露 401 等技术码）与 clock skew
        DiagnosticReport hop4Key = diagnoseFailure(true, true, true, false,
                Collections.singletonList(ProbeOutcome.failed(
                        new CandidateEndpoint("http://203.0.113.10:18957", ExoHostProfileStore.CHANNEL_REMOTE, true, true),
                        401, true, ProbeFailureKind.AUTH_KEY_MISMATCH, "keyId_mismatch", 30L)));
        assertEquals(DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW, hop4Key.hop);
        assertTrue(hop4Key.detail.contains("配对已失效") && hop4Key.detail.contains("重新扫码"));

        DiagnosticReport hop4Skew = diagnoseFailure(true, true, true, false,
                Collections.singletonList(ProbeOutcome.failed(
                        new CandidateEndpoint("http://203.0.113.10:18957", ExoHostProfileStore.CHANNEL_REMOTE, true, true),
                        400, true, ProbeFailureKind.CLOCK_SKEW, "clock_skew", 30L)));
        assertEquals(DiagnosticHop.HOP_4_AUTH_OR_CLOCK_SKEW, hop4Skew.hop);
        assertTrue(hop4Skew.detail.contains("时间不准") && hop4Skew.detail.contains("校准时间"));
    }

    // ==================== 8A. 增补隐患 2 对照测试：外层 502 / 200 非 JSON / 写后断链严禁切路重复 POST；未出站 ConnectException 允许切路 ====================

    @Test
    public void ambiguousPostOutcomeNeverRetriesSecondEndpointWhilePreConnectFailureFailsOverCleanly() throws Exception {
        ExoHostProfileStore.HostProfile host = pairedHost("pc-room-guard", Collections.emptyList(), Collections.emptyList());
        JSONObject roomSendBody = new JSONObject()
                .put("action", "send")
                .put("workspaceDir", "@all")
                .put("requestId", "req-room-idem-001")
                .put("text", "请帮我看下这张图");

        AtomicReference<HttpFixtureMode> primaryMode = new AtomicReference<>(HttpFixtureMode.GATEWAY_502);
        AtomicInteger primaryHits = new AtomicInteger(0);
        AtomicInteger secondaryHits = new AtomicInteger(0);

        try (ServerSocket primarySrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
             ServerSocket secondarySrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {

            Thread t1 = startFlexibleE2eeHttpServer(primarySrv, primaryMode, primaryHits);
            Thread t2 = startFlexibleE2eeHttpServer(secondarySrv,
                    new AtomicReference<>(HttpFixtureMode.E2EE_VALID_TARGET_HOST), secondaryHits);

            List<ExoRemoteClient.PairedE2eeCandidate> twoPaths = Arrays.asList(
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + primarySrv.getLocalPort(), ExoHostProfileStore.CHANNEL_REMOTE, 1500),
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + secondarySrv.getLocalPort(), ExoHostProfileStore.CHANNEL_LAN, 1500)
            );

            // (a1) 主路服务端已收到请求并落地，外层返回 HTTP 502 -> 必须 outcomeUnknown=true 且绝不向次路重复 POST！
            primaryMode.set(HttpFixtureMode.GATEWAY_502);
            ExoRemoteClient.EngineJsonResponse r502 = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    null, host, twoPaths, "wifi:test", "POST", ProjectRoomClient.PATH, roomSendBody, 3000, false);
            assertFalse(r502.ok);
            assertTrue("HTTP 502 on non-idempotent POST MUST mark outcomeUnknown=true", r502.outcomeUnknown);
            assertEquals(1, primaryHits.get());
            assertEquals("Secondary endpoint MUST NOT receive duplicate POST after 502", 0, secondaryHits.get());

            // (a2) 主路返回 HTTP 200 非 JSON (例如 HTML 代理页) -> 必须 outcomeUnknown=true 且绝不向次路重复 POST！
            primaryMode.set(HttpFixtureMode.CAPTIVE_HTML_200);
            ExoRemoteClient.EngineJsonResponse r200Html = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    null, host, twoPaths, "wifi:test", "POST", ProjectRoomClient.PATH, roomSendBody, 3000, false);
            assertFalse(r200Html.ok);
            assertTrue("HTTP 200 non-JSON on non-idempotent POST MUST mark outcomeUnknown=true", r200Html.outcomeUnknown);
            assertEquals(2, primaryHits.get());
            assertEquals("Secondary endpoint MUST NOT receive duplicate POST after 200 non-JSON", 0, secondaryHits.get());

            // (a3) 主路读完 POST 请求体后粗暴断链丢回执 -> 必须 outcomeUnknown=true 且绝不向次路重复 POST！
            primaryMode.set(HttpFixtureMode.DROP_AFTER_READ_REQUEST);
            ExoRemoteClient.EngineJsonResponse rDrop = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    null, host, twoPaths, "wifi:test", "POST", ProjectRoomClient.PATH, roomSendBody, 3000, false);
            assertFalse(rDrop.ok);
            assertTrue("Post-write disconnect MUST mark outcomeUnknown=true", rDrop.outcomeUnknown);
            assertEquals(3, primaryHits.get());
            assertEquals("Secondary endpoint MUST NOT receive duplicate POST after dropped receipt", 0, secondaryHits.get());

            // (b) 对照用例：首条路确实未出站（指向未监听端口触发 ConnectException）-> 允许自动换次路发送成功！
            int closedPort;
            try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                closedPort = tmp.getLocalPort();
            }
            List<ExoRemoteClient.PairedE2eeCandidate> deadThenLive = Arrays.asList(
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + closedPort, ExoHostProfileStore.CHANNEL_LAN, 800),
                    new ExoRemoteClient.PairedE2eeCandidate(
                            "http://127.0.0.1:" + secondarySrv.getLocalPort(), ExoHostProfileStore.CHANNEL_REMOTE, 1500)
            );
            ExoRemoteClient.EngineJsonResponse rFailover = ExoRemoteClient.requestEngineJsonOverPairedE2eeCandidates(
                    null, host, deadThenLive, "wifi:test", "POST", ProjectRoomClient.PATH, roomSendBody, 3000, false);
            assertTrue("Confirmed pre-connect failure (ConnectException) MUST fail over to second path and succeed",
                    rFailover.ok);
            assertEquals(1, secondaryHits.get());

            primarySrv.close();
            secondarySrv.close();
            t1.join(2000);
            t2.join(2000);
        }
    }

    // ==================== 8B. 断网丢回执 -> 切网按原 ID 续拉同图与修正仅落地一次（群聊 + 单聊） ====================

    @Test
    public void lostReceiptThenNetworkSwitchResumeDeduplicatesImageAndRevisionInRoomAndDirectChat() throws Exception {
        // ---- 1) 群聊（ProjectRoomClient.Feed）幂等续拉验证 ----
        ProjectRoomClient.Project room = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "@all").put("title", "全部活跃会话"));
        ProjectRoomClient.Feed feed = new ProjectRoomClient.Feed();

        JSONObject imgAtt1 = new JSONObject()
                .put("name", "board_photo.jpg")
                .put("kind", "image")
                .put("mimeType", "image/jpeg")
                .put("sizeBytes", 48200)
                .put("sha256", "deadbeef00112233445566778899aabb")
                .put("mediaToken", "tok-room-img-1");
        JSONObject imgAtt1Dup = new JSONObject()
                .put("name", "board_photo.jpg")
                .put("kind", "image")
                .put("mimeType", "image/jpeg")
                .put("sizeBytes", 48200)
                .put("sha256", "DEADBEEF00112233445566778899AABB") // 同哈希大小写变体
                .put("mediaToken", "tok-room-img-1");

        // 切网按原 requestId 续拉第 1 帧（回复初稿 + 图片，甚至回包里含重复附件）
        JSONObject page1Json = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", "@all")
                .put("participants", new JSONArray().put(new JSONObject().put("id", "a").put("name", "Codex").put("canSend", true)))
                .put("messages", new JSONArray().put(new JSONObject()
                        .put("id", "room-msg-101")
                        .put("requestId", "req-lost-receipt-77")
                        .put("from", "Codex")
                        .put("fromId", "a")
                        .put("text", "初版回复：白板要点已提取")
                        .put("attachments", new JSONArray().put(imgAtt1).put(imgAtt1Dup))))
                .put("nextCursor", "cur-1");
        assertTrue(feed.merge(new ProjectRoomClient.Page(room, page1Json), false));
        assertEquals(1, feed.messages.size());
        assertNotNull(feed.findByRequestId("req-lost-receipt-77"));
        assertEquals("Duplicate same-hash attachment in same message MUST collapse to 1",
                1, feed.messages.get("room-msg-101").attachments.size());

        // 随后切网再次按原 ID 续拉到同一消息的修正版（正文修订，且局部修正回包未重复携带旧附件）
        JSONObject page2Revision = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", "@all")
                .put("participants", new JSONArray().put(new JSONObject().put("id", "a").put("name", "Codex").put("canSend", true)))
                .put("messages", new JSONArray().put(new JSONObject()
                        .put("id", "room-msg-101")
                        .put("requestId", "req-lost-receipt-77")
                        .put("from", "Codex")
                        .put("fromId", "a")
                        .put("text", "修正版回复：白板 3 条结论与排期已校准")
                        .put("updatedAt", "2026-12-28T08:05:00Z")))
                .put("nextCursor", "cur-1");
        assertTrue(feed.merge(new ProjectRoomClient.Page(room, page2Revision), false));
        assertEquals("Revised message MUST update in place and land only once", 1, feed.messages.size());
        ProjectRoomClient.Message updatedRoomMsg = feed.messages.get("room-msg-101");
        assertEquals("修正版回复：白板 3 条结论与排期已校准", updatedRoomMsg.text);
        assertEquals("Existing attachment MUST NOT be lost on partial revision pull", 1, updatedRoomMsg.attachments.size());
        assertEquals("tok-room-img-1", updatedRoomMsg.attachments.get(0).mediaToken);

        // 旧游标重放初版页面（older=true）绝不能把修正版倒退覆盖，也不增加重复条目或重复图片
        feed.merge(new ProjectRoomClient.Page(room, page1Json), true);
        assertEquals(1, feed.messages.size());
        assertEquals("修正版回复：白板 3 条结论与排期已校准", feed.messages.get("room-msg-101").text);
        assertEquals(1, feed.messages.get("room-msg-101").attachments.size());

        List<HarnessV2Contracts.DualSpeedMessage> dualMsgs =
                feed.toDualSpeedMessages("@all", HarnessV2Contracts.SpaceKind.GLOBAL_ROOM);
        assertEquals(1, dualMsgs.size());
        assertEquals("DualSpeedMessage MUST carry the single deduplicated attachment",
                1, dualMsgs.get(0).attachments.size());

        // ---- 2) 单聊（RemoteConversationState + RemoteCodexChat）断网丢回执 -> 切网续拉同图与修正验证 ----
        RemoteCodexChat.Target target = new RemoteCodexChat.Target("codex", "sess-res-1", "C:/ws/app", "组会讨论");
        RemoteConversationState state = new RemoteConversationState();
        state.switchHost("codex");
        state.choose(target);

        RemoteCodexChat.Attachment localPhoto = new RemoteCodexChat.Attachment(
                "slide.jpg", "image", "image/jpeg", 90123L, "", "cafebabe11223344", "/local/remote_media/out_cafebabe.jpg");
        RemoteConversationState.OptimisticTurn opt = state.beginOptimisticAt(
                target, "req-direct-99", "帮我整理这页 PPT", Collections.singletonList(localPhoto), 0, "", true, 1000L);
        // 发送后断网丢回执 -> 乐观气泡进入 UNCERTAIN
        state.markOptimisticUncertain(target, opt.localId, "req-direct-99", "network_drop");

        // 切网到 4G/中转后按原 ID 拉回服务端历史（带同一 sha256 的云端 mediaToken + 助手回复）
        LinkedHashMap<String, RemoteCodexChat.Message> serverStore = new LinkedHashMap<>();
        RemoteCodexChat.Attachment serverPhoto = new RemoteCodexChat.Attachment(
                "slide.jpg", "image", "image/jpeg", 90123L, "mt-cloud-77", "cafebabe11223344", "");
        RemoteCodexChat.Message srvUser = new RemoteCodexChat.Message(
                "srv-u-1", "user", "user", "帮我整理这页 PPT", "Codex", "req-direct-99", "del-99",
                Collections.singletonList(serverPhoto));
        RemoteCodexChat.Message srvAsstV1 = new RemoteCodexChat.Message(
                "srv-a-1", "assistant", "final_answer", "初步结论：A 方案可行", "Codex", "", "",
                Collections.singletonList(serverPhoto));
        assertTrue(RemoteConversationState.mergeServerPage(serverStore, Arrays.asList(srvUser, srvAsstV1), false, false));

        // 切网后再次拉到助手回复的修正版（同 messageId，改写正文并补传同一 sha256 图）+ 重复拉取同一页
        RemoteCodexChat.Message srvAsstV2 = new RemoteCodexChat.Message(
                "srv-a-1", "assistant", "final_answer", "修正结论：A 方案需先补单测再合并", "Codex", "", "",
                Arrays.asList(serverPhoto, serverPhoto));
        assertTrue(RemoteConversationState.mergeServerPage(serverStore, Arrays.asList(srvUser, srvAsstV2), false, false));
        // 再次重复拉取同页应完全幂等（changed=false）
        assertFalse(RemoteConversationState.mergeServerPage(serverStore, Arrays.asList(srvUser, srvAsstV2), false, false));

        RemoteConversationState.MergedTimeline timeline = state.mergeTimelineAt(target, serverStore.values(), null, 5000L);
        assertEquals("Must render exactly 1 user turn + 1 revised assistant reply (zero duplicates)",
                2, timeline.items.size());

        RemoteCodexChat.Message renderedUser = timeline.items.get(0).message;
        assertEquals("srv-u-1", renderedUser.id);
        assertEquals("Same photo across optimistic local + server cloud MUST deduplicate to 1",
                1, renderedUser.attachments.size());
        assertEquals("/local/remote_media/out_cafebabe.jpg", renderedUser.attachments.get(0).localPath);
        assertEquals("mt-cloud-77", renderedUser.attachments.get(0).mediaToken);

        RemoteCodexChat.Message renderedAsst = timeline.items.get(1).message;
        assertEquals("srv-a-1", renderedAsst.id);
        assertEquals("修正结论：A 方案需先补单测再合并", renderedAsst.text);
        assertEquals("Duplicate image in assistant revision MUST collapse to 1", 1, renderedAsst.attachments.size());
    }

    // ==================== 9. 群聊/单聊不重开时跟随最新 active 档案 LAN 地址且切电脑零请求拒绝 ====================

    @Test
    public void existingRoomAndDirectClientsFollowUpdatedLanIpAndRejectSwitchedComputerWithZeroRequests() throws Exception {
        final AtomicInteger hitsA = new AtomicInteger(0);
        final AtomicInteger hitsB = new AtomicInteger(0);
        final AtomicInteger hitsC = new AtomicInteger(0);
        final AtomicReference<String> serverBRespHostId = new AtomicReference<>("pc-lan-roam");
        ExoRemoteClient.testCellularOnlyOverride = false;

        try (ServerSocket srvA = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
             ServerSocket srvB = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
             ServerSocket srvC = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {

            Thread tA = startRoomAndChatE2eeServer(srvA, hitsA, KEY_32, KEY_ID, new AtomicReference<>("pc-lan-roam"));
            Thread tB = startRoomAndChatE2eeServer(srvB, hitsB, KEY_32, KEY_ID, serverBRespHostId);
            byte[] keyC = makeKey32(0x61);
            String keyCB64 = Base64.getEncoder().encodeToString(keyC);
            String keyIdC = "deadbeef";
            Thread tC = startRoomAndChatE2eeServer(srvC, hitsC, keyC, keyIdC, new AtomicReference<>("pc-other-c"));

            String lanA = "http://shellmind-fixture.internal:" + srvA.getLocalPort();
            String lanB = "http://shellmind-fixture.internal:" + srvB.getLocalPort();
            String lanC = "http://shellmind-fixture.internal:" + srvC.getLocalPort();

            // 开群时电脑档案仅含局域网地址 A（无 remoteUrls / 无 usbUrl）
            ExoHostProfileStore.HostProfile hostOnLanA = new ExoHostProfileStore.HostProfile(
                    "pc-lan-roam", "Lab-PC", "",
                    Collections.singletonList(lanA),
                    Collections.emptyList(),
                    TOKEN, KEY_B64, KEY_ID, "codex");
            // 同一台配对电脑换 Wi-Fi/重连后仅 LAN 从 A 更新为 B（hostId / keyId / token / e2eeKey 完全不变）
            ExoHostProfileStore.HostProfile hostOnLanB = new ExoHostProfileStore.HostProfile(
                    "pc-lan-roam", "Lab-PC", "",
                    Collections.singletonList(lanB),
                    Collections.emptyList(),
                    TOKEN, KEY_B64, KEY_ID, "codex");
            // 另一台不同配对身份的电脑 C
            ExoHostProfileStore.HostProfile hostOtherC = new ExoHostProfileStore.HostProfile(
                    "pc-other-c", "Other-PC", "",
                    Collections.singletonList(lanC),
                    Collections.emptyList(),
                    "tok-other-c", keyCB64, keyIdC, "codex");

            assertTrue("Same computer with updated LAN IP must satisfy samePair", hostOnLanA.samePair(hostOnLanB));
            assertFalse("Different computer must NOT satisfy samePair", hostOnLanA.samePair(hostOtherC));

            // 模拟打开原群与原单聊面板时绑定的是旧快照 hostOnLanA，随后活跃档案动态更新为 hostOnLanB
            AtomicReference<ExoHostProfileStore.HostProfile> activeStoreRef = new AtomicReference<>(hostOnLanA);
            ProjectRoomClient roomClient = new ProjectRoomClient(null, hostOnLanA, activeStoreRef::get);
            RemoteCodexChat directClient = new RemoteCodexChat(null, hostOnLanA, activeStoreRef::get, null);

            // 档案已更新为新 LAN 地址 B，原群与原单聊弹窗不关闭重开，直接复用原对象发请求
            activeStoreRef.set(hostOnLanB);

            ProjectRoomClient.Project room = new ProjectRoomClient.Project(
                    new JSONObject().put("workspaceDir", "@all").put("title", "全部活跃会话"));
            ProjectRoomClient.Page histPage = roomClient.history(room, "");
            assertEquals(1, histPage.messages.size());
            assertEquals("m-lan-b", histPage.messages.get(0).id);

            ProjectRoomClient.Feed feed = new ProjectRoomClient.Feed();
            feed.merge(histPage, false);
            ProjectRoomClient.Draft draft = new ProjectRoomClient.Draft(
                    room, "在吗，已切到新局域网地址 B", "", Collections.singletonList("a"), feed);
            roomClient.send(draft);

            assertEquals("Existing ProjectRoomClient MUST NOT dial old LAN A after profile moved to B", 0, hitsA.get());
            assertEquals("Existing ProjectRoomClient MUST send both history & send to updated LAN B", 2, hitsB.get());
            assertEquals(0, hitsC.get());

            // 同理验证原 RemoteCodexChat 复用也不再拨旧地址 A，只拨新地址 B
            RemoteCodexChat.Target directTarget = new RemoteCodexChat.Target("codex", "sid-b", "C:/ws", "测试会话");
            RemoteCodexChat.Page directPage = directClient.history(directTarget, "", false);
            assertEquals(1, directPage.messages.size());
            assertEquals("Existing RemoteCodexChat MUST NOT dial old LAN A", 0, hitsA.get());
            assertEquals("Existing RemoteCodexChat MUST dial updated LAN B", 3, hitsB.get());

            // 校验回包身份 hostId 不一致时必须拦截拒绝
            serverBRespHostId.set("pc-impostor-999");
            try {
                roomClient.history(room, "");
                fail("Response with mismatched hostId MUST be rejected");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("身份"));
            }
            serverBRespHostId.set("pc-lan-roam");
            int hitsBBeforeSwitch = hitsB.get();

            // 用例 2：活跃档案切换到另一台配对电脑 C，原群与原单聊对象不重开直接请求 -> 必须立即拒绝且对 A/B/C 全部零网络发出！
            activeStoreRef.set(hostOtherC);
            try {
                roomClient.history(room, "");
                fail("Switched computer MUST be rejected by existing ProjectRoomClient on history");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("已切换"));
            }
            try {
                roomClient.send(draft);
                fail("Switched computer MUST be rejected by existing ProjectRoomClient on send");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("已切换"));
            }
            try {
                directClient.history(directTarget, "", false);
                fail("Switched computer MUST be rejected by existing RemoteCodexChat");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("已变化"));
            }

            assertEquals("Zero requests allowed to old LAN A after computer switch", 0, hitsA.get());
            assertEquals("Zero new requests allowed to LAN B after computer switch", hitsBBeforeSwitch, hitsB.get());
            assertEquals("Zero requests allowed to new computer C from old room/chat client", 0, hitsC.get());

            srvA.close();
            srvB.close();
            srvC.close();
            tA.join(2000);
            tB.join(2000);
            tC.join(2000);
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
        }
    }

    private Thread startRoomAndChatE2eeServer(
            ServerSocket server,
            AtomicInteger hitCounter,
            byte[] key32,
            String keyId,
            AtomicReference<String> hostIdRef
    ) {
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket sock = server.accept()) {
                    sock.setSoTimeout(3000);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    String headerBlock = readHttpHeaders(in);
                    if (headerBlock.isEmpty()) continue;
                    int contentLen = extractContentLength(headerBlock);
                    byte[] reqBodyBytes = new byte[Math.max(0, contentLen)];
                    int off = 0;
                    while (off < reqBodyBytes.length) {
                        int n = in.read(reqBodyBytes, off, reqBodyBytes.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                    hitCounter.incrementAndGet();

                    JSONObject reqEnv = new JSONObject(new String(reqBodyBytes, StandardCharsets.UTF_8));
                    String reqNonce = reqEnv.getString("nonce");
                    JSONObject innerReq = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                            key32, keyId, reqEnv, System.currentTimeMillis(), 300_000L);
                    String innerPath = innerReq.optString("path", "");
                    JSONObject reqPayload = innerReq.optJSONObject("body");
                    String action = reqPayload != null ? reqPayload.optString("action", "") : "";

                    JSONObject innerData = new JSONObject()
                            .put("ok", true)
                            .put("hostId", hostIdRef.get())
                            .put("keyId", keyId);
                    if (ProjectRoomClient.PATH.equals(innerPath)) {
                        innerData.put("workspaceDir", "@all");
                        if ("history".equals(action)) {
                            innerData.put("nextCursor", "")
                                    .put("participants", new JSONArray().put(
                                            new JSONObject().put("id", "a").put("name", "Codex").put("canSend", true).put("active", true)))
                                    .put("messages", new JSONArray().put(
                                            new JSONObject().put("id", "m-lan-b").put("from", "Codex").put("fromId", "a").put("text", "来自新地址 B")));
                        } else if ("send".equals(action)) {
                            innerData.put("messageId", "m-sent-on-b");
                        }
                    } else if (RemoteCodexChat.CHAT.equals(innerPath)) {
                        innerData.put("hostId", "codex")
                                .put("sessionId", "sid-b")
                                .put("workspaceDir", "C:/ws")
                                .put("receiptSupported", true)
                                .put("nextCursor", "")
                                .put("messages", new JSONArray().put(
                                        new JSONObject().put("id", "dm-lan-b").put("role", "assistant")
                                                .put("phase", "final_answer").put("text", "单聊新地址 B 回复")));
                    }
                    byte[] iv12 = ExoE2eeCrypto.generateRandomIv12();
                    JSONObject encResp = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                            key32, keyId, 200, innerData, iv12, System.currentTimeMillis(), reqNonce);
                    writeHttp(sock.getOutputStream(), 200, "application/json", encResp.toString(), "");
                } catch (Throwable ignored) {}
            }
        }, "sm-test-room-fresh-host");
        t.setDaemon(true);
        t.start();
        return t;
    }

    // ==================== 10. 合规守卫（零彩色 emoji、零商业域名硬编码、零触碰代理/防火墙） ====================

    @Test
    public void newResilienceEngineContainsZeroColorEmojiAndZeroCommercialHardcoding() throws Exception {
        File f = new File("src/main/java/io/github/shellmind/ExoConnectionResilienceEngine.java");
        if (!f.exists()) f = new File("app/src/main/java/io/github/shellmind/ExoConnectionResilienceEngine.java");
        String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertFalse("Must contain zero color emoji", MonoIcons.containsColorEmoji(src));
        for (String banned : Arrays.asList("com.android.chrome", "com.microsoft.emmx", "tailscale.com", "cloudflare.com", "netsh ", "iptables")) {
            assertFalse("Must not hardcode commercial domain or touch firewall/proxy: " + banned,
                    src.toLowerCase(Locale.ROOT).contains(banned));
        }
    }

    // ==================== 测试辅助本地回环 HTTP/WS 服务端 ====================

    private enum HttpFixtureMode {
        CAPTIVE_HTML_200,
        PORTAL_REDIRECT_302,
        GENERIC_PLAIN_JSON_200,
        E2EE_WRONG_HOST_ID,
        AUTH_401_KEY_MISMATCH,
        CLOCK_SKEW_400,
        E2EE_VALID_TARGET_HOST,
        GATEWAY_502,
        DROP_AFTER_READ_REQUEST
    }

    private Thread startFlexibleE2eeHttpServer(
            ServerSocket server,
            AtomicReference<HttpFixtureMode> modeRef,
            AtomicInteger hitCounter
    ) {
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket sock = server.accept()) {
                    sock.setSoTimeout(3000);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    String headerBlock = readHttpHeaders(in);
                    if (headerBlock.isEmpty()) continue;
                    int contentLen = extractContentLength(headerBlock);
                    byte[] reqBodyBytes = new byte[Math.max(0, contentLen)];
                    int off = 0;
                    while (off < reqBodyBytes.length) {
                        int n = in.read(reqBodyBytes, off, reqBodyBytes.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                    if (hitCounter != null) hitCounter.incrementAndGet();

                    HttpFixtureMode mode = modeRef.get();
                    if (mode == HttpFixtureMode.DROP_AFTER_READ_REQUEST) {
                        // 模拟服务端已收到完整 POST 但网络突然断链丢回执
                        continue;
                    }

                    OutputStream out = sock.getOutputStream();
                    if (mode == HttpFixtureMode.CAPTIVE_HTML_200) {
                        writeHttp(out, 200, "text/html; charset=utf-8",
                                "<!DOCTYPE html><html><head><title>Campus Portal</title></head><body>Please login</body></html>",
                                "");
                    } else if (mode == HttpFixtureMode.PORTAL_REDIRECT_302) {
                        writeHttp(out, 302, "text/html", "", "Location: http://portal.campus.local/login\r\n");
                    } else if (mode == HttpFixtureMode.GENERIC_PLAIN_JSON_200) {
                        writeHttp(out, 200, "application/json", "{\"ok\":true,\"status\":\"ok\",\"pong\":true}", "");
                    } else if (mode == HttpFixtureMode.AUTH_401_KEY_MISMATCH) {
                        writeHttp(out, 401, "application/json", "{\"ok\":false,\"error\":\"invalid_key_id\"}", "");
                    } else if (mode == HttpFixtureMode.CLOCK_SKEW_400) {
                        writeHttp(out, 400, "application/json", "{\"ok\":false,\"error\":\"clock_skew_exceeded\"}", "");
                    } else if (mode == HttpFixtureMode.GATEWAY_502) {
                        writeHttp(out, 502, "text/html", "<html><body>502 Bad Gateway</body></html>", "");
                    } else {
                        JSONObject reqEnv = new JSONObject(new String(reqBodyBytes, StandardCharsets.UTF_8));
                        String reqNonce = reqEnv.getString("nonce");
                        String respHostId = (mode == HttpFixtureMode.E2EE_WRONG_HOST_ID)
                                ? "pc-other-roommate" : "pc-target-01";
                        JSONObject innerData = new JSONObject()
                                .put("ok", true)
                                .put("hostId", respHostId)
                                .put("keyId", KEY_ID)
                                .put("hostName", "Lab-Workstation")
                                .put("workspaceDir", "@all");
                        byte[] iv12 = ExoE2eeCrypto.generateRandomIv12();
                        JSONObject encResp = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                KEY_32, KEY_ID, 200, innerData, iv12, System.currentTimeMillis(), reqNonce);
                        writeHttp(out, 200, "application/json", encResp.toString(), "");
                    }
                } catch (Throwable ignored) {}
            }
        }, "sm-test-flex-e2ee-http");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void completeWsServerHandshake(BufferedInputStream in, OutputStream out) throws Exception {
        String reqHeaders = readHttpHeaders(in);
        String wsKey = "";
        for (String line : reqHeaders.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && "sec-websocket-key".equalsIgnoreCase(line.substring(0, idx).trim())) {
                wsKey = line.substring(idx + 1).trim();
                break;
            }
        }
        String accept = ExoE2eeStreamClient.computeWebSocketAccept(wsKey);
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        ExoE2eeStreamClient.WsFrame helloFrame = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
        JSONObject hello = new JSONObject(new String(helloFrame.payload, StandardCharsets.UTF_8));
        String cNonce = hello.getString("clientNonceB64");
        String devId = hello.getString("deviceId");
        String sNonce = Base64.getEncoder().encodeToString(new byte[]{1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16});
        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(KEY_32, cNonce, sNonce);
        String tag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(keys.s2cKey, cNonce, sNonce, devId);
        JSONObject helloOk = new JSONObject()
                .put("type", "hello_ok")
                .put("v", 1)
                .put("serverNonceB64", sNonce)
                .put("sessionId", "sess-wake-01")
                .put("resumedCount", 0)
                .put("latestSeq", 0)
                .put("authTagB64", tag);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                helloOk.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static void writeHttp(OutputStream out, int code, String ct, String body, String extraHeaders) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " Fixture\r\n"
                + "Connection: close\r\n"
                + "Content-Type: " + ct + "\r\n"
                + (extraHeaders != null ? extraHeaders : "")
                + "Content-Length: " + bytes.length + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static String readHttpHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) return "";
            buf.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static int extractContentLength(String headerBlock) {
        for (String line : headerBlock.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && "content-length".equalsIgnoreCase(line.substring(0, idx).trim())) {
                try {
                    return Integer.parseInt(line.substring(idx + 1).trim());
                } catch (NumberFormatException ignored) {}
            }
        }
        return 0;
    }
}
