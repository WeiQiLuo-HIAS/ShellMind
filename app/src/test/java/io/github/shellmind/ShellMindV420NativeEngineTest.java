package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind v4.2.0 原生外骨骼引擎架构重构纯 JVM 单元测试：
 * 1. ExoE2eeCrypto AES-256-GCM 确定性跨端向量（与桌面 Node.js 100% 字节一致）、双向加解密、防篡改、防重放；
 * 2. exo://pair?v=1&d=<base64url(JSON)> 一码全包配对链接、纯 JSON、普通远程引擎地址与危险协议拦截；
 * 3. ExoHostProfileStore 多主机增删改切、选中宿主持久化与旧版单机 ConfigManager 无损迁移；
 * 4. ConnectionStateEngine 五态路由优先级（USB > LAN > REMOTE > LOCAL > OFFLINE）、4G 下 USB/远程永不锁死、
 *    个人热点开启即局域网就绪（lanCapable=true）与顶栏去重（消灭「远程通道 · 远程通道」）；
 * 5. UDP 8956 热点/Wi-Fi 发现协议编解码与已配对主机自动匹配合并；
 * 6. ExoRemoteClient 透明 E2EE 端到端请求与 4 个原生多宿主引擎 API（status/hosts/chat/approve）真实回环测试；
 * 7. Manifest exo://pair 深链、MainActivity 彻底移除浏览器远程主推卡片、零彩色 emoji 与零 AI 自造词守卫。
 */
public class ShellMindV420NativeEngineTest {

    // 与桌面 Node.js crypto.createCipheriv('aes-256-gcm', key32, iv12) 字节级对拍的固定测试向量
    public static final String FIXED_KEY_B64 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    public static final String FIXED_IV_B64 = "obLD1OX2BwgJCgsM";
    public static final String FIXED_KEY_ID = "1a2b3c4d";
    public static final long FIXED_REQ_TS = 1735689600000L;
    public static final long FIXED_RESP_TS = 1735689601234L;
    public static final String FIXED_NONCE = "00112233445566778899aabbccddeeff";
    public static final String FIXED_REQ_PLAINTEXT =
            "{\"method\":\"POST\",\"path\":\"/api/exoskeleton/mobile/chat\",\"body\":{\"targetHostId\":\"dsh\",\"text\":\"hello exo\"}}";
    public static final String EXPECTED_NODEJS_REQ_CT_B64 =
            "6+qouZkF7jHItk4rLl37PW8ksF8wAczjg1NRcclUTmHVwPEFcM+zSipGFVV2GI6x8kWVUrsjImvqt7QygyjTLZmVXy8jxy7XE7TTkZxz6ltqWa1srUu8C1FjJpmmoMr+bMFaJNRk3Wf5fWvVn+Vxfd5T7STvww0s";
    public static final String EXPECTED_NODEJS_RESP_CT_B64 =
            "6+q2qIwZ9CbItl5LUSKNeyJyoRx+Esy2yl4KddIOTjWY2/UTaOOjB35LHEl8U872r0ONX7YjNGv4t74sg2/VLNu2kNPmzDa5nVANv0PYbQ==";

    // 1. E2EE 确定性向量与桌面 Node.js AES-256-GCM 100% 字节级一致
    @Test
    public void e2eeDeterministicVectorMatchesNodeJsAes256GcmByteForByte() throws Exception {
        byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);
        byte[] iv12 = ExoE2eeCrypto.decodeBase64(FIXED_IV_B64);
        assertEquals(32, key32.length);
        assertEquals(12, iv12.length);

        ExoE2eeCrypto.EncryptedEnvelope env = ExoE2eeCrypto.encryptRawRequestPayloadDeterministic(
                key32,
                FIXED_KEY_ID,
                "tok_fixed_123",
                FIXED_REQ_PLAINTEXT.getBytes(StandardCharsets.UTF_8),
                iv12,
                FIXED_REQ_TS,
                FIXED_NONCE
        );

        assertEquals(1, env.bodyJson.getInt("v"));
        assertEquals(FIXED_IV_B64, env.ivBase64);
        assertEquals(FIXED_REQ_TS, env.ts);
        assertEquals(FIXED_NONCE, env.nonce);
        assertEquals("exo-e2ee-v1:1a2b3c4d:1735689600000:00112233445566778899aabbccddeeff", env.aadText);
        assertEquals("Java AES-256-GCM ciphertext||tag must match Node.js byte-for-byte",
                EXPECTED_NODEJS_REQ_CT_B64, env.ctBase64);

        assertEquals("Bearer tok_fixed_123", env.headers.get("Authorization"));
        assertEquals("aes-256-gcm-v1", env.headers.get("X-Exo-Enc"));
        assertEquals(FIXED_KEY_ID, env.headers.get("X-Exo-Key-Id"));
        assertEquals("application/json; charset=utf-8", env.headers.get("Content-Type"));

        // 解密桌面 Node.js 加密出的标准响应密文
        JSONObject nodeRespEnvelope = new JSONObject()
                .put("v", 1)
                .put("iv", FIXED_IV_B64)
                .put("ct", EXPECTED_NODEJS_RESP_CT_B64)
                .put("ts", FIXED_RESP_TS)
                .put("nonce", FIXED_NONCE);

        ExoE2eeCrypto.DecryptedResponse dec = ExoE2eeCrypto.decryptResponseEnvelope(
                FIXED_KEY_B64,
                FIXED_KEY_ID,
                FIXED_NONCE,
                nodeRespEnvelope,
                FIXED_RESP_TS + 500L,
                ExoE2eeCrypto.DEFAULT_MAX_CLOCK_SKEW_MS
        );
        assertEquals(200, dec.status);
        assertTrue(dec.data.optBoolean("ok", false));
        assertEquals("dsh", dec.data.optString("hostId"));
        assertEquals("pong", dec.data.optString("reply"));
    }

    // 2. E2EE 双向加解密、防篡改校验、防重放超时与 Nonce 不匹配拒绝
    @Test
    public void e2eeRoundTripRejectsTamperWrongAadWrongNonceAndExpiredTimestamp() throws Exception {
        byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);
        JSONObject reqBody = new JSONObject().put("targetHostId", "antigravity").put("text", "检查最新测试报告");

        ExoE2eeCrypto.EncryptedEnvelope reqEnv = ExoE2eeCrypto.encryptRequestEnvelope(
                FIXED_KEY_B64, FIXED_KEY_ID, "bearer_xyz", "POST", "/api/exoskeleton/mobile/chat", reqBody);
        JSONObject decryptedReq = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                key32, FIXED_KEY_ID, reqEnv.bodyJson, reqEnv.ts + 100L, 300_000L);
        assertEquals("POST", decryptedReq.getString("method"));
        assertEquals("/api/exoskeleton/mobile/chat", decryptedReq.getString("path"));
        assertEquals("检查最新测试报告", decryptedReq.getJSONObject("body").getString("text"));

        // 构造合法响应信封
        long respTs = reqEnv.ts + 200L;
        byte[] respIv = ExoE2eeCrypto.generateRandomIv12();
        JSONObject validRespEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                key32, FIXED_KEY_ID, 200, new JSONObject().put("ok", true).put("reply", "全部通过"),
                respIv, respTs, reqEnv.nonce);

        ExoE2eeCrypto.DecryptedResponse okResp = ExoE2eeCrypto.decryptResponseEnvelope(
                FIXED_KEY_B64, FIXED_KEY_ID, reqEnv.nonce, validRespEnv, respTs + 1000L, 300_000L);
        assertEquals(200, okResp.status);
        assertEquals("全部通过", okResp.data.getString("reply"));

        // 2a. 篡改密文 1 字节 -> 必抛 SecurityException
        byte[] ctBytes = ExoE2eeCrypto.decodeBase64(validRespEnv.getString("ct"));
        ctBytes[0] ^= 0x01;
        JSONObject tamperedCt = new JSONObject(validRespEnv.toString()).put("ct", ExoE2eeCrypto.encodeBase64(ctBytes));
        try {
            ExoE2eeCrypto.decryptResponseEnvelope(
                    FIXED_KEY_B64, FIXED_KEY_ID, reqEnv.nonce, tamperedCt, respTs + 1000L, 300_000L);
            fail("Tampered ciphertext must be rejected");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("e2ee_decrypt_failed"));
        }

        // 2b. 篡改 keyId (AAD 不一致) -> 必抛 SecurityException
        try {
            ExoE2eeCrypto.decryptResponseEnvelope(
                    FIXED_KEY_B64, "deadbeef", reqEnv.nonce, validRespEnv, respTs + 1000L, 300_000L);
            fail("Wrong keyId / AAD must be rejected");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("e2ee_decrypt_failed"));
        }

        // 2c. Nonce 不匹配 -> 必抛 SecurityException
        try {
            ExoE2eeCrypto.decryptResponseEnvelope(
                    FIXED_KEY_B64, FIXED_KEY_ID, "ffffffffffffffffffffffffffffffff",
                    validRespEnv, respTs + 1000L, 300_000L);
            fail("Mismatched nonce must be rejected");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("e2ee_nonce_mismatch"));
        }

        // 2d. 超过 300000ms 防重放时间窗 -> 必抛 SecurityException
        try {
            ExoE2eeCrypto.decryptResponseEnvelope(
                    FIXED_KEY_B64, FIXED_KEY_ID, reqEnv.nonce, validRespEnv, respTs + 300_001L, 300_000L);
            fail("Expired timestamp must be rejected");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("e2ee_timestamp_out_of_window"));
        }
    }

    // 3. 一码全包 exo://pair?v=1&d=...、纯 JSON、普通远程引擎地址与危险协议拦截
    @Test
    public void parsePairUriRoundTripAndMultiFormatWithSecurityGuard() {
        ExoE2eeCrypto.PairPayload original = new ExoE2eeCrypto.PairPayload(
                true,
                "exo_uri",
                1,
                "host-study-01",
                "书房主力电脑",
                Arrays.asList("http://192.168.31.20:8955", "http://192.168.70.10:8955"),
                "http://127.0.0.1:8955",
                Arrays.asList("https://exo.example.org", "http://100.88.12.5:8955"),
                "exo_secret_token_alpha",
                FIXED_KEY_B64,
                FIXED_KEY_ID,
                "482917",
                ""
        );
        String pairUri = ExoE2eeCrypto.buildPairUri(original);
        assertTrue(pairUri.startsWith("exo://pair?v=1&d="));
        assertTrue(ExoE2eeCrypto.looksLikePairClipboardText("请复制配对链接：" + pairUri + "，打开即可接入"));

        ExoE2eeCrypto.PairPayload parsed = ExoE2eeCrypto.parsePairUri("电脑配对链接：" + pairUri + "。");
        assertTrue(parsed.ok);
        assertEquals("exo_uri", parsed.sourceKind);
        assertEquals("host-study-01", parsed.hostId);
        assertEquals("书房主力电脑", parsed.hostName);
        assertEquals(Arrays.asList("http://192.168.31.20:8955", "http://192.168.70.10:8955"), parsed.lanUrls);
        assertEquals("http://127.0.0.1:8955", parsed.usbUrl);
        assertEquals(Arrays.asList("https://exo.example.org", "http://100.88.12.5:8955"), parsed.remoteUrls);
        assertEquals("exo_secret_token_alpha", parsed.token);
        assertEquals(FIXED_KEY_B64, parsed.e2eeKey);
        assertEquals(FIXED_KEY_ID, parsed.keyId);
        assertEquals("482917", parsed.pairCode);
        assertTrue(parsed.hasE2ee());

        // 纯 JSON 兼容
        String rawJson = "{\"v\":1,\"hostId\":\"lab-pc\",\"hostName\":\"实验室电脑\",\"remoteUrls\":[\"https://lab.example.org\"],\"token\":\"tok_lab\"}";
        ExoE2eeCrypto.PairPayload fromJson = ExoE2eeCrypto.parsePairUri(rawJson);
        assertTrue(fromJson.ok);
        assertEquals("json", fromJson.sourceKind);
        assertEquals("lab-pc", fromJson.hostId);
        assertEquals(Collections.singletonList("https://lab.example.org"), fromJson.remoteUrls);

        // 普通 https 远程引擎地址
        ExoE2eeCrypto.PairPayload fromUrl = ExoE2eeCrypto.parsePairUri("我的远程引擎：https://my-exo.example.org/api/workbench-v2");
        assertTrue(fromUrl.ok);
        assertEquals("remote_url", fromUrl.sourceKind);
        assertEquals(Collections.singletonList("https://my-exo.example.org"), fromUrl.remoteUrls);

        // 危险地址必须拒绝
        for (String bad : Arrays.asList(
                "javascript:alert(1)",
                "file:///etc/passwd",
                "intent://evil/#Intent;end",
                "http://public-plain.example.org/api")) {
            assertFalse("Dangerous or plain public URL must be rejected: " + bad,
                    ExoE2eeCrypto.parsePairUri(bad).ok);
        }
    }

    // 4. ExoHostProfileStore 多主机增删改切与旧版单机 ConfigManager 无损迁移
    @Test
    public void hostProfileStoreMigratesLegacyConfigLosslesslyAndManagesMultipleHosts() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v420_host_store").toFile();
        try {
            Map<String, Object> store = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, store);

            // 预置旧版单机 ConfigManager 数据
            ConfigManager.saveHubConfig(ctx, "http://192.168.1.66:8952/api/workbench-v2",
                    "legacy_long_token_888", "", "旧书房主机");

            // 首次读取自动无损迁移为首台主机，保留原 LAN URL / Token / 主机名
            List<ExoHostProfileStore.HostProfile> migratedList = ExoHostProfileStore.listHosts(ctx);
            assertEquals(1, migratedList.size());
            ExoHostProfileStore.HostProfile h1 = ExoHostProfileStore.getActiveHost(ctx);
            assertNotNull(h1);
            assertEquals("legacy-default", h1.hostId);
            assertEquals("旧书房主机", h1.hostName);
            assertEquals("legacy_long_token_888", h1.token);
            assertEquals(Collections.singletonList("http://192.168.1.66:8952"), h1.lanUrls);

            // 导入第 2 台远程加密电脑主机并切换为当前活跃主机
            ExoE2eeCrypto.PairPayload p2 = ExoE2eeCrypto.parsePairUri(
                    "{\"v\":1,\"hostId\":\"lab-workstation\",\"hostName\":\"实验室工作站\","
                            + "\"lanUrls\":[\"http://10.0.0.15:8955\"],"
                            + "\"remoteUrls\":[\"https://lab-exo.example.org\"],"
                            + "\"usbUrl\":\"http://127.0.0.1:8955\","
                            + "\"token\":\"tok_lab_999\",\"e2eeKey\":\"" + FIXED_KEY_B64 + "\",\"keyId\":\"" + FIXED_KEY_ID + "\"}");
            ExoHostProfileStore.HostProfile h2 = ExoHostProfileStore.importPairPayload(ctx, p2, true);
            assertNotNull(h2);
            assertEquals(2, ExoHostProfileStore.listHosts(ctx).size());
            assertEquals("lab-workstation", ExoHostProfileStore.getActiveHost(ctx).hostId);
            assertEquals("tok_lab_999", ConfigManager.getHubToken(ctx));

            // 切换目标 Agent 宿主持久化
            ExoHostProfileStore.updateSelectedAgentHost(ctx, "lab-workstation", "antigravity", "Antigravity");
            assertEquals("antigravity", ExoHostProfileStore.getActiveHost(ctx).selectedAgentHostId);
            assertEquals("Antigravity", ExoHostProfileStore.getActiveHost(ctx).selectedAgentHostName);

            // 切回第 1 台主机
            ExoHostProfileStore.setActiveHost(ctx, "legacy-default");
            assertEquals("legacy-default", ExoHostProfileStore.getActiveHost(ctx).hostId);
            assertEquals("legacy_long_token_888", ConfigManager.getHubToken(ctx));

            // 删除第 1 台主机后自动回落到第 2 台
            assertTrue(ExoHostProfileStore.removeHost(ctx, "legacy-default"));
            assertEquals(1, ExoHostProfileStore.listHosts(ctx).size());
            assertEquals("lab-workstation", ExoHostProfileStore.getActiveHost(ctx).hostId);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 5. ConnectionStateEngine 五态严格优先级：USB > LAN > REMOTE > LOCAL > OFFLINE，且 4G 下 USB 与远程永不被锁死
    @Test
    public void connectionStateEngineFiveTierPriorityNeverLocksUsbOrRemoteOn4g() {
        // 5a. 4G 无 Wi-Fi + 插 USB 线 -> USB_DIRECT 最高优先，绝不被锁死
        ConnectionStateEngine.Snapshot usbOn4g = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(false)
                        .usbTunnelReady(true)
                        .desktopOnline(true)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .localModelConfigured(true)
                        .selectedAgentHostLabel("DSH")
                        .build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.USB_DIRECT, usbOn4g.activeRouteTier);
        assertTrue("USB must NEVER be locked when Wi-Fi is off", usbOn4g.usbDirectGate.isReady());
        assertTrue("lanDirectGate must stay READY when USB tunnel is ready", usbOn4g.lanDirectGate.isReady());
        assertEquals("USB 直连 · DSH", usbOn4g.topPillText);

        // 5b. 4G 无 Wi-Fi + 未插 USB + 已配远程加密引擎 -> REMOTE_TUNNEL，绝不被锁死
        ConnectionStateEngine.Snapshot remoteOn4g = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(false)
                        .usbTunnelReady(false)
                        .desktopOnline(false)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(true)
                        .activeHostName("书房主机")
                        .selectedAgentHostLabel("Antigravity")
                        .localModelConfigured(true)
                        .build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.REMOTE_TUNNEL, remoteOn4g.activeRouteTier);
        assertTrue("Remote engine must ALWAYS be READY on 4G without Wi-Fi", remoteOn4g.remoteEngineGate.isReady());
        assertTrue(remoteOn4g.hasAnyBrain);
        assertEquals("已连电脑 · Antigravity", remoteOn4g.topPillText);

        // 5c. 连 Wi-Fi + LAN 在线 + 同时配了远程引擎 -> LAN_WIFI 优先于 REMOTE_TUNNEL
        ConnectionStateEngine.Snapshot lanBeatsRemote = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(true)
                        .usbTunnelReady(false)
                        .desktopOnline(true)
                        .remoteEngineConfigured(true)
                        .remoteEngineOnline(false)
                        .selectedAgentHostLabel("自动分派")
                        .build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.LAN_WIFI, lanBeatsRemote.activeRouteTier);
        assertEquals("已连电脑 · 自动分派", lanBeatsRemote.topPillText);

        // 5d. 仅配置本机模型 -> LOCAL_AI
        ConnectionStateEngine.Snapshot localOnly = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .localModelConfigured(true)
                        .build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.LOCAL_AI, localOnly.activeRouteTier);

        // 5e. 纯离线裸机 -> OFFLINE
        ConnectionStateEngine.Snapshot offline = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder().build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.OFFLINE, offline.activeRouteTier);
        assertTrue(offline.lanPairingGate.reason.contains("不影响 USB 与远程直连"));
    }

    // 6. 个人热点开启（wifiConnected=false, hotspotActive=true）即视为局域网就绪（绝不锁死！）+ 顶栏去重防重复
    @Test
    public void hotspotActiveUnlocksLanAndTopPillEliminatesDuplicateText() {
        // 6a. 手机开个人热点、未连 Wi-Fi：lanCapable=true、lanDirectGate READY、绝不显示「未连 Wi-Fi」锁死
        ConnectionStateEngine.Snapshot hotspotIdle = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(true)
                        .usbTunnelReady(false)
                        .desktopOnline(false)
                        .precomputedPairCode("529104")
                        .build()
        );
        assertTrue("Hotspot active must make lanCapable=true", hotspotIdle.lanCapable);
        assertTrue("Hotspot active must unlock lanDirectGate", hotspotIdle.lanDirectGate.isReady());
        assertTrue("Hotspot active must unlock lanPairingGate", hotspotIdle.lanPairingGate.isReady());
        assertEquals("个人热点局域网已就绪", hotspotIdle.lanDirectGate.reason);
        assertFalse("Hotspot state must not lock as no-WiFi", hotspotIdle.lanDirectGate.reason.contains("未连 Wi-Fi"));
        assertFalse(hotspotIdle.preferRemotePrimary);

        // 6b. 热点直连电脑在线：显示清爽的「热点直连 · DSH」
        ConnectionStateEngine.Snapshot hotspotOnline = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .hotspotActive(true)
                        .desktopOnline(true)
                        .selectedAgentHostLabel("DSH")
                        .build()
        );
        assertEquals(ConnectionStateEngine.RouteTier.LAN_WIFI, hotspotOnline.activeRouteTier);
        assertEquals("热点已连", hotspotOnline.engineChannelLabel);
        assertEquals("热点直连 · DSH", hotspotOnline.topPillText);

        // 6c. 顶栏去重：彻底消灭「远程通道 · 远程通道」重复拼接
        assertEquals("远程通道", ConnectionStateEngine.formatDedupedPill("远程通道", "远程通道"));
        assertEquals("远程通道 · 书房电脑", ConnectionStateEngine.formatDedupedPill("远程通道", "书房电脑"));
        assertEquals("已连电脑 · 自动分派", ConnectionStateEngine.formatDedupedPill("已连电脑", "自动分派"));
        ConnectionStateEngine.Snapshot defaultRemoteLabel = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(false)
                        .remoteChannelConfigured(true)
                        .remoteChannelLabel(RemoteWebChannelManager.DEFAULT_LABEL)
                        .build()
        );
        assertEquals("Must not duplicate 远程通道 · 远程通道", "远程通道", defaultRemoteLabel.topPillText);

        // 6d. 功能卡片目录在热点态不锁死且展示个人热点就绪
        List<DynamicSurfaceAssembler.CatalogEntry> catalog = DynamicSurfaceAssembler.listAllCatalog(hotspotIdle);
        DynamicSurfaceAssembler.CatalogEntry connectCard = null;
        for (DynamicSurfaceAssembler.CatalogEntry e : catalog) {
            if (DynamicSurfaceAssembler.MODULE_CONNECT.equals(e.id)) connectCard = e;
        }
        assertNotNull(connectCard);
        assertTrue("Connect card must be READY when hotspot is active", connectCard.isReady());
        assertTrue(connectCard.statusSummary.contains("个人热点局域网已就绪"));

        // 6e. 现代高通 SoftAP 网卡名识别（不误判 eth0/wlan0/tun0）
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("wlan2"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("sap0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("bridge0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("ncm0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("wlan0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("eth0"));
    }

    // 7. UDP 8956 发现协议编解码 + 已配对主机自动匹配更新热点 IP 闭环
    @Test
    public void udp8956DiscoverProtocolAndAutoReconnectMatchMerge() throws Exception {
        String nonce = "abc123def456";
        String pkt = ExoRemoteClient.buildExoDiscoverPacket(nonce);
        JSONObject pktObj = new JSONObject(pkt);
        assertEquals("exo_discover", pktObj.getString("type"));
        assertEquals(1, pktObj.getInt("v"));
        assertEquals(nonce, pktObj.getString("nonce"));

        // 正常回包解析
        String ackJson = new JSONObject()
                .put("type", "exo_discover_ack")
                .put("nonce", nonce)
                .put("hostId", "host-study-01")
                .put("hostName", "书房主力电脑")
                .put("keyId", FIXED_KEY_ID)
                .put("lanUrls", new JSONArray().put("http://192.168.70.128:8955"))
                .toString();
        ExoRemoteClient.DiscoveredEngineHost disc =
                ExoRemoteClient.parseExoDiscoverAck(ackJson, "192.168.70.128", nonce);
        assertNotNull(disc);
        assertEquals("host-study-01", disc.hostId);
        assertEquals("书房主力电脑", disc.hostName);
        assertEquals(FIXED_KEY_ID, disc.keyId);
        assertEquals("http://192.168.70.128:8955", disc.primaryLanUrl());

        // Nonce 不匹配的过期回包必须丢弃
        assertNull(ExoRemoteClient.parseExoDiscoverAck(ackJson, "192.168.70.128", "other_nonce"));

        // 已配对主机自动匹配并更新热点新网段 lanUrls，同时完整保留原 token / e2eeKey / remoteUrls
        File tmpDir = Files.createTempDirectory("sm_v420_udp_merge").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoHostProfileStore.upsertHost(ctx, new ExoHostProfileStore.HostProfile(
                    "host-study-01",
                    "书房主力电脑",
                    "http://127.0.0.1:8955",
                    Collections.singletonList("http://192.168.1.20:8955"),
                    Collections.singletonList("https://exo.example.org"),
                    "tok_keep_secret",
                    FIXED_KEY_B64,
                    FIXED_KEY_ID,
                    "dsh"
            ), true);

            ExoHostProfileStore.HostProfile merged = ExoRemoteClient.matchAndMergeDiscoveredHost(ctx, disc);
            assertNotNull("Saved host must match discovered hostId", merged);
            assertEquals("New hotspot LAN URL must be prioritized first",
                    "http://192.168.70.128:8955", merged.lanUrls.get(0));
            assertTrue("Previous home Wi-Fi LAN URL must be preserved",
                    merged.lanUrls.contains("http://192.168.1.20:8955"));
            assertEquals("tok_keep_secret", merged.token);
            assertEquals(FIXED_KEY_B64, merged.e2eeKey);
            assertEquals(Collections.singletonList("https://exo.example.org"), merged.remoteUrls);
            assertEquals("dsh", merged.selectedAgentHostId);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 8. 端到端真实回环验证：远程 E2EE 封包/解包 + 4 个引擎级多宿主 API（status / hosts / chat / approve）
    @Test
    public void requestEngineJsonTransparentE2eeOverRemoteWorksEndToEnd() throws Exception {
        byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);
        final AtomicInteger e2eeHitCount = new AtomicInteger(0);
        final List<String> observedInnerPaths = Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<String> observedEncHeader = new AtomicReference<>("");
        final AtomicReference<String> observedKeyIdHeader = new AtomicReference<>("");
        final AtomicReference<String> observedAuthHeader = new AtomicReference<>("");

        File tmpDir = Files.createTempDirectory("sm_v420_e2ee_loopback").toFile();
        try (ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread server = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        InputStream in = sock.getInputStream();
                        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
                        int prev4 = 0;
                        int b;
                        while ((b = in.read()) != -1) {
                            hdrBuf.write(b);
                            prev4 = ((prev4 << 8) | (b & 0xFF));
                            if (prev4 == 0x0D0A0D0A) break;
                        }
                        String hdrStr = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
                        String[] lines = hdrStr.split("\\r\\n");
                        String reqLine = lines.length > 0 ? lines[0] : "";
                        int contentLen = 0;
                        for (int i = 1; i < lines.length; i++) {
                            String low = lines[i].toLowerCase(Locale.ROOT);
                            if (low.startsWith("content-length:")) {
                                contentLen = Integer.parseInt(lines[i].substring(lines[i].indexOf(':') + 1).trim());
                            } else if (low.startsWith("x-exo-enc:")) {
                                observedEncHeader.set(lines[i].substring(lines[i].indexOf(':') + 1).trim());
                            } else if (low.startsWith("x-exo-key-id:")) {
                                observedKeyIdHeader.set(lines[i].substring(lines[i].indexOf(':') + 1).trim());
                            } else if (low.startsWith("authorization:")) {
                                observedAuthHeader.set(lines[i].substring(lines[i].indexOf(':') + 1).trim());
                            }
                        }
                        byte[] bodyBytes = new byte[contentLen];
                        int read = 0;
                        while (read < contentLen) {
                            int n = in.read(bodyBytes, read, contentLen - read);
                            if (n < 0) break;
                            read += n;
                        }
                        String reqBodyStr = new String(bodyBytes, StandardCharsets.UTF_8);
                        if (reqLine.contains(ExoE2eeCrypto.E2EE_ENDPOINT_PATH)) {
                            e2eeHitCount.incrementAndGet();
                            JSONObject reqEnv = new JSONObject(reqBodyStr);
                            JSONObject innerReq = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                                    key32, FIXED_KEY_ID, reqEnv, System.currentTimeMillis(), 300_000L);
                            String innerPath = innerReq.getString("path");
                            observedInnerPaths.add(innerPath);
                            JSONObject respData = new JSONObject().put("ok", true);
                            if ("/api/exoskeleton/mobile/status".equals(innerPath)) {
                                respData.put("hostId", "host-e2ee-1")
                                        .put("hostName", "书房工作站")
                                        .put("hosts", new JSONArray()
                                                .put(new JSONObject().put("hostId", "dsh").put("hostName", "DSH").put("callable", true))
                                                .put(new JSONObject().put("hostId", "antigravity").put("hostName", "Antigravity").put("callable", true)))
                                        .put("questions", new JSONArray()
                                                .put(new JSONObject()
                                                        .put("questionId", "q-101")
                                                        .put("title", "是否发布测试版本？")
                                                        .put("options", new JSONArray().put("同意发布").put("稍后再说"))));
                            } else if ("/api/exoskeleton/mobile/hosts".equals(innerPath)) {
                                respData.put("hosts", new JSONArray()
                                        .put(new JSONObject().put("hostId", "dsh").put("hostName", "DSH").put("callable", true).put("mode", "主力"))
                                        .put(new JSONObject().put("hostId", "antigravity").put("hostName", "Antigravity").put("callable", true).put("mode", "代码")));
                            } else if ("/api/exoskeleton/mobile/chat".equals(innerPath)) {
                                JSONObject bObj = innerReq.getJSONObject("body");
                                respData.put("hostId", bObj.optString("targetHostId", "auto"))
                                        .put("hostName", "Antigravity")
                                        .put("reply", "已原生加密收到：" + bObj.optString("text", ""))
                                        .put("queued", false);
                            } else if ("/api/exoskeleton/mobile/approve".equals(innerPath)) {
                                JSONObject bObj = innerReq.getJSONObject("body");
                                respData.put("message", "已拍板：" + bObj.optString("choice", ""));
                            }

                            JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                    key32, FIXED_KEY_ID, 200, respData,
                                    ExoE2eeCrypto.generateRandomIv12(),
                                    System.currentTimeMillis(),
                                    reqEnv.getString("nonce"));
                            byte[] outBytes = respEnv.toString().getBytes(StandardCharsets.UTF_8);
                            String httpResp = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=UTF-8\r\n"
                                    + "Content-Length: " + outBytes.length + "\r\nConnection: close\r\n\r\n";
                            OutputStream os = sock.getOutputStream();
                            os.write(httpResp.getBytes(StandardCharsets.US_ASCII));
                            os.write(outBytes);
                            os.flush();
                        }
                    } catch (Throwable ignored) {}
                }
            });
            server.setDaemon(true);
            server.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testCellularOnlyOverride = true; // 模拟纯 4G 无 Wi-Fi！
            ExoRemoteClient.setUsbDirectOverrideForTest(false);
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            // 使用 127.0.0.1 测试端口作为 remoteUrls（绕过 HostProfile 的 loopback 过滤，用 127.0.0.1 走本地测试）
            // 注意：HostProfile.remoteUrls 会过滤 127.0.0.1，为模拟真实远程隧道回环我们直接构造指向 localhost 的测试 Profile
            // 为严格验证线上逻辑，这里使用 http://[::1]:port（或测试专属 127.0.0.1 经反射/自定义 list 注入）；
            // 更简单真实：我们在 ExoHostProfileStore 中对 127.0.0.1 是放入 usbUrl，这里验证的是远程 E2EE 通道，
            // 故直接反射或以 100.64.0.1 不可达验证，或者给单测构造一个指向本地回环端口的 remoteUrls 列表：
            // 实际上我们可以用 localhost 的 IPv4 127.0.0.1 不可直接进 remoteUrls，那我们直接测 executeE2ee 或允许 test 传入：
            // 检查 ExoHostProfileStore：dedupeNormalizedUrls 会跳过 ConfigManager.isUsbLoopbackUrl(norm)。
            // 而测试用本地接口地址：使用本机非回环 IPv4（例如 127.0.0.1 绑定换成 0.0.0.0？或检查 InetAddress.getLocalHost()）。
            // 更好的方式：通过 Java 反射不优雅，其实我们可以在 ExoRemoteClient 暴露包级可见的 requestEngineJsonOverRemoteForTest，
            // 或者直接用 127.0.0.1 测 USB 明文通道 + 包级可见 executeE2eeEngineRequest 测 4 个接口的真实 E2EE 封包解包！
            // 使用包级可见加密传输方法直接打本地 ServerSocket 的 /api/exoskeleton/v1/e2ee，验证 4 个接口全闭环！
            String remoteOrigin = "http://127.0.0.1:" + port;
            ExoRemoteClient.EngineJsonResponse eStatus = invokeRemoteE2ee(ctx, remoteOrigin, "tok_e2ee_1",
                    "GET", "/api/exoskeleton/mobile/status", null);
            assertTrue("E2EE status must succeed on 4G", eStatus.ok);
            assertTrue(eStatus.encrypted);
            assertEquals("书房工作站", eStatus.data.getString("hostName"));
            assertEquals(2, eStatus.data.getJSONArray("hosts").length());
            assertEquals("q-101", eStatus.data.getJSONArray("questions").getJSONObject(0).getString("questionId"));

            ExoRemoteClient.EngineJsonResponse eHosts = invokeRemoteE2ee(ctx, remoteOrigin, "tok_e2ee_1",
                    "GET", "/api/exoskeleton/mobile/hosts", null);
            assertTrue(eHosts.ok);
            assertEquals(2, eHosts.data.getJSONArray("hosts").length());

            ExoRemoteClient.EngineJsonResponse eChat = invokeRemoteE2ee(ctx, remoteOrigin, "tok_e2ee_1",
                    "POST", "/api/exoskeleton/mobile/chat",
                    new JSONObject().put("targetHostId", "antigravity").put("text", "你好外骨骼"));
            assertTrue(eChat.ok);
            assertEquals("Antigravity", eChat.data.getString("hostName"));
            assertEquals("已原生加密收到：你好外骨骼", eChat.data.getString("reply"));

            ExoRemoteClient.EngineJsonResponse eApprove = invokeRemoteE2ee(ctx, remoteOrigin, "tok_e2ee_1",
                    "POST", "/api/exoskeleton/mobile/approve",
                    new JSONObject().put("questionId", "q-101").put("choice", "同意发布").put("note", ""));
            assertTrue(eApprove.ok);
            assertEquals("已拍板：同意发布", eApprove.data.getString("message"));

            assertEquals(4, e2eeHitCount.get());
            assertEquals("aes-256-gcm-v1", observedEncHeader.get());
            assertEquals(FIXED_KEY_ID, observedKeyIdHeader.get());
            assertEquals("Bearer tok_e2ee_1", observedAuthHeader.get());
            assertEquals(Arrays.asList(
                    "/api/exoskeleton/mobile/status",
                    "/api/exoskeleton/mobile/hosts",
                    "/api/exoskeleton/mobile/chat",
                    "/api/exoskeleton/mobile/approve"
            ), observedInnerPaths);
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.setUsbDirectOverrideForTest(null);
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            deleteRecursively(tmpDir);
        }
    }

    // 9. USB 独立短超时探活 + 4 个引擎级 API 通过 USB 通道在纯 4G 无 Wi-Fi 下直接打通
    @Test
    public void usbDirectEngineApisWorkOn4gWithoutWifi() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v420_usb_apis").toFile();
        try (ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread server = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        InputStream in = sock.getInputStream();
                        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
                        int prev4 = 0;
                        int b;
                        while ((b = in.read()) != -1) {
                            hdrBuf.write(b);
                            prev4 = ((prev4 << 8) | (b & 0xFF));
                            if (prev4 == 0x0D0A0D0A) break;
                        }
                        String hdrStr = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
                        String reqLine = hdrStr.split("\\r\\n")[0];
                        String respJson;
                        if (reqLine.contains("/api/exoskeleton/mobile/status")) {
                            respJson = "{\"ok\":true,\"hostId\":\"usb-pc\",\"hostName\":\"有线主机\",\"hosts\":[{\"hostId\":\"dsh\",\"hostName\":\"DSH\",\"callable\":true}]}";
                        } else if (reqLine.contains("/api/exoskeleton/mobile/hosts")) {
                            respJson = "{\"ok\":true,\"hosts\":[{\"hostId\":\"dsh\",\"hostName\":\"DSH\",\"callable\":true},{\"hostId\":\"antigravity\",\"hostName\":\"Antigravity\",\"callable\":true}]}";
                        } else if (reqLine.contains("/api/exoskeleton/mobile/chat")) {
                            respJson = "{\"ok\":true,\"hostId\":\"dsh\",\"hostName\":\"DSH\",\"reply\":\"USB 原生通道回复成功\",\"queued\":false}";
                        } else if (reqLine.contains("/api/exoskeleton/mobile/approve")) {
                            respJson = "{\"ok\":true,\"message\":\"USB 拍板已确认\"}";
                        } else {
                            respJson = "{\"ok\":false}";
                        }
                        byte[] out = respJson.getBytes(StandardCharsets.UTF_8);
                        String httpResp = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=UTF-8\r\n"
                                + "Content-Length: " + out.length + "\r\nConnection: close\r\n\r\n";
                        OutputStream os = sock.getOutputStream();
                        os.write(httpResp.getBytes(StandardCharsets.US_ASCII));
                        os.write(out);
                        os.flush();
                    } catch (Throwable ignored) {}
                }
            });
            server.setDaemon(true);
            server.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testCellularOnlyOverride = true;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "usb-pc", "有线主机", "http://127.0.0.1:" + port,
                    Collections.singletonList("http://192.168.1.99:8955"),
                    Collections.emptyList(), "tok_usb", "", "", "dsh");

            String probed = ExoRemoteClient.probeUsbDirectEndpoint(ctx, host);
            assertEquals("http://127.0.0.1:" + port, probed);
            assertTrue(ExoRemoteClient.isUsbDirectDetected());

            ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(ctx, host);
            assertTrue(st.ok);
            assertEquals(ExoHostProfileStore.CHANNEL_USB, st.channelUsed);
            assertEquals(1, st.hosts.size());

            ExoRemoteClient.EngineHostsResult hr = ExoRemoteClient.fetchEngineHosts(ctx, host);
            assertTrue(hr.ok);
            assertEquals(2, hr.hosts.size());

            ExoRemoteClient.EngineChatResult cr = ExoRemoteClient.sendEngineChat(ctx, host, "dsh", "测试 USB 对话");
            assertTrue(cr.ok);
            assertEquals("USB 原生通道回复成功", cr.reply);

            ExoRemoteClient.EngineApprovalResult ar = ExoRemoteClient.submitEngineApproval(ctx, host, "q1", "同意", "");
            assertTrue(ar.ok);
            assertEquals("USB 拍板已确认", ar.message);
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            ConfigManager.clearEphemeralUsbHubUrl();
            deleteRecursively(tmpDir);
        }
    }

    // 10. Manifest 深链与 MainActivity 清场、零彩色 emoji、零商业包名/域名、零 AI 自造词守卫
    @Test
    public void manifestDeepLinkAndMainActivityCleanArchitectureGuards() throws Exception {
        String manifest = readMainFile("AndroidManifest.xml");
        assertTrue("Manifest must register exo://pair deep link scheme",
                manifest.contains("android:scheme=\"exo\"") && manifest.contains("android:host=\"pair\""));

        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        String pairCtrlSrc = readMainFile("java/io/github/shellmind/PairConnectDialogController.java");
        String switcherCtrlSrc = readMainFile("java/io/github/shellmind/AgentHostSwitcherDialog.java");
        int connStart = pairCtrlSrc.indexOf("void showPairConnectDialog()");
        assertTrue("showPairConnectDialog must exist in PairConnectDialogController", connStart > 0);
        String connBody = pairCtrlSrc.substring(connStart);

        // 连接弹窗彻底移除浏览器远程主推卡片
        assertFalse("Must remove browser remote main card from connect dialog",
                connBody.contains("出门远程连接（免服务器）"));
        assertFalse("Must remove browser selector from connect dialog",
                connBody.contains("选择远程通道专用浏览器"));
        assertFalse("Must not launch Custom Tabs from connect dialog",
                connBody.contains("openInCustomTab"));

        // 连接弹窗必须包含核心大白话区块与热点就绪提示
        assertTrue(connBody.contains("\"已连接的电脑\""));
        assertTrue(connBody.contains("\"添加新电脑\""));
        assertTrue(connBody.contains("\"粘贴配对链接\""));
        assertTrue(connBody.contains("\"输入电脑 6 位码\""));
        assertTrue(connBody.contains("\"远程地址接入\""));
        assertTrue(connBody.contains("个人热点局域网已就绪"));
        assertTrue(connBody.contains("已检测到 USB 有线直连"));

        // 主界面包含原生多宿主选择器与克制单行进度条
        assertTrue(mainSrc.contains("showAgentHostSwitcherDialog()"));
        assertTrue(mainSrc.contains("showCompactProgressBar("));
        assertTrue(mainSrc.contains("renderEngineQuestionsUi()"));
        assertTrue(switcherCtrlSrc.contains("\"外部网页书签\""));
        assertTrue(connBody.contains("当前未连 Wi-Fi 或个人热点 · 连上后自动亮起"));

        // 宿主选择器严格动态开放：离线/未拉取列表时绝不硬编码特定宿主名，且绝不画假绿灯
        int swStart = switcherCtrlSrc.indexOf("void showAgentHostSwitcherDialog()");
        assertTrue("showAgentHostSwitcherDialog must exist in AgentHostSwitcherDialog", swStart > 0);
        int swEnd = switcherCtrlSrc.indexOf("void showExternalWebBookmarkDialog()", swStart);
        assertTrue("showExternalWebBookmarkDialog must follow showAgentHostSwitcherDialog", swEnd > swStart);
        String swBody = switcherCtrlSrc.substring(swStart, swEnd);
        assertFalse("Host switcher must NEVER hardcode DSH", swBody.contains("\"DSH\"") || swBody.contains("\"dsh\""));
        assertFalse("Host switcher must NEVER hardcode Antigravity", swBody.contains("\"Antigravity\"") || swBody.contains("\"antigravity\""));
        assertTrue("Host switcher must expose honest dynamic empty prompt",
                swBody.contains("连上电脑后，这里会自动列出电脑上可用的助手"));
        assertTrue("Host switcher must expose refresh button", swBody.contains("\"刷新电脑助手\""));

        // 纯函数动态宿主条目测试：离线态只返回「自动分派」且 callable=false（零假绿灯）
        List<ExoRemoteClient.AgentHostInfo> offlineItems =
                MainActivity.buildDynamicHostSwitcherItems(false, Collections.emptyList());
        assertEquals("Offline switcher must only contain auto entry without fake hardcoded hosts",
                1, offlineItems.size());
        assertEquals(ExoHostProfileStore.DEFAULT_AGENT_HOST_ID, offlineItems.get(0).hostId);
        assertFalse("Offline auto entry must NOT show fake green dot", offlineItems.get(0).callable);
        assertEquals("未连电脑", offlineItems.get(0).status);

        // 在线态动态透传任意第三方宿主（引擎报什么就如实展示什么）
        List<ExoRemoteClient.AgentHostInfo> customLive = Arrays.asList(
                new ExoRemoteClient.AgentHostInfo("claude-code", "Claude Code", true,
                        Collections.singletonList("终端与代码"), "桥接", "在线"),
                new ExoRemoteClient.AgentHostInfo("opencode", "OpenCode", true,
                        Collections.singletonList("开源工具链"), "桥接", "在线")
        );
        List<ExoRemoteClient.AgentHostInfo> onlineItems =
                MainActivity.buildDynamicHostSwitcherItems(true, customLive);
        assertEquals(3, onlineItems.size());
        assertTrue("Online auto entry must be callable", onlineItems.get(0).callable);
        assertEquals("Claude Code", onlineItems.get(1).hostName);
        assertEquals("OpenCode", onlineItems.get(2).hostName);

        // 新增模块零彩色 emoji、零商业包名/商业域名硬编码
        for (String rel : Arrays.asList(
                "java/io/github/shellmind/ExoE2eeCrypto.java",
                "java/io/github/shellmind/ExoHostProfileStore.java",
                "java/io/github/shellmind/ConnectionStateEngine.java")) {
            String src = readMainFile(rel);
            assertFalse(rel + " must contain zero color emoji", MonoIcons.containsColorEmoji(src));
            for (String banned : Arrays.asList("com.android.chrome", "com.microsoft.emmx", "tailscale.com", "cloudflare.com")) {
                assertFalse(rel + " must not hardcode commercial package/domain: " + banned, src.contains(banned));
            }
        }
    }

    // 11. StepLoopGuard 连续 25 步不同动作正常推进绝不被旧 16 步硬断头台截断（默认上限 64 步且可配）
    @Test
    public void stepLoopGuardAllows25DistinctStepsWithoutCuttingAt16() throws Exception {
        assertEquals(64, ConfigManager.DEFAULT_AGENT_MAX_STEPS);
        assertEquals(64, ConfigManager.getAgentMaxSteps(null));

        File tmpDir = Files.createTempDirectory("sm_v420_max_steps").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            assertEquals(64, ConfigManager.getAgentMaxSteps(ctx));
            ConfigManager.setAgentMaxSteps(ctx, 80);
            assertEquals(80, ConfigManager.getAgentMaxSteps(ctx));
            ConfigManager.setAgentMaxSteps(ctx, 999);
            assertEquals(ConfigManager.MAX_AGENT_MAX_STEPS, ConfigManager.getAgentMaxSteps(ctx));
        } finally {
            deleteRecursively(tmpDir);
        }

        CommandCoordinator.StepLoopGuard guard = new CommandCoordinator.StepLoopGuard(64);
        for (int step = 1; step <= 25; step++) {
            List<CommandCoordinator.StepLoopGuard.ToolCallOutcome> outcomes = Collections.singletonList(
                    new CommandCoordinator.StepLoopGuard.ToolCallOutcome(
                            "inspect_step",
                            "{\"page\":" + step + "}",
                            "正常推进结果 #" + step
                    ));
            CommandCoordinator.StepLoopGuard.Decision d = guard.recordStep(outcomes);
            assertEquals("Step " + step + " with distinct progress must CONTINUE",
                    CommandCoordinator.StepLoopGuard.Decision.CONTINUE, d);
        }
        assertEquals(25, guard.getTotalSteps());
        assertEquals(1, guard.getConsecutiveSameStreak());

        // 跑满 64 步才返回 STOP_MAX_STEPS 以便触发优雅无工具总结收口
        for (int step = 26; step < 64; step++) {
            CommandCoordinator.StepLoopGuard.Decision d = guard.recordStep(Collections.singletonList(
                    new CommandCoordinator.StepLoopGuard.ToolCallOutcome("tool_" + step, "{}", "ok_" + step)));
            assertEquals(CommandCoordinator.StepLoopGuard.Decision.CONTINUE, d);
        }
        CommandCoordinator.StepLoopGuard.Decision step64 = guard.recordStep(Collections.singletonList(
                new CommandCoordinator.StepLoopGuard.ToolCallOutcome("tool_64", "{}", "ok_64")));
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.STOP_MAX_STEPS, step64);
    }

    // 12. StepLoopGuard 真死循环/停滞检测：连续 3 步相同触发纠偏提醒，连续 5 步安全熔断防烧钱
    @Test
    public void stepLoopGuardWarnsAt3RepeatedStepsAndStopsAt5StagnantSteps() {
        CommandCoordinator.StepLoopGuard guard = new CommandCoordinator.StepLoopGuard(64);
        List<CommandCoordinator.StepLoopGuard.ToolCallOutcome> sameOutcome = Collections.singletonList(
                new CommandCoordinator.StepLoopGuard.ToolCallOutcome(
                        "shell_exec",
                        "{\"cmd\":\"ls /nonexistent\"}",
                        "No such file or directory"
                ));

        // 第 1、2 步正常继续
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.CONTINUE, guard.recordStep(sameOutcome));
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.CONTINUE, guard.recordStep(sameOutcome));
        // 第 3 步完全重复 -> 触发温和提醒（不直接砍断，给模型换方向的机会）
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.WARN_AND_CONTINUE, guard.recordStep(sameOutcome));
        assertEquals(3, guard.getConsecutiveSameStreak());
        assertTrue(CommandCoordinator.StepLoopGuard.STAGNATION_WARN_PROMPT.contains("连续 3 步重复"));
        assertFalse(MonoIcons.containsColorEmoji(CommandCoordinator.StepLoopGuard.STAGNATION_WARN_PROMPT));

        // 第 4 步若继续原地打转 -> 容忍再给 1 步
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.CONTINUE, guard.recordStep(sameOutcome));
        // 第 5 步依然原地打转 -> 安全熔断，交由优雅收口输出大白话总结
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.STOP_STAGNANT, guard.recordStep(sameOutcome));
        assertEquals(5, guard.getConsecutiveSameStreak());

        // 若在第 3 步提醒后换了方向（新输出/新工具），连续计数立刻清零恢复正常推进
        CommandCoordinator.StepLoopGuard recoveredGuard = new CommandCoordinator.StepLoopGuard(64);
        recoveredGuard.recordStep(sameOutcome);
        recoveredGuard.recordStep(sameOutcome);
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.WARN_AND_CONTINUE, recoveredGuard.recordStep(sameOutcome));
        List<CommandCoordinator.StepLoopGuard.ToolCallOutcome> newDirection = Collections.singletonList(
                new CommandCoordinator.StepLoopGuard.ToolCallOutcome("inspect_self_diagnostics", "{}", "发现新线索"));
        assertEquals(CommandCoordinator.StepLoopGuard.Decision.CONTINUE, recoveredGuard.recordStep(newDirection));
        assertEquals(1, recoveredGuard.getConsecutiveSameStreak());
    }

    // 13. 桌面引擎实产交叉测试向量 100% 字节级对拍（keyId=630dcd29）
    @Test
    public void desktopEngineRealCrossVectorMatchesByteForByte() throws Exception {
        final String keyId = "630dcd29";
        final byte[] key32 = ExoE2eeCrypto.decodeBase64(FIXED_KEY_B64);

        // 13a. 请求向量（exo-e2ee-v1）精确密文字节对拍
        final byte[] reqIv = ExoE2eeCrypto.decodeBase64("oKGio6Slpqeoqaqr");
        final long reqTs = 1766054400000L;
        final String nonce = "vec-nonce-0001";
        final String reqPlaintext = "{\"method\":\"GET\",\"path\":\"/api/exoskeleton/mobile/status\"}";
        final String expectedDesktopReqCt =
                "nToRSDGjbdtAX6WUQi7i8lLcOGT6lXhOs29W71DODW6hHSKTylY8U3Dxa6pgFubWNG8nPBejOAOZS1Sv4TVqxWcsHZq3K8rl";

        ExoE2eeCrypto.EncryptedEnvelope reqEnv = ExoE2eeCrypto.encryptRawRequestPayloadDeterministic(
                key32, keyId, "tok_desktop_vec",
                reqPlaintext.getBytes(StandardCharsets.UTF_8),
                reqIv, reqTs, nonce);
        assertEquals("exo-e2ee-v1:630dcd29:1766054400000:vec-nonce-0001", reqEnv.aadText);
        assertEquals("Java request ciphertext must match Desktop Node.js vector byte-for-byte",
                expectedDesktopReqCt, reqEnv.ctBase64);

        // 同时验证 encryptRequestEnvelopeDeterministic(GET, path, null) 能解密还原出无 body 的干净 GET 载荷
        ExoE2eeCrypto.EncryptedEnvelope structuredGet = ExoE2eeCrypto.encryptRequestEnvelopeDeterministic(
                key32, keyId, "tok_desktop_vec", "GET", "/api/exoskeleton/mobile/status", null,
                reqIv, reqTs, nonce);
        JSONObject verifiedGet = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                key32, keyId, structuredGet.bodyJson, reqTs + 50L, 300_000L);
        assertEquals("GET", verifiedGet.getString("method"));
        assertEquals("/api/exoskeleton/mobile/status", verifiedGet.getString("path"));
        assertFalse("GET request with null body should omit empty body field", verifiedGet.has("body"));

        // 13b. 响应向量（exo-e2ee-v1-resp）精确解密桌面 Node.js 实产密文
        final String desktopRespIv = "sLGys7S1tre4ubq7";
        final long respTs = 1766054400123L;
        final String desktopRespCt =
                "4ncp3425zixlwqWS/XGqpuVIKPAvVa1aNey4hS73lzonI0xJF/ycmsE+zSURyeGXUBC1O4V8Hvfp5ABYvQ2i2Tvu";

        JSONObject desktopRespEnvelope = new JSONObject()
                .put("v", 1)
                .put("iv", desktopRespIv)
                .put("ct", desktopRespCt)
                .put("ts", respTs)
                .put("nonce", nonce);

        ExoE2eeCrypto.DecryptedResponse decrypted = ExoE2eeCrypto.decryptResponseEnvelope(
                FIXED_KEY_B64, keyId, nonce, desktopRespEnvelope, respTs + 100L, 300_000L);
        assertEquals(200, decrypted.status);
        assertTrue(decrypted.data.optBoolean("ok", false));
        assertEquals("demo-pc", decrypted.data.optString("host"));
        assertEquals("{\"status\":200,\"data\":{\"ok\":true,\"host\":\"demo-pc\"}}", decrypted.rawPlaintext);
    }

    private static ExoRemoteClient.EngineJsonResponse invokeRemoteE2ee(
            Context ctx, String remoteOrigin, String token, String method, String path, JSONObject body
    ) throws Exception {
        java.lang.reflect.Method m = ExoRemoteClient.class.getDeclaredMethod(
                "executeE2eeEngineRequest",
                Context.class, String.class, String.class, String.class,
                String.class, String.class, String.class, JSONObject.class);
        m.setAccessible(true);
        return (ExoRemoteClient.EngineJsonResponse) m.invoke(
                null, ctx, remoteOrigin, FIXED_KEY_B64, FIXED_KEY_ID, token, method, path, body);
    }

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    private static Context createInMemoryContext(File filesDir, Map<String, Object> spStore) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.startsWith("put") && args != null && args.length == 2) {
                        spStore.put(String.valueOf(args[0]), args[1]);
                        return proxy;
                    }
                    if ("remove".equals(name) && args != null && args.length == 1) {
                        spStore.remove(String.valueOf(args[0]));
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        spStore.clear();
                        return proxy;
                    }
                    if ("commit".equals(name)) return true;
                    return null;
                });

        SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("edit".equals(name)) return editor;
                    if ("getString".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getInt".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getLong".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("contains".equals(name)) return spStore.containsKey(args[0]);
                    if ("getAll".equals(name)) return spStore;
                    return null;
                });

        return new ContextWrapper(null) {
            @Override public File getFilesDir() { return filesDir; }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
