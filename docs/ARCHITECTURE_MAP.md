# ShellMind 架构垂线地图 (Architecture Map)

> 一页式导航，供 AI 与开发者快速定位每个业务垂线对应的核心源码、协议入口与单测覆盖，无需全仓盲搜。

## 1. 设计红线与全局约束
- **纯 Java + 轻量化可插拔依赖**：主体仅使用 Android Framework、Java 17 标准库、Shizuku AIDL 与单测依赖（`junit`、`org.json`）；端侧中文识字通过可插拔 `LocalOcrEngine.OcrProvider` 接口接入 Apache-2.0 随包离线识别包（无 GMS 联网依赖），零 AndroidX UI 强制绑定。
- **开放多宿主生态**：所有在线 AI 宿主均由桌面外骨骼引擎实时返回，绝不写死单一宿主名称、商业包名、商业域名或固定端口。
- **零彩色 Emoji 与大白话**：用户可见界面统一使用 `MonoIcons` 单色矢量图标与平实中文文案。

---

## 2. 核心功能垂线索引

| 垂线领域 | 核心类 | 关键职责与对外契约 |
| :--- | :--- | :--- |
| **主界面与单屏交互** | `MainActivity.java`<br>`DynamicSurfaceAssembler.java`<br>`ThemeManager.java`<br>`MonoIcons.java`<br>`MarkdownRenderer.java` | 单屏原生对话、顶栏状态胶囊、多宿主切换弹窗、紧凑折叠进度条、原生审批卡片、记忆出处弹窗、设置与关于更新弹窗、按需装配功能卡。 |
| **五态连接真值与多主机** | `ConnectionStateEngine.java`<br>`ExoHostProfileStore.java`<br>`ExoE2eeCrypto.java` | 五态路由真值（`USB_DIRECT > LAN_WIFI > REMOTE_TUNNEL > LOCAL_AI > OFFLINE`）；个人热点与 USB 不受无 Wi-Fi 锁死；多台电脑档案持久化；AES-256-GCM 双向 E2EE（`exo-e2ee-v1`）与 `exo://pair` 一码导入。 |
| **外骨骼多通道引擎通信** | `ExoRemoteClient.java` | 透明按 USB → LAN → REMOTE(E2EE) 路由；4 个引擎级 API（`/api/exoskeleton/mobile/status`、`/hosts`、`/chat`、`/approve`）；UDP 8956 局域网/热点发现与自动匹配更新 IP；`provides` 人话清洗与防原始 JSON 泄露；**只读 GET 可切路重试 / 有副作用 POST 已发出读超时严禁重放**。 |
| **任务调度与 AI 自控原语** | `CommandCoordinator.java`<br>`AiRouterClient.java`<br>`FastNluEngine.java`<br>`HarnessSessionStore.java` | 本地快反 → 电脑引擎原生多宿主 → 本地多模型容灾瀑布流（Gemini / OpenAI 双协议）；64 步自适应防死循环守卫（`StepLoopGuard`）；声明式自控原语 `shellmind_control`（`inspect_capabilities` / `discover_engines` / `connect_host` / `switch_agent_host` / `revive_bg_display`）。 |
| **单真值记忆与出处脚印** | `DualMemoryVault.java`<br>`ExoRemoteClient.MemoryRef` | 已绑定主机且存在桌面外置皮层镜像时，系统提示词唯一使用桌面外置皮层现行认知，不再叠加旧本机 `USER.md`；仅在纯离线无镜像时回退本地只读缓存；解析桌面真实返回的 `memoryRefs` 并在气泡底部展示「参考了 N 条记忆」，支持点击查看摘要并一键调用 `/api/exoskeleton/memory/mark-stale`。 |
| **进度通知与审批同步** | `ExoNotificationSync.java`<br>`ShellMindNotificationService.java` | 低打扰静音渠道（`sm_task_progress`, `IMPORTANCE_LOW`）持续进度条与完成撤回；对比桌面 `questions` 与 `recentlyResolvedApprovals` 自动静默撤回手机残留审批通知并收起首页旧审批卡片；快递通知自动提取取件码。 |
| **后台副屏与免电脑授权** | `BgVirtualDisplayManager.java`<br>`LocalOcrEngine.java`<br>`BgBrowserRelayController.java`<br>`PrivilegeExecutor.java`<br>`PrivilegeSeedManager.java`<br>`WirelessAdbPairer.java` | 在不打断主屏的后台虚拟屏中执行无图优先查数与跨应用协同；语义树节点稀疏时在非敏感页面自动触发本地离线中文 OCR 兜底（敏感支付/银行/密码屏跳过）；三关前置门控无线调试配对；游戏/银行两级防检测真隐身（`AutoStealthGuard`）。 |
| **应用内 SHA-256 验签更新** | `AppSelfUpdater.java`<br>`UpdateApkProvider.java`<br>`ConfigManager.java` | 可配置公开更新源（默认 GitHub Releases API）；语义版本与 `versionCode` 比对；下载 APK 与 `SHA256SUMS.txt` 并强制逐字节校验 SHA-256（不匹配立即删除并拒绝安装）；通过原生 `UpdateApkProvider` 拉起系统安装器原地覆盖升级。 |
| **离线演示模式** | `OfflineDemoController.java` | 空态欢迎页「先体验离线演示」轻入口；全内存隔离演示多步折叠进度条、可点原生审批卡片与示例记忆脚印，零污染 `SESSION_HISTORY` 与 `DualMemoryVault`，一键退出演示恢复原状。 |

---

## 3. 多通道与防重放时序速览

```text
用户发消息 / 拉状态
  └─> ExoRemoteClient.requestEngineJson(method, path, body)
        ├─ 1. USB 有线直连 (127.0.0.1 隧道)
        │     ├─ 成功 ──> 刷新 usbConnectedCached=true
        │     └─ 失败 ──> 若 POST 已发出且读超时 -> 立即停止重放，回报 outcomeUnknown=true
        │                 若连接前失败或 GET -> 清空旧 USB 缓存，进入通道 2
        ├─ 2. 局域网 Wi-Fi / 个人热点直连
        │     ├─ 成功 ──> 同步清零 USB 缓存，切为 LAN 在线
        │     └─ 失败 ──> 同上防重放守卫，进入通道 3
        └─ 3. 远程加密直连 (Tailscale / IPv6 / HTTPS + AES-256-GCM E2EE)
              └─ 成功 ──> 同步清零 USB 缓存，切为 REMOTE 加密在线，刷新顶栏与宿主条
```

---

## 4. 验证与回归单测索引

| 测试套件 | 覆盖重点 |
| :--- | :--- |
| `ShellMindV421ClosureTest.java` | F1 `provides` 人话解析零 JSON 泄露、F2 通道切换清旧 USB 缓存、单真值记忆收口、`memoryRefs` 解析、桌面已批审批静默撤回判定、`shellmind_control` 路由、`AppSelfUpdater` 版本与 SHA-256 校验拦截、GET 重试与 POST 防重放、离线演示零污染。 |
| `ShellMindV420NativeEngineTest.java` | AES-256-GCM 跨端向量字节级对拍、`exo://pair` 解析、多主机档案迁移、五态路由优先级与热点解锁、UDP 8956 发现、64 步死循环守卫。 |
| `ShellMindV410FoundationTest.java` | 单一物理真值、动态功能卡装配、外置皮层卡片同步与标过时、两级真隐身。 |
| `ShellMindCoreTest.java` / `V31` / `V32` / `V4` / `V401` | NLU 快反、双账本记忆、通知回复、响应式布局与会话持久化全链路。 |

运行命令：`.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon`
