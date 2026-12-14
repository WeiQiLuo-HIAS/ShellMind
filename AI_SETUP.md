# ShellMind · AI 接入与一次性授权说明

> 给人类用户看：不管你用的是 [DSH 电脑工作台（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，还是电脑上任意支持 MCP / Skill 的 AI 助手，都可以用两句话让它帮你自动完成配置：
> - 已经装好手机应用想直接连电脑 AI：打开手机 ShellMind 第 2 个标签「🖥 电脑联动」（未连接时直接展示，已连接时点开折叠的「⚙ 连接设置」），点一下「📋 复制 AI 接入引导卡」发给你的电脑 AI 助手即可；
> - 还没装到手机上，想让电脑 AI 帮你下载安装并授权：把下面这句话发给你的电脑端 AI 助手：
>
> `请帮我把 https://github.com/WeiQiLuo-HIAS/ShellMind 这个安卓应用装到连着电脑的手机上，完成一次性永久权限授权并体检确认。`

---

## 一、通用 MCP 接入流程（任意 MCP 兼容 AI 客户端适用）

`ShellMind v3.3.0` 内置了标准 Streamable-HTTP MCP 服务端 (`/mcp`) 与自描述动态能力文档，无需额外安装特定插件即可直接接入，且每台手机自动分配空闲端口（零固定端口配置）：

### 1. 获取手机端引导卡（推荐）
1. 在手机打开 **ShellMind → 第 2 个标签「🖥 电脑联动」**（若已连上电脑，点开顶部折叠的 **`⚙ 连接设置`**），确认伴侣网关已运行（系统会自动绑定可用空闲端口，界面会实时显示当前实际端口及 `MCP:` / `Skill:` 地址）。
2. 点击 **`📋 复制 AI 接入引导卡`** 并粘贴发给你的电脑端 AI 助手。
3. AI 助手会按引导卡自动执行以下步骤：
   - 若尚未配对：支持**双向对称「1 步点允许」弹窗配对**（电脑发起 `POST <baseUrl>/companion/pair/request` + `GET <baseUrl>/companion/pair/status?requestId=...`，手机端弹窗核对 4 位验证码 1 步确认，60 秒过期且带频控与队列上限；或通过手机屏幕的 **6 位限时配对码**（5 分钟 TTL、连错 5 次自动换码）调用 `POST <baseUrl>/companion/pair` 换取真实 `hubToken`；彻底移除外部扫码并将 32 位长密钥隐藏于高级手动设置）；
   - 读取动态能力说明 **`GET <baseUrl>/companion/skill.md`** 与自描述清单元数据 **`GET <baseUrl>/companion/manifest`**；
   - **先征得机主确认**，再把 **`<baseUrl>/mcp`** 挂载到该 AI 客户端自己的原生 MCP / Skill 配置中（不使用任何硬编码外部路径）。

### 2. 手动配置标准 Streamable-HTTP MCP 客户端
如果你的 MCP 客户端支持直接填写远程 HTTP 端点，使用引导卡或界面中显示的实时地址即可接入：
- **Endpoint URL**：`http://<手机局域网IP或127.0.0.1>:<动态端口>/mcp`（若使用 USB 插线，可执行 `adb forward tcp:<动态端口> tcp:<动态端口>` 转发到本地）
- **Transport**：Streamable-HTTP (`GET /mcp` 返回服务元数据，`POST /mcp` 处理 JSON-RPC 2.0 `initialize` / `tools/list` / `tools/call`)
- **Authentication（三选一即可）**：
  - `Authorization: Bearer <token>`
  - `X-Companion-Token: <token>`
  - 查询参数 `?token=<token>`
- **暴露的 8 个核心 MCP 工具**：
  - `mobile_search(app, query, recipeId?, registerPreview?)`：直接传自然应用显示名（本机 `PackageManager` 动态解析，零硬编码包名），后台离屏副屏启动、跳过开屏广告并搜索。
  - `mobile_open(app?, packageName?, recipeId?, uri?)`：在后台离屏副屏打开指定应用或深链。
  - `mobile_act(steps, app?, packageName?)`：批量执行点击、滑动、输入、返回等动作。
  - `mobile_snapshot(includeImage?, registerPreview?, previewLabel?)`：默认同时返回紧凑页面文本摘要与标准 MCP `image/jpeg` 截图块（遇到 0 节点自绘界面时自动截图供视觉识别）。
  - `mobile_recipe(action, app?, packageName?, recipeId?, recipe?)`：管理本机沉淀的应用操作配方（`list` / `get` / `save` / `delete`）。
  - `mobile_handoff(app?, packageName?, reason?)`：遇到登录、验证码或确认付款时安全挂起并交由机主处理。
  - `mobile_catalog(query?, limit?)`：按需检索已存配方与本机可启动应用列表。
  - `mobile_close()`：释放离屏后台副屏会话。

---

## 二、给执行装机的 AI 助手的标准流程

### 1. 判断获取 APK 的方式（二选一）
- **优先方案**：直接引导或下载项目 GitHub Releases 的最新签名正式包 **`ShellMind-v3.3.0.apk`**（<https://github.com/WeiQiLuo-HIAS/ShellMind/releases>）。
- **本地源码编译（仅当本机已有 JDK 17 与 Android SDK）**：
  ```bash
  gradle testDebugUnitTest assembleDebug
  # 输出路径：app/build/outputs/apk/debug/app-debug.apk
  ```

### 2. 检查手机连接并无损安装 / 覆盖升级
> ⚠️ **严禁执行 `adb uninstall io.github.shellmind` 或 `adb shell pm clear io.github.shellmind`！** 会直接清空用户本机密钥、备忘、多会话时间轴、应用配方与已授权记录。

```bash
adb devices -l
adb install -r ShellMind-v3.3.0.apk
```
*(若首次安装与旧测试包签名不同提示 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，先征得用户同意再处理，不可擅自删数据。)*

### 3. 授予「拔线后依然长期有效」的系统权限（Android 14/15 实测 6/6 全通过）

> 提示：若用户使用的是 **Android 11+** 手机且身边没有电脑，也可直接引导用户在手机 **ShellMind** 点击 **`📱 纯手机 6 位码配对无线调试`**，通过系统通知栏完成纯本机 SPAKE2 6 位码配对。

```bash
adb shell pm grant io.github.shellmind android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant io.github.shellmind android.permission.DUMP
adb shell appops set io.github.shellmind WRITE_SETTINGS allow
adb shell appops set io.github.shellmind GET_USAGE_STATS allow
adb shell appops set io.github.shellmind SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener io.github.shellmind/io.github.shellmind.ShellMindNotificationService
```

*(兼容性说明：Android 14/15 禁止通过 `pm grant` 直接授予 `PACKAGE_USAGE_STATS` 或 `WRITE_SETTINGS`，请务必使用上述 `appops set` 命令以确保 6/6 全部干净通过；如果旧版系统不支持 `cmd notification allow_listener`，可先读取现有 `settings get secure enabled_notification_listeners` 后拼接追加 `io.github.shellmind/io.github.shellmind.ShellMindNotificationService`，不要粗暴覆盖用户原有的其他通知监听器。)*

### 4. 可选：为第三方 Shizuku 工具开启「内置权限共享」
如果用户同时使用第三方需要 Shizuku 的玩机工具，可以用当前连接的 ADB 拉起 ShellMind 内置的轻量权限共享服务（`uid=2000`），并引导用户在 ShellMind **「🎛 快捷操作」** 里单独勾选白名单：

```bash
# 具体启动命令可在手机 ShellMind 的「快捷操作 -> 复制电脑启动命令」直接一键复制
```

### 5. 可选：联动电脑端「DSH 电脑工作台（`dsh-exoskeleton`）」
如果用户电脑安装了开源项目 [DSH 电脑工作台（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)：
- **双向对称「1 步点允许」配对 + 对称 6 位限时码（Joint Contract v2）**：
  - 方向 A（电脑找手机，热点撞 Windows 防火墙时最稳）：电脑端调用手机 `POST /companion/pair/request`（携带 4 位 `verifyCode`）并轮询 `GET /companion/pair/status?requestId=...`；手机弹出置顶确认窗，用户核对 4 位码点「允许」即 1 步完成双向互信（一次性送达、60 秒自动过期、同 IP 限流与待审队列上限）。
  - 方向 B（手机找电脑）：手机点击「🔗 请求电脑弹窗确认连接」调用 `POST /remote/mobile/pair/request` + 轮询 `GET /remote/mobile/pair/status`，或在手机端输入电脑的 6 位限时配对码调用 `POST /remote/mobile/pair/code` 换取真正的 32 位 `hubToken`（绝不把 6 位码误写成密钥；双向 6 位码均为 5 分钟有效期 + 连错 5 次自动换码）。外部扫码已移除，32 位长密钥收纳于「⚙ 连接设置」高级抽屉。
- **「🖥 电脑联动」与事件驱动省电单源探活**：
  - 打开页面或网络变化时执行单源探活（有线 USB 隧道 `127.0.0.1` 与无线/热点候选地址分离保存、1 秒快速降级互不覆盖；纯 4G 蜂窝无热点时快跳过 RFC1918 私网并在 2 秒内如实落定离线，保留 `127.0.0.1` 与 Tailscale `100.64.0.0/10` 正常快速探测；隐身模式 0 流量暂停一切网络探测）。
  - 连上后主屏展示 3 张协作卡片：
    1. 手机遥控电脑与拍照传图：发指令、急单、草稿，或点「📷 拍照传到电脑窗口」一步上传图片并通知电脑助手（`/remote/mobile/artifact` 支持 `wakeCoordinator=true` 与 `wakeText`，校验 `coordinatorWoken` 诚实回执并在未通知时提供重试）；电脑端执行高风险操作时经 `/companion/progress` 携带 `approvalId` 实时推送手机置顶横幅、紧急通知与审批卡片，手机一键允许/拒绝（超时审批自动带 `userApprovedOnce` 续跑）；同一 `requestId` 跨同步直出、`/companion/reply` 推送与 `/remote/replies` 轮询严格幂等去重；
    2. 电脑指挥手机后台查 App：电脑 AI 经标准 `/mcp` 调用手机后台小屏幕查应用、汇总信息；遇登录/验证码/风控时走三段式切前台与续跑（拉起对应应用前台给机主操作，处理完回 ShellMind 点继续续跑）；
    3. 手机聊天直接用电脑里的 AI：手机不用填密钥即可调用电脑端 AI，并在电脑端固定复用独立的日常会话不与开发工单混杂（手机后台翻 App 查信息任务派给独立隔离的轻量模型如 `gemini-2.5-flash` / `deepseek-chat` 执行并只回传精炼结果）；手机端实时显示电脑执行进度、切后台自动发系统通知、切回自动补刷，遇到异常时弹出状态卡提供 5 条一键补救按钮；手机直连受限时自动改由已配对的电脑端 AI 接力作答。
- **同 Wi-Fi / 手机热点（SoftAP）免防火墙发现与全等反向中继**：手机伴侣服务自动分配空闲动态端口，UDP 发现严格区分 `FIND_HUB` / `DISCOVER` 与 `role="mobile-companion"` 杜绝自回声，同时自动枚举本机 **SoftAP 热点网卡**；当手机开热点直连撞上 Windows 公用网络防火墙时，全部 6 条业务路由（`/remote/command`、`/remote/approve`、`/remote/mobile/artifact`、`/remote/dialogue`、`/remote/replies`、`/remote/state`）无缝自动走 `:8953` 反向中继（`/companion/outbox` + `/companion/inbox`）零丢字段全等打通。
- **插线兜底模式**：若设备间无法走局域网，可按桌面端实际监听端口执行 `adb reverse tcp:<桌面动态端口> tcp:<桌面动态端口>`，并在高阶连接设置填入 `http://127.0.0.1:<桌面动态端口>/api/workbench-v2`。
- **对话交互与写后真值核验细节**：主聊天底栏左下角配有 **`↩` 撤回按钮**（亮度、静音、隐身与勿扰均做真实权限与写后回读核验——其中 Android 14 勿扰模式优先使用系统「勿扰访问权限」，走 `WRITE_SECURE_SETTINGS` 写 `zen_mode` 后强制延迟 80ms 双重回读 `zen_mode` 与 `interruptionFilter`，被系统回滚时诚实拒绝并提示前往系统「勿扰访问权限」授权）；输入 `/export`（或全角 `／export`）会自动保存 Markdown 至手机 **Downloads（下载）** 目录并弹出系统分享面板，`/compact`（或 `／compact`）同样兼容全角斜杠。
- **ADB 静默无界面唤醒伴侣（不亮屏、不弹出界面）**：已授 `DUMP` 权限且经由 ADB (`uid=2000`) 可发送受 `android.permission.DUMP` 保护的广播静默拉起伴侣网关与远控 Worker：
  ```bash
  adb shell am broadcast -n io.github.shellmind/.ExoBridgeReceiver --es cmd ensure_companion
  ```

### 6. 验收（纯只读命令，禁止随意弹出录音悬浮窗）

```bash
adb shell "dumpsys package io.github.shellmind | grep -E 'WRITE_SECURE_SETTINGS|DUMP'"
adb shell "appops get io.github.shellmind WRITE_SETTINGS"
adb shell "appops get io.github.shellmind GET_USAGE_STATS"
adb shell "appops get io.github.shellmind SYSTEM_ALERT_WINDOW"
adb shell "settings get secure enabled_notification_listeners"
```

确认 `WRITE_SECURE_SETTINGS` 与 `DUMP` 为 `granted=true`、`WRITE_SETTINGS`/`GET_USAGE_STATS`/`SYSTEM_ALERT_WINDOW` 为 `allow`、且通知监听器已包含 `io.github.shellmind`（**6/6 全通过**）后，通知用户拔掉数据线，打开手机上的 **ShellMind -> 🩺 体检授权** 点一次「🩺 重新体检」确认状态为 **`完整就绪✓`** 即可收工。
