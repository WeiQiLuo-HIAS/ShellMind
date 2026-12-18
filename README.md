# ShellMind

一个装在安卓手机和平板里的极简随身 AI 助手：免刷机、无广告、数据留在你自己手里，自动适配亮暗外观和华为平板双栏。平时能打字或按住说话帮你记取件码、调手机开关、在后台小屏替你翻软件查信息；连上家里电脑后，无论是插数据线、连 Wi-Fi、开个人热点，还是出门用 4G/5G 加密直连，全程都在手机原生界面里顺手操控电脑上的各种 AI 软件，并同步同一份记忆。

[在线网页体验（不用安装）](https://weiqiluo-hias.github.io/ShellMind/) ｜ [下载安卓安装包（.apk）](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md) ｜ [English](./README_EN.md)

第一次打开 GitHub 不会下载？点页面右侧的「Releases」（手机浏览器往下翻就能看到），点开最新版本里的 `.apk` 文件下载安装即可。不要点绿色的「Code -> Download ZIP」，那是给开发者看的源码包，手机装不上。

---

## 装完不用翻教程，不懂直接问 App 里的 AI

打开 ShellMind 首页，画面干净得只有顶部状态栏、中间对话区和底部输入框。刚装好还没连电脑也没填密钥时，可以直接点底部的「先体验离线演示」30 秒看懂完整用法，或者直接试着让它记个取件码、整理笔记；一旦连上电脑或填好模型密钥（就是各家 AI 平台发给你的专属接入密码 / API Key；如果连电脑一起用，手机上完全不用填），里面的 AI 会主动问你平时最常用什么、最烦什么琐事，按你的习惯只把真正用得上的功能摆到眼前。

---

## 装到手机上能帮你干什么

- **纯原生手机界面直连电脑，在家出门都不缩屏**  
  连接电脑时全程在 ShellMind 专为单手竖屏设计的界面里聊天和拍板，不再跳转缩小成蚂蚁字的电脑网页。支持保存多台电脑并随时切换：插数据线、连同一 Wi-Fi 或手机开个人热点给电脑连时自动发现直连；出门切 4G/5G 自动切到端到端加密直连，不经第三方保存你的对话。连上电脑后，点顶部即可自由切换这台电脑上已经接入的任意 AI 软件或工具。
- **把电脑的进度和待确认事项推到手机上**  
  离开电脑座位也不用干等：长任务进展会静默显示在手机通知栏，遇到需要你点头拍板或试听确认的步骤（比如音场调节每轮听感确认、代码改动放行），手机直接弹出「待你拍板」一键选择卡片；如果你已经在电脑上点过确认，手机上的旧提醒会自动静默消失。
- **后台小屏自动查软件，自带纯离线中文识字**  
  查比价、翻列表时，可以在后台小屏自动翻页提炼纯文本，不打断你正常刷手机；遇到纯图片、图表或常规方式读不到文字的页面，会自动用内置的免费离线中文识字提取文字和位置（国内无谷歌框架、完全断网也能用），不再反复上传几十张大图耗流量。遇到登录、验证码或最终付款界面一定会停手交给你本人。
- **银行与游戏两级真隐身保护**  
  1 级不用额外权限，随时点设置里的「立即一键隐身」或下拉快捷开关即可暂停后台辅助和连电脑调试状态，避免被银行或游戏软件误判；2 级在自愿开启「使用情况访问」后，打开银行、支付或游戏软件时自动隐身，切回普通软件再恢复。
- **离线记取件码、控手机与系统分享直投**  
  说一句「帮我记个取件码：菜鸟驿站 4-2-1088」，断网也能存进左滑抽屉的「临时备忘」，随时问「我的取件码是多少」离线秒答；调亮度、开手电筒、静音、开勿扰本地立刻生效并可撤回。在微信、小红书、浏览器点系统「分享」给 ShellMind，半秒就能存进备忘或转给电脑处理。
- **电脑手机共用一份记忆，应用内一键安全更新**  
  连上电脑上的 [外骨骼](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) 后，电脑总结的长期习惯自动带到手机，回复参考了哪条记忆会在下方标出出处，点开就能看原文或一键「标过时」。后续发新版时，直接在抽屉「设置 → 关于与更新」点「检查更新」，自动核对安装包完整未被篡改后直接覆盖升级，不丢记录。

---

## 3 步开始用

1. 去右侧「Releases」下载最新 `.apk` 安装到安卓手机或平板（含华为平板）。升级新版直接覆盖安装即可，聊天记录和设置都会保留。
2. 刚打开就可以直接点「先体验离线演示」，或者试着让它记个取件码、调手机开关。
3. 按你的场景任选连接方式：
   - **连家里电脑一起用（最推荐）**：在电脑上启动 [外骨骼](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，复制配对链接，到手机里点顶部状态栏 →「粘贴配对链接」就能一次配好有线、局域网、热点和 4G 加密直连；如果手机和电脑正连着同一 Wi-Fi 或个人热点，直接点一下发现到的电脑或互输 6 位码也能连上。
   - **手机单独用**：左滑抽屉 → 底部「设置」→「进阶选项」→「手机独立模型与密钥」，粘贴你的模型密钥，会自动识别厂商并填好地址（密钥仅保存在你手机本地）。

---

## 相关资料与配套项目

- 配套电脑端项目：[外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)（[在线体验](https://weiqiluo-hias.github.io/dsh-exoskeleton/)）
- [新手图文教程](./docs/BEGINNER_GUIDE_ZH.md) · [完整更新日志](./CHANGELOG.md) · [电脑与其他 AI 接入说明](./AI_SETUP.md) · [一页式架构定位地图](./docs/ARCHITECTURE_MAP.md)

---

<details>
<summary>开发者架构、协议与编译说明（程序员点击展开）</summary>

1. **五态自动路由与端到端加密直连**：
   - `ConnectionStateEngine` 与 `ExoRemoteClient` 按 `USB_DIRECT > LAN_WIFI(含个人热点) > REMOTE_TUNNEL(exo-e2ee-v1) > LOCAL_AI > OFFLINE` 自动择优；只读 `GET` 超时允许切路重试，有副作用 `POST` 发出后遇未知超时绝不盲重放。
   - `ExoE2eeCrypto` 使用标准 `javax.crypto` 实现 `AES-256-GCM`（12B IV + 128-bit AuthTag + 请求/响应独立 AAD + ±5 分钟防重放）与 `exo://pair?v=1&d=...` 深链导入；`ExoHostProfileStore` 支持多主机档案与动态拉取 `/api/exoskeleton/mobile/hosts`（零硬编码宿主）。
   - 支持 UDP `8956` 局域网与个人热点广播零延迟发现，已保存主机自动合并新网段地址并静默重连。
2. **后台小屏采数、离线中文 OCR 与两级隐身**：
   - `LocalOcrEngine` 定义可插拔 `OcrProvider` 接口，默认内置 `com.google.mlkit:text-recognition-chinese:16.0.1`（随包离线模型、Apache-2.0、零 GMS 联网依赖），接入 `BgVirtualDisplayManager` 的 `bg_snapshot` 与 `bg_scroll_collect` 在 0 节点页面自动提字与坐标去重；敏感银行/支付/密码页物理禁采禁 OCR。
   - `AutoStealthGuard` 提供 1 级零权限手动真隐身与 2 级 `PACKAGE_USAGE_STATS` 自动场景隐身。
3. **驻留 AI 自控原语、持续进度通知、离线演示与自更新**：
   - `CommandCoordinator` 提供 `StepLoopGuard`（默认 64 步大上限 + 连续重复停滞熔断 + 无工具优雅汇总收口）与通用声明式 `shellmind_control` 自控原语；
   - `ExoNotificationSync` 提供静音低打扰 `setProgress` 持续进度条及基于 `recentlyResolvedApprovals` 的跨端自动撤回；
   - `AppSelfUpdater` + `UpdateApkProvider` 实现 GitHub Release 拉取、`SHA256SUMS.txt` 逐字节校验与覆盖安装；`OfflineDemoController` 提供内存隔离免配置体验。
4. **从源码编译**（JDK 17、Android SDK 35、Gradle 8.7）：
   ```bash
   ./gradlew testDebugUnitTest assembleDebug assembleRelease
   ```
   完整代码定位见 [`docs/ARCHITECTURE_MAP.md`](./docs/ARCHITECTURE_MAP.md) 与 [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md)。

</details>

---

## 开源协议

[MIT License](LICENSE)
