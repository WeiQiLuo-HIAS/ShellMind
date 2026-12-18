# ShellMind

一个装在安卓手机和平板里的极简 AI 助手：免刷机、无广告、数据留在手机本地，单主幕界面自适应亮暗外观；平时能打字或说话帮你记取件码、调手机开关、在后台小屏省流量查软件，在家无线连电脑共享记忆与文件，出门切 4G 也能免服务器直连你的官方远程 AI 网页。

[在线网页体验（不用安装）](https://weiqiluo-hias.github.io/ShellMind/) ｜ [下载安卓安装包（.apk）](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [出门远程连接指南](./docs/REMOTE_CHANNEL_KIT.md) ｜ [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md) ｜ [English](./README_EN.md)

第一次打开 GitHub 不会下载？请点页面右侧的「Releases」（手机浏览器往下翻就能看到），点开最新版本里的 `.apk` 文件下载安装即可。不要点绿色的「Code -> Download ZIP」，那是给开发者看的源码包，手机装不上。

## 装完不用翻长教程，不懂直接问 App 里的 AI

打开 ShellMind 首页，界面干净得只有顶部状态栏、中间对话区和底部输入框。不知道怎么用、怎么连电脑或怎么开权限，直接在对话框里问它就行。哪怕刚装好还没填密钥也没连电脑，直接点首页的示例问题，或者问「怎么连电脑」，它会一步步用大白话带你点。

## 装到手机上能帮你干什么

- **单主幕极简设计，可见但防误触，自动适配亮暗与平板双栏**：去掉繁杂的底部栏和旧双轨面板，顶栏状态胶囊与底部输入框实时呈现当前连接状态；受前置条件限制的附件、开关与按钮在条件未齐前保持可见但柔和锁灰并直接标明解锁条件，告别误点报错与开关弹回。左滑抽屉集中收纳「临时备忘」「我记住的事」「以前聊过」「功能面板」和「设置」，默认跟随系统浅色/暗色外观并支持华为平板常驻左栏与右侧内容预览。
- **取件码离线存/查闭环与控手机秒执行**：说一句「帮我记个取件码：菜鸟驿站 4-2-1088」，零网络、零密钥也能立刻落进左滑抽屉的「临时备忘」；随时直接问「我的取件码是多少」或「我刚才记了什么」，无需网络和密钥也能离线按时间倒序秒查；连上模型后未过期备忘也会自动带入对话上下文。调亮度、开手电筒、静音、开启勿扰同样在手机本地完成，并在改完后复核真实权限，点撤回即可恢复。
- **后台小屏纯文本采数与银行与游戏隐身**：需要比价或翻看其他应用时，可在后台小屏按无图优先方式翻页采集纯文本并去重（副屏无可读节点时绝不偷抓主屏，改为提示改用单次截图或交由机主处理）；遇到登录、验证码或最终付款界面一定会停手交给你本人确认。隐身保护分为两级：1 级零额外权限，随时点设置里的「立即一键隐身」或下拉快捷磁贴即可真实关闭无障碍、后台副屏与调试开关；2 级在自愿授权系统「使用情况访问权限」后，后台自动监测前台切入银行、支付或游戏应用并真实隐身，切回普通应用后再按原状态恢复。
- **电脑与手机双向记忆同步，标过时真正生效**：连上家里的 [DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) 后，手机与电脑端的「我的记忆」双向同步长期习惯卡片并在本机持久化缓存（重启不丢）；手机新记下的偏好会自动异步同步回电脑，在左滑抽屉一键「标过时」后会立刻从模型上下文中剔除并回写电脑（核心原则卡片带二次确认）。
- **出门切 4G 自动切换主副位，本机正版浏览器免密一键远程直达**：点顶部状态胶囊打开连接窗口，6 位局域网连接码已提前算好直接可见；在家连 Wi-Fi 时局域网直连居上方主位，出门切 4G 后自动把「出门远程连接（免服务器）」升至上方主位并将局域网卡柔和锁灰。无论手机连电脑还是电脑反向配对，都会完整同步远程地址与无线凭据；贴入电脑 AI 软件自带的官方 `https://` 远程地址保存后，点击「打开远程页」即可借本机正版浏览器免密直达。详见 [出门远程连接指南](./docs/REMOTE_CHANNEL_KIT.md)。
- **真按住说话、系统分享直投与纯文本模型语音适配**：录音未授权时右下角直接提示「开启语音」，授权后变为真正的「按住说话」（按下震动开录、松开发送、上滑取消）；使用 DeepSeek 等纯文本模型时自动优先本机系统语音识别转成文字，绝不盲打云端转写 404。在其他应用点系统「分享」发给 ShellMind，离线也能「存进临时备忘」和「离线整理要点」，连上电脑或模型后直接「让 AI 处理」。

## 和手机自带语音助手有什么不同

| 手机自带语音助手（小爱 / Siri 等） | ShellMind 4.1 |
| :--- | :--- |
| 常常提示暂不支持，或者霸占当前屏幕慢慢点 | 在后台小屏里无图优先翻页采数，不打断你刷手机 |
| 只能用手机厂商固定模型，无法联动电脑 | 在家有线/局域网连电脑共享记忆和算力，出门切 4G 免服务器借正版浏览器直连远程页 |
| 换台手机习惯就清零，不记得连续任务 | 记忆条目透明可见、一点标过时，换安卓机和华为平板也能导出脱敏备份 |
| 封闭在单一厂商云端 | 数据留在手机本地，进银行/游戏自动隐身，付款与登录前一律停手交给你本人 |

## 3 步开始用

1. 去右侧「Releases」下载最新的 `.apk` 安装到安卓手机或平板（含华为平板）。升级新版直接覆盖安装即可，聊天记录与记忆都会完整保留。
2. 打开首页即可直接试着记取件码、整理笔记或开系统设置；左滑抽屉底部点「设置」，默认只露最常用的 5 个选项，展开「进阶选项（极客模式）」可统一通过 4.1 主题弹窗进入「手机独立模型与密钥」「后台副屏与无线调试」「设备状态体检」和「运行诊断日志」。
3. 按你的使用场景任选一种连接方式（支持自动按顺序切换）：
   - **在家连电脑一起用**：打开电脑上的 [DSH 电脑工作台](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，点顶部状态胶囊即可看到已提前算好的 6 位连接码，点一键连接或输入电脑 6 位码（输满第 6 位自动连接），手机不用填密钥。
   - **出门切 4G 远程直连（免服务器）**：切 4G 后打开连接窗口，上方主位自动切换为「出门远程连接（免服务器）」，贴入官方 `https://` 远程地址（剪贴板有链接时自动提示一键填入）保存即可借本机正版浏览器免密直连。
   - **手机单独用**：左滑抽屉 -> 点底部「设置」-> 展开「进阶选项（极客模式）」-> 进入「手机独立模型与密钥」，直接粘贴密钥自动识别对应厂商并填好默认地址，填齐即点亮「测通并保存」（密钥仅存手机本地）。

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

1. **ShellMind 4.1 单一物理真值引擎与可见防误触 UI 体系**：
   - `ConnectionStateEngine` 纯函数底座一次性采集 Wi-Fi / 热点 / USB / 配对 / 远程通道 / 本地模型 / 后台副屏 / 权限状态并输出统一门控快照（`READY` / `LOCKED_VISIBLE`），驱动顶栏状态胶囊、输入框引导语、附件四宫格、连接弹窗 4G/Wi-Fi 自动主副位升降以及无线调试 3 关锁灰 + 分屏原地输码面板。
   - `ThemeManager` 固化亮/暗双态色板（Light `#FFFFFF` / `#F7F7F8` / `#F2F3F5` / `#111214`，Dark `#111215` / `#181A1F` / `#1F2228` / `#F2F3F5`）与 `MODE_SYSTEM` / `MODE_LIGHT` / `MODE_DARK` 切换，`MonoIcons` 提供 25+ 原生单色线性矢量图标并内置零彩色 Emoji 回归守卫；全应用统一使用 4.1 主题圆角弹窗，彻底清场 3.x 旧双轨入口。
   - `ScreenLayoutSpec.computeFromMetrics` 结合实时窗口像素、`density`、`fontScale` 与 `TextPaint.measureText("汉")` 动态推导手机单幕抽屉与平板双栏/右侧预览画板排版，支持 HarmonyOS/Android 自由多窗与外接键盘不重建。
2. **BYOT 零服务器远程网页通道（本机正版浏览器免密直达）**：
   - `RemoteWebChannelManager` 纯 Java 零第三方依赖实现标准 `Chrome Custom Tabs`（原生 `ACTION_VIEW` + `EXTRA_SESSION` / `EXTRA_TOOLBAR_COLOR` / `EXTRA_COLOR_SCHEME` / `EXTRA_TITLE_VISIBILITY` / `EXTRA_SHARE_MENU_ITEM`），通过 `PackageManager` 查询 `android.support.customtabs.action.CustomTabsService` 动态发现本机正版浏览器，零商业网址与零商业包名硬编码；严格校验 `https://` 与本地回环/私网测试地址并拦截 `javascript:`/`file:`/`content:`/`data:`。
   - `MobileCompanionServer` 在 `/companion/pair` 与 `/companion/pair/request` 反向配对路径同步解析并灌入 `bootstrapBundle` 与 `remoteWebUrl`，双向配对均不丢失远程通道和无线凭据。
3. **移动端开放 Agent Harness：副屏防错抓采数与两级真隐身**：
   - `BgVirtualDisplayManager` 提供 `bg_scroll_collect`（对应 MCP 工具 `mobile_scroll_collect`），支持多页去重合并、连续 2 页无新增自动触底与 `stopKeywords` 提前停止；在后台副屏（`displayId > 0`）拿不到无障碍节点时严禁回退抓取主屏 Display 0，诚实返回结构化提示。
   - `AutoStealthGuard` 提供两级真隐身：1 级 `enterTrueStealth` / `exitTrueStealth` 零额外权限手点真实关闭并按原状态恢复无障碍、后台副屏与调试开关；2 级 `UsageStatsForegroundWatcher` 脱离无障碍服务鸡生蛋依赖，在用户自愿授权 `PACKAGE_USAGE_STATS` 后基于 `ApplicationInfo.CATEGORY_GAME` 与通用金融/支付/游戏特征低耗电自动守护。
4. **我的记忆双向同步与通用 MCP 伴侣通道**：
   - `DualMemoryVault` 与 `ExoRemoteClient` 支持拉取电脑端记忆 `/api/exoskeleton/memory/cards` 并本地持久化缓存、将手机新记忆异步上行提议至 `/api/exoskeleton/memory/propose`、标过时时真正过滤出 `getFrozenUserMarkdown` 提示词并回写 `/api/exoskeleton/memory/mark-stale`（针对 `canon/` 核心原则二次确认并传 `confirmed: true, actor: "human"`）。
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
