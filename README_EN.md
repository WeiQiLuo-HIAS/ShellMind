# ShellMind

A minimalist Android AI assistant for phones and tablets — no root, no ads, local-first privacy, automatic light/dark themes, and split-screen tablet support. Type or press-and-hold to save pickup codes, toggle phone switches, or silently read apps on a background screen with built-in offline Chinese text recognition. When linked to your PC via USB cable, Wi-Fi, personal hotspot, or end-to-end encrypted 4G/5G direct connection, you can control the AI tools on your computer right inside ShellMind's native mobile interface while sharing one memory across devices.

[Try Live Web Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/) ｜ [Download Android App (.apk)](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [中文版](./README.md)

New to GitHub? Open **Releases** on the right side of this page (or scroll down on mobile) and download the latest `.apk` file to install. Do not click green `Code -> Download ZIP` — that is source code for developers and cannot be installed on a phone.

---

## No Manuals Required — Try the Offline Demo or Ask the Built-in AI

ShellMind opens to a clean single screen: a status pill at the top, your conversation in the middle, and one input bar at the bottom. Before connecting a PC or entering an API key, tap **Try Offline Demo** right on the home screen to explore the full workflow in 30 seconds (isolated in memory, leaving no test data behind), or try saving a pickup code and organizing notes right away. Once linked to a PC or phone model key, the built-in AI greets you and surfaces only the handy feature cards that fit your routine.

---

## What ShellMind Can Do on Your Phone

- **Native mobile interface for your PC — at home or on 4G/5G**  
  Chat and approve desktop steps in an interface built for one-handed portrait use instead of pinching through tiny desktop web pages. Save multiple computers and switch anytime: USB cable, home Wi-Fi, and phone personal hotspot are discovered automatically, while 4G/5G switches smoothly to end-to-end encrypted direct transport without storing your chats on third-party servers. Tap the top bar to switch dynamically among any AI host or tool connected on that computer.
- **Live task progress notifications & automatic desktop approval sync**  
  Step away from your desk without guessing: long-running tasks display a quiet progress bar in your notification shade, and decisions requiring your confirmation pop up as one-tap cards on your phone. If you already approved or dismissed an item on your PC, returning to ShellMind automatically syncs in the background and clears the old card and notification.
- **Background screen reading with built-in offline Chinese text recognition**  
  When checking prices or browsing lists on the background screen, ShellMind extracts clean text across pages without interrupting what you are doing. For image-heavy or canvas screens, a bundled, free offline Chinese text recognizer reads text and coordinates directly on-device (works offline without Google Play Services) instead of uploading large screenshots. Login, CAPTCHA, and payment screens always pause and hand control back to you.
- **Two-tier stealth protection for banking and games**  
  Tier 1 requires zero extra permissions: tap **Instant Stealth** in Settings or the Quick Settings tile anytime to pause accessibility and debugging states cleanly. Tier 2 is opt-in via Android Usage Access and automatically activates stealth when banking, payment, or game apps enter the foreground, restoring when you leave.
- **Offline pickup codes, phone controls & system Share Sheet**  
  Say "save pickup code: Station 4-2-1088" offline to store it in Temporary Notes and ask "what is my pickup code?" anytime for instant offline recall. Brightness, flashlight, mute, and Do Not Disturb apply locally with undo. Share text or images from any app straight to ShellMind to file notes offline or send directly to your PC.
- **Transparent shared memory & verified in-app updates**  
  When linked with [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) on your PC, replies cite the exact memories they referenced — tap to view the note or mark it **Outdated** in one tap. For future releases, open **Settings -> About & Updates** to check new versions, verify file integrity automatically, and upgrade in place without losing chats or settings.

---

## Get Started in 3 Steps

1. Go to **Releases** on the right and download the latest `.apk` file to install on your Android phone or tablet (including Huawei HarmonyOS tablets). Future upgrades install over the existing app while keeping your chats and memories.
2. Open the app and tap **Try Offline Demo**, or test saving a pickup code and toggling phone settings immediately.
3. Connect the way that fits you best:
   - **Link with your PC (Recommended)**: Start [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) on your computer, copy the pairing link, then tap the top status pill in ShellMind -> **Paste Pairing Link** to configure USB, LAN, personal hotspot, and 4G encrypted direct access in one step. On the same Wi-Fi or personal hotspot, you can also tap the discovered PC or exchange a 6-digit code.
   - **Standalone phone mode**: Open the left drawer -> **Settings** -> **Advanced** -> **Standalone Model & Key**. Paste your API key to auto-detect the matching provider endpoint locally (stored only on your phone).

---

## Guides & Companion Project

- Companion desktop project: [dsh-exoskeleton](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ([Live Web Demo](https://weiqiluo-hias.github.io/dsh-exoskeleton/))
- [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) · [Full Changelog](./CHANGELOG.md) · [Desktop & Multi-AI Setup](./AI_SETUP.md) · [Architecture Map](./docs/ARCHITECTURE_MAP.md)

---

<details>
<summary>Developer Architecture, Protocols & Build Guide (Click to Expand)</summary>

1. **Five-Tier Transport Routing & End-to-End Encryption (`v4.2.0`)**:
   - `ConnectionStateEngine` and `ExoRemoteClient` route automatically in priority order: `USB_DIRECT > LAN_WIFI (including Personal Hotspot) > REMOTE_TUNNEL (exo-e2ee-v1) > LOCAL_AI > OFFLINE`. Idempotent `GET` requests fail over across channels, while side-effecting `POST` requests with unknown timeout outcomes never blindly replay.
   - `ExoE2eeCrypto` implements `AES-256-GCM` with standard `javax.crypto` (12B IV, 128-bit AuthTag, request/response AAD separation, ±5-minute replay window) and `exo://pair?v=1&d=...` deep-link import.
   - `ExoHostProfileStore` manages multiple PC profiles, dynamically fetches `/api/exoskeleton/mobile/hosts` with zero hardcoded host names, preserves human-readable display names across refreshes, and pairs with UDP `8956` discovery for LAN and phone personal hotspots.
2. **Background Screen Collection, Offline Chinese OCR & Two-Tier Stealth**:
   - `LocalOcrEngine` exposes a pluggable `OcrProvider` backed by `com.google.mlkit:text-recognition-chinese:16.0.1` (bundled offline model, Apache-2.0, zero online GMS dependency) integrated into `BgVirtualDisplayManager` (`bg_snapshot` and `bg_scroll_collect`) with coordinate deduplication and strict hardware-level blocks on sensitive banking/payment/password screens.
   - `AutoStealthGuard` delivers Tier 1 zero-permission manual stealth and Tier 2 `PACKAGE_USAGE_STATS` automatic foreground guarding.
3. **Self-Control Primitive, Progress Notifications, Offline Demo & Verified Self-Update**:
   - `CommandCoordinator` provides `StepLoopGuard` (64-step budget + stagnation breaker + graceful final summary) and the declarative `shellmind_control` tool;
   - `ExoNotificationSync` drives low-intrusion `setProgress` task notifications and automatic cross-device dismissal via `recentlyResolvedApprovals` plus debounced `onResume` background reconciliation;
   - `AppSelfUpdater` and `UpdateApkProvider` fetch GitHub Releases, verify `SHA256SUMS.txt` byte-for-byte, and hand off to the Android package installer; `OfflineDemoController` runs an in-memory isolated preview.
4. **Build from Source** (JDK 17, Android SDK 35, Gradle 8.7):
   ```bash
   ./gradlew testDebugUnitTest assembleDebug assembleRelease
   ```
   See [`docs/ARCHITECTURE_MAP.md`](./docs/ARCHITECTURE_MAP.md) and [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md) for detailed module mapping and engineering notes.

</details>

---

## License

[MIT License](LICENSE)
