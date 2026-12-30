package io.github.shellmind;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import org.json.JSONObject;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;

import java.util.Base64;
import java.util.Collections;

import static org.junit.Assert.*;

/**
 * 远程 4G 断线切流与指定会话解耦隔离测试：
 * 1. 插过 USB 线留下 lastActiveEndpoint=127.0.0.1 后拔线切纯 4G，WS 选路必须丢弃失效 USB 地址自动切往公网 E2EE；
 * 2. 离开 Wi-Fi 后，旧局域网私网 lastActiveEndpoint 同样必须自动切往公网远程 E2EE；
 * 3. 用户显式锁定会话与默认发送严格隔离，切宿主时不串会话 ID。
 */
public class RemoteActivationAndStreamFailoverTest {

    @After
    public void tearDown() {
        ExoStreamHub.clearExplicitTargetSession();
    }

    @Test
    public void unplugged4GSkipsStaleUsbLoopbackLastActiveEndpointAndSwitchesToPublicRemote() {
        String keyB64 = Base64.getEncoder().encodeToString(new byte[32]);
        String keyId = "a1b2c3d4";
        ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                "exo-pc-01",
                "LAPTOP-TEST",
                "http://127.0.0.1:18956",
                Collections.singletonList("http://192.168.1.25:18956"),
                Collections.singletonList("http://203.0.113.10:18957"),
                "tok-valid-123456",
                keyB64,
                keyId,
                "antigravity",
                "Antigravity",
                ExoHostProfileStore.CHANNEL_USB,
                System.currentTimeMillis(),
                "http://203.0.113.10:18957"
        );

        // 拔掉数据线 + 关闭 Wi-Fi（纯 4G），但 lastActiveEndpoint 仍缓存着之前的 USB 127.0.0.1
        ExoStreamHub.StreamEndpointSelection selAfterUnplug = ExoStreamHub.selectBestStreamEndpoint(
                host,
                false, // wifiOrHotspotActive = false (纯 4G)
                false, // usbDetected = false (已拔线)
                "",
                "http://127.0.0.1:18956",
                "tok-valid-123456",
                "dev-phone-4g"
        );
        assertNotNull("Must fall back to remote E2EE endpoint when USB is unplugged on 4G", selAfterUnplug);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, selAfterUnplug.channel);
        assertEquals("http://203.0.113.10:18957", selAfterUnplug.baseUrl);

        // 离开 Wi-Fi 切纯 4G，lastActiveEndpoint 缓存着内网 192.168.1.25 -> 同样必须自动切往公网 E2EE
        ExoStreamHub.StreamEndpointSelection selAfterLeaveWifi = ExoStreamHub.selectBestStreamEndpoint(
                host,
                false,
                false,
                "",
                "http://192.168.1.25:18956",
                "tok-valid-123456",
                "dev-phone-4g"
        );
        assertNotNull(selAfterLeaveWifi);
        assertEquals(ExoHostProfileStore.CHANNEL_REMOTE, selAfterLeaveWifi.channel);
        assertEquals("http://203.0.113.10:18957", selAfterLeaveWifi.baseUrl);

        // 当真插着 USB 线（usbDetected=true）时，仍优先走 USB 有线直连
        ExoStreamHub.StreamEndpointSelection selPluggedUsb = ExoStreamHub.selectBestStreamEndpoint(
                host,
                false,
                true,
                "http://127.0.0.1:18956",
                "http://127.0.0.1:18956",
                "tok-valid-123456",
                "dev-phone-usb"
        );
        assertNotNull(selPluggedUsb);
        assertEquals(ExoHostProfileStore.CHANNEL_USB, selPluggedUsb.channel);
        assertEquals("http://127.0.0.1:18956", selPluggedUsb.baseUrl);
    }

    @Test
    public void explicitTargetSessionIsIsolatedFromDefaultSendsAndCrossHostSwitches() {
        assertEquals("", ExoStreamHub.getExplicitTargetSessionId("antigravity"));

        ExoStreamHub.setExplicitTargetSession("antigravity", "conv-paper-123", "论文修改", "C:\\ws\\paper");
        assertEquals("conv-paper-123", ExoStreamHub.getExplicitTargetSessionId("antigravity"));
        assertEquals("conv-paper-123", ExoStreamHub.getExplicitTargetSessionId("auto"));
        // 切到 DSH 时绝不把 Antigravity 的会话 UUID 串传过去
        assertEquals("", ExoStreamHub.getExplicitTargetSessionId("dsh"));
        assertEquals("C:\\ws\\paper", ExoStreamHub.getExplicitTargetWorkspaceDir());

        // 用户切回宿主本身（默认模式）时清空锁定，确保默认发送不粘连旧会话
        ExoStreamHub.clearExplicitTargetSession();
        assertEquals("", ExoStreamHub.getExplicitTargetSessionId("antigravity"));
        assertEquals("", ExoStreamHub.getExplicitTargetWorkspaceDir());
    }

    @Test
    public void selectedTargetAndDecisionKeepComputerHostAndProjectTogether() throws Exception {
        ExoStreamHub.setExplicitTargetSession("pc-a", "antigravity", "sid", "title", "C:/project");
        ExoStreamHub.ExplicitTarget t = ExoStreamHub.explicitTarget();
        assertTrue(t.matches("pc-a", "auto"));
        assertTrue(t.matches("pc-a", "antigravity"));
        assertFalse(t.matches("pc-b", "auto"));
        assertFalse(t.matches("pc-a", "dsh"));
        assertEquals("C:/project", t.workspaceDir);
        ExoStreamHub.clearExplicitTargetSession();
        assertNull(ExoStreamHub.explicitTarget());
        JSONObject frame = new JSONObject().put("question", new JSONObject()
                .put("questionId", "q").put("title", "confirm")
                .put("workspaceDir", "C:/project").put("artifactVersion", "v2"));
        ExoRemoteClient.EngineQuestion q = ExoStreamHub.parseDecisionSyncQuestions(frame)
                .get(0).withSourceHost("pc-a", "fixture");
        assertEquals("pc-a", q.sourceHostId);
        assertEquals("C:/project", q.workspaceDir);
        assertEquals("v2", q.artifactVersion);
    }

    @Test
    public void staleEndpointsOnAnotherComputerAreNotPreferred() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                "pc-a", "fixture", "http://127.0.0.1:8955", Collections.emptyList(),
                Collections.singletonList("https://current.example.org"), "token", key, "12345678", "auto");
        ExoStreamHub.StreamEndpointSelection first = ExoStreamHub.selectBestStreamEndpoint(host, false,
                false, "", "https://stale.example.org", "token", "phone");
        assertNotNull(first);
        assertEquals(host.primaryRemoteUrl(), first.baseUrl);
        ExoStreamHub.StreamEndpointSelection second = ExoStreamHub.selectBestStreamEndpoint(host, false,
                true, "http://127.0.0.1:9999", "", "token", "phone");
        assertEquals(host.usbUrl, second.baseUrl);
    }

    @Test
    public void receiptDoesNotTurnQueuedWakeIntoReadOrTreatAnotherHostAsSuccess() throws Exception {
        JSONObject frame = new JSONObject().put("hostId", "antigravity").put("sessionId", "sid")
                .put("deliveryStatus", "queued_for_hook_inject").put("deliveryId", "d-1")
                .put("wake", new JSONObject().put("state", "accepted").put("reason", "requested"));
        MobileDeliveryReceipt queued = new MobileDeliveryReceipt(frame, "antigravity", "sid");
        assertTrue(queued.queued);
        assertEquals("accepted", queued.wakeState);
        assertTrue(queued.displayText("完成").contains("等待原对话签收"));
        assertTrue(queued.displayText("").contains("d-1"));
        assertFalse(queued.displayText("完成").contains("完成"));
        frame.put("ackStatus", "acknowledged");
        assertTrue(new MobileDeliveryReceipt(frame, "antigravity", "sid").displayText("").contains("任务结果待核对"));
        assertFalse(new MobileDeliveryReceipt(frame, "dsh", "sid").validationError.isEmpty());
        assertFalse(new MobileDeliveryReceipt(frame, "antigravity", "wrong").validationError.isEmpty());
        frame.put("deliveryStatus", "created_continuation");
        assertFalse(new MobileDeliveryReceipt(frame, "antigravity", "sid").validationError.isEmpty());
        assertTrue(new MobileDeliveryReceipt(new JSONObject().put("deliveryStatus", "queued_timeline"),
                "auto", "").displayText("").contains("共享时间线"));
    }

    @Test
    public void usbReadOnlyChecksIdentityAndExplicitHttpFailureIsFinal() throws Exception {
        boolean oldDiscovery = ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery;
        ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
        ExoRemoteClient.clearUsbDirectCache();
        ServerSocket server = new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger httpStatus = new AtomicInteger(200);
        AtomicReference<String> response = new AtomicReference<>("{\"ok\":true,\"hostId\":\"pc-a\"}");
        AtomicReference<String> posted = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();
        Thread fixture = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket client = server.accept()) {
                    client.setSoTimeout(3000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            client.getInputStream(), StandardCharsets.US_ASCII));
                    String first = reader.readLine();
                    if (first == null) continue;
                    requests.incrementAndGet();
                    int length = 0;
                    String header;
                    while ((header = reader.readLine()) != null && !header.isEmpty()) {
                        String[] parts = header.split(": ", 2);
                        if ("Authorization".equalsIgnoreCase(parts[0])) auth.set(parts[1]);
                        if ("Content-Length".equalsIgnoreCase(parts[0])) length = Integer.parseInt(parts[1]);
                    }
                    if (first.startsWith("POST ")) {
                        char[] body = new char[length];
                        for (int off = 0; off < length;) {
                            int n = reader.read(body, off, length - off);
                            if (n < 0) throw new java.io.EOFException();
                            off += n;
                        }
                        posted.set(new String(body));
                    }
                    byte[] data = response.get().getBytes(StandardCharsets.UTF_8);
                    String extra = httpStatus.get() == 302 ? "Location: /api/exoskeleton/mobile/elsewhere\r\n" : "";
                    String headers = "HTTP/1.1 " + httpStatus.get() + " Fixture\r\nConnection: close\r\n"
                            + extra + "Content-Type: application/json\r\nContent-Length: " + data.length + "\r\n\r\n";
                    OutputStream stream = client.getOutputStream();
                    stream.write(headers.getBytes(StandardCharsets.US_ASCII));
                    stream.write(data);
                    stream.flush();
                } catch (java.io.IOException e) {
                    if (!server.isClosed()) throw new AssertionError(e);
                }
            }
        });
        fixture.setDaemon(true);
        fixture.start();
        try {
            String base = "http://127.0.0.1:" + server.getLocalPort();
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-a", "fixture", base, Collections.emptyList(), Collections.emptyList(),
                    "paired-token", "", "", "antigravity");
            assertTrue(ExoRemoteClient.checkPairedUsb(null, host).contains("电脑身份已核对"));
            assertEquals("Bearer paired-token", auth.get());
            response.set("{\"ok\":true,\"hostId\":\"pc-b\"}");
            assertTrue(ExoRemoteClient.checkPairedUsb(null, host).contains("不一致"));
            httpStatus.set(401);
            assertTrue(ExoRemoteClient.checkPairedUsb(null, host).contains("校验未通过"));
            httpStatus.set(302);
            String usbFailMsg = ExoRemoteClient.checkPairedUsb(null, host);
            assertTrue(usbFailMsg.contains("USB 暂未连上"));
            assertFalse("Must not leak raw CLI command to everyday users", usbFailMsg.contains("node bin/exo"));
            assertEquals(4, requests.get());
            httpStatus.set(404);
            response.set("{\"ok\":false,\"error\":\"session_not_found\"}");
            ExoRemoteClient.EngineChatResult result = ExoRemoteClient.sendEngineChat(null, host,
                    "antigravity", "sid", "C:/project", "message", "request-a");
            assertFalse(result.ok);
            assertEquals(404, result.status);
            assertEquals(5, requests.get());
            JSONObject body = new JSONObject(posted.get());
            assertEquals("request-a", body.getString("idempotencyKey"));
            assertEquals("existing", body.getString("mode"));
            assertEquals("C:/project", body.getString("workspaceDir"));
            assertEquals("sid", body.getString("sessionId"));
            assertTrue(body.getBoolean("autoActivateIdle"));
            httpStatus.set(401);
            assertEquals("", ExoRemoteClient.probeUsbDirectEndpoint(null, host));
            assertFalse(ExoRemoteClient.isUsbDirectDetected());
            httpStatus.set(200);
            response.set("{\"ok\":true,\"hostId\":\"pc-b\"}");
            assertEquals("", ExoRemoteClient.probeUsbDirectEndpoint(null, host));
        } finally {
            server.close();
            fixture.join(3000);
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = oldDiscovery;
        }
    }
}
