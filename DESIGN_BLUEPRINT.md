# ShellMind（随身外骨骼）架构设计蓝图 (`v3.3.0`)

> 本文件描述 **ShellMind（随身外骨骼）`v3.3.0`** 的真实工程架构：2×3 满屏 6 标签驾驶舱、写后真值核验与诚实拒绝、Android 14/15 6/6 `appops` 授权与纯本机 SPAKE2 无线调试配对、零硬编码设备原生应用解析与 0 节点视觉兜底、零固定端口假设的动态端口协商与手机热点 SoftAP 发现、通用标准 Streamable-HTTP MCP (`/mcp`) 与自描述伴侣网关、以及电脑端 **[DSH 外骨骼工作台（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)** 双层大脑隔离（`📱 随身主脑` + `🏃 外勤轻骑`）与 5 通道一键补救架构（Joint Contract v2）。

---

## 1. 设计哲学与核心定位

- **核心定位**：免 Root Android 原生多会话随身外骨骼 AI 助手、**通用自描述 MCP 手机伴侣** & **DSH 外骨骼工作台（`dsh-exoskeleton`）** 无线协同端，纯 Java 原生构建（零 Termux 依赖、零遥测上报、零商业包名硬编码、零固定端口硬编码假定）。
- **四大设计哲学**：
  1. **动作层真红线（不搞形式主义弹窗墙）**：浏览页面、查看价格、点击返回与翻页一律放行；仅在真正点击「立即支付 / 确认付款」按钮或系统安全密码键盘弹出时，在动作执行层物理冻结并挂起为可恢复检查点（MCP 中对应 `mobile_handoff`）。
  2. **100% 零商业包名硬编码**：核心引擎不内置任何商业包名白名单或别名映射表，完全依赖设备端 `PackageManager` 实时应用标签、`DeviceAssetCard`、按需 `bg_catalog` 目录检索与用户自己沉淀的 `AppRecipeVault` 配方；遇 0 节点自绘页面自动截图兜底识图。
  3. **自描述通用 MCP 与客户端无关接入**：手机端直接暴露 `/mcp`、`/companion/manifest` 与 `/companion/skill.md`，配合「📋 复制 AI 接入引导卡」，让任意 MCP 兼容客户端按自身原生方式接入，不硬编码任何外部外部工具目录或路径。
  4. **省 Token 与上下文卫生**：首轮冻结静态《本机资产卡》与 `USER.md` 保护 KV Cache；`bg_snapshot` 默认返回紧凑 `pageDigest` 与 JPEG 截图（MCP 中自动分离 `text` 块与标准 `image/jpeg` 块），支持多模态图文、`2×2` 视频关键帧故事板与 0-API WAV 语音直传桌面外骨骼。

---

## 2. 2×3 满屏 6 标签驾驶舱 & 原生多会话调度底座 (`HarnessSessionStore`)

- **2×3 满屏 6 标签驾驶舱 (`MainActivity`)**：
  - 顶部导航采用 2 行 × 3 列无溢出网格布局：**`💬 AI 对话`**、**`🖥 电脑联动`**、**`🎛 快捷操作`**、**`🗂 能力清单`**、**`📒 备忘习惯`**、**`🩺 体检授权`**，窄屏手机无需横向滚动即可一屏直达全部核心能力。
  - 底栏左下角内置 **`↩` 撤回按钮**，支持随时回滚最近一次本机状态快照（手电筒、亮度、静音、勿扰、隐身模式）。
- **持久化目录结构**：
  - `files/harness_sessions/index.json`：维护全量会话元数据（`id`、`title`、状态 `idle/running/paused_checkpoint`、断点上下文 `checkpoint`、消息计数、时间戳）与 `activeSessionId`。
  - `files/harness_sessions/<sessionId>/timeline.jsonl`：单调追加渲染事件流（`user` / `thought` / `tool` / `checkpoint` / `assistant` / `system`），超大 base64 多模态附件落盘前外部归档，避免撑爆索引。
  - `files/harness_sessions/<sessionId>/llm_history.json`：标准多轮模型上下文。
- **上下文压缩 (`/compact`)、Markdown 导出 (`/export`) 与全角斜杠归一化**：
  - 支持半角 `/` 与中文输入法全角 **`／`**（如 `／compact`、`／export`）无缝触发斜杠指令。
  - `compactLlmHistory(rootDir, sessionId, keepRecentTurns)` 严格在「干净的用户纯文本轮次（`isCleanTextUserTurn`）」处切分保留边界，**绝不切片到孤立的 `functionResponse` 或 `model` 轮次上**；被裁剪的历史自动生成 `[前序会话归档摘要]` 对话头并写入时间轴系统事件。
  - `exportSessionMarkdown(rootDir, sessionId)` 将会话元信息与 `timeline.jsonl` 写入手机系统 **Downloads（下载）** 目录并自动拉起系统分享面板（Share Sheet）。
- **主界面 `🎙` 语音、`🗣 连续语音对话`、`🖼` 附图直通与 0-API 本机能力自检**：
  - `MainActivity` 底栏内置 `↩` 撤回、`🖼` 附图选择器与 `🎙` 语音直听按钮；`OverlayHudManager` 与快捷操作支持 **`🗣 连续语音对话`** 开关，TTS 播报结束后自动续录下一句。
  - 首页欢迎卡内置 0-API **「🤖 看看我这台手机自带哪些可调用能力」** 自检动作，无需模型密钥即可输出实时硬件开关、权限状态与已识别应用能力摘要。
  - 当手机未配置本地 API Key 且路由处于 `prefer_exo` 时，`UniversalVoiceEngine` 录制 WAV 音频并通过 `ExoRemoteClient` 0-API 直传 **DSH 外骨骼工作台（`dsh-exoskeleton`）** 转写处理。
  - `MainActivity` 与悬浮窗 `OverlayHudManager` 读写同一 `activeSessionId`，遇到登录/付款检查点挂起为 **`▶ 我处理完了，继续执行`** 卡片。

---

## 3. 真 `PUBLIC` 离屏后台副屏、0 节点视觉兜底与 `2×2` 视频关键帧

- **系统上下文预热与 `PUBLIC` 标志梯队 (`ShellUserService` + `StealthShizukuServer`)**：
  - `StealthShizukuServer` 在主 `Looper` 启动阶段即调用 `prewarmSystemContextOnMainLooper()` 预热系统上下文（Binder 工作线程未命中时跨线程同步初始化并附带 `getContextInitStatus()` 诊断），消除 `no_system_context` 建屏失败。
  - `ShellUserService.ensureBgDisplay(...)` 按优先不含受限标志的通用 AOSP `PUBLIC` 标志梯队创建 `VirtualDisplay`，并实时上报 `public=<true|false> dispFlags=<int>` 诊断信息。
- **设备原生应用名解析与按需目录 (`BgVirtualDisplayManager` + `AppRecipeVault`)**：
  - `resolvePackageOrAppName(app, rawAppOrPkg)` 按本机 `PackageManager`、`AppRecipeVault`（支持 `id` / `recipeId`、`displayName`、`aliases`）与 `DeviceAssetCard` 100% 动态解析。
  - 支持 `bg_catalog`（MCP 中对应 `mobile_catalog`）按需检索本机配方与可启动应用，以及 `recordRecentTouchedApp`（写入 `manifest.recentApps`）。
- **0 节点自动截图视觉兜底与动作层红线**：
  - `shouldIncludeBgScreenshot(safeArgs)` 默认返回 `true`；当后台副屏页面无障碍节点数为 0（如游戏/自绘页面）时，`BgVirtualDisplayManager` 自动触发视觉兜底标志并附带当前真实 JPEG 截图交由视觉模型识别坐标。
  - 动作层精确冻结支付确认按钮与密码键盘，放行阅读与返回。
- **分享短链、视频流字幕与 `2×2` 关键帧故事板 (`ShareLinkResolver`)**：
  - `read_share_link` 纯 HTTP 跟踪分享短链重定向，提取标题、摘要、`og:image` 原图、视频流 URL 与内嵌字幕；遇到视频链接时使用 `MediaMetadataRetriever` 抽取并拼接 **`2×2` 关键帧故事板** JPEG，供本地多模态模型或桌面外骨骼沙盘一次看懂。
- **原厂助手闭环监督 (`StockAssistantScaffold`)**：
  - 自动探测手机预装原厂语音助手（及 3 秒自学习包名 `learned_assistant_pkg`），将复杂口语编译为单句原子指令并轮询窗口与无障碍事件，过滤回显与瞬态提示后诚实回读真实回复（`reply_captured` / `dispatched_no_reply_captured`）。

---

## 4. 纯手机 6 位码 SPAKE2 配对、无线自唤醒与防检测隐身

- **纯 Java SPAKE2 本机无线调试配对 (`WirelessAdbPairer`)**：
  - 严格实现 Twisted Edwards Ed25519 SPAKE2、`adb pair client\0` / `adb pair server\0` 角色协商、TLS 1.3 Keying Material Exporter（`label="adb-label\0"`）、HKDF-SHA256 AES-128-GCM 與 `PeerInfo` RSA 公钥帧格式；结合 `_adb-tls-pairing._tcp.` mDNS 与通知栏 `RemoteInput`，在 Android 11+ 免电脑输入 6 位配对码即可完成本机首次授信。
- **永久权限过户 (`PrivilegeSeedManager`) & 无线自唤醒 (`SelfAdbReviver`)**：
  - 兼容 Android 14/15：通过 `pm grant` 授予 `WRITE_SECURE_SETTINGS`、`DUMP`，通过 `appops set` 授予 `WRITE_SETTINGS`、`GET_USAGE_STATS`、`SYSTEM_ALERT_WINDOW`，并通过 `cmd notification allow_listener` 授予通知监听（**6/6 全通过**）；`SelfAdbReviver` 支持 RSA-2048 + TLS 1.3 `_adb-tls-connect._tcp` 按需本地自唤醒 `uid=2000` 权限共享服务 (`ShizukuCompatHub`)。
- **写后真值核验（Post-Write Truth Verification）与诚实拒绝**：
  - `FastNluEngine` / `PrivilegeExecutor` 在执行防检测隐身模式、屏幕亮度调节、勿扰模式（DND）与静音切换时，先校验对应前置权限（未授权时直接诚实拒绝并引导前往 **`🩺 体检授权`**，绝不静默假装成功）；写入系统设置后立即回读 `Settings.System` / `Settings.Global` / `AudioManager` / `NotificationManager` 实际状态做写后真值核验（其中 Android 14 勿扰模式优先检查 `isNotificationPolicyAccessGranted()`，走 `WRITE_SECURE_SETTINGS` 写 `zen_mode` 后强制延迟 `80ms` 回读 `zen_mode` 与 `getCurrentInterruptionFilter()` 双重校验，防止 3ms 系统回滚导致假成功），同时保留操作前快照供左下角 **`↩`** 一键撤回。
- **防检测隐身模式 (`CleanShieldTileService` & 控制台一键恢复)**：
  - 一键关闭无障碍、无线调试、开发者选项可见性及伴侣端口并做写后核验；需要恢复时通过「🔓 退出隐身恢复调试」、语音口令或左下角 `↩` 秒级恢复。
- **快慢双轨、三档真状态体检与双账本记忆**：
  - `FastNluEngine`（`<1ms` 本地直控）+ `AiRouterClient`（多模型协议路由 + 90 秒软熔断 + 视觉回退，默认真实轻量模型如 `gemini-2.5-flash` / `deepseek-chat`）+ `DualMemoryVault`（支持增改删查的瞬态备忘 vs 纯净个人偏好）+ `ShellMindDoctor`（实时汇总为 **`基础模式`** / **`副屏待激活`** / **`完整就绪✓`** 三档真状态徽章）。

---

## 5. 通用自描述伴侣网关、`/mcp` 与 DSH 外骨骼双层大脑协同架构 (`v3.3.0`)

```text
手机端 ShellMind（随身外骨骼 v3.3.0）                  电脑端 AI / DSH 外骨骼工作台 (dsh-exoskeleton)
+-----------------------------------+                       +--------------------------------------+
| MainActivity (2×3 6Tab / ↩/🖼/🎙) |                       | 1) 任意兼容 Streamable-HTTP MCP 客户端 |
|   ├── 📋 复制 AI 接入引导卡       |                       |    └── GET /companion/skill.md       |
|   ├── ExoRemoteClient             | === LAN / SoftAP ===> |    └── GET /companion/manifest       |
|   │   (非VPN物理网卡 / SoftAP热点 |   (+ /mobile/artifact |    └── POST /mcp (JSON-RPC 2.0)      |
|   │    + 实时3态自检 + 5通道补救) |    + WAV语音 + 2x2帧  +--------------------------------------+
|   ├── ExoBridgeReceiver (DUMP)    |    + urgent:true)     | 2) DSH 外骨骼工作台 (<动态端口>)        |
|   └── MobileCompanionServer       | <== 6位短码主动反连 ==|   ├── 📱 随身主脑 (固定复用隔离会话)    |
|       (动态空闲端口 <port 0>      |   (/companion/pair       ├── 🏃 外勤轻骑 (轻量模型后台查 App)   |
|        + DSH_EXOSKELETON_DISCOVER |    hubUrls + hubToken    ├── /remote/mobile/poll | result | artifact
|        + _shellmind._tcp. mDNS)   |    + /mcp + /skill.md)   └── /dialogue (角色直聊路由)        |
+-----------------------------------+                       +--------------------------------------+
```

1. **通用标准 Streamable-HTTP MCP (`/mcp`) (`MobileCompanionServer`)**：
   - `GET /mcp` 返回服务元信息与 `serverInfo`（版本同步 `BuildConfig.VERSION_NAME`）；`POST /mcp` 实现 JSON-RPC 2.0 `initialize`、`notifications/initialized`、`ping`、`tools/list`（8 个扁平工具）与 `tools/call`（自动分离 `text` 与 `image/jpeg` 块）。
   - 三通道鉴权：`Authorization: Bearer <token>`、`X-Companion-Token: <token>` 与 `?token=<token>`。
2. **动态自描述端点 (`/companion/ping`, `/companion/manifest`, `/companion/skill.md`) & `📋 复制 AI 接入引导卡`**：
   - `GET /companion/ping` 返回实时 `port`、`mcpPath`、`skillPath`、`companionUrls`、`manifestSummary`、`savedRecipeCount` 与 `capabilities`；`GET /companion/manifest` 与 `GET /companion/skill.md` 实时输出当前动态端点、配方数量、安全红线与上下文卫生指南。
3. **双向对称「1 步点允许」配对、对称 6 位限时码与事件驱动省电单源探活**：
   - **双向对称配对（Joint Contract v2）**：
     - 方向 A（电脑找手机）：`POST /companion/pair/request` + `GET /companion/pair/status?requestId=...`，携带 4 位 `verifyCode`，手机弹出置顶确认窗 1 步点允许（一次性消费防重放、60 秒自动过期、单 IP 频控 `<= 5/min` 与待审队列上限 `<= 3`）；
     - 方向 B（手机找电脑）：`POST /remote/mobile/pair/request` + `GET /remote/mobile/pair/status` / `POST /remote/mobile/pair/code`，支持手机/电脑双向 **6 位限时配对码**（5 分钟 TTL + 连错 5 次自动换码熔断，绝不将 6 位短码污染写入 `hubToken`）；彻底移除外部扫码入口，32 位 `hubToken` 隐藏进高级手动设置。
   - **事件驱动省电单源探活 & 全等反向中继**：
     - `ExoRemoteClient.probeLiveConnectionWithAutoHeal` 仅在切页、手动刷新或网络事件变化时单源触发并透传 `statePayload`（同时驱动顶部状态胶囊与动态卡片，根治“上绿下灰”与后台轮询耗电）；
     - 有线 USB (`127.0.0.1`) 与无线/热点候选地址分离保存、1 秒快速降级互不覆盖；当检测到纯蜂窝移动网络（无 Wi-Fi / 无热点 / 无本地局域网接口）时快跳过 RFC1918 私网 IP 并在 `< 2s` 内诚实落定离线，同时完整保留 `127.0.0.1` USB 隧道与 Tailscale `100.64.0.0/10` 正常快速探测；防检测隐身开启时 0 流量暂停所有网络探测与广播。
     - UDP `:8954` 发现报文严格区分 `FIND_HUB`（找电脑）与 `DISCOVER`（找手机），响应标注 `role="mobile-companion"` / `desktop-hub`，彻底消灭手机自回声；同时支持 **SoftAP 热点网卡**自动发现；手机热点撞 Windows 公用网络防火墙时，全部 6 条核心路由（`/remote/command`、`/remote/approve`、`/remote/mobile/artifact`、`/remote/dialogue`、`/remote/replies`、`/remote/state`）无缝自动走 `:8953` 反向中继（`/companion/outbox` + `/companion/inbox`）零字段丢失全等通信。
4. **双层大脑隔离（`📱 随身主脑` + `🏃 外勤轻骑`）、实时安全审批推送、三段式登录交接与拍照原子唤醒**：
   - 手机聊天气泡发起 **`🧠 升维交主脑`** 或借用电脑大脑时，在电脑端固定复用独立的 **`📱 随身主脑`** 会话（与开发工单彻底隔离），后台翻 App 查信息任务下发给独立上下文的 Hydrogen/Flash **`🏃 外勤轻骑`** 轻量专员（如 `gemini-2.5-flash` / `deepseek-chat`）干净执行，只回传精炼结果；同步 HTTP 直出、`/companion/reply` 推送与 `/remote/replies` 轮询共用 `CommandCoordinator.tryClaimDesktopRequestDelivery(requestId)` 严格幂等去重，确保同一 `requestId` 仅渲染一条回复气泡。
   - **实时安全审批置顶通知与全局横幅**：`/companion/progress` 携带 `approvalId` 时即时弹出全页面置顶审批横幅、高优先级通知与悬浮窗提示，动态区自动合并实时活跃 `approvalId`（存在待审时绝不显示矛盾的“当前无卡点”绿字）；超时失效的审批在用户点击允许后自动携带 `userApprovedOnce: true` 重跑续接。
   - **三段式登录/验证精准切前台与续跑**：`handoff_required` 解析真实应用包名与名称，一键精准拉起目标应用前台给机主登录/验证，完成后点「我处理完了，继续执行」带 `resumeAfterHandoff: true` 无缝续跑。
   - **拍照一步原子唤醒诚实回执**：`uploadPhotoAndWakeCoordinator` 通过 `/remote/mobile/artifact`（`wakeCoordinator=true` + `wakeText`）一步传图并原子唤醒总指挥，严格校验 `coordinatorWoken` 后回执成功或提供「🔄 重试唤醒总指挥」按钮。
   - 当外勤流程中断、超时或触发风控/登录检查点时，手机端渲染 **5 通道一键补救卡**（`📱 改由手机本机后台查`、`✅ 允许电脑本次执行`、`👋 切前台我来登录/验证`、`🔄 换备用轻量模型重跑`、`💬 跳过翻 App 直接推荐`），并保留非 VPN 物理局域网绑定（`ipv4InCidr` + `ConnectivityManager`）、`urgent: true` 急单、`DUMP` 权限隔离静默唤醒器（`ExoBridgeReceiver`）及 `/dialogue` 角色直聊。
