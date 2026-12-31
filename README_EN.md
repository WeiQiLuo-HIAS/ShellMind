# ShellMind

A rootless, ad-free standalone Android AI assistant with an off-screen background virtual display for cross-app tasks (with automatic light/dark themes and tablet split-screen support). It runs independently on your phone without a computer, and pairs with your desktop as an equal partner to share files, approvals, and multi-AI sessions whenever you want.

[Try Live Interactive Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/demo/) ｜ [Download Latest Release APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [3-Minute Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [Companion Desktop App (dsh-exoskeleton)](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ｜ [中文版](./README.md)

Not sure how to configure it after installing? Just type your question straight into the chat box inside the app — built-in offline guidance walks you through every step even before you add an API key or pair a PC. New to GitHub? Use the APK download link above and pick the `.apk` file under **Assets** (do not click green `Code -> Download ZIP`, which is source code and cannot be installed on a phone).

---

## What ShellMind Does (v4.7.8)

ShellMind uses a clean **3-tab navigation**: **Messages** (`消息` — standalone Mobile Assistant, paired desktop AI sessions, and project rooms in one unified single-canvas feed with 1-tap switching), **Toolbox** (`百宝箱` — offline OCR, off-screen runner, stealth shield, quick notes, and bidirectional PC file transfer), and **Me** (`我的` — model keys, voice takeover, one-code PC pairing, and automatic silent updates).

### 1. Rootless Standalone Mobile AI Assistant (Works Without a PC)

- **Bring your own model key, encrypted on device**: Open **Me** -> **Standalone Model & Key** (`手机独立模型与密钥`) to connect DeepSeek, Gemini, Doubao, SiliconFlow, Qwen, OpenRouter, or any OpenAI-compatible provider. Keys are verified via a free read-only probe before saving, stored encrypted in Android Keystore (excluded from cloud backups), and removable anytime.
- **Smart IME voice takeover without accidental auto-send**: Works seamlessly even with text-only models (such as DeepSeek) and even without granting ShellMind separate microphone permission by cleanly triggering your keyboard's built-in voice typing (iFlytek, WeType, Sogou, Baidu, Gboard, and system IMEs). Floating overlays and inputs never auto-submit while you pause to think — drafts stay intact until you tap Send.
- **Offline OCR, local PDF reading & daily pocket tools**: Extract Chinese/English text from photos offline, read local PDFs and docs without a PC, save parcel pickup codes and quick notes, use system-wide text-selection actions, Circle-to-Ask, streaming voice replies with natural barge-in, 7-day notification digesting, natural-language reminders, and a 4×1 home widget.
- **Clear privacy boundaries**: Say "local only" or "do not upload" to block outbound traffic at the network boundary (images automatically fall back to on-device offline OCR). Say "stop" or "my turn" anytime to pause immediately.

### 2. Off-Screen Background Runner + Privacy Stealth Shield

- **Runs off-screen and keeps working unplugged on 4G/5G**: After enabling **Background Screen & Wireless Debugging** (`后台副屏与无线调试`), ShellMind can look up prices or browse apps on a hidden background screen without interrupting what you are doing. Once active, the service stays local on your phone even unplugged on pure 4G/5G, and supports on-demand silent resume (zero toggling without Wi-Fi, preserves your original system toggle, and cancels cleanly if a protected app opens).
- **Five-stage first-frame verification + offline OCR clicking**: Verifies daemon liveness, permission, display allocation, foreground target app, and non-black first frame before acting — rejecting false-ready blank screens. When accessibility trees are unavailable on mini-programs or custom canvases, built-in offline OCR locates text by pixel coordinates automatically.
- **Automatic stealth shield for banking, payments & games**: Under **Privacy & Stealth** (`隐私与隐身`), toggle one-tap stealth anytime (or via the Quick Settings tile), or let ShellMind step aside automatically on banking, payment, password, biometric, and game screens.

### 3. Equal-Partner Desktop Collaboration (Optional Bonus)

Pair with [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) under **Me** -> **My Computer** (`我的电脑`) by scanning, pasting a link, or entering a 6-digit code. One pairing automatically relays across USB cable, local Wi-Fi, personal hotspot, and end-to-end encrypted 4G/5G (no third-party server stores plaintext chats):

- **In-bubble 25 MB deliverable previews & built-in Markdown reader**: Desktop-generated PDFs, Markdown (`.md`), HTML, text/JSON files, PPTX decks, Word/Excel files, and high-res images up to **25 MB** render directly as cards inside chat bubbles and prefetch quietly in the background. Markdown, HTML, and text documents open straight inside ShellMind's offline rich reader with inline comment-back support (no third-party Markdown app needed), and high-res images support full-screen pinch-zoom and inline annotations.
- **Start new PC AI sessions, dual interactive side drawers & zero message pile-ups**: Open **New Chat** from Messages, the left drawer, or the right workbench drawer to launch a brand-new `Antigravity` or `DSH` session right on your paired computer with workspace and model selection (with idempotency guards against duplicate windows). Inside any conversation (Mobile Assistant, PC chat, or Project Room), short in-canvas swipes right or tapping the top-left button open the left session drawer, while short swipes left or tapping the top-right panel button open the symmetric right workbench drawer (current-session actions, Tasks & Schedules, Desktop Reports, Offline Replies, Desktop Files, and all Toolbox utilities without leaving your chat); system back always returns cleanly to Home, top-level tabs never trigger redundant drawers, latest messages stay above the soft keyboard, and old unmatched optimistic bubbles auto-prune unconditionally even while a newer turn is thinking.
- **Offline replies, mobile approvals & bidirectional file transfer**: Leave long desktop tasks running and review finished answers in **Offline Replies** (`离线回复`) or **Desktop Reports** (`电脑汇报`), approve or reject pending cards with comments right on your phone, and transfer files both ways via **Desktop Files** (`电脑文件`) with offline caching.

### 4. One-Tap Install Banner & Trusted-PC Automatic Silent Updates

- **Synced install banner in chats and home**: Once a verified update finishes downloading in the background (with SHA-256 integrity checks), a concise install banner appears right at the top of both **Messages** and active chat screens so you can upgrade in one tap while keeping all chats, keys, notes, and pairings intact.
- **Trusted-PC automatic silent update toggle**: Paired users can enable automatic silent updates directly under **Me** -> **About & Updates** (`关于与更新`) without entering Developer Options — when the background service is running, verified packages from your paired PC install silently and relaunch automatically, or fall back smoothly to the Android installer otherwise.

---

## Up and Running in 3 Minutes

1. **Try the demo or install the APK**: Explore the [Live Interactive Demo](https://weiqiluo-hias.github.io/ShellMind/demo/) in your browser, or grab the latest `.apk` from [Download Latest Release APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) for any Android 8.0+ phone or tablet. Future updates install directly over the existing app without losing data.
2. **Start standalone right away**: Try offline OCR and pickup-code notes immediately, or open **Me** -> **Standalone Model & Key** (`手机独立模型与密钥`), paste a key from your preferred provider, and verify to start chatting standalone. If you get stuck anywhere, just ask the built-in AI directly.
3. **Unlock optional extras anytime**: Enable **Background Screen & Wireless Debugging** (`后台副屏与无线调试`) for off-screen cross-app tasks, or scan/enter a 6-digit code from [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) under **My Computer** (`我的电脑`) to pair your PC.

---

## Links & Docs

- [3-Minute Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md)
- [Full Changelog](./CHANGELOG.md)
- [Desktop & MCP AI Setup Guide](./AI_SETUP.md)
- [Companion Desktop Project: dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ([Live Demo](https://weiqiluo-hias.github.io/dsh-exoskeleton/))

---

<details>
<summary>Developer Architecture, Layout & Build Guide (Click to Expand)</summary>

### Architecture Highlights
- **Five-Tier Auto Routing & Guards**: `ConnectionStateEngine` and `ExoRemoteClient` route in order `USB_DIRECT > LAN_WIFI > REMOTE_TUNNEL (exo-e2ee-v1) > LOCAL_AI > OFFLINE`, with read-only retry and strict anti-replay on side-effect `POST` timeouts.
- **Keystore & Execution Isolation**: `SecureCredentialStore` stores local keys via Android Keystore AES-256-GCM under `getNoBackupFilesDir()`; `ExecutionGuard` enforces route-level `localOnly` blocking and immediate human takeover cancellation.
- **On-Demand Silent Resume & Five-Stage Verification**: `SelfAdbReviver.OnDemandAutoResumeCoordinator` and `BgDisplayRecoveryEngine` enforce single-flight coalescing, per-network failure caching, original `adb_wifi_enabled` preservation, instant stealth cancellation, and five-stage first-frame readiness checks.
- **25 MB Deliverable Cache & Broadcast Self-Update**: `RemoteAttachmentStore` caches multi-format deliverables up to 25 MB with background prefetch; `SelfUpdateOrchestrator` broadcasts ready updates across Home, active chats, and About dialogs with tiered automatic silent installation.
- **Anti-Drift Gate**: `ProductTruthRegistry`, `ProductTruthAntiDriftTest`, and `PlanBSingleCanvasNavigationTest` keep UI anchors, single-canvas navigation, and public docs in sync.

### Repository Layout
- `app/src/main/java/io/github/shellmind/`: Pure Java Android application source
- `app/src/test/java/io/github/shellmind/`: JVM unit test & anti-drift suites
- `docs/ARCHITECTURE_MAP.md`: One-page architecture reference
- `docs/KNOWLEDGE_BASE.md`: Rootless Android engineering field notes
- `docs/demo/index.html`: Zero-dependency interactive 400dp web demo (GitHub Pages)

### Build from Source (JDK 17, Android SDK 35, Gradle 8.7)
```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

</details>

---

## License

[MIT License](LICENSE)
