# ShellMind

A rootless, ad-free Android AI assistant for phones and tablets (with automatic light/dark themes and Huawei tablet split-screen support). It runs standalone on your phone without a computer, and pairs seamlessly with your desktop when you want cross-device collaboration.

[Download Latest Release APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [Try Live Web Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/) ｜ [3-Minute Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [Companion Desktop App (dsh-exoskeleton)](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ｜ [中文版](./README.md)

Not sure how to configure it after installing? Just type your question straight into the chat box inside the app — built-in offline guidance walks you through every step even before you add an API key or link a PC. New to GitHub? Use the APK download link above and pick the `.apk` file under **Assets** (do not click green `Code -> Download ZIP`, which is source code and cannot be installed on a phone).

---

## What ShellMind Does (v4.5.0)

ShellMind uses a clean 4-tab bottom navigation: **Assistant** (`助理`), **Rooms & Chats** (`群聊`), **Toolbox** (`百宝箱`), and **Me** (`我的`).

### 1. Rootless Standalone Mobile AI Brain (Works Without a PC)

- **Bring your own model key, encrypted on device**: Open **Me** -> **Settings** -> **Standalone Model & Key** (`手机独立模型与密钥`) to connect DeepSeek, Gemini, Doubao, SiliconFlow, Qwen, OpenRouter, or any OpenAI-compatible provider. Keys are verified via a free read-only probe before saving, stored encrypted in Android Keystore (excluded from cloud backups), and removable anytime.
- **Multimodal chat, Circle-to-Ask, unified Live Camera & streaming voice**: Tap `+` to open the unified **Live Vision Camera** (Look & Ask + offline live OCR), pick gallery images, read local PDFs/docs offline without a PC, or trigger **Quick Scenes**; long-press the floating ball for **Circle-to-Ask** anytime; open **Toolbox** (`百宝箱`) for daily tools including **Notification Hub & Natural Scheduler** (with deterministic one-time reminder guard) and **Quick Scenes**. Replies render crisp rounded thumbnails with pinch-to-zoom preview, clickable horizontal **Reference Source** cards for web searches, and sentence-level streaming TTS with natural voice barge-in.
- **System-wide text selection, multi-file share intake & 4×1 home widget**: Select text in any app to polish, translate, summarize, draft a reply, or replace in place via Android's text selection menu; share multiple images, PDFs, or short links for automatic web digests, offline OCR, and pocket preservation. Built-in 7-day Notification Hub extracts parcel pickup codes, train/flight tickets, and bills with 3-tap Smart Replies, alongside a natural-language recurring/calendar scheduler and a 4×1 quick home widget.
- **Personal memory & strict privacy controls**: Say "do not upload" or "local only" to enforce a physical outbound block (images automatically fall back to offline on-device OCR). Say "stop" or "my turn" anytime to halt an ongoing action immediately.

### 2. Hidden Background Screen + Unified Visual OCR Clicking

- **Runs off-screen and keeps working unplugged on 4G/5G**: After enabling **Background Screen & Wireless Debugging** (`后台副屏与无线调试`), ShellMind can look up prices or browse apps on a background virtual display without stealing your main screen. Once started, the service runs locally on your phone — unplugging USB or switching off Wi-Fi onto 4G/5G continues working normally (a brief Wi-Fi connection for one-tap codeless wakeup, or a quick USB trust, is only needed after a reboot or manual stealth shutdown).
- **Automatic visual OCR fallback when accessibility is restricted**: On apps, mini-programs, or custom-rendered canvases where accessibility trees return zero nodes, both foreground and background engines fall back to bundled offline OCR to read text and click by exact pixel coordinates.
- **One-tap & automatic stealth for banking and games**: Under **Privacy & Stealth** (`隐私与隐身`), tap one-tap stealth anytime (or add the Quick Settings tile) to pause helper and debugging states, or enable optional automatic stealth when opening banking, payment, or game apps. Login, CAPTCHA, biometric, and payment screens always pause for you.

### 3. Seamless Desktop Collaboration (Optional Companion Bonus)

Pair with [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) under **Settings** -> **My Computer** (`我的电脑`) by pasting a pairing link or pairing over USB, Wi-Fi, personal hotspot, or end-to-end encrypted 4G/5G (no third-party server stores your chats):

- **Control native desktop sessions from anywhere**: Jump into native `Antigravity`, `Codex`, and `DSH` conversations in the **Rooms & Chats** tab with real titles, running-first sorting, and timestamps. Attach up to 8 images, PDFs, or text files per message, see sent messages appear in 0 ms with live thinking feedback, and view original images inline.
- **Project rooms, 3-line catchup, desktop reports & off-chat formal replies**: Join all-hands or project rooms (`项目群聊`) with clean human-readable PC and member names (zero raw UUID/hex noise, collapsed transfer logs, and expandable technical details), collapsible discussion threads, seamless Wi-Fi/4G/5G encrypted reconnection, and one-tap 3-line catchup summaries that jump straight to and highlight the original message. Tap any member to open their original session without losing your room draft, quote, or reading position across switches or restarts. Leave long tasks running and check formal answers later in **Replies** (`原会话回信`) or follow progress cards in **Desktop Reports** (`电脑汇报`).
- **Desktop files & shared memory**: Open `+` -> **Desktop Files** (`电脑文件`) to view recent PC images, PDFs (with built-in page viewer), and documents, with the latest 15 files cached offline. Shared memories show clickable source citations on replies so you can verify or mark outdated items anytime.

### 4. Clean Release Experience & Data-Safe Upgrades

- Regular users get clean official release checks with SHA-256 verification under **About & Updates** (`关于与更新`), installing cleanly over the existing app while keeping all chats, keys, notes, and pairings intact.
- Developer-only encrypted hot-push test builds from a paired PC (with silent overwrite when the background service is running, or smooth fallback to the Android installer) are neatly tucked under **Developer Options** (`开发者选项`, unlocked by tapping the version number 5 times).

---

## Up and Running in 3 Minutes

1. **Install the APK**: Open [Download Latest Release APK](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) and install the latest `.apk` on any Android 8.0+ phone or tablet. Future updates install directly over the existing app without losing data.
2. **Add a model key to start**: Try offline pickup codes or OCR right away, or open **Me** -> **Standalone Model & Key** (`手机独立模型与密钥`), paste a key from your preferred provider, and verify to start chatting standalone. If you get stuck anywhere, just ask the built-in AI directly.
3. **Optional extras**: Turn on **Background Screen & Wireless Debugging** (`后台副屏与无线调试`) for off-screen app tasks, or paste a pairing link from [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) under **My Computer** (`我的电脑`) to connect your PC.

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
- **Keystore & Execution Isolation**: `SecureCredentialStore` stores local keys via Android Keystore AES-256-GCM under `getNoBackupFilesDir()`; `AiBootstrapCoordinator` isolates candidate probes by monotonic `attemptId`; `ExecutionGuard` enforces route-level `localOnly` blocking and immediate human takeover cancellation.
- **Unified Visual OCR Engine**: `UnifiedScreenEngine` unifies foreground and off-screen virtual display accessibility + offline Chinese `LocalOcrEngine` pixel coordinate clicking with hard payment/password screen blocking.
- **Multimodal Harness & Split Update Tracks**: `ChatAttachmentMedia`, `RemoteAttachmentStore`, and `RemoteConversationState` handle multimodal persistence and 0 ms optimistic bubble reconciliation. Official releases use `AppSelfUpdater` (SHA-256 + system installer); enabling Developer Options unlocks paired E2EE dual-track updates (`PairedUpdate` + `PairedSilentInstaller`).
- **Anti-Drift Gate**: `ProductTruthRegistry` and `ProductTruthAntiDriftTest` keep UI anchors, prompts, and docs in sync.

### Repository Layout
- `app/src/main/java/io/github/shellmind/`: Pure Java Android application source
- `app/src/test/java/io/github/shellmind/`: JVM unit test & anti-drift suites
- `docs/ARCHITECTURE_MAP.md`: One-page architecture reference
- `docs/KNOWLEDGE_BASE.md`: Rootless Android engineering field notes
- `docs/demo/index.html`: Zero-dependency interactive web demo (GitHub Pages)

### Build from Source (JDK 17, Android SDK 35, Gradle 8.7)
```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

</details>

---

## License

[MIT License](LICENSE)
