# ShellMind（随身外骨骼）工程哲学与实战避坑知识手册

> **开源脱敏公开版说明**：本手册面向 ShellMind 独立贡献者与 AI 协作者公开发布，已对本机路径、设备型号/序列号、真实内网 IP、私人会话标识与个人使用场景完成 100% 脱敏处理。
>
> **为什么要写成“现场 + 推导链 + 正反对照”而不是“注意事项清单”？**
> 机械背诵清单在上下文压缩或新会话切换后极易失效——模型会立刻滑回“调用即成功、单测全绿即完工、盲扫私网卡 35 秒、把内部系统卡糊在用户脸上”的默认惯性。本手册提炼了 ShellMind（移动端研发线 v2.6 → v3.3.0）与双端独立黑盒验收实测中踩穿的全部核心物理墙与跨端契约深坑，帮助任意新接手会话在动手前把底层心智**完整重推一遍**。
>
> **本仓关联原典**：[DESIGN_BLUEPRINT.md](../DESIGN_BLUEPRINT.md) · [AI_SETUP.md](../AI_SETUP.md) · [BEGINNER_GUIDE_ZH.md](./BEGINNER_GUIDE_ZH.md) · [README.md](../README.md) · [CHANGELOG.md](../CHANGELOG.md)

---

## 一、ShellMind 核心设计哲学与不可逾越的边界

1. **纯 Java 原生、零硬编码、开放中立（[`DESIGN_BLUEPRINT.md`](../DESIGN_BLUEPRINT.md)）**：
   - 零 Termux 依赖、零广告零遥测、**100% 零商业包名硬编码**（一律通过本机 `PackageManager`、`DeviceAssetCard`、`bg_catalog` 与有机沉淀的 `AppRecipeVault` 动态解析应用）、**零固定端口假定**（动态绑定并在端口冲突时回退 `port 0`，通过 mDNS `_shellmind._tcp.` 与 UDP 广播通告真实端口）。
2. **动作层真红线（不搞形式主义弹窗墙）**：
   - 浏览页面、查看信息、点击返回与翻页一律放行；**仅在真正点击「立即支付 / 确认付款」按钮或系统安全密码键盘弹出时，在动作执行层物理冻结**并交由人类前台接管。
3. **自描述标准 `/mcp` 优先，绝不造私下暗号**：
   - 手机端原生暴露标准 Streamable-HTTP `POST /mcp`（8 个扁平工具、`tools/list` 自描述、原生分离文本与标准 `image/jpeg` 内容块）、`GET /companion/manifest` 与 `GET /companion/skill.md`，让任意 MCP 客户端（包括电脑端 `dsh-exoskeleton`）以开放标准接入，彻底避免私有协议字段漂移。
4. **自己手机连自己电脑，配对必须「双向对称、1 步点允许、永不暴露 32 位乱码」**：
   - 方向 A（电脑找手机）：扫描只安静列出新手机（绝不无码硬闯 `/companion/pair` 撞 403）→ 手机弹原生 4 位核对码确认框 → 点一下「允许」；
   - 方向 B（手机找电脑）：搜到电脑点连接 → 电脑按需确认卡点「允许」→ 后台交换高熵共享钥匙；
   - 双向均备 **5 分钟有效、错 5 次自动作废轮换的 6 位限时配对码**；32 位密钥彻底收纳进折叠「高级手动设置」，严禁在 401 提示“输 6 位码”时把焦点指进 32 位密钥框。

---

## 二、免 Root 安卓 14/15 物理现场深坑与「写后延迟真值回读」原则

### 现场 1：Android 14 勿扰模式写入成功 3 毫秒后被系统静默回滚
- **一手 `logcat` 与底层真值实证**：在已获 `WRITE_SECURE_SETTINGS` 但未获 `NotificationManager.isNotificationPolicyAccessGranted` 的 Android 14 环境下，写入 `Settings.Global.zen_mode` 返回 `true` 后：
  ```text
  00:33:29.177 I vol.Events: writeEvent zen_mode_changed important_interruptions
  00:33:29.180 I vol.Events: writeEvent zen_mode_changed off
  $ adb shell settings get global zen_mode  ->  0
  ```
- **推导出的工程铁律（Post-Write Delayed Readback）**：
  - ❌ **危险假成功**：API 返回 `true` 且未抛异常就立刻提示「🌙 勿扰已开」或「🛡 已进入防检测隐身，可放心开银行/游戏」（底层 `adb_enabled=1` 会直接把用户送进风控）。
  - ✅ **写后延迟真值回读**：涉及系统开关（勿扰、亮度、隐身关 ADB/无障碍）必须先查对应系统授权，写入后等待约 **`80ms` 再次回读真实系统值**（`zen_mode` / `screen_brightness` / `adb_enabled`）；真变了才报成功，未变则诚实报错并附一键直达系统授权页按钮。

### 现场 2：Android 14/15 下 `pm grant` 退出码 0 却完全不生效
- **一手实证**：按旧教程逐条执行 `pm grant` 全部返回退出码 `0`，回到 App 体检仍报 `WRITE_SETTINGS=false, USAGE_STATS=false`。
- **根因与正法**：Android 14/15 下 `WRITE_SETTINGS` 与 `PACKAGE_USAGE_STATS` 属于 **AppOps 权限**，必须使用：
  - `adb shell appops set io.github.shellmind WRITE_SETTINGS allow`
  - `adb shell appops set io.github.shellmind GET_USAGE_STATS allow`

### 现场 3：浅色系统主题把全应用 Toast 变成“白底白字空白灰药丸”
- **根因与正法**：`Theme.DeviceDefault.NoActionBar` 在浅色系统下渲染浅色 Toast 背景，叠加暗色主题白字 `#F3F4F6` 导致对比度归零。必须使用显式暗色基主题 `Theme.Material.NoActionBar` + `ApplicationContext` 弹 Toast。

### 现场 4：国产定制 ROM 碎片化、`uid=2000` 残留与真机安全红线
1. **`uid=2000` 升级旧路径残留**：APK 无损覆盖安装后，旧 `sm_shz_hub` 进程仍挂着旧 `base.apk` 的 `CLASSPATH`，必须按最新 `pm path` 重启守护并静默广播唤醒伴侣；开启防检测隐身模式时必须同步停掉 `sm_shz_hub`、伴侣监听端口与全部网络探测，做到 **0 流量**。
2. **真机操作三条死线**：① 日常主力真机存有用户真实对话与密钥，**严禁 `adb uninstall` 或 `pm clear`**，永远用同签名 `adb install -r`；② 部分国产定制 ROM 熄屏时执行 `adb install -r` 会无限挂起等待点「安全中心允许 USB 安装」，执行前须先查亮屏状态且必设超时；③ USB 停在 `MIDI / 仅充电` 时 `adb devices` 看不到设备但系统 PnP 有硬件，切勿瞎猜环境已通。
3. **面向中文免 Root 用户的细节防线**：
   - 斜杠命令必须同时识别半角 `/` 与中文输入法全角 `／`；
   - `/export` 严禁只写进 `/data/user/0/io.github.shellmind/files/` 私有目录（免 Root 文件管理器不可见），必须写入公共 `Downloads` + 复制剪贴板 + 拉起系统分享面板；
   - 国产 ROM 缺标准 `RecognitionService` 或限制后台 `bindService` 时，语音需配 1150ms 看门狗自动降级 WAV 录音传电脑（出错前务必重置 `userCancelled = false`）；
   - Windows 下 Android `compileSdk 35` JVM 单测不可用 `com.sun.net.httpserver.HttpServer`，改用 `java.net.ServerSocket` 极简测试服务端。

---

## 三、双端对齐契约：为什么各自单测全绿，合到真机依然全炸？

> 独立会话写单测时，双方都在用自己脑补的 Mock JSON 当对手——**A 的 Mock 永远和 A 匹配，B 的 Mock 永远和 B 匹配，真连起来却曾一次性炸出 16 处交接错位**。改动任何跨端字段前，必须同时核对以下 6 条契约边界：

1. **优先走标准 `/mcp`，避免私有动作名与参数分叉**：电脑调手机直连走标准 `POST /mcp`（原生拿到 `image/jpeg` 块回传沙盘），避免私有 `/companion/exec` 曾炸出的 `bg_action` vs `bg_act_batch`、`includeScreenshot` 被忽略、`manifest.ops` 对象与数组错配三连坑。
2. **实时审批冒泡 + 超时收口闭环**：`/companion/progress` 携带 `approvalId`、`/remote/state` 读取 `pendingApprovals[]` 与 `board.questions[]`，驱动置顶横幅 + 紧急通知；若审批已超时（`found: false`），点允许自动携带 `userApprovedOnce: true` + 新 `idempotencyKey` 优雅续跑，绝不卡死在“等待继续”。
3. **5 项补救卡 8 枚举对齐 & 三段式人机接力复位**：
   - 统一以电脑端真实 `failureKind` 枚举（如 `approval_required`、`handoff_required`、`model_rate_limit`、`tool_timeout` 等）为准；
   - `handoffTarget` 必须交付动态解析的真实 `packageName`（绝不把整个 JSON 对象传给 `getLaunchIntentForPackage()`）；
   - 人工登录验证后点「我已弄好，让电脑继续」发送 `resumeAfterHandoff: true`，绝不能与 `skipMobileTools: true` 混用，且收到 `guardState: "normal"` 必须覆写旧异常态防永久锁死。
4. **拍照一步原子唤醒与诚实回执**：传图同请求携带 `workspaceDir` + `wakeCoordinator` 一步原子唤醒同项目总指挥，**只有收到电脑端 `coordinatorWoken === true` 才报“已唤醒”**；否则诚实提示“照片已进预览窗，暂未唤醒总指挥”并附重试按钮。
5. **「生活闲聊」与「遥控工程」彻底分家 + 人类身份正名**：首页聊天固定走隔离生活大脑；「遥控电脑干活」卡片强制发 `contextMode: "engineering"`；来自 ShellMind 的消息在电脑端属于人类本人最高优先级，绝不当成 AI 串门丢弃。
6. **反向中继 6 路由 100% 全等价 + 认亲凭证与临时门牌分离**：
   - 当手机开热点撞上电脑防火墙时，反向中继是唯一生命线：`/remote/command`、`/remote/approve`、`/remote/mobile/artifact`、`/remote/dialogue`、`/remote/replies`（`requestId` 拼入 query 且防全量拉取）、`/remote/state` 全部 6 条路由在失败响应拆包（含 `data` 层）与成功响应上必须与直连 100% 等价；
   - 长期落盘的只有「认亲凭证（身份 + 密钥）」，有线 `127.0.0.1` 与无线/热点候选地址必须分槽保存、互不覆写，绝不把旧地址当“已连接”的证据。

---

## 四、反假绿灯、零高频轮询、纯 4G 断路器与热点单向破壁

| 真实翻车病灶 | ❌ 典型错误做法 | ✅ 唯一正确工程方案 |
| :--- | :--- | :--- |
| **同屏假绿灯 / 左右互搏** | 顶栏读本地缓存的旧 `hubUrl`/Token 亮绿框，下方动态卡实探报灰 `⚪ 未连接`；或有活跃 `approvalId` 上方还写 `✅ 当前无卡点` | 全页绑定单次 `LiveConnectionProbe` 唯一真值源（复现单源 `statePayload` 同时喂顶部横幅与下方动态卡）；未连上同步落灰并展开配对；存在待审批立刻隐藏“无卡点”绿字 |
| **纯 4G 移动网探活卡 35 秒** | 仅开 4G 无 Wi-Fi/热点时，拿旧 `192.168.x.x`/`10.x.x.x` 和子网扫描挨个死等 TCP 超时 | 纯蜂窝无热点时快跳过 RFC1918 私网 IP 与子网盲扫（保留 `127.0.0.1` USB 隧道与 Tailscale `100.64.0.0/10`），**2 秒内诚实落定离线** |
| **5 秒高频心跳反 Doze** | 照搬桌面长连思路搞 5s Ping / 15s 跌落，在 Android 上每小时唤醒射频 720 次，锁屏进 Doze 反而制造假离线 | **后台锁屏 0 高频定时心跳**；改用事件驱动（打开页面、`NetworkCallback` 切网回调、真实请求回执）刷新状态；隐身模式 0 流量 |
| **热点撞 4 堵物理墙 & 自回声** | 硬刚 Windows Public 入站防火墙、Android 10 SELinux 禁读 ARP、SoftAP 被 `tun0` VPN 劫持；且 `:8954` UDP 收到自己发的 `FIND_HUB` 把自己 `:8953` 认成电脑 | UDP 回包严格按 `role` 过滤杜绝自回声；绝不触碰用户 VPN（检测到 `TRANSPORT_VPN` 不叠本地代理、死代理遇 `IOException` 秒切直连）；顺物理方向由电脑反连手机热点网关并撑起全等价 `:8953` 反向中继 |

---

## 五、去工程味与发版前独立黑盒验收 5 步体检链

### 去工程味硬红线（❌ 错例 vs ✅ 正法）
- ❌ **直接把给 AI 看的系统卡糊给人类**：`🗂 功能清单` 整屏渲染 `Self-Blueprint`、源码类名（`CameraManager.setTorchMode`、`PrivilegeSeedManager`）、内部禁令、微秒耗时（`54501μs`）、JSON 块、内部工具名或开发者个人规则。
- ✅ **编译/接口级双层隔离**：给大模型读的 `private` 系统卡与给人类看的大白话视图（`renderHumanFriendlyCapabilities`）物理分离；默认 `USER.md` 仅放普通人生活习惯示例；所有设置、体检、报错弹窗与 README 首屏坚持 0 源码词。
- ❌ **窄屏溢出与零配置红错**：5~6 标签塞进无提示单行滚动条把第 6 页挤出屏外；悬浮窗回主 App 压死输入框；首屏快捷按钮冷启动报缺 API Key。
- ✅ **一屏直达与零配置可验**：主标签用 **2×3 满屏 6 格**一屏看全；悬浮窗回主屏自动贴边收起；顶栏文本 `ellipsize` 防压右侧按钮；首屏免密钥基础能力按钮 0 配置全可跑通。

### 发版前强制「冷眼二轮黑盒体检链」（逐项实测打勾才准交卷！）
1. **无源码路人实机通点**：在 `1080×2400` 真实手机或 Android 14/15 虚拟机上以零配置新手身份点遍首屏全部按钮、2×3 六标签、浅色/深色主题 Toast、全角 `／` 命令与公共 `Downloads` 导出。
2. **底层真值交叉打假**：用 `adb shell settings get` / `appops get` / `dumpsys` / `logcat` 交叉核验勿扰 80ms 回读、亮度、防检测隐身（`adb_enabled`、`sm_shz_hub` 停服、0 流量）与动态监听端口，绝不只信 UI 绿字。
3. **跨端五大黄金闭环实跑**：① 纯 4G 2 秒内诚实变灰无假绿灯；② USB 与热点双向对称 1 步配对零 401/403；③ 电脑经 `/mcp` 调手机并带截图入沙盘；④ 实时审批冒泡 + 三段式人工登录切前台复位续跑；⑤ 拍照一步原子唤醒诚实回执 + 遥控工程与生活闲聊彻底分家。
4. **文档与演示页同步零 404**：同步核验 `README.md`、`README_EN.md`、`docs/BEGINNER_GUIDE_ZH.md`、`CHANGELOG.md` 与 `docs/demo/index.html`，确保 README 首屏前 5 行无代码黑话、演示页全交互无死链。
5. **公开推送前隐私清零扫描**：全仓正则扫描本机用户路径、主机名、真机型号/序列号、真实内网 IP、私人会话 ID 与 PNG 截图 `tEXt`/`zTXt` 元数据块，确认 **0 命中** 再提交。

---

## 六、完整双端工程与设计哲学知识库总索引（六篇深度推导体系）

若你需要查阅**电脑端工作台架构演进、两次哲学红队跑偏完整现场、双端 16 处交接错位全表、DSH 宿主大版本 7 焊点升级崩溃栈、以及完整的 ❌/✅ 跨端黑盒诊断对照库**，请同步阅读配套仓库 **`dsh-exoskeleton`（`dsh-workbench-v2`）** 中的完整六篇脱敏公开知识库目录 `docs/knowledge_base/`：

| 模块编号 | 配套仓库文档路径（`dsh-workbench-v2/docs/knowledge_base/`） | 核心解剖内容 |
| :---: | :--- | :--- |
| **`00`** | `00_外骨骼双端工程与设计哲学知识库_总览.md` | 全库导航、双仓原典溯源路径与 LLM 动工前强制 3 步心智激活协议。 |
| **`01`** | `01_外骨骼设计哲学与两次跑偏红队推导录.md` | 双仓设计原典摘录 + 两次真实架构跑偏被当场打回的红队现场（反重型堆料、反 Dify 静态流程机）与 5 步动工灵魂拷问链。 |
| **`02`** | `02_跨端双仓库协同与防错位契约实战录.md` | 双端单测全绿时仍炸出的 16 处真实交接错位全表 + 6 条跨端第一性规律与 4 步改接口前自检链。 |
| **`03`** | `03_宿主共生与大版本升级适配解剖.md` | DSH `0.2.2-rc.5 → 0.3.0-rc.2` 升级实录（7 焊点 10 处断点精确崩溃栈）、隔离沙箱一次跑穿法与“宿主成熟即退让”减法心智。 |
| **`04`** | `04_本土真机物理现场与免Root安卓深坑解剖.md` | 中文 Windows `arp -a` GBK 乱码、热点 4 堵物理墙、Android 14 勿扰 3ms 回滚、`pm grant` vs `appops` 与纯 4G 35s 超时等 10 大一手物理现场。 |
| **`05`** | `05_去工程味、防造假与独立黑盒验收诊断手册.md` | AI 编程三重固有病因剖析 + 8 大类真实翻车（❌）vs 正确示范（✅）对照库 + 发版前冷眼二轮黑盒体检清单。 |

> **AI 协作者动工前 3 步快速激活**：① 先读本手册对应章节（改双端契约或电脑端架构时同步读 `01` / `02` / `04`）；② 脑内自问有没有违背“开放标准 `/mcp`、写后延迟回读、事件驱动省电、去工程味、零硬编码”五条底线；③ 改完后切无源码路人视角走完第 5 节黑盒体检链，再行交卷。
