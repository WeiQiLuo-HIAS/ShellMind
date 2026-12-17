# ShellMind

一个装在安卓手机和平板里的 AI 助手：免刷机、无广告、不上传个人隐私，平时可以打字或说话帮你控手机、查信息，也能无线连上电脑互相配合。

[在线网页体验（不用安装）](https://weiqiluo-hias.github.io/ShellMind/) ｜ [下载安卓安装包（.apk）](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md) ｜ [English](./README_EN.md)

第一次打开 GitHub 不会下载？请点页面右侧的「Releases」（手机浏览器往下翻就能看到），点开最新版本里的 `.apk` 文件下载安装即可。不要点绿色的「Code -> Download ZIP」，那是给开发者看的源码包，手机装不上。

## 装完不用翻长教程，不懂直接问 App 里的 AI

打开 ShellMind 首页就能看到一句提示：不知道怎么用、怎么连电脑或怎么开权限，直接在对话框里问它就行。哪怕你刚装好、还没填密钥也没连电脑，点首页的「你是干嘛的？怎么连我的电脑？」就能看到一步步的大白话指引，照着点即可，不用先背一套专业词。

## 装到手机上能帮你干什么

- 说话或打字办事：点对话框旁的麦克风、或开启屏幕侧边悬浮球随时开口，能聊天、查资料、发图识图、记取件码和临时待办，也支持免按键连续对话。
- 调手机开关并支持点错撤回：直接说「打开手电筒」「调低亮度」「静音」「开启勿扰」，手机本地就能执行；每一步都会先确认真实权限并在改完后复核，没权限就如实提醒去开启，操作错了点输入框最左边的「↩」按钮就能撤回。
- 后台小屏幕帮查软件：需要比价或翻看手机里的应用时，它会在后台小屏幕（在后台查软件，不打断当前屏幕）里查好并把结果带回来，每次都会按真实执行结果如实反馈，未开启时直接给出一步步唤醒引导；遇到登录、验证码或最终付款页面时一定会停下来交给你本人操作，绝不私自付款。
- 看懂文章和短视频链接：把分享链接或截图发给它，它会自动提取正文、图片或短视频的关键画面，帮你整理出重点。
- 无线连上电脑，借用电脑里的 AI 和传图：手机和电脑连同一个 Wi-Fi，或者用手机开热点给电脑连，切到顶部的「电脑联动」页就能连上。连上之后，手机可以免费直接用电脑里的 AI 聊天、远程给电脑发指令、随手拍照片传到电脑预览窗口；电脑端也能让手机在后台小屏幕查软件，遇到电脑需要高风险操作时，手机还会弹出实时审批提醒交给你点允许或拒绝。
- 手机、平板与分屏自动排版，还能直接让 AI 装卸界面模块：软件会按你设备当前的窗口大小和系统字号实时算排版——手机竖屏保持紧凑易点，平板横屏自动切成左对话右功能的双栏工作台（开大字体时会自动退回单栏不挤字），大屏下卡片自动分多列排布，支持华为平板智慧多窗、自由小窗和外接磁吸键盘。随时可以对 AI 说「把能力清单和快捷操作装到右边」「把备忘先收起来」或「恢复默认界面」，它会当场帮你调好排版。

## 和手机自带语音助手有什么不同

| 手机自带语音助手（小爱 / Siri 等） | ShellMind |
| :--- | :--- |
| 常常提示暂不支持，或者霸占当前屏幕慢慢点 | 在后台小屏幕里查软件，不打断你刷手机 |
| 只能用手机厂商固定模型，无法联动电脑 | 可自由选手机模型，也能无线连电脑免费用电脑里的 AI、远程传图和互控 |
| 换台手机习惯就清零，不记得连续任务 | 每个对话独立保存，跑通一次的操作路线会自动记住，换安卓机也能用 |
| 封闭在单一厂商云端 | 数据留在手机本地，付款前停手确认，也能代为调用手机自带助手 |

## 3 步开始用

1. 去右侧「Releases」下载最新的 `.apk` 安装到安卓手机或平板（含华为平板）。以后升级新版直接覆盖安装即可，不用先卸载，聊天记录和设置都会保留。
2. 打开 App 后，可以先点首页的「打开手电筒」或「一键体检」试试基础功能；缺悬浮球、麦克风或勿扰控制权限时，去顶部「体检授权」点对应蓝色按钮即可直接跳到手机设置页打开。
3. 想要 AI 聊天，有两条路任选：
   - 连电脑免费用：打开电脑上的配套工作台 [DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，在手机顶部点「电脑联动」，自动搜寻电脑后点「请求电脑弹窗确认连接」（核对 4 位验证码在电脑上点「允许」），或互输 6 位限时配对码即可连上。不用扫码，也不用抄长串密钥；插数据线连接不会覆盖你原来保存的无线局域网地址，外出只用移动网络时 2 秒内就会如实提示未连接、不会误弹本地连接报错；玩游戏或开银行软件前可以在「快捷操作」里一键开启防检测隐身模式。
   - 手机单独用：点右上角设置图标填入你自己的模型密钥，密钥只存在你手机本地。
4. 可选功能：如果想开启「后台小屏幕」在后台自动查软件，Android 11 及以上可以在「快捷操作」里用纯手机 6 位无线调试配对码开启，具体步骤直接问 App 里的 AI 或看 [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md)。

## 相关指南与配套项目

- [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md)
- [完整更新日志](./CHANGELOG.md)
- [电脑与其他 AI 助手接入说明](./AI_SETUP.md)
- [社区机型适配示例](./examples/oem-recipes/README.md)
- 配套电脑端项目：[DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)（[网页演示](https://weiqiluo-hias.github.io/dsh-exoskeleton/)）

---

<details>
<summary>开发者架构、协议与编译说明（程序员点击展开）</summary>

1. **通用标准 Streamable-HTTP MCP (`/mcp`) 与自描述接口**：
   - `MobileCompanionServer` 动态绑定可用端口并在端口占用时自动回退到系统分配空闲端口（`port 0`），通过 UDP 发现广播（`DSH_EXOSKELETON_DISCOVER` / `DSH_EXOSKELETON_FIND_HUB` / `SHELLMIND_DISCOVER`）与 `_shellmind._tcp.` mDNS/NSD 广播真实监听端口与 `companionUrls`。
   - 提供标准 JSON-RPC 2.0 `POST /mcp`（`initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`）与 `GET /mcp`，支持 `Authorization: Bearer`、`X-Companion-Token` 与 `?token=` 三通道鉴权。
   - 暴露 8 个扁平 Schema MCP 工具：`mobile_search`、`mobile_open`、`mobile_act`、`mobile_snapshot`（默认附带并分离为标准 `image/jpeg` 内容块）、`mobile_recipe`、`mobile_handoff`、`mobile_catalog` 与 `mobile_close`。
   - 提供 `GET /companion/manifest` 与 `GET /companion/skill.md` 动态能力说明，实时返回当前可用基址、真实端口、已保存应用配方数量与安全红线。
2. **纯 Java SPAKE2 本机无线调试配对 (`WirelessAdbPairer`)**：
   - 对齐 AOSP `adbd` `pairing_auth` / `pairing_connection` / `tls_connection`（Twisted Edwards Ed25519 + TLS 1.3 Keying Material Exporter `"adb-label\0"` + HKDF-SHA256 AES-128-GCM），配合 `_adb-tls-pairing._tcp.` mDNS 与通知栏 `RemoteInput`，在 Android 11+ 免 PC 完成本地 RSA 公钥授信。
3. **零商业包名硬编码、`PUBLIC` 离屏副屏 0 节点视觉兜底与 2×2 视频关键帧**：
   - `BgVirtualDisplayManager` 基于本机 `PackageManager` 已安装应用标签、`DeviceAssetCard`、按需 `bg_catalog` 与 `AppRecipeVault` 动态解析应用；遇到 0 节点界面自动附带 JPEG 截图。
   - `ShareLinkResolver` 支持视频流探测、内嵌字幕提取与 `MediaMetadataRetriever` 2×2 关键帧拼图；`StockAssistantScaffold` 支持原厂助手单句指令编译与回复回读。
4. **双向对称配对、事件驱动单源探活与反向中继**：
   - 双向对称配对：方向 A（电脑找手机：`POST /companion/pair/request` + `GET /companion/pair/status`，4 位验证码弹窗 1 步确认，60s 过期与频控）与方向 B（手机找电脑：`POST /remote/mobile/pair/request` + `GET /remote/mobile/pair/status` / `POST /remote/mobile/pair/code`，支持双向 6 位限时配对码 5 分钟 TTL + 5 次失败自动轮换），32 位 `hubToken` 收纳于高级手动设置。
   - `ExoRemoteClient` 支持事件驱动单源探活（`probeLiveConnectionWithAutoHeal` 复用单源 `statePayload`，有线/无线候选地址分离保存，纯 4G 蜂窝无热点时快跳过私网 IP 并在 2 秒内确认离线，保留 `127.0.0.1` 与 Tailscale 快速探测）；热点遇 Windows 防火墙时，全部 6 条核心路由（`/remote/command`、`/remote/approve`、`/remote/mobile/artifact`、`/remote/dialogue`、`/remote/replies`、`/remote/state`）自动走反向中继。
   - 实时安全审批推送（`/companion/progress` 携带 `approvalId` 驱动置顶横幅、紧急通知与审批卡片）、三段式 `handoff_required` 拉起前台与续跑、拍照上传并校验 `coordinatorWoken` 诚实回执、`requestId` 同步/推送/轮询幂等去重、`FastNluEngine` 勿扰模式 `80ms` 写入后双重回读、以及 `SelfExplainGuide` 内置新手零配置引导。
   - `SelfAdbReviver` 实现 Android 524 字节小端序 RSA + 纯 Java TLS 1.3 无线 ADB 自唤醒 `uid=2000`；`ExoBridgeReceiver` 提供受 `DUMP` 权限保护的无界面静默唤醒。
5. **实测字宽现算自适应布局、平板双栏与 AI 实时模块装配（v3.4.0）**：
   - `ScreenLayoutSpec.computeFromMetrics` 不写死设备档位阈值，直接结合实时窗口像素、`DisplayMetrics.density`、`Configuration.fontScale` 与 `TextPaint.measureText("汉")` 实测字符宽度推导导航列数、`dualPane`、`cardCols`、`compactTopBar` 与宽屏单栏阅读限宽，大字体或更宽厂商字形下自动退回单栏不挤字。
   - `WorkspaceLayoutConfig` + `configure_workspace` 工具 + `ModuleCraneAnimator` 纯原生属性动画，支持对话实时装卸、重排模块与切换单/双栏；`UiLayoutInspector` 支持全 6 页实测截断自检；`AndroidManifest.xml` 声明 `resizeableActivity="true"`、`android.max_aspect` 与外接键盘/字号/密度不重建配置，适配 HarmonyOS/Android 平板多窗。
6. **思考模型多轮工具稳定兼容与连接抗错护栏（v3.4.1）**：
   - `AiRouterClient` 与 `CommandCoordinator` 完整支持 DeepSeek 思考模型（如 `deepseek-reasoner`）当前轮 `reasoning_content` 往返透传、孤立 `tool_calls`/`tool` 历史清洗与单轮异常回滚（保留用户原提问不污染会话），并将 HTTP 400/网络异常转为脱敏大白话。
   - `bg_app_session` 审计严格校验真实 `ok` 标志与失败原因；`SelfExplainGuide` 补充副屏唤醒离线问答；`ConfigManager` 与 `ExoRemoteClient` 物理隔离临时 USB `127.0.0.1` 隧道与持久局域网 `hubUrl`，并在 4xx 或纯移动网络离线时拒绝错误回退至本机端口。
7. **从源码编译**：
   - 环境要求：JDK 17、Android SDK 35、Gradle 8.7：
     ```bash
     gradle testDebugUnitTest assembleDebug assembleRelease --stacktrace
     ```
   - 如需构建正式签名 APK，请通过 Gradle 属性或 `apksigner` 传入自己的 `.jks` 签名证书（仓库不包含个人证书与密钥）。
8. **工程实践与避坑手册**：
   - 详见 [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md)。

</details>

---

## 开源协议

[MIT License](LICENSE)
