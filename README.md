# ShellMind

一个免 Root、无广告的安卓独立随身 AI 助手，自带后台副屏跨 App 跑腿能力（自动适配亮暗外观与平板双栏）。不用连电脑就能在手机里独立聊天、离线识字和后台办事；连上电脑后，手机与电脑平权互借能力，随时直看电脑交付的大文件、处理待确认事项和跨端协作。

[在线互动演示（不用安装）](https://weiqiluo-hias.github.io/ShellMind/demo/) ｜ [下载最新正式版 APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [3 分钟新手上手指南](./docs/BEGINNER_GUIDE_ZH.md) ｜ [配套电脑端（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ｜ [English](./README_EN.md)

装完不知道怎么配，直接打字问 App 里的 AI 就行（哪怕还没填密钥、也没连电脑，内置离线引导也会一步步带你点）。第一次用 GitHub 下载直接点上面的正式版 APK 链接，进页面往下拉找到 `.apk` 文件安装即可，不要点绿色的 `Code -> Download ZIP`（那是源码包，手机装不上）。

---

## ShellMind 能帮你干什么（v4.7.5）

打开 App 底部是清爽的 **3-Tab 极简架构**：**消息**（统一消息列表：手机独立「随身助理」、电脑对话与项目群聊平等混排，点进同一主画布聊天并可在顶栏 1 步互切）、**百宝箱**（离线识字、后台小窗、隐身护盾、取件码备忘与双向文件互传）、**我的**（模型密钥、语音接管、一码连电脑与自动静默更新）。

### 1. 免 Root 独立随身 AI 助手（离电脑也能单独用）

- **直连主流模型，密钥只留在自己手机里**：打开「我的」→「手机独立模型与密钥」，支持 DeepSeek、Gemini、豆包、硅基流动、通义千问、OpenRouter 及任意 OpenAI 兼容服务。保存前先做免费只读测通，密钥经安卓系统密钥库加密存在本机（不上传云端备份），随时可一键移除。
- **讯飞 / 系统输入法语音一键接管，停顿绝不误发**：支持纯文本模型在前台输入框直接唤起手机当前输入法语音键（适配讯飞、微信输入法、搜狗、百度、Gboard 等），即便未单独授予麦克风权限也能流畅听写；悬浮窗与输入框彻底取消停顿自动提交，思考停顿再久都完整保留草稿，确认后再手动发送。
- **离线拍照识字、多模态阅读与随身工具**：断网就能离线拍照提取中文文字、直读手机本地 PDF 与文档、记取件码和零碎备忘、呼出划词快处与圈屏问答；支持逐句流式语音朗读与真人插话打断、7 天通知取件码聚合、自然语言定时提醒以及 4×1 桌面快捷小组件。
- **严格守住隐私边界**：涉及敏感内容直接说「别传到网上」或「仅本机处理」，系统会在出口物理拦截外发（图片自动改走本机离线识字）；任务中途随时说「停一下」或「我来」立刻停手交给你。

### 2. 后台副屏跨 App 跑腿 + 隐身护盾

- **不抢主屏，拔掉数据线切 4G/5G 照常跑**：在「我的」→「后台副屏与无线调试」启动后台小窗后，查价格、翻列表、查信息可在后台静默完成，不打断你正常刷手机。服务拉起后运行在本机，拔掉数据线、断开 Wi-Fi 切纯 4G/5G 照常运行（支持按需静默续接：无 Wi-Fi 零拨动、不破坏原有系统开关、恢复中途遇隐私应用立刻中止还原）。
- **五阶段首帧诚实校验 + 离线视觉识字点击**：启动后台任务前逐项核验服务、权限、虚拟屏、目标应用前台与首帧画面有效（彻底拒绝纯黑假就绪）；遇到微信、小程序或自绘页面拿不到无障碍控件时，主屏与副屏统一自动切入内置离线中文识字，读出文字并按像素坐标点击。
- **支付、密码与游戏自动隐身护盾**：在「我的」→「隐私与隐身」可随时点「立即一键隐身」（或放进下拉快捷开关），也可按需开启银行、支付、密码与游戏自动避让保护。遇到登录、验证码、指纹/面容或密码付款屏一定会停手交给你本人。

### 3. 与电脑平权互借能力（选配加分项）

如果你电脑上同时装了配套的 [外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，在「我的」→「我的电脑」扫码、粘贴配对链接或输入 6 位配对码，一次配好数据线、同局域网 Wi-Fi、手机热点与出门 4G/5G 端到端加密公网中转自动接力（对话内容不经第三方明文留存）：

- **气泡内 25MB 交付文件直看与自动静默预下载**：电脑端回传的实验周报 PDF、项目方案 PPTX、Word、表格与高清图（单文件支持最大 **25MB**）直接在聊天气泡里展示卡片并后台静默预下载，点「打开」即可直看预览，高清图支持全屏双指缩放与底部内联批注直发回对话。
- **多 AI 对话秒切与失败气泡一键删除**：在「消息」统一列表直达 `Antigravity`（反重力）、`Codex`、`DSH` 对话与「项目群聊」，顶栏 1 步互切并保留草稿与阅读位；发送失败的气泡支持一键「重试」或一键「删除」（彻底移除不再复活），陈旧或附件失效的失败记录也会自动清理。
- **离线回复、待确认拍板与双向文件互传**：发完长任务可以放心离开，在「离线回复」查收正式结果、在「电脑汇报」看阶段进展，遇到待确认事项直接在手机点通过或写意见打回；通过「百宝箱」或输入框左下角「+」→「电脑文件」可随时双向互传图片、PDF 与文档，最近看过的文件离线也能回看。

### 4. 一键安装横幅与可信电脑自动静默更新

- **聊天页与首页同步提醒，无损覆盖升级**：新版在后台完成下载与 SHA-256 完整性校验后，首页与聊天页顶部都会浮出「ShellMind 新版 v4.7.5 已下载好 · 一键安装」横幅，点一下即可无损覆盖升级，完整保留聊天记录、密钥、备忘与电脑配对。
- **允许已配对电脑自动静默更新**：在「我的」→「关于与更新」里，已配对电脑的普通用户可直接开启「可信电脑自动静默更新」开关（无需进入开发者选项）；开启后在后台副屏在线时优先静默覆盖并自动重开新版，条件不足时平滑切回系统安装页确认。

---

## 3 分钟装好开用

1. **先看演示或直接安装**：想先体验效果可以直接打开 [在线互动演示](https://weiqiluo-hias.github.io/ShellMind/demo/)；准备安装就点顶部 [下载最新正式版 APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) 下载 `.apk` 装到 Android 8.0 及以上手机或平板，升级时直接覆盖安装即可，不用先卸载。
2. **装完立刻能用**：不填密钥就能先用离线识字、取件码备忘和本机快捷工具；想开启 AI 对话，去「我的」→「手机独立模型与密钥」选一家常用服务商粘贴密钥点「测通并保存」。卡住随时在首页直接打字问内置 AI。
3. **按需开启进阶能力**：
   - 想在后台不抢屏跨 App 跑腿：进「我的」→「后台副屏与无线调试」按步骤开启。
   - 想与电脑平权互借能力：在电脑启动 [外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，到手机「我的」→「我的电脑」扫码或输入 6 位配对码即可连上。

---

## 相关文档

- [3 分钟新手上手指南](./docs/BEGINNER_GUIDE_ZH.md)
- [完整更新日志](./CHANGELOG.md)
- [电脑与任意 MCP AI 接入说明](./AI_SETUP.md)
- [配套电脑端：外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)（[在线演示](https://weiqiluo-hias.github.io/dsh-exoskeleton/)）

---

<details>
<summary>开发者架构、目录与源码编译说明（程序员点击展开）</summary>

### 核心架构与工程约束
- **五态路由与防错护栏**：`ConnectionStateEngine` 与 `ExoRemoteClient` 按 `USB_DIRECT > LAN_WIFI(含个人热点) > REMOTE_TUNNEL(exo-e2ee-v1) > LOCAL_AI > OFFLINE` 自动择优；只读 `GET` 超时允许切路重试，有副作用 `POST` 发出后遇未知超时绝不盲重放。
- **密钥与边界硬隔离**：`SecureCredentialStore` 基于 Android Keystore AES-256-GCM 加密存放模型密钥（位于 `getNoBackupFilesDir()`，不参与云备份）；`ExecutionGuard` 在网络出口实施 `localOnly` 硬锁与人工接管强取消。
- **后台副屏按需静默续接与五阶段核验**：`SelfAdbReviver.OnDemandAutoResumeCoordinator` 与 `BgDisplayRecoveryEngine` 实现单飞合并、网络签名失败缓存、系统开关原值守恒、隐私应用即时中断还原及五阶段首帧诚实就绪校验。
- **25MB 交付缓存与多监听者自更新编排**：`RemoteAttachmentStore` 支持最高 25MB 多后缀交付文件原子缓存与后台预下载；`SelfUpdateOrchestrator` 采用线程安全多监听者广播，同步驱动首页、会话页与「关于与更新」弹窗的更新横幅和可信电脑自动静默更新分级路由。
- **自动化防漂移门禁**：`ProductTruthRegistry`、`ProductTruthAntiDriftTest` 与 `PlanBSingleCanvasNavigationTest` 守卫界面锚点、单画布导航与公开文档同步。

### 目录速览
- `app/src/main/java/io/github/shellmind/`：纯 Java 原生 Android 客户端源码
- `app/src/test/java/io/github/shellmind/`：JVM 单元测试与防漂移门禁套件
- `docs/ARCHITECTURE_MAP.md`：一页式核心垂线定位地图
- `docs/KNOWLEDGE_BASE.md`：工程哲学与免 Root 安卓实战避坑手册
- `docs/demo/index.html`：纯前端零依赖 400dp 互动演示页（发布至 GitHub Pages）

### 从源码编译（JDK 17、Android SDK 35、Gradle 8.7）
```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

</details>

---

## 开源协议

[MIT License](LICENSE)
