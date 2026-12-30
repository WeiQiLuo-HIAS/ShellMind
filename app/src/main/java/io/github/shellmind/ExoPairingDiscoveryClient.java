package io.github.shellmind;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 局域网/热点发现、电脑配对交换、配对链接解析、Bootstrap Bundle 整包灌入与 UDP 8956 自动重连客户端：
 * 从 {@link ExoRemoteClient} 拆出，由 {@link ExoRemoteClient} 保留 100% 兼容静态门面。
 */
final class ExoPairingDiscoveryClient {

    private static final String LOG_AREA = "PairingDiscovery";
    private static final long HOTSPOT_CACHE_TTL_MS = 2_500L;
    private static final AtomicBoolean hotspotRefreshInFlight = new AtomicBoolean(false);
    private static volatile boolean cachedHotspotActive = false;
    private static volatile long cachedHotspotAtMs = 0L;
    private static volatile boolean wifiApMethodResolved = false;
    private static volatile java.lang.reflect.Method cachedWifiApMethod = null;

    private ExoPairingDiscoveryClient() {}

    static void invalidateHotspotCache() {
        cachedHotspotAtMs = 0L;
    }

    static void refreshHotspotCacheAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!hotspotRefreshInFlight.compareAndSet(false, true)) return;
        AppExecutors.runIo(() -> {
            try {
                boolean active = computeMobileHotspotActiveBlocking(app);
                cachedHotspotActive = active;
                cachedHotspotAtMs = System.currentTimeMillis();
            } catch (Throwable ignored) {
            } finally {
                hotspotRefreshInFlight.set(false);
            }
        });
    }

    static List<String> parseHubDiscoveryReply(String jsonBody, String senderIp, String localDeviceId) {
        Set<String> out = new LinkedHashSet<>();
        if (jsonBody == null || jsonBody.trim().isEmpty()) return new ArrayList<>();
        try {
            JSONObject obj = new JSONObject(jsonBody.trim());
            String role = obj.optString("role", "").trim().toLowerCase(Locale.ROOT);
            // 严格过滤非 desktop-hub 角色（如 mobile-companion），彻底杜绝手机自回声冒充电脑
            if (!role.isEmpty() && !"desktop-hub".equals(role)) {
                return new ArrayList<>();
            }
            String replyDeviceId = obj.optString("deviceId", "").trim();
            if (localDeviceId != null && !localDeviceId.trim().isEmpty()
                    && !replyDeviceId.isEmpty()
                    && localDeviceId.trim().equalsIgnoreCase(replyDeviceId)) {
                return new ArrayList<>();
            }
            if (role.isEmpty()) {
                String svc = obj.optString("service", "").trim().toLowerCase(Locale.ROOT);
                if ("shellmind-mobile".equals(svc)) {
                    return new ArrayList<>();
                }
                boolean hasDesktopHint = obj.has("hubPort") || obj.has("apiBase")
                        || obj.has("lanPort") || obj.has("hubUrl") || obj.has("hubUrls");
                // 兼容无 role 字段但显式含 hubPort/apiBase/lanPort/hubUrl(s) 的旧工作台；拒绝无桌面标记的伴侣回包
                if (!hasDesktopHint) {
                    return new ArrayList<>();
                }
            }

            int lanPort = obj.optInt("hubPort", obj.optInt("lanPort", obj.optInt("port", -1)));
            JSONArray urlsArr = obj.optJSONArray("hubUrls");
            if (urlsArr == null) urlsArr = obj.optJSONArray("urls");
            if (urlsArr != null) {
                for (int i = 0; i < urlsArr.length(); i++) {
                    String raw = urlsArr.optString(i, "").trim();
                    if (!raw.isEmpty()) {
                        String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
                        if (norm.startsWith("http://") || norm.startsWith("https://")) {
                            out.add(norm);
                        }
                    }
                }
            }
            String singleUrl = obj.optString("apiBase",
                    obj.optString("hubUrl", obj.optString("url", ""))).trim();
            if (!singleUrl.isEmpty()) {
                String norm = ExoRemoteClient.normalizeExoBaseUrl(singleUrl);
                if (norm.startsWith("http://") || norm.startsWith("https://")) {
                    out.add(norm);
                }
            }
            if (lanPort > 0 && lanPort <= 65535 && senderIp != null && ExoRemoteClient.isLocalOrVirtualLanHost(senderIp)) {
                out.add("http://" + senderIp.trim() + ":" + lanPort + "/api/workbench-v2");
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "parseHubDiscoveryReply", err);
        }
        return new ArrayList<>(out);
    }

    static void mergeAndSaveCandidateUrls(Context ctx, List<String> newUrls) {
        if (ctx == null || newUrls == null || newUrls.isEmpty()) return;
        List<String> normalized = new ArrayList<>();
        for (String u : newUrls) {
            if (u != null && !u.trim().isEmpty()) {
                String norm = ExoRemoteClient.normalizeExoBaseUrl(u);
                if (!norm.isEmpty() && !normalized.contains(norm)) {
                    normalized.add(norm);
                }
            }
        }
        if (!normalized.isEmpty()) {
            ConfigManager.mergeHubCandidatesSeparated(ctx, normalized);
        }
    }

    static boolean isHotspotInterfaceName(String ifName) {
        if (ifName == null) return false;
        String n = ifName.trim().toLowerCase(Locale.ROOT);
        if (n.isEmpty() || "lo".equals(n) || "wlan0".equals(n)) return false;
        if (n.startsWith("eth")
                || n.startsWith("rmnet")
                || n.startsWith("v4-rmnet")
                || n.startsWith("ccmni")
                || n.startsWith("pdp")
                || n.startsWith("tun")
                || n.startsWith("ppp")
                || n.startsWith("dummy")) {
            return false;
        }
        return n.startsWith("ap")
                || n.startsWith("wlan1")
                || n.startsWith("wlan2")
                || n.startsWith("wlan3")
                || n.startsWith("sap")
                || n.startsWith("swlan")
                || n.startsWith("softap")
                || n.startsWith("tether")
                || n.startsWith("rndis")
                || n.startsWith("ncm")
                || n.startsWith("bridge")
                || n.startsWith("bt-pan");
    }

    static boolean isWlanOrHotspotInterfaceName(String ifName) {
        if (ifName == null) return false;
        String n = ifName.trim().toLowerCase(Locale.ROOT);
        return n.startsWith("wlan") || isHotspotInterfaceName(n);
    }

    static boolean isMobileHotspotActive(Context ctx) {
        Looper mainLooper = Looper.getMainLooper();
        boolean onMainThread = mainLooper != null && Looper.myLooper() == mainLooper;
        long now = System.currentTimeMillis();
        if (onMainThread) {
            // 严禁在主线程触发 reflectIsWifiApEnabled 或枚举网卡造成掉帧：直接返回缓存并去重异步刷新
            if (cachedHotspotAtMs <= 0L || (now - cachedHotspotAtMs) >= HOTSPOT_CACHE_TTL_MS) {
                refreshHotspotCacheAsync(ctx);
            }
            return cachedHotspotActive;
        }
        // 后台线程：在 Android 真机上复用极短窗口缓存减少重复反射；纯 JVM 单测（mainLooper == null）每次直测保证确定性
        if (mainLooper != null && cachedHotspotAtMs > 0L && (now - cachedHotspotAtMs) < 800L) {
            return cachedHotspotActive;
        }
        boolean active = computeMobileHotspotActiveBlocking(ctx);
        cachedHotspotActive = active;
        cachedHotspotAtMs = now;
        return active;
    }

    private static boolean computeMobileHotspotActiveBlocking(Context ctx) {
        if (ctx != null) {
            try {
                Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    java.lang.reflect.Method m = resolveWifiApMethod(wm);
                    if (m != null) {
                        Object res = m.invoke(wm);
                        if (res instanceof Boolean && ((Boolean) res)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable err) {
                // 反射受限后静默降级为网卡枚举，避免高频打印告警
                wifiApMethodResolved = true;
                cachedWifiApMethod = null;
            }
        }
        boolean wifiConnected = ctx != null && WirelessAdbPairer.isWifiConnected(ctx);
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName();
                boolean explicitHotspot = isHotspotInterfaceName(name);
                // 真机高通/Android 14+ 开个人热点时可能复用 wlan0，此时 wifiConnected==false 且 wlan0 持有私网 IPv4
                boolean softApReusedWlan = !wifiConnected && isWlanOrHotspotInterfaceName(name);
                if (!explicitHotspot && !softApReusedWlan) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address
                            && !addr.isLoopbackAddress()
                            && addr.isSiteLocalAddress()) {
                        return true;
                    }
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "scanHotspotInterfaces", err);
        }
        return false;
    }

    private static java.lang.reflect.Method resolveWifiApMethod(WifiManager wm) {
        if (wifiApMethodResolved) {
            return cachedWifiApMethod;
        }
        synchronized (ExoPairingDiscoveryClient.class) {
            if (wifiApMethodResolved) {
                return cachedWifiApMethod;
            }
            try {
                java.lang.reflect.Method m = wm.getClass().getDeclaredMethod("isWifiApEnabled");
                m.setAccessible(true);
                cachedWifiApMethod = m;
            } catch (Throwable ignored) {
                cachedWifiApMethod = null;
            } finally {
                wifiApMethodResolved = true;
            }
            return cachedWifiApMethod;
        }
    }

    static String buildScanNotFoundGuidance(boolean isHotspotActive) {
        if (isHotspotActive) {
            return "手机开热点时，Windows 防火墙常会拦住连接。建议在电脑工作台点「查找手机」反向连上，或把热点网络设为「专用网络」后再搜，不会弄直接问 AI 就行。";
        }
        return "还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。";
    }

    static List<Integer> collectFallbackProbePorts(String savedUrl, String savedCandidatesCsv) {
        Set<Integer> ports = new LinkedHashSet<>();
        List<String> rawUrls = new ArrayList<>();
        if (savedUrl != null && !savedUrl.trim().isEmpty()) {
            rawUrls.add(savedUrl.trim());
        }
        if (savedCandidatesCsv != null && !savedCandidatesCsv.trim().isEmpty()) {
            for (String u : savedCandidatesCsv.split(",")) {
                if (u != null && !u.trim().isEmpty()) {
                    rawUrls.add(u.trim());
                }
            }
        }
        for (String raw : rawUrls) {
            try {
                String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
                if (!norm.isEmpty()) {
                    int p = new URL(norm).getPort();
                    if (p > 0 && p <= 65535) {
                        ports.add(p);
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "collectFallbackProbePorts:" + raw, err);
            }
        }
        for (int p : ExoRemoteClient.FALLBACK_EXO_PORTS) {
            ports.add(p);
        }
        return new ArrayList<>(ports);
    }

    static void bindDatagramSocketToPhysicalLan(Context ctx, DatagramSocket ds) {
        if (ctx == null || ds == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return;
            for (Network net : networks) {
                if (net == null) continue;
                NetworkCapabilities nc = cm.getNetworkCapabilities(net);
                if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || nc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                    net.bindSocket(ds);
                    return;
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "bindDatagramSocketToPhysicalLan", err);
        }
    }

    static List<InetAddress> collectBroadcastAddresses() {
        Set<InetAddress> addrs = new LinkedHashSet<>();
        try {
            addrs.add(InetAddress.getByName("255.255.255.255"));
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "resolveGlobalBroadcast", err);
        }
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia != null && ia.getBroadcast() != null) {
                        addrs.add(ia.getBroadcast());
                    }
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "collectBroadcastAddresses", err);
        }
        return new ArrayList<>(addrs);
    }

    private static List<String> filterOutSelfCompanionUrls(List<String> urls, Set<String> selfIps) {
        if (urls == null || urls.isEmpty()) return Collections.emptyList();
        int selfCompanionPort = MobileCompanionServer.getActivePort();
        List<String> filtered = new ArrayList<>(urls.size());
        for (String raw : urls) {
            if (raw == null || raw.trim().isEmpty()) continue;
            try {
                URL u = new URL(raw);
                int p = u.getPort();
                String h = u.getHost();
                if (selfCompanionPort > 0 && p == selfCompanionPort
                        && h != null && (selfIps.contains(h) || "127.0.0.1".equals(h))) {
                    continue;
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "filterSelfCompanionUrl", err);
            }
            filtered.add(raw);
        }
        return filtered;
    }

    private static List<String> discoverHubViaUdpBroadcast(Context ctx) {
        final Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        final String localDeviceId = ExoRemoteClient.resolveLocalDeviceId(ctx);
        List<ExoRemoteClient.LocalLanInterface> ifaces = ExoRemoteClient.listActiveLocalLanInterfaces();
        final Set<String> selfIps = new LinkedHashSet<>();
        for (ExoRemoteClient.LocalLanInterface iface : ifaces) {
            if (iface.inet4 != null && iface.inet4.getHostAddress() != null) {
                selfIps.add(iface.inet4.getHostAddress());
            }
        }
        // 仅广播找电脑的 FIND_HUB 报文，绝不发找手机的 DISCOVER，避免触发任何手机伴侣自回声
        final byte[][] probes = new byte[][]{
                ExoRemoteClient.UDP_PROBE_FIND_HUB.getBytes(StandardCharsets.UTF_8)
        };
        if (ifaces.isEmpty()) {
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket();
                ds.setBroadcast(true);
                ds.setSoTimeout(350);
                bindDatagramSocketToPhysicalLan(ctx, ds);
                List<InetAddress> bcasts = collectBroadcastAddresses();
                for (InetAddress bcast : bcasts) {
                    for (byte[] probe : probes) {
                        try {
                            ds.send(new DatagramPacket(probe, probe.length, bcast, ExoRemoteClient.HUB_UDP_DISCOVERY_PORT));
                        } catch (Throwable sendErr) {
                            ExoRemoteClient.logWarn(LOG_AREA, "udpBroadcastSendFallback", sendErr);
                        }
                    }
                }
                long deadline = System.currentTimeMillis() + 900L;
                byte[] buf = new byte[4096];
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        ds.receive(pkt);
                        String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                        String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                        found.addAll(filterOutSelfCompanionUrls(
                                parseHubDiscoveryReply(body, senderIp, localDeviceId), selfIps));
                    } catch (Throwable timeoutOrErr) {
                        if (System.currentTimeMillis() >= deadline) break;
                    }
                }
            } catch (Throwable sockErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "udpBroadcastFallbackSocket", sockErr);
            } finally {
                if (ds != null) {
                    try {
                        ds.close();
                    } catch (Throwable closeErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "udpFallbackSocketClose", closeErr);
                    }
                }
            }
            return new ArrayList<>(found);
        }

        final InetAddress globalBcast;
        InetAddress gb = null;
        try {
            gb = InetAddress.getByName("255.255.255.255");
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "resolveGlobalBcast", err);
        }
        globalBcast = gb;

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(6, ifaces.size())));
        final CountDownLatch latch = new CountDownLatch(ifaces.size());
        for (final ExoRemoteClient.LocalLanInterface iface : ifaces) {
            pool.execute(() -> {
                DatagramSocket ds = null;
                try {
                    ds = new DatagramSocket(new InetSocketAddress(iface.inet4, 0));
                    ds.setBroadcast(true);
                    ds.setSoTimeout(300);

                    List<InetAddress> targets = new ArrayList<>();
                    if (iface.broadcast != null) targets.add(iface.broadcast);
                    if (globalBcast != null && !targets.contains(globalBcast)) targets.add(globalBcast);
                    for (InetAddress bcast : targets) {
                        for (byte[] probe : probes) {
                            try {
                                ds.send(new DatagramPacket(probe, probe.length, bcast, ExoRemoteClient.HUB_UDP_DISCOVERY_PORT));
                            } catch (Throwable sendErr) {
                                ExoRemoteClient.logWarn(LOG_AREA, "udpIfaceSend:" + iface.name, sendErr);
                            }
                        }
                    }

                    long deadline = System.currentTimeMillis() + 750L;
                    byte[] buf = new byte[4096];
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                            ds.receive(pkt);
                            String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                            String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                            found.addAll(filterOutSelfCompanionUrls(
                                    parseHubDiscoveryReply(body, senderIp, localDeviceId), selfIps));
                        } catch (Throwable timeoutOrErr) {
                            if (System.currentTimeMillis() >= deadline) break;
                        }
                    }
                } catch (Throwable sockErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "udpIfaceSocket:" + iface.name, sockErr);
                } finally {
                    if (ds != null) {
                        try {
                            ds.close();
                        } catch (Throwable closeErr) {
                            ExoRemoteClient.logWarn(LOG_AREA, "udpIfaceSocketClose", closeErr);
                        }
                    }
                    latch.countDown();
                }
            });
        }
        try {
            latch.await(1050L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return new ArrayList<>(found);
    }

    private static List<String> discoverHubViaNsd(Context ctx) {
        final Set<String> found = Collections.synchronizedSet(new LinkedHashSet<>());
        if (ctx == null) return new ArrayList<>();
        NsdManager nsd = null;
        NsdManager.DiscoveryListener listener = null;
        try {
            nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return new ArrayList<>();
            final NsdManager finalNsd = nsd;
            final CountDownLatch latch = new CountDownLatch(1);
            listener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { latch.countDown(); }
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
                @Override
                public void onServiceFound(NsdServiceInfo serviceInfo) {
                    if (serviceInfo == null) return;
                    try {
                        finalNsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo si, int errorCode) {}
                            @Override
                            public void onServiceResolved(NsdServiceInfo resolved) {
                                if (resolved != null && resolved.getHost() != null && resolved.getPort() > 0) {
                                    String ip = resolved.getHost().getHostAddress();
                                    if (ip != null && !ip.trim().isEmpty()) {
                                        found.add("http://" + ip.trim() + ":" + resolved.getPort() + "/api/workbench-v2");
                                        latch.countDown();
                                    }
                                }
                            }
                        });
                    } catch (Throwable resolveErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "nsdResolveService", resolveErr);
                    }
                }
            };
            nsd.discoverServices(ExoRemoteClient.HUB_NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(1200L, TimeUnit.MILLISECONDS);
        } catch (Throwable nsdErr) {
            ExoRemoteClient.logWarn(LOG_AREA, "discoverHubViaNsd", nsdErr);
        } finally {
            if (nsd != null && listener != null) {
                try {
                    nsd.stopServiceDiscovery(listener);
                } catch (Throwable stopErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "nsdStopDiscovery", stopErr);
                }
            }
        }
        return new ArrayList<>(found);
    }

    private static final class ProbeHit {
        final String base;
        final int httpCode;

        ProbeHit(String base, int httpCode) {
            this.base = base;
            this.httpCode = httpCode;
        }

        boolean isAuthorized() {
            return httpCode >= 200 && httpCode < 300;
        }

        boolean isAuthRequired() {
            return httpCode == 401 || httpCode == 403;
        }
    }

    static String discoverDesktopExoUrl(Context ctx) {
        if (ctx == null) return "未找到有效上下文";
        ExoRemoteClient.captureAppContext(ctx);
        if (ConfigManager.isCleanShieldStealthActive(ctx)) {
            return "隐私隐身模式已开启，已暂停网络探测";
        }
        ExoRemoteClient.lastDiscoveryNeedsAuth = false;
        ExoRemoteClient.lastDiscoveredHubUrl = "";
        String token = ConfigManager.getHubToken(ctx);
        boolean cellularOnly = ExoRemoteClient.isCellularOnlyWithoutLanOrHotspot(ctx);
        Set<String> fastCandidates = new LinkedHashSet<>();
        Set<String> explicitSavedBases = new LinkedHashSet<>();

        // 0. 优先动态探测：按所有物理 LAN / SoftAP 网卡绑定的 UDP 广播 + mDNS (_dsh-exoskeleton._tcp.) 自动发现动态端口
        if (!cellularOnly) {
            List<String> dynamicDiscovered = new ArrayList<>();
            dynamicDiscovered.addAll(discoverHubViaUdpBroadcast(ctx));
            dynamicDiscovered.addAll(discoverHubViaNsd(ctx));
            if (!dynamicDiscovered.isEmpty()) {
                for (String u : dynamicDiscovered) {
                    String clean = ExoRemoteClient.trimSlash(u);
                    if (!clean.isEmpty()) {
                        fastCandidates.add(clean);
                        explicitSavedBases.add(clean);
                    }
                }
            }
        }

        String ephemeralUsb = ExoRemoteClient.trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        if (!ephemeralUsb.isEmpty()) {
            fastCandidates.add(ephemeralUsb);
            explicitSavedBases.add(ephemeralUsb);
        }

        String rawSaved = ConfigManager.getHubUrl(ctx);
        String saved = ExoRemoteClient.trimSlash(rawSaved);
        if (!saved.isEmpty() && !ExoRemoteClient.shouldFastSkipLanProbe(cellularOnly, saved)) {
            fastCandidates.add(saved);
            explicitSavedBases.add(saved);
        }

        String savedCandidates = ConfigManager.getHubCandidates(ctx);
        if (!savedCandidates.isEmpty()) {
            for (String u : savedCandidates.split(",")) {
                String clean = ExoRemoteClient.trimSlash(u.trim());
                if (!clean.isEmpty() && !ExoRemoteClient.shouldFastSkipLanProbe(cellularOnly, clean)) {
                    fastCandidates.add(clean);
                    explicitSavedBases.add(clean);
                }
            }
        }

        List<Integer> fallbackPorts = collectFallbackProbePorts(rawSaved, savedCandidates);

        // 1. USB adb reverse 回环地址全端口组快速探测
        if (!ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery) {
            for (int port : fallbackPorts) {
                fastCandidates.add("http://127.0.0.1:" + port + "/api/workbench-v2");
            }
        }

        List<String> neighborIps = Collections.emptyList();
        if (!cellularOnly) {
            // 2. 手机热点/Wi-Fi 邻居 ARP 秒级扫描
            String arpProc = ExoRemoteClient.shouldReadProcNetArp(Build.VERSION.SDK_INT)
                    ? ExoRemoteClient.readFileTextQuietly("/proc/net/arp")
                    : "";
            PrivilegeExecutor.Mode m = PrivilegeExecutor.detectBestMode();
            String ipNeighOut = (m == PrivilegeExecutor.Mode.SHIZUKU || m == PrivilegeExecutor.Mode.ROOT)
                    ? PrivilegeExecutor.execute(m, "ip neigh 2>/dev/null")
                    : ShellUserService.runLocalProcess(new String[]{"/system/bin/sh", "-c", "ip neigh 2>/dev/null"}, 2);
            neighborIps = ExoRemoteClient.parseNeighborIpsFromArpAndIpNeigh(arpProc, ipNeighOut);
            for (String ip : neighborIps) {
                for (int port : fallbackPorts) {
                    fastCandidates.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
            }
        }

        ProbeHit hit = probeFirstReachableHit(
                ctx, new ArrayList<>(fastCandidates), token, explicitSavedBases, cellularOnly ? 900L : 1800L);

        // 3. 优先对所有活跃 LAN / SoftAP /24 子网扫描默认主端口 18956
        if (hit == null && !cellularOnly) {
            List<String> allSubnetIps = enumerateLocalSubnetCandidates(600);
            List<String> primaryPortBases = new ArrayList<>(allSubnetIps.size());
            for (String ip : allSubnetIps) {
                primaryPortBases.add("http://" + ip + ":" + ExoRemoteClient.DEFAULT_PORT + "/api/workbench-v2");
            }
            hit = probeFirstReachableHit(ctx, primaryPortBases, token, explicitSavedBases, 3800L);
        }

        // 4. 若主端口 18956 全部 /24 子网均未命中，再扫描兼容备用端口 8955..8962, 8952
        if (hit == null && !cellularOnly) {
            Set<String> fallbackBases = new LinkedHashSet<>();
            List<String> priorityIps = enumerateLocalSubnetCandidates(180);
            for (int port : fallbackPorts) {
                if (port == ExoRemoteClient.DEFAULT_PORT) continue;
                for (String ip : neighborIps) {
                    fallbackBases.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
                for (String ip : priorityIps) {
                    fallbackBases.add("http://" + ip + ":" + port + "/api/workbench-v2");
                }
            }
            hit = probeFirstReachableHit(ctx, new ArrayList<>(fallbackBases), token, explicitSavedBases, 2500L);
        }

        if (hit != null && hit.base != null && !hit.base.isEmpty()) {
            ExoRemoteClient.lastDiscoveredHubUrl = hit.base;
            if (hit.isAuthRequired() || (token.isEmpty() && !hit.isAuthorized())) {
                ExoRemoteClient.lastDiscoveryNeedsAuth = true;
                return "已发现电脑端（" + hit.base + "，需确认配对完成授权）";
            }
            ExoRemoteClient.lastDiscoveryNeedsAuth = false;
            ExoRemoteClient.markDesktopOnline();
            mergeAndSaveCandidateUrls(ctx, Collections.singletonList(hit.base));
            ConfigManager.saveExoPairing(ctx, hit.base, null, null);
            if (ConfigManager.isUsbLoopbackUrl(hit.base)) {
                maybeSyncBootstrapBundleSilentlyAsync(ctx, hit.base, token);
            }
            if (!ConfigManager.isCleanShieldStealthActive(ctx)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(ctx);
            }
            return "已自动找到电脑工作台并切换到: " + hit.base;
        }
        return "暂未扫到在线的电脑工作台。请确认电脑已打开配套工作台，且手机和电脑连着同一 Wi-Fi、手机热点或 USB 数据线。";
    }

    static boolean isDiscoverySuccessText(String disc) {
        return disc != null && (disc.startsWith("✅") || disc.startsWith("已自动找到"));
    }

    private static ProbeHit probeFirstReachableHit(
            Context ctx, List<String> bases, String token, Set<String> explicitSavedBases, long budgetMs) {
        if (bases == null || bases.isEmpty()) return null;
        int poolSize = Math.max(1, Math.min(48, bases.size()));
        ExecutorService pool = Executors.newFixedThreadPool(poolSize);
        CompletionService<ProbeHit> ecs = new ExecutorCompletionService<>(pool);
        ProbeHit authRequiredFallback = null;
        try {
            for (final String base : bases) {
                final boolean allowAny = explicitSavedBases != null && explicitSavedBases.contains(base);
                ecs.submit(() -> probeBaseStatus(ctx, base, token, allowAny));
            }
            long deadline = System.currentTimeMillis() + Math.max(500L, budgetMs);
            int remaining = bases.size();
            while (remaining > 0) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                Future<ProbeHit> f = ecs.poll(remain, TimeUnit.MILLISECONDS);
                if (f == null) break;
                remaining--;
                try {
                    ProbeHit hit = f.get();
                    if (hit != null) {
                        if (hit.isAuthorized()) {
                            return hit;
                        }
                        if (hit.isAuthRequired() && authRequiredFallback == null) {
                            authRequiredFallback = hit;
                        }
                    }
                } catch (Throwable taskErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "probeFutureGet", taskErr);
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return authRequiredFallback;
    }

    private static ProbeHit probeBaseStatus(Context ctx, String base, String token, boolean allowAnyExplicitUrl) {
        // 优先探测统一健康路径 /health，兼容旧版 /remote/ping 与 /remote/state 兜底
        String origin = ExoMemorySyncClient.resolveExoskeletonOriginUrl(base);
        int healthCode = !origin.isEmpty()
                ? probeSingleEndpoint(ctx, origin + "/health", token, allowAnyExplicitUrl)
                : -1;
        if (healthCode == 200) {
            int stateCode = probeSingleEndpoint(ctx, base + "/remote/state?sinceSeq=0", token, allowAnyExplicitUrl);
            if (stateCode == 200) {
                return new ProbeHit(base, 200);
            }
            if (stateCode == 401 || stateCode == 403) {
                return new ProbeHit(base, stateCode);
            }
            int mobileStatusCode = probeSingleEndpoint(
                    ctx, origin + "/api/exoskeleton/mobile/status", token, allowAnyExplicitUrl);
            if (mobileStatusCode == 200 || mobileStatusCode == 401 || mobileStatusCode == 403) {
                return new ProbeHit(base, mobileStatusCode);
            }
            return new ProbeHit(base, 401);
        }
        if (healthCode == 401 || healthCode == 403) {
            return new ProbeHit(base, healthCode);
        }

        int pingCode = probeSingleEndpoint(ctx, base + "/remote/ping", token, allowAnyExplicitUrl);
        if (pingCode == 200) {
            int stateCode = probeSingleEndpoint(ctx, base + "/remote/state?sinceSeq=0", token, allowAnyExplicitUrl);
            if (stateCode == 200) {
                return new ProbeHit(base, 200);
            }
            if (stateCode == 401 || stateCode == 403) {
                return new ProbeHit(base, stateCode);
            }
            return new ProbeHit(base, 401);
        }
        if (pingCode == 401 || pingCode == 403) {
            return new ProbeHit(base, pingCode);
        }
        if (pingCode == 404 || healthCode == 404) {
            int stateCode = probeSingleEndpoint(ctx, base + "/remote/state?sinceSeq=0", token, allowAnyExplicitUrl);
            if (stateCode == 200 || stateCode == 401 || stateCode == 403) {
                return new ProbeHit(base, stateCode);
            }
        }
        return null;
    }

    static boolean isValidHealthBody(String body) {
        if (body == null || body.trim().isEmpty()) return false;
        JSONObject j = ExoRemoteClient.parseJsonSafe(body);
        if (j == null || !j.optBoolean("ok", false)) return false;
        return j.has("apiBase")
                || j.has("uiBuildId")
                || j.has("standalone")
                || j.has("port")
                || "exoskeleton-e2ee".equalsIgnoreCase(j.optString("service", ""))
                || isValidPingBody(body);
    }

    static boolean isValidPingBody(String body) {
        if (body == null || body.isEmpty()) return false;
        return body.contains("dsh-exoskeleton") || body.contains("seq") || body.contains("contractVersion");
    }

    private static int probeSingleEndpoint(Context ctx, String urlStr, String token, boolean allowAnyExplicitUrl) {
        try {
            URL u = new URL(urlStr);
            String proto = u.getProtocol();
            if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) {
                return -1;
            }
            String host = u.getHost();
            if (!allowAnyExplicitUrl && !ExoRemoteClient.isLocalOrVirtualLanHost(host)) {
                return -1;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            if (token != null && !token.isEmpty()) {
                headers.put("Authorization", "Bearer " + token);
            }
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, urlStr, "GET", headers, null, 450, 500);
            if (resp.code == 200) {
                if (urlStr.endsWith("/health")) {
                    return isValidHealthBody(resp.body) ? 200 : -1;
                }
                if (urlStr.contains("/remote/ping")) {
                    return isValidPingBody(resp.body) ? 200 : -1;
                }
                return 200;
            }
            return resp.code;
        } catch (Throwable unreachable) {
            // Expected during LAN subnet sweeps where most host IPs do not listen on the port
            return -1;
        }
    }

    private static List<String> enumerateLocalSubnetCandidates(int cap) {
        Set<String> out = new LinkedHashSet<>();
        List<String[]> subnets = new ArrayList<>();
        for (ExoRemoteClient.LocalLanInterface iface : ExoRemoteClient.listActiveLocalLanInterfaces()) {
            if (iface.inet4 == null) continue;
            String ip = iface.inet4.getHostAddress();
            int lastDot = ip.lastIndexOf('.');
            if (lastDot <= 0) continue;
            subnets.add(new String[]{ip.substring(0, lastDot + 1), ip.substring(lastDot + 1)});
        }
        if (subnets.isEmpty()) {
            try {
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface nif = ifaces.nextElement();
                    if (!nif.isUp() || nif.isLoopback() || ExoRemoteClient.isSkippedVirtualOrCellularIface(nif.getName())) continue;
                    Enumeration<InetAddress> addrs = nif.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        InetAddress addr = addrs.nextElement();
                        if (!(addr instanceof Inet4Address)) continue;
                        String ip = addr.getHostAddress();
                        if (!ExoRemoteClient.isRfc1918PrivateLanHost(ip)) continue;
                        int lastDot = ip.lastIndexOf('.');
                        if (lastDot <= 0) continue;
                        subnets.add(new String[]{ip.substring(0, lastDot + 1), ip.substring(lastDot + 1)});
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "enumerateLocalSubnetCandidates", err);
            }
        }

        // Pass 1: priority hosts (1..30, 100..145) across active interfaces
        for (String[] sn : subnets) {
            if (out.size() >= cap) break;
            emitRange(out, sn[0], sn[1], 1, 30, cap);
            emitRange(out, sn[0], sn[1], 100, 145, cap);
        }
        // Pass 2: remaining hosts (31..99, 146..254) so 100% of .1..254 DHCP leases are covered
        for (String[] sn : subnets) {
            if (out.size() >= cap) break;
            emitRange(out, sn[0], sn[1], 31, 99, cap);
            emitRange(out, sn[0], sn[1], 146, 254, cap);
        }
        return new ArrayList<>(out);
    }

    private static void emitRange(Set<String> out, String prefix, String selfLast, int start, int end, int cap) {
        for (int h = start; h <= end && out.size() < cap; h++) {
            if (!String.valueOf(h).equals(selfLast)) {
                out.add(prefix + h);
            }
        }
    }

    // ==================== 电脑端配对交换与配对链接解析 ====================

    static String generateVerifyCode4() {
        return String.valueOf(1000 + ExoRemoteClient.PAIR_RNG.nextInt(9000));
    }

    static ExoRemoteClient.DesktopPairResult requestDesktopPairApproval(
            Context ctx,
            String baseUrl,
            String verifyCode,
            AtomicBoolean cancelFlag,
            java.util.function.Consumer<String> onPendingCodeCallback,
            long pollIntervalMs,
            long maxWaitMs
    ) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "隐私隐身模式已开启，请先退出隐身后再配对");
        }
        String base = ExoRemoteClient.normalizeExoBaseUrl(baseUrl);
        if (base.isEmpty()) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "未找到电脑端地址，请先点击自动搜寻电脑");
        }
        String resolvedVerifyCode = (verifyCode != null && verifyCode.trim().matches("^\\d{4}$"))
                ? verifyCode.trim()
                : generateVerifyCode4();
        String requestId = UUID.randomUUID().toString();
        String deviceId = ExoRemoteClient.resolveLocalDeviceId(ctx);
        String deviceName = ExoRemoteClient.resolveLocalDeviceName();
        int activePort = MobileCompanionServer.getActivePort();
        int companionPort = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray companionUrls = MobileCompanionServer.collectCompanionUrls(companionPort);

        JSONObject reqBody = new JSONObject();
        try {
            reqBody.put("requestId", requestId);
            reqBody.put("deviceId", deviceId);
            reqBody.put("deviceName", deviceName);
            reqBody.put("verifyCode", resolvedVerifyCode);
            reqBody.put("companionPort", companionPort);
            reqBody.put("companionUrls", companionUrls);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildPairApprovalRequest", err);
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");

        String effectiveReqId = requestId;
        String effectiveCode = resolvedVerifyCode;
        try {
            ExoRemoteClient.HttpWireResponse initResp = ExoRemoteClient.executeHttpRequest(
                    ctx, base + "/remote/mobile/pair/request", "POST", headers,
                    reqBody.toString().getBytes(StandardCharsets.UTF_8), 2500, 5000);
            JSONObject initJson = ExoRemoteClient.parseJsonSafe(initResp.body);
            if (initResp.code < 200 || initResp.code >= 300
                    || (initJson != null && initJson.has("ok") && !initJson.optBoolean("ok", true))) {
                String err = initJson != null
                        ? ExoRemoteClient.firstNonEmpty(initJson.optString("error", ""), initJson.optString("message", ""), "HTTP " + initResp.code)
                        : ("HTTP " + initResp.code);
                return new ExoRemoteClient.DesktopPairResult(false, "error", effectiveReqId, effectiveCode, base, "", "", null, initResp.code, err);
            }
            if (initJson != null) {
                String serverReqId = initJson.optString("requestId", "").trim();
                if (!serverReqId.isEmpty()) effectiveReqId = serverReqId;
                String serverCode = initJson.optString("verifyCode", "").trim();
                if (!serverCode.isEmpty()) effectiveCode = serverCode;
                String initStatus = initJson.optString("status", "").trim().toLowerCase(Locale.ROOT);
                if ("approved".equals(initStatus)) {
                    return finalizeDesktopPairResponse(ctx, base, effectiveReqId, effectiveCode, initResp.code, initJson, null);
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "pairApprovalInitRequest", err);
            return new ExoRemoteClient.DesktopPairResult(false, "error", effectiveReqId, effectiveCode, base, "", "", null, -1,
                    err.getMessage() != null ? err.getMessage() : "无法连接电脑发起配对请求");
        }

        if (onPendingCodeCallback != null) {
            try {
                onPendingCodeCallback.accept(effectiveCode);
            } catch (Throwable cbErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "pairPendingCodeCallback", cbErr);
            }
        }

        long safePollMs = Math.max(20L, pollIntervalMs);
        long safeMaxMs = Math.max(safePollMs, maxWaitMs);
        long deadline = System.currentTimeMillis() + safeMaxMs;
        String statusUrl = base + "/remote/mobile/pair/status?requestId=" + ExoRemoteClient.encodeQueryParam(effectiveReqId);

        while (System.currentTimeMillis() < deadline) {
            if (cancelFlag != null && cancelFlag.get()) {
                return new ExoRemoteClient.DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
            }
            long sleepUntil = Math.min(deadline, System.currentTimeMillis() + safePollMs);
            while (System.currentTimeMillis() < sleepUntil) {
                if (cancelFlag != null && cancelFlag.get()) {
                    return new ExoRemoteClient.DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
                }
                long slice = Math.min(150L, sleepUntil - System.currentTimeMillis());
                if (slice <= 0) break;
                try {
                    Thread.sleep(slice);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return new ExoRemoteClient.DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
                }
            }
            if (cancelFlag != null && cancelFlag.get()) {
                return new ExoRemoteClient.DesktopPairResult(false, "cancelled", effectiveReqId, effectiveCode, base, "", "", null, 0, "已取消等待");
            }
            try {
                ExoRemoteClient.HttpWireResponse pollResp = ExoRemoteClient.executeHttpRequest(
                        ctx, statusUrl, "GET", null, null, 1800, 3000);
                JSONObject pollJson = ExoRemoteClient.parseJsonSafe(pollResp.body);
                if (pollJson == null) {
                    if (pollResp.code == 404 || pollResp.code == 410) {
                        return new ExoRemoteClient.DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "配对请求已超时失效");
                    }
                    continue;
                }
                String st = pollJson.optString("status", "").trim().toLowerCase(Locale.ROOT);
                if ("approved".equals(st)) {
                    return finalizeDesktopPairResponse(ctx, base, effectiveReqId, effectiveCode, pollResp.code, pollJson, null);
                }
                if ("rejected".equals(st)) {
                    return new ExoRemoteClient.DesktopPairResult(false, "rejected", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "电脑端已拒绝本次连接");
                }
                if ("expired".equals(st)) {
                    return new ExoRemoteClient.DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, pollResp.code, "等待确认已超时");
                }
            } catch (Throwable pollErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "pairApprovalPollStatus", pollErr);
            }
        }
        return new ExoRemoteClient.DesktopPairResult(false, "expired", effectiveReqId, effectiveCode, base, "", "", null, 0, "等待电脑确认已超时（60 秒）");
    }

    static ExoRemoteClient.DesktopPairResult pairWithDesktopCode(Context ctx, String baseUrl, String sixDigitCode) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "隐私隐身模式已开启，请先退出隐身后再配对");
        }
        String cleanCode = sixDigitCode != null ? sixDigitCode.replaceAll("\\s+", "") : "";
        if (!cleanCode.matches("^\\d{6}$")) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", "", "", "", null, 400,
                    "请输入电脑屏幕上显示的 6 位数字配对码");
        }
        String base = ExoRemoteClient.normalizeExoBaseUrl(baseUrl);
        if (base.isEmpty()) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", "", "", "", null, -1,
                    "未找到电脑端地址，请先点击自动搜寻电脑");
        }

        String deviceId = ExoRemoteClient.resolveLocalDeviceId(ctx);
        String deviceName = ExoRemoteClient.resolveLocalDeviceName();
        int activePort = MobileCompanionServer.getActivePort();
        int companionPort = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray companionUrls = MobileCompanionServer.collectCompanionUrls(companionPort);

        JSONObject reqBody = new JSONObject();
        try {
            reqBody.put("pairingCode", cleanCode);
            reqBody.put("deviceId", deviceId);
            reqBody.put("deviceName", deviceName);
            reqBody.put("companionPort", companionPort);
            reqBody.put("companionUrls", companionUrls);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildPairCodeBody", err);
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("x-workbench-remote", "1");

        try {
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, base + "/remote/mobile/pair/code", "POST", headers,
                    reqBody.toString().getBytes(StandardCharsets.UTF_8), 2500, 6000);
            JSONObject json = ExoRemoteClient.parseJsonSafe(resp.body);
            if (resp.code < 200 || resp.code >= 300
                    || json == null
                    || (json.has("ok") && !json.optBoolean("ok", false))) {
                String err = json != null
                        ? ExoRemoteClient.firstNonEmpty(json.optString("error", ""), json.optString("message", ""), "HTTP " + resp.code)
                        : ("HTTP " + resp.code);
                return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", base, "", "", null, resp.code, err);
            }
            return finalizeDesktopPairResponse(ctx, base, "", "", resp.code, json, cleanCode);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "pairWithDesktopCode", err);
            return new ExoRemoteClient.DesktopPairResult(false, "error", "", "", base, "", "", null, -1,
                    err.getMessage() != null ? err.getMessage() : "连接电脑校验配对码失败");
        }
    }

    private static ExoRemoteClient.DesktopPairResult finalizeDesktopPairResponse(
            Context ctx,
            String fallbackBase,
            String requestId,
            String verifyCode,
            int httpCode,
            JSONObject json,
            String forbiddenRawCode
    ) {
        JSONObject dataObj = json != null ? json.optJSONObject("data") : null;
        String hubToken = ExoRemoteClient.firstNonEmpty(
                json != null ? json.optString("hubToken", "") : "",
                json != null ? json.optString("token", "") : "",
                json != null ? json.optString("bearerToken", "") : "",
                dataObj != null ? dataObj.optString("hubToken", "") : "",
                dataObj != null ? dataObj.optString("token", "") : "");
        if (hubToken.isEmpty()
                || (forbiddenRawCode != null && !forbiddenRawCode.isEmpty() && forbiddenRawCode.equals(hubToken))
                || hubToken.matches("^\\d{6}$")) {
            return new ExoRemoteClient.DesktopPairResult(false, "error", requestId, verifyCode, fallbackBase, "", "", null, httpCode,
                    "电脑端未返回有效的配对访问密钥");
        }

        String rawPrimary = ExoRemoteClient.firstNonEmpty(
                json != null ? json.optString("hubUrl", "") : "",
                json != null ? json.optString("apiBase", "") : "",
                json != null ? json.optString("url", "") : "",
                dataObj != null ? dataObj.optString("hubUrl", "") : "",
                dataObj != null ? dataObj.optString("apiBase", "") : "");
        String primaryUrl = !rawPrimary.isEmpty() ? ExoRemoteClient.normalizeExoBaseUrl(rawPrimary) : "";

        Set<String> allUrls = new LinkedHashSet<>();
        if (!fallbackBase.isEmpty()) allUrls.add(fallbackBase);
        if (!primaryUrl.isEmpty()) allUrls.add(primaryUrl);
        for (String key : new String[]{"hubUrls", "candidateUrls", "urls"}) {
            JSONArray arr = json != null ? json.optJSONArray(key) : null;
            if (arr == null && dataObj != null) arr = dataObj.optJSONArray(key);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String norm = ExoRemoteClient.normalizeExoBaseUrl(arr.optString(i, ""));
                    if (!norm.isEmpty()) allUrls.add(norm);
                }
            }
        }
        String effectiveBase = !fallbackBase.isEmpty()
                ? fallbackBase
                : (!primaryUrl.isEmpty() ? primaryUrl : (allUrls.isEmpty() ? "" : allUrls.iterator().next()));
        String desktopName = ExoRemoteClient.firstNonEmpty(
                json != null ? json.optString("desktopName", "") : "",
                json != null ? json.optString("hostName", "") : "",
                json != null ? json.optString("name", "") : "",
                dataObj != null ? dataObj.optString("desktopName", "") : "");
        String workspaceDir = ExoRemoteClient.firstNonEmpty(
                json != null ? json.optString("workspaceDir", "") : "",
                json != null ? json.optString("workspace", "") : "",
                dataObj != null ? dataObj.optString("workspaceDir", "") : "");

        List<String> urlList = new ArrayList<>(allUrls);
        if (ctx != null) {
            if (!urlList.isEmpty()) {
                mergeAndSaveCandidateUrls(ctx, urlList);
            }
            ConfigManager.saveHubConfig(ctx, effectiveBase, hubToken, workspaceDir.isEmpty() ? null : workspaceDir,
                    desktopName.isEmpty() ? null : desktopName);
            ConfigManager.setHubLastOnlineAt(ctx, System.currentTimeMillis());
            ExoRemoteClient.BootstrapBundleResult inlineBundle = hasExplicitBootstrapBundle(json)
                    ? applyBootstrapBundle(ctx, json)
                    : null;
            if ((inlineBundle == null || !inlineBundle.applied)
                    && (ConfigManager.getHubUrl(ctx).isEmpty()
                    || !RemoteWebChannelManager.loadConfig(ctx).hasValidUrl())) {
                maybeSyncBootstrapBundleSilentlyAsync(ctx, effectiveBase, hubToken);
            }
            ExoRemoteClient.lastDiscoveryNeedsAuth = false;
            ExoRemoteClient.lastDiscoveredHubUrl = effectiveBase;
            if (!ConfigManager.isCleanShieldStealthActive(ctx)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(ctx);
            }
            CommandCoordinator.notifyConfigUpdated();
        }
        return new ExoRemoteClient.DesktopPairResult(true, "approved", requestId, verifyCode, effectiveBase, hubToken,
                desktopName, urlList, httpCode, "");
    }

    static ExoRemoteClient.PairingParseResult parsePairingPayload(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return new ExoRemoteClient.PairingParseResult(false, "", "", "", "", "", "", null, "输入内容为空");
        }
        String trimmed = rawInput.trim();
        if (trimmed.matches("^\\d{6}$")) {
            return new ExoRemoteClient.PairingParseResult(true, "pairing_code", "", "", "", "", trimmed, null, "");
        }

        // 1. JSON payload from dsh-exoskeleton / companion pair
        if (trimmed.startsWith("{")) {
            try {
                JSONObject j = new JSONObject(trimmed);
                String rawUrl = ExoRemoteClient.firstNonEmpty(
                        j.optString("hubUrl", ""),
                        j.optString("apiBase", ""),
                        j.optString("url", ""),
                        j.optString("companionUrl", ""));
                String hubToken = ExoRemoteClient.firstNonEmpty(
                        j.optString("hubToken", ""),
                        j.optString("token", ""),
                        j.optString("bearerToken", ""));
                String workspace = ExoRemoteClient.firstNonEmpty(
                        j.optString("workspaceDir", ""),
                        j.optString("workspace", ""));
                String desktopName = j.optString("desktopName", "").trim();
                String pairingCode = ExoRemoteClient.firstNonEmpty(
                        j.optString("pairingCode", ""),
                        j.optString("code", ""));
                Set<String> cands = new LinkedHashSet<>();
                String normPrimary = ExoRemoteClient.normalizeExoBaseUrl(rawUrl);
                if (!normPrimary.isEmpty()) cands.add(normPrimary);
                for (String arrKey : new String[]{"hubUrls", "candidateUrls", "urls"}) {
                    JSONArray arr = j.optJSONArray(arrKey);
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String norm = ExoRemoteClient.normalizeExoBaseUrl(arr.optString(i, ""));
                            if (!norm.isEmpty()) cands.add(norm);
                        }
                    }
                }
                if (normPrimary.isEmpty() && !cands.isEmpty()) {
                    normPrimary = cands.iterator().next();
                }
                if (normPrimary.isEmpty() && hubToken.isEmpty() && cands.isEmpty() && pairingCode.isEmpty()) {
                    return new ExoRemoteClient.PairingParseResult(false, "json", "", "", "", "", "", null, "配对内容里未找到有效的电脑连接地址或密钥");
                }
                return new ExoRemoteClient.PairingParseResult(true, "json", normPrimary, hubToken, workspace, desktopName,
                        pairingCode, new ArrayList<>(cands), "");
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "parsePairingJsonPayload", err);
            }
        }

        // 2. Single URL or custom scheme URI
        if (!trimmed.contains("\n") && (trimmed.startsWith("http://") || trimmed.startsWith("https://")
                || trimmed.startsWith("dsh-exoskeleton://") || trimmed.startsWith("shellmind://"))) {
            ExoRemoteClient.PairingParseResult uriRes = parseSinglePairingUri(trimmed);
            if (uriRes != null && uriRes.ok) {
                return uriRes;
            }
        }

        // 3. Multi-line AI Bootstrap Card markdown
        Set<String> cardUrls = new LinkedHashSet<>();
        String extractedToken = "";
        String extractedWs = "";
        String extractedCode = "";

        Matcher bearerMatcher = Pattern.compile("(?i)Authorization\\s*:\\s*Bearer\\s+([^\\s`\"'<>]+)").matcher(trimmed);
        if (bearerMatcher.find()) {
            String tok = bearerMatcher.group(1).trim();
            if (!tok.isEmpty() && !tok.startsWith("<")) {
                extractedToken = tok;
            }
        }
        Matcher urlMatcher = Pattern.compile("https?://[^\\s\\)\\]\"'<>]+").matcher(trimmed);
        while (urlMatcher.find()) {
            String foundUrl = urlMatcher.group();
            ExoRemoteClient.PairingParseResult sub = parseSinglePairingUri(foundUrl);
            if (sub != null && sub.ok) {
                if (!sub.hubUrl.isEmpty()) cardUrls.add(sub.hubUrl);
                cardUrls.addAll(sub.candidateUrls);
                if (extractedToken.isEmpty() && !sub.hubToken.isEmpty()) extractedToken = sub.hubToken;
                if (extractedWs.isEmpty() && !sub.workspaceDir.isEmpty()) extractedWs = sub.workspaceDir;
                if (extractedCode.isEmpty() && !sub.pairingCode.isEmpty()) extractedCode = sub.pairingCode;
            }
        }
        if (!cardUrls.isEmpty() || !extractedToken.isEmpty()) {
            String primary = cardUrls.isEmpty() ? "" : cardUrls.iterator().next();
            return new ExoRemoteClient.PairingParseResult(true, "bootstrap_card", primary, extractedToken, extractedWs,
                    "", extractedCode, new ArrayList<>(cardUrls), "");
        }

        return new ExoRemoteClient.PairingParseResult(false, "", "", "", "", "", "", null,
                "未识别到有效配对信息（请复制电脑端生成的配对口令、连接链接或连接话术）");
    }

    private static ExoRemoteClient.PairingParseResult parseSinglePairingUri(String rawUri) {
        try {
            String trimmed = rawUri.trim();
            String query = "";
            String fragment = "";
            int hashIdx = trimmed.indexOf('#');
            String noFrag = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
            if (hashIdx >= 0 && hashIdx + 1 < trimmed.length()) {
                fragment = trimmed.substring(hashIdx + 1);
            }
            int qIdx = noFrag.indexOf('?');
            String basePart = qIdx >= 0 ? noFrag.substring(0, qIdx) : noFrag;
            if (qIdx >= 0 && qIdx + 1 < noFrag.length()) {
                query = noFrag.substring(qIdx + 1);
            }

            Map<String, String> params = new LinkedHashMap<>();
            parseQueryIntoMap(query, params);
            parseQueryIntoMap(fragment, params);

            String token = ExoRemoteClient.firstNonEmpty(params.get("hubToken"), params.get("token"), params.get("auth"));
            String ws = ExoRemoteClient.firstNonEmpty(params.get("workspaceDir"), params.get("workspace"));
            String desktopName = ExoRemoteClient.firstNonEmpty(params.get("desktopName"), params.get("name"));
            String pairCode = ExoRemoteClient.firstNonEmpty(params.get("pairingCode"), params.get("code"));
            String explicitHub = ExoRemoteClient.firstNonEmpty(params.get("hubUrl"), params.get("apiBase"), params.get("url"));

            Set<String> cands = new LinkedHashSet<>();
            String normHub = ExoRemoteClient.normalizeExoBaseUrl(explicitHub);
            if (!normHub.isEmpty()) cands.add(normHub);
            if (basePart.startsWith("http://") || basePart.startsWith("https://")) {
                String normSelf = ExoRemoteClient.normalizeExoBaseUrl(basePart);
                if (!normSelf.isEmpty()) {
                    if (normHub.isEmpty()) normHub = normSelf;
                    cands.add(normSelf);
                }
            }
            if (normHub.isEmpty() && token.isEmpty() && pairCode.isEmpty()) {
                return null;
            }
            return new ExoRemoteClient.PairingParseResult(true, "uri", normHub, token, ws, desktopName, pairCode,
                    new ArrayList<>(cands), "");
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "parseSinglePairingUri", err);
            return null;
        }
    }

    private static void parseQueryIntoMap(String rawQuery, Map<String, String> out) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return;
        for (String pair : rawQuery.split("&")) {
            if (pair == null || pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) {
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8").trim();
                    String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                    if (!k.isEmpty() && !v.isEmpty()) out.put(k, v);
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "parseQueryParam", err);
            }
        }
    }

    static void applyPairingPayload(Context ctx, ExoRemoteClient.PairingParseResult parsed) {
        if (ctx == null || parsed == null || !parsed.ok) return;
        String urlToSave = !parsed.hubUrl.isEmpty() ? parsed.hubUrl : null;
        String tokenToSave = !parsed.hubToken.isEmpty() ? parsed.hubToken : null;
        String wsToSave = !parsed.workspaceDir.isEmpty() ? parsed.workspaceDir : null;
        ConfigManager.saveExoPairing(ctx, urlToSave, tokenToSave, wsToSave);
        if (!parsed.desktopName.isEmpty()) {
            ConfigManager.prefs(ctx).edit().putString("hub_desktop_name", parsed.desktopName).apply();
        }
        if (!parsed.candidateUrls.isEmpty()) {
            mergeAndSaveCandidateUrls(ctx, parsed.candidateUrls);
        }
    }

    // ==================== 一次连接/USB 整包灌入 (Bootstrap Bundle v4.1.0) ====================

    static boolean hasExplicitBootstrapBundle(JSONObject obj) {
        if (obj == null) return false;
        if (obj.optJSONObject("bootstrapBundle") != null) return true;
        JSONObject dataObj = obj.optJSONObject("data");
        if (dataObj != null && (dataObj.optJSONObject("bootstrapBundle") != null
                || hasDirectBootstrapKeys(dataObj))) {
            return true;
        }
        return hasDirectBootstrapKeys(obj);
    }

    private static boolean hasDirectBootstrapKeys(JSONObject obj) {
        if (obj == null) return false;
        return !obj.optString("lanUrl", "").trim().isEmpty()
                || !obj.optString("wirelessUrl", "").trim().isEmpty()
                || !obj.optString("apiToken", "").trim().isEmpty()
                || !obj.optString("remoteWebUrl", "").trim().isEmpty()
                || !obj.optString("remoteChannelUrl", "").trim().isEmpty();
    }

    private static String pickBootstrapString(
            JSONObject primary, JSONObject secondary, JSONObject root, String... keys) {
        if (keys == null) return "";
        JSONObject[] sources = new JSONObject[]{primary, secondary, root};
        for (JSONObject src : sources) {
            if (src == null) continue;
            for (String key : keys) {
                String val = src.optString(key, "").trim();
                if (!val.isEmpty()) return val;
            }
        }
        return "";
    }

    private static boolean pickBootstrapBoolean(
            JSONObject primary, JSONObject secondary, JSONObject root, String... keys) {
        if (keys == null) return false;
        JSONObject[] sources = new JSONObject[]{primary, secondary, root};
        for (JSONObject src : sources) {
            if (src == null) continue;
            for (String key : keys) {
                if (src.has(key) && src.optBoolean(key, false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectNormalizedBundleUrls(Set<String> out, JSONObject src) {
        if (src == null || out == null) return;
        for (String key : new String[]{
                "lanUrl", "wirelessUrl", "hubLanUrl", "lanBaseUrl", "hubUrl", "apiBase", "url"}) {
            String raw = src.optString(key, "").trim();
            if (!raw.isEmpty()) {
                String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
                if (!norm.isEmpty()) out.add(norm);
            }
        }
        for (String arrKey : new String[]{"lanUrls", "wirelessUrls", "hubUrls", "candidateUrls", "urls"}) {
            JSONArray arr = src.optJSONArray(arrKey);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                String raw = arr.optString(i, "").trim();
                if (!raw.isEmpty()) {
                    String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
                    if (!norm.isEmpty()) out.add(norm);
                }
            }
        }
    }

    static ExoRemoteClient.BootstrapBundleResult applyBootstrapBundle(Context ctx, JSONObject bundle) {
        if (ctx == null || bundle == null) {
            return new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        JSONObject dataObj = bundle.optJSONObject("data");
        JSONObject inner = bundle.optJSONObject("bootstrapBundle");
        if (inner == null && dataObj != null) {
            inner = dataObj.optJSONObject("bootstrapBundle");
        }
        if (inner == null) {
            inner = bundle;
        }

        boolean applied = false;

        // 1. 无线局域网地址与候选地址池（严格排除 127.0.0.1 回环）
        Set<String> allUrls = new LinkedHashSet<>();
        collectNormalizedBundleUrls(allUrls, inner);
        if (dataObj != null && dataObj != inner) {
            collectNormalizedBundleUrls(allUrls, dataObj);
        }
        if (bundle != inner) {
            collectNormalizedBundleUrls(allUrls, bundle);
        }

        String explicitLan = ExoRemoteClient.normalizeExoBaseUrl(pickBootstrapString(
                inner, dataObj, bundle, "lanUrl", "wirelessUrl", "hubLanUrl", "lanBaseUrl"));
        String resolvedLanUrl = "";
        if (!explicitLan.isEmpty() && !ConfigManager.isUsbLoopbackUrl(explicitLan)) {
            resolvedLanUrl = explicitLan;
        } else {
            String fallbackHub = ExoRemoteClient.normalizeExoBaseUrl(pickBootstrapString(
                    inner, dataObj, bundle, "hubUrl", "apiBase"));
            if (!fallbackHub.isEmpty() && !ConfigManager.isUsbLoopbackUrl(fallbackHub)) {
                resolvedLanUrl = fallbackHub;
            } else {
                for (String u : allUrls) {
                    if (!ConfigManager.isUsbLoopbackUrl(u)) {
                        resolvedLanUrl = u;
                        break;
                    }
                }
            }
        }
        if (!allUrls.isEmpty()) {
            mergeAndSaveCandidateUrls(ctx, new ArrayList<>(allUrls));
        }
        if (!resolvedLanUrl.isEmpty()) {
            ConfigManager.setHubUrl(ctx, resolvedLanUrl);
            applied = true;
        }

        // 2. 长期通信凭据（严禁把 6 位临时配对码当成长期 Token 写入）
        String apiToken = pickBootstrapString(
                inner, dataObj, bundle, "apiToken", "hubToken", "token", "bearerToken");
        boolean tokenUpdated = false;
        if (!apiToken.isEmpty() && !apiToken.matches("^\\d{6}$")) {
            ConfigManager.saveHubConfig(ctx, null, apiToken, null, null);
            tokenUpdated = true;
            applied = true;
        }

        // 3. 电脑可读名称与工作区
        String resolvedHostName = pickBootstrapString(
                inner, dataObj, bundle, "hostName", "desktopName", "machineName", "computerName");
        if (!resolvedHostName.isEmpty()) {
            ConfigManager.saveDesktopName(ctx, resolvedHostName);
            applied = true;
        }
        String workspaceDir = pickBootstrapString(inner, dataObj, bundle, "workspaceDir", "workspace");
        if (!workspaceDir.isEmpty()) {
            ConfigManager.saveHubConfig(ctx, null, null, workspaceDir, null);
        }

        // 4. 合法 https:// 远程通道地址
        String rawRemoteWebUrl = pickBootstrapString(
                inner, dataObj, bundle, "remoteWebUrl", "remoteChannelUrl", "remoteUrl", "webChannelUrl");
        String rawRemoteLabel = pickBootstrapString(
                inner, dataObj, bundle, "remoteWebLabel", "remoteChannelLabel", "remoteLabel");
        boolean forceRemoteUpdate = pickBootstrapBoolean(
                inner, dataObj, bundle, "forceRemoteWebUrlUpdate", "overrideRemoteWebUrl", "replaceRemoteWebUrl");

        String appliedRemoteUrl = "";
        boolean remoteRejected = false;
        if (!rawRemoteWebUrl.isEmpty()) {
            String sanitized = RemoteWebChannelManager.sanitizeAndValidateUrl(rawRemoteWebUrl);
            boolean isHttps = !sanitized.isEmpty()
                    && sanitized.toLowerCase(Locale.ROOT).startsWith("https://");
            if (!isHttps) {
                remoteRejected = true;
            } else {
                RemoteWebChannelManager.Config existing = RemoteWebChannelManager.loadConfig(ctx);
                boolean hasExisting = existing != null && existing.hasValidUrl();
                if (!hasExisting || forceRemoteUpdate) {
                    String effectiveLabel = !rawRemoteLabel.isEmpty()
                            ? rawRemoteLabel
                            : (hasExisting && !RemoteWebChannelManager.DEFAULT_LABEL.equals(existing.effectiveLabel())
                                    ? existing.effectiveLabel()
                                    : (!resolvedHostName.isEmpty()
                                            ? resolvedHostName
                                            : RemoteWebChannelManager.DEFAULT_LABEL));
                    boolean keepRelay = existing != null && existing.relayEnabled;
                    String keepBrowser = existing != null ? existing.preferredBrowserPackage : "";
                    RemoteWebChannelManager.saveConfig(ctx, sanitized, effectiveLabel, keepRelay, keepBrowser);
                    appliedRemoteUrl = sanitized;
                    applied = true;
                }
            }
        }

        // 4.5 若包含多主机/E2EE 字段或基础配对信息，同步写入 ExoHostProfileStore
        try {
            String hostId = pickBootstrapString(inner, dataObj, bundle, "hostId", "deviceId");
            String e2eeKey = pickBootstrapString(inner, dataObj, bundle, "e2eeKey");
            String keyId = pickBootstrapString(inner, dataObj, bundle, "keyId");
            String usbUrl = pickBootstrapString(inner, dataObj, bundle, "usbUrl");
            List<String> remoteEngineUrls = new ArrayList<>();
            JSONArray remArr = inner.optJSONArray("remoteUrls");
            if (remArr == null && dataObj != null) remArr = dataObj.optJSONArray("remoteUrls");
            if (remArr == null) remArr = bundle.optJSONArray("remoteUrls");
            if (remArr != null) {
                for (int i = 0; i < remArr.length(); i++) {
                    String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(remArr.optString(i, ""));
                    if (!u.isEmpty() && !remoteEngineUrls.contains(u)) remoteEngineUrls.add(u);
                }
            }
            String singleRem = ExoE2eeCrypto.normalizeEngineOriginOrBase(
                    pickBootstrapString(inner, dataObj, bundle, "remoteEngineUrl"));
            if (!singleRem.isEmpty() && !remoteEngineUrls.contains(singleRem)) {
                remoteEngineUrls.add(singleRem);
            }
            if (!resolvedLanUrl.isEmpty() || !remoteEngineUrls.isEmpty() || !e2eeKey.isEmpty() || tokenUpdated) {
                List<String> lanEngineUrls = new ArrayList<>();
                if (!resolvedLanUrl.isEmpty()) {
                    String normLan = ExoE2eeCrypto.normalizeEngineOriginOrBase(resolvedLanUrl);
                    if (!normLan.isEmpty()) lanEngineUrls.add(normLan);
                }
                for (String u : allUrls) {
                    String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
                    if (!norm.isEmpty() && !ConfigManager.isUsbLoopbackUrl(norm)
                            && ExoRemoteClient.isRfc1918PrivateLanHost(norm) && !lanEngineUrls.contains(norm)) {
                        lanEngineUrls.add(norm);
                    }
                }
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(ctx);
                String targetHostId = !hostId.isEmpty()
                        ? hostId
                        : (cur != null ? cur.hostId : "legacy-default");
                String effectiveName = !resolvedHostName.isEmpty()
                        ? resolvedHostName
                        : (cur != null ? cur.hostName : ExoHostProfileStore.DEFAULT_HOST_NAME);
                ExoHostProfileStore.HostProfile synced = new ExoHostProfileStore.HostProfile(
                        targetHostId,
                        effectiveName,
                        usbUrl,
                        lanEngineUrls,
                        remoteEngineUrls,
                        tokenUpdated ? apiToken : "",
                        ExoE2eeCrypto.isValidKeyBase64(e2eeKey) ? e2eeKey : "",
                        ExoE2eeCrypto.isValidKeyId(keyId) ? keyId : "",
                        cur != null ? cur.selectedAgentHostId : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID,
                        cur != null ? cur.selectedAgentHostName : ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                        cur != null ? cur.lastActiveChannel : ExoHostProfileStore.CHANNEL_OFFLINE,
                        cur != null ? cur.lastOnlineAtMs : 0L
                );
                ExoHostProfileStore.upsertHost(ctx, synced, true);
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "syncBootstrapHostProfile", err);
        }

        if (applied) {
            try {
                CommandCoordinator.notifyConfigUpdated();
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "notifyConfigUpdatedAfterBootstrap", err);
            }
        }

        return new ExoRemoteClient.BootstrapBundleResult(
                applied,
                resolvedLanUrl,
                tokenUpdated,
                resolvedHostName,
                appliedRemoteUrl,
                remoteRejected,
                200
        );
    }

    static ExoRemoteClient.BootstrapBundleResult fetchAndApplyBootstrapBundle(
            Context ctx, String hubBaseUrl, String token) {
        if (ctx == null) {
            return new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        String base = ExoRemoteClient.normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) {
            return new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, 0);
        }
        String endpoint = base + "/mobile/bootstrap-bundle";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("x-workbench-remote", "1");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, endpoint, "GET", headers, null, 1500, 2500);
            if (resp.code >= 200 && resp.code < 300) {
                JSONObject json = ExoRemoteClient.parseJsonSafe(resp.body);
                if (json != null) {
                    ExoRemoteClient.BootstrapBundleResult appliedRes = applyBootstrapBundle(ctx, json);
                    return new ExoRemoteClient.BootstrapBundleResult(
                            appliedRes.applied,
                            appliedRes.lanUrl,
                            appliedRes.tokenUpdated,
                            appliedRes.desktopName,
                            appliedRes.remoteWebUrl,
                            appliedRes.remoteWebUrlRejected,
                            resp.code
                    );
                }
            }
            return new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, resp.code);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "fetchAndApplyBootstrapBundle", err);
            return new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, -1);
        }
    }

    static void fetchAndApplyBootstrapBundleAsync(
            Context ctx,
            String hubBaseUrl,
            String token,
            java.util.function.Consumer<ExoRemoteClient.BootstrapBundleResult> callback
    ) {
        if (ctx == null) {
            if (callback != null) {
                try {
                    callback.accept(new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, 0));
                } catch (Throwable cbErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "bootstrapNullCtxCallback", cbErr);
                }
            }
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String base = ExoRemoteClient.normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) {
            if (callback != null) {
                try {
                    callback.accept(new ExoRemoteClient.BootstrapBundleResult(false, "", false, "", "", false, 0));
                } catch (Throwable cbErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "bootstrapEmptyBaseCallback", cbErr);
                }
            }
            return;
        }
        final String safeToken = token != null ? token.trim() : "";
        ExoRemoteClient.BOOTSTRAP_SYNC_EXECUTOR.execute(() -> {
            ExoRemoteClient.BootstrapBundleResult res = fetchAndApplyBootstrapBundle(app, base, safeToken);
            if (callback != null) {
                try {
                    callback.accept(res);
                } catch (Throwable cbErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "bootstrapAsyncCallback", cbErr);
                }
            }
        });
    }

    static void maybeSyncBootstrapBundleSilentlyAsync(Context ctx, String hubBaseUrl, String token) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) return;
        String base = ExoRemoteClient.normalizeExoBaseUrl(hubBaseUrl);
        if (base.isEmpty()) return;
        long now = System.currentTimeMillis();
        Long last = ExoRemoteClient.LAST_BOOTSTRAP_SYNC_MS.get(base);
        if (last != null && (now - last) < ExoRemoteClient.BOOTSTRAP_SILENT_SYNC_COOLDOWN_MS) {
            return;
        }
        ExoRemoteClient.LAST_BOOTSTRAP_SYNC_MS.put(base, now);
        fetchAndApplyBootstrapBundleAsync(ctx, base, token, null);
    }

    // ==================== UDP 8956 热点/Wi-Fi 零延迟发现与已配对自动重连 ====================

    static String buildExoDiscoverPacket(String nonce) {
        String safeNonce = (nonce != null && !nonce.trim().isEmpty())
                ? nonce.trim() : ExoE2eeCrypto.generateRandomNonceHex();
        JSONObject obj = new JSONObject();
        try {
            obj.put("type", "exo_discover");
            obj.put("v", 1);
            obj.put("nonce", safeNonce);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildExoDiscoverPacket", err);
        }
        return obj.toString();
    }

    static ExoRemoteClient.DiscoveredEngineHost parseExoDiscoverAck(
            String jsonBody, String senderIp, String expectedNonce) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) return null;
        JSONObject obj = ExoRemoteClient.parseJsonSafe(jsonBody);
        if (obj == null) return null;
        String type = obj.optString("type", "").trim();
        if (!"exo_discover_ack".equals(type)) return null;
        String ackNonce = obj.optString("nonce", "").trim();
        if (expectedNonce != null && !expectedNonce.trim().isEmpty() && !ackNonce.isEmpty()
                && !expectedNonce.trim().equals(ackNonce)) {
            return null;
        }

        String hostId = obj.optString("hostId", "").trim();
        String hostName = obj.optString("hostName", obj.optString("desktopName", "")).trim();
        String keyId = obj.optString("keyId", "").trim().toLowerCase(Locale.ROOT);
        String usbUrl = ExoE2eeCrypto.normalizeEngineOriginOrBase(obj.optString("usbUrl", ""));

        Set<String> lanSet = new LinkedHashSet<>();
        JSONArray lanArr = obj.optJSONArray("lanUrls");
        if (lanArr != null) {
            for (int i = 0; i < lanArr.length(); i++) {
                String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(lanArr.optString(i, ""));
                if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) lanSet.add(u);
            }
        }
        int port = obj.optInt("port", 0);
        if (senderIp != null && !senderIp.trim().isEmpty() && ExoRemoteClient.isLocalOrVirtualLanHost(senderIp)) {
            int p = port > 0 ? port : ExoRemoteClient.DEFAULT_ENGINE_PORT;
            String fromSender = "http://" + senderIp.trim() + ":" + p;
            if (lanSet.isEmpty()) {
                lanSet.add(fromSender);
            }
        }

        Set<String> remSet = new LinkedHashSet<>();
        JSONArray remArr = obj.optJSONArray("remoteUrls");
        if (remArr != null) {
            for (int i = 0; i < remArr.length(); i++) {
                String u = ExoE2eeCrypto.normalizeEngineOriginOrBase(remArr.optString(i, ""));
                if (!u.isEmpty() && !ConfigManager.isUsbLoopbackUrl(u)) remSet.add(u);
            }
        }

        if (lanSet.isEmpty() && remSet.isEmpty() && hostId.isEmpty()) return null;
        return new ExoRemoteClient.DiscoveredEngineHost(
                hostId,
                hostName,
                keyId,
                new ArrayList<>(lanSet),
                usbUrl,
                new ArrayList<>(remSet),
                senderIp
        );
    }

    static List<ExoRemoteClient.DiscoveredEngineHost> discoverEnginesViaUdp8956(Context ctx, int timeoutMs) {
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) {
            return Collections.emptyList();
        }
        int effectiveTimeout = Math.max(300, Math.min(3000, timeoutMs));
        String nonce = ExoE2eeCrypto.generateRandomNonceHex();
        byte[] packetBytes = buildExoDiscoverPacket(nonce).getBytes(StandardCharsets.UTF_8);
        Map<String, ExoRemoteClient.DiscoveredEngineHost> deduped = new LinkedHashMap<>();

        List<ExoRemoteClient.LocalLanInterface> ifaces = ExoRemoteClient.listActiveLocalLanInterfaces();
        Set<String> selfIps = new LinkedHashSet<>();
        for (ExoRemoteClient.LocalLanInterface li : ifaces) {
            if (li.inet4 != null) selfIps.add(li.inet4.getHostAddress());
        }

        // 1. 按网卡绑定发送子网广播（热点 SoftAP + VPN 开启时直穿热点网段，不被 TUN 吞掉）
        int perSocketTimeout = ifaces.isEmpty()
                ? effectiveTimeout
                : Math.max(350, effectiveTimeout / Math.max(1, Math.min(3, ifaces.size() + 1)));

        for (ExoRemoteClient.LocalLanInterface li : ifaces) {
            if (li.inet4 == null) continue;
            try (DatagramSocket ds = new DatagramSocket(new InetSocketAddress(li.inet4, 0))) {
                ds.setBroadcast(true);
                ds.setSoTimeout(220);
                if (li.broadcast != null) {
                    ds.send(new DatagramPacket(packetBytes, packetBytes.length, li.broadcast, ExoRemoteClient.EXO_UDP_DISCOVERY_PORT));
                }
                try {
                    ds.send(new DatagramPacket(packetBytes, packetBytes.length,
                            InetAddress.getByName("255.255.255.255"), ExoRemoteClient.EXO_UDP_DISCOVERY_PORT));
                } catch (Throwable bcastErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "udp8956GlobalBcast:" + li.name, bcastErr);
                }
                collectUdp8956Replies(ds, nonce, selfIps, perSocketTimeout, deduped);
            } catch (Throwable sockErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "udp8956IfaceSocket:" + li.name, sockErr);
            }
        }

        // 2. 兜底通用套接字发往 255.255.255.255
        if (deduped.isEmpty()) {
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true);
                bindDatagramSocketToPhysicalLan(ctx, ds);
                ds.setSoTimeout(250);
                for (InetAddress bcast : collectBroadcastAddresses()) {
                    try {
                        ds.send(new DatagramPacket(packetBytes, packetBytes.length, bcast, ExoRemoteClient.EXO_UDP_DISCOVERY_PORT));
                    } catch (Throwable sendErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "udp8956FallbackSend", sendErr);
                    }
                }
                collectUdp8956Replies(ds, nonce, selfIps, Math.min(effectiveTimeout, 800), deduped);
            } catch (Throwable sockErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "udp8956FallbackSocket", sockErr);
            }
        }

        List<ExoRemoteClient.DiscoveredEngineHost> result = new ArrayList<>(deduped.values());
        ExoRemoteClient.lastDiscoveredEngineHosts = Collections.unmodifiableList(result);
        if (!result.isEmpty() && !result.get(0).primaryLanUrl().isEmpty()) {
            ExoRemoteClient.lastDiscoveredHubUrl = ExoRemoteClient.normalizeExoBaseUrl(result.get(0).primaryLanUrl());
        }
        return result;
    }

    private static void collectUdp8956Replies(
            DatagramSocket ds,
            String nonce,
            Set<String> selfIps,
            int budgetMs,
            Map<String, ExoRemoteClient.DiscoveredEngineHost> out
    ) {
        long deadline = System.currentTimeMillis() + budgetMs;
        byte[] buf = new byte[4096];
        while (System.currentTimeMillis() < deadline) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                ds.receive(pkt);
                String senderIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                if (!senderIp.isEmpty() && selfIps.contains(senderIp)) continue;
                String body = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                ExoRemoteClient.DiscoveredEngineHost host = parseExoDiscoverAck(body, senderIp, nonce);
                if (host != null) {
                    String key = !host.hostId.isEmpty() ? host.hostId : (!host.primaryLanUrl().isEmpty() ? host.primaryLanUrl() : senderIp);
                    out.put(key, host);
                }
            } catch (java.net.SocketTimeoutException timeout) {
                // Expected receive slice timeout until budgetMs expires
            } catch (Throwable recvErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "collectUdp8956Replies", recvErr);
                break;
            }
        }
    }

    static ExoHostProfileStore.HostProfile matchAndMergeDiscoveredHost(
            Context ctx, ExoRemoteClient.DiscoveredEngineHost discovered) {
        if (ctx == null || discovered == null) return null;
        List<ExoHostProfileStore.HostProfile> savedList = ExoHostProfileStore.listHosts(ctx);
        ExoHostProfileStore.HostProfile matched = null;
        for (ExoHostProfileStore.HostProfile saved : savedList) {
            if (!discovered.hostId.isEmpty() && discovered.hostId.equals(saved.hostId)) {
                matched = saved;
                break;
            }
            if (!discovered.keyId.isEmpty() && !saved.keyId.isEmpty()
                    && discovered.keyId.equalsIgnoreCase(saved.keyId)) {
                matched = saved;
                break;
            }
        }
        if (matched == null && savedList.size() == 1) {
            ExoHostProfileStore.HostProfile only = savedList.get(0);
            if ("legacy-default".equals(only.hostId)
                    || (!discovered.hostName.isEmpty() && discovered.hostName.equalsIgnoreCase(only.hostName))) {
                matched = only;
            }
        }
        if (matched == null) return null;

        ExoHostProfileStore.HostProfile patch = new ExoHostProfileStore.HostProfile(
                matched.hostId,
                !discovered.hostName.isEmpty() ? discovered.hostName : matched.hostName,
                !discovered.usbUrl.isEmpty() ? discovered.usbUrl : matched.usbUrl,
                discovered.lanUrls,
                discovered.remoteUrls,
                "",
                "",
                "",
                matched.selectedAgentHostId,
                matched.selectedAgentHostName,
                matched.lastActiveChannel,
                matched.lastOnlineAtMs
        );
        // 局域网自动发现仅更新匹配主机的候选地址，严禁擅自 makeActive=true 强切用户当前选定的电脑！
        return ExoHostProfileStore.upsertHost(ctx, patch, false);
    }

    static ExoRemoteClient.AutoReconnectResult discoverAndAutoReconnectEngines(Context ctx) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.AutoReconnectResult(false, null, null, Collections.emptyList());
        }
        List<ExoRemoteClient.DiscoveredEngineHost> discovered = discoverEnginesViaUdp8956(ctx, 1200);
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(ctx);
        String activeId = activeHost != null ? activeHost.hostId : "";
        String activeKeyId = activeHost != null ? activeHost.keyId : "";

        // 优先合并全部发现到的已配对主机的最新 LAN 地址（不强切活跃电脑），并仅对用户当前选定的电脑执行重连探活
        ExoHostProfileStore.HostProfile activeUpdated = null;
        ExoHostProfileStore.HostProfile firstUpdated = null;
        for (ExoRemoteClient.DiscoveredEngineHost d : discovered) {
            ExoHostProfileStore.HostProfile updated = matchAndMergeDiscoveredHost(ctx, d);
            if (updated == null) continue;
            if (firstUpdated == null) firstUpdated = updated;
            boolean matchesActive = !activeId.isEmpty() && activeId.equals(updated.hostId);
            if (!matchesActive && !activeKeyId.isEmpty() && activeKeyId.equalsIgnoreCase(updated.keyId)) {
                matchesActive = true;
            }
            if (matchesActive) {
                activeUpdated = updated;
            }
        }
        ExoHostProfileStore.HostProfile targetToProbe = activeUpdated != null
                ? activeUpdated
                : (activeId.isEmpty() ? firstUpdated : null);
        if (targetToProbe != null) {
            ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(ctx, targetToProbe);
            if (st.ok) {
                return new ExoRemoteClient.AutoReconnectResult(true, targetToProbe, st, discovered);
            }
        }
        return new ExoRemoteClient.AutoReconnectResult(false, null, null, discovered);
    }

    /**
     * 全通道并发探测可用配对目标（供 6 位码与电脑确认配对零前置拦截使用）：
     * 绝不因未连 Wi-Fi 就一刀切拒绝，而是同步并发探测三路通道：
     * 1. USB 反向代理（http://127.0.0.1:18956 及已有回环口）；
     * 2. 局域网已发现电脑（含实时 UDP 8956 重发现与已保存主机 LAN 地址）；
     * 3. 已保存的公网中继地址（HostProfile.customFrpUrl / remoteUrls / ConfigManager 远程候选）。
     * 返回按 USB -> LAN -> REMOTE 排序的所有可达基地址（规范化为 /api/workbench-v2）。
     */
    static List<String> discoverAllReachablePairingTargets(Context ctx, String explicitHint) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return Collections.emptyList();
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String token = ConfigManager.getHubToken(app);

        final Set<String> usbCands = new LinkedHashSet<>();
        final Set<String> lanCands = new LinkedHashSet<>();
        final Set<String> remoteCands = new LinkedHashSet<>();

        // 1) USB 反向代理候选
        if (!ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery) {
            usbCands.add("http://127.0.0.1:" + ExoRemoteClient.DEFAULT_ENGINE_PORT + "/api/workbench-v2");
        }
        String ephUsb = ExoRemoteClient.normalizeExoBaseUrl(ConfigManager.getEphemeralUsbHubUrl());
        if (!ephUsb.isEmpty()) usbCands.add(ephUsb);
        String lastUsb = ExoRemoteClient.normalizeExoBaseUrl(ExoRemoteClient.getLastDetectedUsbOrigin());
        if (!lastUsb.isEmpty()) usbCands.add(lastUsb);

        // 2) 显式提示 + 已缓存发现地址 + 已保存主机的 USB / LAN / REMOTE 地址
        classifyPairingCandidate(explicitHint, usbCands, lanCands, remoteCands);
        classifyPairingCandidate(ExoRemoteClient.getLastDiscoveredHubUrl(), usbCands, lanCands, remoteCands);
        classifyPairingCandidate(ConfigManager.getHubUrl(app), usbCands, lanCands, remoteCands);
        String savedCsv = ConfigManager.getHubCandidates(app);
        if (savedCsv != null && !savedCsv.trim().isEmpty()) {
            for (String item : savedCsv.split(",")) {
                classifyPairingCandidate(item, usbCands, lanCands, remoteCands);
            }
        }
        for (ExoRemoteClient.DiscoveredEngineHost d : ExoRemoteClient.getLastDiscoveredEngineHosts()) {
            if (d == null) continue;
            classifyPairingCandidate(d.usbUrl, usbCands, lanCands, remoteCands);
            for (String u : d.lanUrls) classifyPairingCandidate(u, usbCands, lanCands, remoteCands);
            for (String u : d.remoteUrls) classifyPairingCandidate(u, usbCands, lanCands, remoteCands);
        }
        for (ExoHostProfileStore.HostProfile h : ExoHostProfileStore.listHosts(app)) {
            if (h == null) continue;
            classifyPairingCandidate(h.usbUrl, usbCands, lanCands, remoteCands);
            for (String u : h.lanUrls) classifyPairingCandidate(u, usbCands, lanCands, remoteCands);
            classifyPairingCandidate(h.customFrpUrl, usbCands, lanCands, remoteCands);
            for (String u : h.remoteUrls) classifyPairingCandidate(u, usbCands, lanCands, remoteCands);
        }

        // 3) 若可能存在局域网/热点接口，并发补跑一次快速 UDP 8956 重发现（不依赖 Wi-Fi 强门禁）
        final Set<String> udpFreshLan = Collections.synchronizedSet(new LinkedHashSet<>());
        final Set<String> udpFreshRemote = Collections.synchronizedSet(new LinkedHashSet<>());
        final CountDownLatch udpLatch = new CountDownLatch(1);
        boolean tryUdp = !ExoRemoteClient.isCellularOnlyWithoutLanOrHotspot(app)
                || !ExoRemoteClient.listActiveLocalLanInterfaces().isEmpty();
        if (tryUdp) {
            AppExecutors.runIo(() -> {
                try {
                    List<ExoRemoteClient.DiscoveredEngineHost> fresh = discoverEnginesViaUdp8956(app, 900);
                    for (ExoRemoteClient.DiscoveredEngineHost d : fresh) {
                        if (d == null) continue;
                        for (String u : d.lanUrls) {
                            String norm = ExoRemoteClient.normalizeExoBaseUrl(u);
                            if (!norm.isEmpty()) udpFreshLan.add(norm);
                        }
                        for (String u : d.remoteUrls) {
                            String norm = ExoRemoteClient.normalizeExoBaseUrl(u);
                            if (!norm.isEmpty()) udpFreshRemote.add(norm);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    udpLatch.countDown();
                }
            });
        } else {
            udpLatch.countDown();
        }

        // 先对已知三路候选并发探活
        List<String> initialAll = new ArrayList<>();
        initialAll.addAll(usbCands);
        initialAll.addAll(lanCands);
        initialAll.addAll(remoteCands);
        Set<String> reachableOrdered = probeReachablePairingBasesConcurrent(app, initialAll, token, 1400L);

        // 等待 UDP 8956 快速发现收口，若有新发现的 LAN/远程地址则立即追加探活
        try {
            udpLatch.await(1050L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        List<String> extraFromUdp = new ArrayList<>();
        for (String u : udpFreshLan) {
            if (!initialAll.contains(u)) extraFromUdp.add(u);
        }
        for (String u : udpFreshRemote) {
            if (!initialAll.contains(u)) extraFromUdp.add(u);
        }
        if (!extraFromUdp.isEmpty()) {
            reachableOrdered.addAll(probeReachablePairingBasesConcurrent(app, extraFromUdp, token, 900L));
        }

        // 按 USB -> LAN -> REMOTE 重新整理顺序
        List<String> outUsb = new ArrayList<>();
        List<String> outLan = new ArrayList<>();
        List<String> outRemote = new ArrayList<>();
        for (String base : reachableOrdered) {
            if (ConfigManager.isUsbLoopbackUrl(base)) {
                outUsb.add(base);
            } else if (ExoRemoteClient.isRfc1918PrivateLanHost(base)) {
                outLan.add(base);
            } else {
                outRemote.add(base);
            }
        }
        List<String> ordered = new ArrayList<>(outUsb.size() + outLan.size() + outRemote.size());
        ordered.addAll(outUsb);
        ordered.addAll(outLan);
        ordered.addAll(outRemote);
        return ordered;
    }

    private static void classifyPairingCandidate(
            String raw,
            Set<String> usbOut,
            Set<String> lanOut,
            Set<String> remoteOut
    ) {
        if (raw == null || raw.trim().isEmpty()) return;
        String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
        if (norm.isEmpty()) return;
        if (ConfigManager.isUsbLoopbackUrl(norm)) {
            usbOut.add(norm);
        } else if (ExoRemoteClient.isRfc1918PrivateLanHost(norm)) {
            lanOut.add(norm);
        } else if (norm.startsWith("http://") || norm.startsWith("https://")) {
            remoteOut.add(norm);
        }
    }

    private static Set<String> probeReachablePairingBasesConcurrent(
            Context ctx,
            List<String> bases,
            String token,
            long budgetMs
    ) {
        Set<String> hits = new LinkedHashSet<>();
        if (bases == null || bases.isEmpty()) return hits;
        int threads = Math.max(1, Math.min(16, bases.size()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CompletionService<ProbeHit> ecs = new ExecutorCompletionService<>(pool);
        try {
            for (final String base : bases) {
                ecs.submit(() -> probeBaseStatus(ctx, base, token, true));
            }
            long deadline = System.currentTimeMillis() + Math.max(400L, budgetMs);
            int remaining = bases.size();
            while (remaining > 0) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0L) break;
                Future<ProbeHit> f = ecs.poll(rem, TimeUnit.MILLISECONDS);
                if (f == null) break;
                remaining--;
                try {
                    ProbeHit h = f.get();
                    if (h != null && h.base != null && !h.base.isEmpty()
                            && (h.isAuthorized() || h.isAuthRequired())) {
                        hits.add(h.base);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        return hits;
    }
}
