# ShellMind · AI 接入与一次性授权说明

> 给人类用户看：不管你用的是 [外骨骼（dsh-exoskeleton）](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton)，还是电脑上任意支持 MCP / Skill 的 AI 助手，都可以直接让 AI 帮你完成配对或装机：
> - 已经装好手机应用想连电脑：在电脑外骨骼复制配对链接，到手机 **左侧抽屉 →「设置」→「我的电脑」** 点「粘贴配对链接」即可一次配好局域网、热点、有线和 4G/5G 端到端加密通道；
> - 还没装到手机上，想让电脑 AI 帮你下载安装并授权，把下面这句话发给你的电脑端 AI 助手：
>
> `请帮我把 https://github.com/WeiQiLuo-HIAS/ShellMind 这个安卓应用装到连着电脑的手机上，完成一次性永久权限授权并体检确认。`

---

## 一、通用 MCP 接入流程（任意 MCP 兼容 AI 客户端适用）

ShellMind 内置标准 Streamable-HTTP MCP 服务端 (`/mcp`) 与自描述动态能力文档，每台手机自动分配空闲端口（零固定端口）：

### 1. 配对入口与认证方式
1. 在手机打开 **左侧抽屉 →「设置」→「我的电脑」**（或点顶部当前助手名 →「配对 / 换电脑」），支持四种接入方式：
   - 粘贴电脑端生成的 `exo://pair?v=1&d=...` 配对链接（一次性导入多网段局域网、热点与 E2EE 远程地址）；
   - 同一 Wi-Fi / 个人热点下「请求电脑确认」（核对 4 位验证码一步允许）或输入 6 位限时配对码；
   - 插数据线走 USB 隧道或 USB 网络共享；
   - 出门 4G/5G 经「高级网络地址」或配对链接走端到端加密中转。
2. 电脑端读取动态能力说明 `GET <baseUrl>/companion/skill.md` 与 `GET <baseUrl>/companion/manifest`，征得机主确认后即可挂载 `<baseUrl>/mcp`（认证头 `Authorization: Bearer <token>`、`X-Companion-Token: <token>` 或 `?token=<token>`）。
3. 暴露的 8 个核心 MCP 工具：`mobile_search`、`mobile_open`、`mobile_act`、`mobile_snapshot`、`mobile_recipe`、`mobile_handoff`、`mobile_catalog`、`mobile_close`（其中后台采集结合内置免费离线中文 OCR，敏感支付与密码屏物理拦截）。

---

## 二、手机端双轨更新机制（公网零额外调试端口）

普通用户默认在 **「我的」或左侧抽屉 →「设置」→「关于与更新」→「检查正式版更新」** 获取正式签名包（核对 SHA-256 后经系统安装页无损覆盖升级）。在「关于与更新」连续点击版本号 5 次开启 **「开发者选项」** 后，已配对手机可额外从 **「关于与更新」→「从配对电脑接收测试包」** 或 **「电脑汇报」→「检查更新」** 接收电脑发布的同签开发测试包：

1. **安全校验链**：全程复用原配对的端到端加密通道（局域网 / USB / 公网中转均适用）分片断点续传，不暴露任何额外公网调试端口；安装前必须同时通过 **SHA-256 逐字节一致**、**同包名同证书签名**、**版本码严格递增** 三重校验。
2. **双轨原地覆盖安装（不丢聊天记录、密钥与电脑配对）**：
   - **轨道 A（静默覆盖自启）**：当本机后台副屏服务（`sm_shz_hub`）在线时，优先由独立脱离应用生命周期的后台进程原地覆盖安装，安装完成后自动拉起新版 `MainActivity` 并按新版路径重启 `sm_shz_hub`（过程记录至 `/data/local/tmp/sm_self_update.log`）。若被机型安全开关拦截，诚实回报原因并立即平滑降级至轨道 B。
   - **轨道 B（系统安装页一次确认）**：当 `sm_shz_hub` 离线或静默安装受限时，Android 12+ 优先使用 `PackageInstaller.Session`（兼容自动回退标准系统安装页），在手机上确认一次即可完成无损覆盖更新。

---

## 三、给执行装机的 AI 助手的标准流程

### 1. 获取 APK（二选一）
- **优先方案**：引导或下载 GitHub Releases 的最新签名正式 `.apk`（<https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest>）。
- **本地源码编译（仅当本机已有 JDK 17 与 Android SDK）**：
  ```bash
  ./gradlew testDebugUnitTest assembleDebug
  # 输出路径：app/build/outputs/apk/debug/app-debug.apk
  ```

### 2. 无损覆盖安装（严禁清数据）
> 严禁执行 `adb uninstall io.github.shellmind` 或 `adb shell pm clear io.github.shellmind`，会清空用户的加密密钥库、备忘、会话记录与电脑配对。

```bash
adb devices -l
adb install -r app-debug.apk
```

### 3. 授予拔线长期有效的系统权限（Android 14/15 实测 6 项通过）

```bash
adb shell pm grant io.github.shellmind android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant io.github.shellmind android.permission.DUMP
adb shell appops set io.github.shellmind WRITE_SETTINGS allow
adb shell appops set io.github.shellmind GET_USAGE_STATS allow
adb shell appops set io.github.shellmind SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener io.github.shellmind/io.github.shellmind.ShellMindNotificationService
```

若旧版系统不支持 `cmd notification allow_listener`，先读现有 `settings get secure enabled_notification_listeners` 再拼接追加，避免覆盖用户原有监听器。

### 4. 后台副屏与本机守护进程机理说明（禁止误导用户）
- 后台副屏依赖拉起后的本机守护进程（`sm_shz_hub`，本地 Binder 通信）。拉起后**拔掉数据线、断开 Wi-Fi 切纯 4G/5G 均正常运行**，不需要保持 Wi-Fi 连接。
- 仅在首次纯手机无线调试配对，或重启手机、从「设置 → 隐私与隐身」进入隐身停掉服务后想免电脑重新唤醒时，才需临时连一下任意 Wi-Fi（或另一设备热点）并在「设置 → 后台副屏与无线调试」点「直接连接唤醒（免输 6 位码）」（或填 5 位无线调试端口）；有电脑时也可插线或经本机 `5555` 端口一次授信直接点亮。

### 5. 只读验收命令

```bash
adb shell "dumpsys package io.github.shellmind | grep -E 'WRITE_SECURE_SETTINGS|DUMP'"
adb shell "appops get io.github.shellmind WRITE_SETTINGS"
adb shell "appops get io.github.shellmind GET_USAGE_STATS"
adb shell "appops get io.github.shellmind SYSTEM_ALERT_WINDOW"
adb shell "settings get secure enabled_notification_listeners"
```

6 项确认生效后即可通知用户拔线，在手机 **左侧抽屉 →「设置」→「更多设置」→「设备状态体检」** 点一次复核即可。
