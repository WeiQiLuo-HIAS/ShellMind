# ShellMind

一个免 Root、无广告的安卓随身 AI 助手（自动适配亮暗外观与华为平板双栏）。离了电脑就能在手机里独立运行，连上电脑还能随时接管电脑上的 AI 对话和文件。

[下载最新正式版 APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [在线交互演示（不用安装）](https://weiqiluo-hias.github.io/ShellMind/) ｜ [3 分钟新手上手指南](./docs/BEGINNER_GUIDE_ZH.md) ｜ [配套电脑端（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ｜ [English](./README_EN.md)

装完不知道怎么配，直接打字问 App 里的 AI 就行（哪怕还没填密钥、也没连电脑，内置离线引导也会一步步带你点）。第一次用 GitHub 下载直接点上面的正式版 APK 链接，进页面往下拉找到 `.apk` 文件安装即可，不要点绿色的 `Code -> Download ZIP`（那是源码包，手机装不上）。

---

## ShellMind 能帮你干什么（v4.3.8）

打开 App 底部是四个清爽分页：**助理**（日常对话与随身办事）、**群聊**（电脑端原会话直聊与项目群）、**百宝箱**（离线识字、后台副屏、备忘与电脑文件）、**我的**（模型密钥、配对连接与正式版更新）。

### 1. 免 Root 安卓独立随身 AI 大脑（离了电脑也能单独用）

- **直连主流模型，密钥只留在自己手机里**：打开左滑抽屉或「我的」→「设置」→「手机独立模型与密钥」，支持 DeepSeek、Gemini、豆包、硅基流动、通义千问、OpenRouter 及任意 OpenAI 兼容服务。填好密钥后会先做免费只读验证，测通再保存，密钥由安卓系统密钥库加密存放在本机（不上传云端备份），随时可一键移除。
- **多模态发图、发 PDF、语音对话与原图查看**：对话框左下角「+」随时拍照识图、从相册选图或附 PDF/文档，气泡内直接呈现圆角高清缩略图，点开即可全屏双指缩放看原图；支持按住说话与连续语音对话，断网时也能离线拍照提取中文文字、整理零碎笔记、记取件码和开手电筒/勿扰模式。
- **个人习惯备忘与随时掌控隐私边界**：说一句「帮我记个取件码：菜鸟驿站 4-2-1088」断网就能存进「临时备忘」，个人习惯记在「我记住的事」里；涉及敏感内容直接说「别传到网上」或「仅本机处理」，系统会在出口物理拦截外发（附带图片自动改走本机离线识字）；任务中途随时说「停一下」或「我来」就会立刻停手交给你。

### 2. 后台隐身副屏跨软件跑腿 + 统一视觉识字点击

- **不抢主屏，拔线切 4G/5G 照常跑**：在「设置」→「后台副屏与无线调试」启动后台副屏后，查价格、翻列表可以在后台静默完成，不打断你正常刷手机。后台副屏启动后运行在手机本地，拔掉数据线、断开 Wi-Fi 切纯 4G/5G 照常运行（只有重启手机或手动隐身停服后想免电脑重新唤醒，才需临时连一下任意 Wi-Fi 点一次免码唤醒，或插数据线授信一次）。
- **无障碍受限时自动视觉识字点击**：遇到微信、小程序或自绘界面拿不到无障碍控件时，主屏和副屏统一自动切入内置免费离线中文识字，直接读文字并按像素坐标点击、滑动或粘贴表单内容。
- **游戏与银行软件一键隐身保护**：在「设置」→「隐私与隐身」里，随时可点「立即一键隐身」（或放进下拉快捷开关）立刻收起辅助与调试态；按需开启自动场景隐身后，切进银行、支付或游戏软件自动隐身，切回普通软件再恢复。遇到登录、验证码、指纹/面容或密码付款屏一定会停手交给你本人。

### 3. 选配电脑端后的无缝协同（平权加分项）

如果你电脑上同时装了配套的 [外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，在手机「设置」→「我的电脑」粘贴配对链接或扫一下，就能一次配好数据线、同 Wi-Fi、手机热点和出门 4G/5G 端到端加密直连（对话内容不经第三方留存）：

- **随时看控电脑原会话与多模型切换**：在「群聊」分页直达电脑上的 `Antigravity`（反重力）、`Codex` 和 `DSH` 原会话，会话列表按真实标题、运行状态和活跃时间排序，运行中的对话自动置顶；在输入框左侧点「资料」可一次直传最多 8 份图片、PDF 或文本，发消息 0 毫秒即时上屏并显示实时思考活态反馈，气泡内直接看原图缩略图。
- **项目群聊、三句速览、电脑汇报与离线查回信**：在「群聊」里支持全员大群与「项目群聊」，内置双速讨论串折叠与「三句速览」（点一条摘要直接滚到并高亮原话）；点群成员可直接跳进对方原会话，返回或重开时保留原位置、引用与草稿；发完长任务不用一直守着，离开聊天页后可在「原会话回信」查收正式答复，阶段进展与待确认事项也会汇总到「电脑汇报」并静音推送到通知栏。
- **电脑文件直看与共享记忆**：点主界面左下角「+」→「电脑文件」（或在「百宝箱」进入），直接浏览电脑里的图片、PDF 与文档，图片和 PDF 支持应用内翻页预览并自动本地缓存最近 15 份，断开电脑也能离线回看；电脑总结的长期习惯自动同步到手机，每条回复参考了哪条记忆都会标明出处，点开即可核对或标过时。

### 4. 清爽正式版体验与无损升级

- 普通用户默认在「我的」→「关于与更新」只走正式版检查与 SHA-256 完整性校验，经系统安装页覆盖安装，不会丢失聊天记录、密钥、备忘或电脑配对。
- 面向重度玩家或开发者的电脑端加密热推测试包（支持后台副屏在线时静默覆盖并自动重开新版，离线时平滑切系统安装页）已统一收纳到「开发者选项」，需要时在「关于与更新」里连续点击版本号 5 次即可开启。

---

## 3 分钟装好开用

1. **下载安装**：点页面顶部的 [下载最新正式版 APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest)，下载最新 `.apk` 安装到 Android 8.0 及以上的手机或平板（含华为平板）。以后升级直接覆盖安装即可，不用先卸载。
2. **填一个模型 Key 立刻开用**：刚装好就可以先试离线记取件码、拍图提字或调系统开关；想用 AI 对话时，点底部「我的」→「手机独立模型与密钥」，选一家常用服务商粘贴密钥，点「测通并保存」就能直接当随身 AI 用。哪里不会点，直接在首页打字问它就行。
3. **按需解锁进阶玩法**：
   - 想让 AI 在后台不抢屏帮你翻软件：打开「我的」→「后台副屏与无线调试」，按界面里的 3 步提示操作即可。
   - 想出门随时看控家里电脑的 AI 和文件：在电脑启动 [外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) 复制配对链接，到手机「我的」→「我的电脑」粘贴即可连上。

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
- **密钥与边界硬隔离**：`SecureCredentialStore` 基于 Android Keystore AES-256-GCM 加密存放模型密钥（位于 `getNoBackupFilesDir()`，不参与云备份）；`AiBootstrapCoordinator` 使用递增 `attemptId` 隔离候选配置与免费只读探活；`ExecutionGuard` 在网络出口实施 `localOnly` 硬锁与人工接管 `CancellationToken` 强取消。
- **统一视觉识字与触控底座**：`UnifiedScreenEngine` 统一主屏与后台虚拟副屏的「无障碍语义树优先 + 离线中文 `LocalOcrEngine` 像素坐标兜底 + 同屏缓存 + Shizuku/无障碍触控」，并对支付/指纹/密码屏实施全链路物理拦截。
- **多模态 Harness 与更新分轨**：`ChatAttachmentMedia`、`RemoteAttachmentStore` 与 `RemoteConversationState` 支撑本地/远程多模态持久化与 0ms 乐观气泡去重融合；普通用户默认走 `AppSelfUpdater` 正式版 SHA-256 校验更新，开启「开发者选项」后解锁 `PairedUpdate` + `PairedSilentInstaller` 端到端加密双轨同签热推（`sm_shz_hub` 在线时静默覆盖自启，受限时降级 Android 12+ `PackageInstaller`）。
- **自动化防漂移门禁**：`ProductTruthRegistry` 与 `ProductTruthAntiDriftTest` 守卫界面锚点、Agent 引导与公开文档同步。

### 目录速览
- `app/src/main/java/io/github/shellmind/`：纯 Java 原生 Android 客户端源码
- `app/src/test/java/io/github/shellmind/`：JVM 单元测试与防漂移门禁套件
- `docs/ARCHITECTURE_MAP.md`：一页式核心垂线定位地图
- `docs/KNOWLEDGE_BASE.md`：工程哲学与免 Root 安卓实战避坑手册
- `docs/demo/index.html`：纯前端零依赖交互演示页（发布至 GitHub Pages）

### 从源码编译（JDK 17、Android SDK 35、Gradle 8.7）
```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

</details>

---

## 开源协议

[MIT License](LICENSE)
