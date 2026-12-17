# ShellMind

一个装在安卓手机和平板里的极简 AI 助手：免刷机、无广告、数据留在手机本地，单主幕界面自适应亮暗外观；平时能打字或说话帮你记取件码、调手机开关、在后台小屏省流量查软件，在家无线连电脑共享记忆与文件，出门切 4G 也能免服务器直连你的官方远程 AI 网页。

[在线网页体验（不用安装）](https://weiqiluo-hias.github.io/ShellMind/) ｜ [下载安卓安装包（.apk）](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [出门远程连接指南](./docs/REMOTE_CHANNEL_KIT.md) ｜ [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md) ｜ [English](./README_EN.md)

第一次打开 GitHub 不会下载？请点页面右侧的「Releases」（手机浏览器往下翻就能看到），点开最新版本里的 `.apk` 文件下载安装即可。不要点绿色的「Code -> Download ZIP」，那是给开发者看的源码包，手机装不上。

## 装完不用翻长教程，不懂直接问 App 里的 AI

打开 ShellMind 首页，界面干净得只有顶部状态栏、中间对话区和底部输入框。不知道怎么用、怎么连电脑或怎么开权限，直接在对话框里问它就行。哪怕刚装好还没填密钥也没连电脑，直接点首页的示例问题，或者问「怎么连电脑」，它会一步步用大白话带你点。

## 装到手机上能帮你干什么

- **单主幕极简设计，自动适配亮暗与平板双栏**：去掉繁杂的底部栏和花哨装饰，顶部一键看连接状态，左滑抽屉集中收纳「随手暂存」「我记住的事」「以前聊过」和「设置」；默认跟随系统浅色和暗色外观，也能在抽屉底部一键切换；华为平板等宽屏设备自动展开常驻左栏、主对话和按需右侧成品预览画板，调大系统字号时不挤字。
- **记事与控手机秒执行，还能点错撤回**：说一句「帮我记个取件码：菜鸟驿站 4-2-1088」，零网络、零密钥也能立刻落进左滑抽屉的「随手暂存」；调亮度、开手电筒、静音、开启勿扰同样在手机本地完成，并在改完后复核真实权限，点输入框旁撤回即可恢复。
- **文字直采省流量的后台小屏，进银行和游戏自动隐身**：需要比价或翻看其他应用时，可在后台小屏按无图优先的方式翻页采集纯文本并去重（只在页面无可读文字时才附带兜底截图），不打断主屏幕；遇到登录、验证码或最终付款界面一定会停手交给你本人确认；切入银行、支付或游戏应用时自动隐身暂缓后台服务，切回普通应用后再安静恢复。
- **电脑与手机双向记忆同步，过时偏好一点作废**：连上家里的 [DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) 后，手机和电脑实时共享长期偏好与成品文件；每条回答下方会用很轻的「参考了 N 条记忆」标出用到了哪条习惯，点一下就能标为过时并同步回电脑，不再翻旧账。
- **出门切 4G 免服务器远程直连（本机正版浏览器免密直达）**：不用买云服务器，也不用配内网穿透。点顶部状态栏打开连接窗口，把电脑 AI 软件自带的官方 `https://` 远程网页地址贴进去保存即可。家里在同网络下自动走有线或局域网；出门切 4G 后自动切成远程通道——既可以一键借手机正版浏览器免密直达（自动帮你复制刚才的话，进网页直接粘贴发送，全程零密码接触），也可以在后台小屏就绪时开启后台接管并安全响应电脑的纯文本白名单回呼。详见 [出门远程连接指南](./docs/REMOTE_CHANNEL_KIT.md)。
- **系统分享直投、看懂链接与短语音**：在其他应用里点系统「分享」发给 ShellMind，可直接选存进记忆、发到电脑或整理重点；发文章链接、照片或短视频链接会自动提取关键画面与正文要点。

## 和手机自带语音助手有什么不同

| 手机自带语音助手（小爱 / Siri 等） | ShellMind 4.0 |
| :--- | :--- |
| 常常提示暂不支持，或者霸占当前屏幕慢慢点 | 在后台小屏里无图优先翻页采数，不打断你刷手机 |
| 只能用手机厂商固定模型，无法联动电脑 | 在家有线/局域网连电脑共享记忆和算力，出门切 4G 免服务器借正版浏览器直连远程页 |
| 换台手机习惯就清零，不记得连续任务 | 记忆条目透明可见、一点标过时，换安卓机和华为平板也能导出脱敏备份 |
| 封闭在单一厂商云端 | 数据留在手机本地，进银行/游戏自动隐身，付款与登录前一律停手交给你本人 |

## 3 步开始用

1. 去右侧「Releases」下载最新的 `.apk` 安装到安卓手机或平板（含华为平板）。升级新版直接覆盖安装即可，聊天记录与记忆都会完整保留。
2. 打开首页即可直接试着记取件码、开手电筒或发一句「怎么连电脑」；左滑抽屉底部点「设置」，默认只露最常用的 5 个开关，需要改模型端点、查看 12 项零件或体检授权时再展开「进阶选项（极客模式）」。
3. 按你的使用场景任选一种连接方式（支持自动按顺序切换）：
   - **在家连电脑一起用**：打开电脑上的 [DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，在手机顶部点「随身助理」，点「请求电脑弹窗确认连接」或输入 6 位限时配对码即可连上，手机不用填密钥。
   - **出门切 4G 远程直连（免服务器）**：在同一个连接窗口往下滑到「出门远程连接（免服务器）」，贴入电脑 AI 软件自带的官方 `https://` 远程地址并保存。出门离开家里 Wi-Fi 后，顶部药丸自动切换显示远程通道，点「打开远程页」直接借本机正版浏览器免密打开。
   - **手机单独用**：左滑抽屉 -> 点底部「设置」-> 展开「进阶选项（极客模式）」-> 进入「模型与端点配置」填入自己的模型密钥（仅存手机本地）。

## 相关指南与配套项目

- [出门远程连接使用指南（免服务器）](./docs/REMOTE_CHANNEL_KIT.md)
- [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md)
- [完整更新日志](./CHANGELOG.md)
- [电脑与其他 AI 助手接入说明](./AI_SETUP.md)
- [社区机型适配示例](./examples/oem-recipes/README.md)
- 配套电脑端项目：[DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)（[网页演示](https://weiqiluo-hias.github.io/dsh-exoskeleton/)）

---

<details>
<summary>开发者架构、协议与编译说明（程序员点击展开）</summary>

1. **ShellMind 4.0 单主幕极简视觉系统与纯原生矢量图标**：
   - `ThemeManager` 固化亮/暗双态色板（Light `#FFFFFF` / `#F7F7F8` / `#F2F3F5` / `#111214`，Dark `#111215` / `#181A1F` / `#1F2228` / `#F2F3F5`）与 `MODE_SYSTEM` / `MODE_LIGHT` / `MODE_DARK` 切换，`MonoIcons` 提供 25+ 原生单色线性矢量图标并内置零彩色 Emoji 回归守卫。
   - `ScreenLayoutSpec.computeFromMetrics` 结合实时窗口像素、`density`、`fontScale` 与 `TextPaint.measureText("汉")` 动态推导手机单幕抽屉与平板双栏/右侧预览画板排版，支持 HarmonyOS/Android 自由多窗与外接键盘不重建。
2. **BYOT 零服务器远程网页通道（v4.0.0）**：
   - `RemoteWebChannelManager` 纯 Java 零第三方依赖实现标准 `Chrome Custom Tabs`（原生 `ACTION_VIEW` + `EXTRA_SESSION` / `EXTRA_TOOLBAR_COLOR` / `EXTRA_COLOR_SCHEME` / `EXTRA_TITLE_VISIBILITY` / `EXTRA_SHARE_MENU_ITEM`），通过 `PackageManager` 查询 `android.support.customtabs.action.CustomTabsService` 动态发现本机正版浏览器，零商业网址与零商业包名硬编码；严格校验 `https://` 与本地回环/私网测试地址并拦截 `javascript:`/`file:`/`content:`/`data:`。
   - 四层传输自动路由 `resolveActiveTransport`：`USB > LAN > REMOTE_RELAY > REMOTE_CCT > LOCAL`。
   - `RelayBeaconProtocol` 解析纯文本双向回呼信标 `[[EXO_MOBILE_CALL:{...}]]` 并回传单行 `[[EXO_MOBILE_RESULT:{...}]]`（`data <= 3200` 字符），物理白名单仅放行 `bg_scroll_collect`（强钳 `1..6` 页）、`pocket_list`、`pocket_add`、`memory_list`、`status`，硬锁拦截非白名单操作及金融/支付/密码/删除关键词。
   - `BgBrowserRelayController` 封装后台小屏托管正版浏览器策略，内置 `detectAuthOrChallengeScreen`（登录/账号选择/二次验证/人机校验检测，长文防误判）与 `shouldYieldToForegroundBrowser`（前台同浏览器礼让），遇阻安全优雅回退至 `Chrome Custom Tabs`。
3. **移动端开放 Agent Harness：无图优先滚屏采数与自动场景隐身**：
   - `BgVirtualDisplayManager` 新增 `bg_scroll_collect`（对应 MCP 工具 `mobile_scroll_collect` 与端侧独立工具），支持多页去重合并、连续 2 页无新增自动触底、`stopKeywords` 提前停止、`uiautomator` XML 文本补采，默认严格不附截图（仅 0 可读文本或显式要求时附兜底图）。
   - `AutoStealthGuard` 基于 `ApplicationInfo.CATEGORY_GAME`、通用金融/支付/游戏包名词干与行业标题特征及用户自选清单实现零商业包名硬编码的自动场景隐身状态机，并严格尊重用户手动隐身锁定覆盖权。
4. **外置皮层双向记忆同步与通用 MCP 伴侣通道**：
   - `DualMemoryVault` 与 `ExoRemoteClient` 支持拉取桌面外置皮层 `/api/exoskeleton/memory/cards`（兼容平铺 `cards` 与分组 `canon/domains/playbooks/archive` 及 ISO-8601 时间戳），并在手机端一键标过时时回写 `/api/exoskeleton/memory/mark-stale`（旧中枢 404 时静默降级回本地）。
   - `MobileCompanionServer` 提供动态端口回退、UDP/mDNS 发现、标准 Streamable-HTTP MCP（`POST /mcp`）以及 `/companion/manifest`、`/companion/skill.md`；`WirelessAdbPairer` 与 `SelfAdbReviver` 提供纯 Java SPAKE2 + TLS 1.3 免电脑无线调试配对与脱机自唤醒。
5. **从源码编译**：
   - 环境要求：JDK 17、Android SDK 35、Gradle 8.7（零新增第三方库）：
     ```bash
     gradle testDebugUnitTest assembleDebug assembleRelease --stacktrace
     ```
   - 如需构建正式签名 APK，请通过 Gradle 属性或 `apksigner` 传入自己的 `.jks` 签名证书（仓库不包含个人证书与密钥）。
6. **工程实践与避坑手册**：
   - 详见 [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md)。

</details>

---

## 开源协议

[MIT License](LICENSE)
