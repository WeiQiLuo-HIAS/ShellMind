# ShellMind

A minimalist Android AI assistant for phones and tablets — no root, no ads, local-first privacy, and a clean single-canvas interface that adapts to light and dark modes. Type or speak to save pickup codes, toggle phone settings, read apps silently on a background screen with minimal data, sync memories with your PC at home, or reach your official remote AI web page directly on 4G/5G without renting a server.

[Try Live Web Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/) ｜ [Download Android App (.apk)](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [Serverless Remote Channel Guide (ZH)](./docs/REMOTE_CHANNEL_KIT.md) ｜ [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [中文版](./README.md)

New to GitHub? Open **Releases** on the right side of this page (or scroll down on mobile) and download the latest `.apk` file to install. Do not click green `Code -> Download ZIP` — that is source code for developers and cannot be installed on a phone.

## No Long Manuals Required — Just Ask the Built-in AI

ShellMind opens to one clean screen: a slim status bar at the top, your conversation in the middle, and a single input bar at the bottom. Whenever you are unsure how a feature works, how to pair your PC, or which permission to enable, just ask directly in the chat — even before adding an API key or connecting a PC, the built-in offline guide walks you through every step in plain words.

## What ShellMind Can Do on Your Phone

- **Minimalist single canvas with adaptive light/dark themes and tablet split view**: No cluttered bottom bars or loud decorations. The left drawer neatly holds Temporary Notes, Remembered Preferences, Past Chats, and Settings. Light and dark themes follow your system automatically or toggle with one tap. On tablets (including HarmonyOS multi-window), ShellMind expands into a persistent left rail, chat stream, and on-demand right preview pane while keeping text readable at large font scales.
- **Instant local quick actions with undo**: Say "save pickup code: Station 4-2-1088" to file it straight into Temporary Notes with zero network or API key required. Flashlight, brightness, mute, and Do Not Disturb run locally with real post-write permission checks and one-tap undo.
- **Text-first background screen & automatic stealth for banking and games**: When checking prices or reading another app on the background screen, ShellMind collects deduplicated text across pages first (only attaching a fallback screenshot when a screen exposes no readable text) without interrupting your foreground screen. It always stops before login, captcha, or final payment screens to hand control back to you, and automatically pauses background helpers whenever you open a banking, payment, or game app.
- **Two-way memory sync with one-tap "mark outdated"**: When linked with [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton), your phone and PC share long-term preferences and output files. Replies show a subtle "Referenced N memories" footprint so you can mark outdated preferences inactive in one tap and sync the change back to your PC.
- **Serverless remote web channel on 4G/5G (passwordless via your phone's real browser)**: No cloud server or port forwarding needed. Open the connection sheet from the top bar and paste the official `https://` remote web URL from your desktop AI tool. At home, ShellMind automatically uses USB or local Wi-Fi; once you step out onto 4G/5G, it switches cleanly to your remote channel — copying your prompt and opening the page directly in your phone's own browser (zero password or cookie access by ShellMind), or optionally relaying messages through the background screen with strict read/write-safe text beacons. See [Serverless Remote Channel Guide](./docs/REMOTE_CHANNEL_KIT.md).
- **Direct Android Share intake & link summaries**: Share text, photos, or links from any app straight into ShellMind to save to memory, send to your PC, or extract key points.

## How It Compares to Built-in Phone Assistants

| Built-in Voice Assistants (Siri / XiaoAi, etc.) | ShellMind 4.0 |
| :--- | :--- |
| Often says "not supported" or takes over your main screen | Collects text cleanly on a background screen without interrupting you |
| Locked to one vendor model with no PC or remote workflow | Uses USB/LAN PC link at home and switches smoothly to your official remote web channel on 4G/5G |
| Memory is opaque and resets across phone brands | Transparent memory cards with one-tap "mark outdated" and sanitized backup export |
| Closed vendor cloud | Local-first privacy, auto-stealth for banking/games, and hard stops before login or payment |

## Get Started in 3 Steps

1. Go to **Releases** on the right and download the latest `.apk` file to install on your Android phone or tablet (including HarmonyOS tablets). Later upgrades install directly over the old version without losing chats or memories.
2. Open the app and try saving a pickup code, toggling the flashlight, or asking "how do I connect my PC?". Swipe from the left edge and tap **Settings** for 5 everyday controls; expand **Advanced (Geek Mode)** only when you want model endpoints, health checks, or modular switches.
3. Pick any connection mode (ShellMind automatically picks the best active route):
   - **Home PC Link**: Run [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) on your PC, tap the top bar in ShellMind, and confirm via the 1-tap Allow popup or 6-digit timed code — no phone API key needed.
   - **Out-and-About 4G/5G Remote Channel (No Server)**: Scroll to **Remote Connection (No Server)** inside the same connection sheet, paste your official `https://` remote URL, and save. Away from home Wi-Fi, the top pill switches to your remote channel and opens it passwordlessly in your phone's own browser.
   - **Standalone Phone Mode**: Open the left drawer -> **Settings** -> **Advanced (Geek Mode)** -> **Model & Endpoint Setup** to enter your own key (stored locally on your device).

## Guides & Companion Project

- [Serverless Remote Channel Guide (ZH)](./docs/REMOTE_CHANNEL_KIT.md)
- [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md)
- [Full Changelog](./CHANGELOG.md)
- [Desktop & Multi-AI Setup](./AI_SETUP.md)
- [Community OEM Recipes](./examples/oem-recipes/README.md)
- Companion desktop app: [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) ([Web Demo](https://weiqiluo-hias.github.io/dsh-exoskeleton/))

---

<details>
<summary>Developer Architecture, Protocols & Build Guide (Click to Expand)</summary>

```text
+-----------------------------------------------------------------------+
|                   ShellMind Android APK (v4.0.0)                      |
|                                                                       |
|  [Single Canvas + Drawer + Tablet Preview] -> [FastNluEngine (<1ms)]  |
|             |                                  [DualMemoryVault]      |
|             v                                                         |
|  [CommandCoordinator + 4-Tier Transport Router]                       |
|     | USB / LAN          | 4G Remote Channel        | Local Fallback  |
|     v                    v                          v                 |
|  [ExoRemoteClient]   [RemoteWebChannelManager]  [AiRouterClient]      |
|  (USB/LAN/Hotspot    (Zero-dep Custom Tabs +    (OpenAI/Provider      |
|   + Cortex Memory     BgBrowserRelayController   Compatible)          |
|   Sync + MCP Hub)     + RelayBeaconProtocol)                          |
|                               |                                       |
|                               v                                       |
|  [BgVirtualDisplayManager (bg_scroll_collect) + AutoStealthGuard]     |
+-----------------------------------------------------------------------+
```

1. **ShellMind 4.0 Minimalist UI & Theme Engine**:
   - `ThemeManager` ships deterministic Light/Dark palettes (`#FFFFFF`/`#F7F7F8`/`#111214` and `#111215`/`#181A1F`/`#F2F3F5`) with system `uiMode` tracking; `MonoIcons` renders 25+ monochrome 1.5dp vector icons with a zero-color-emoji regression guard.
   - `ScreenLayoutSpec.computeFromMetrics` computes single-canvas mobile drawer vs. tablet split + right preview pane from live pixels, `density`, `fontScale`, and measured glyph width.
2. **BYOT Serverless Remote Web Channel (`v4.0.0`)**:
   - `RemoteWebChannelManager` implements pure-Java, zero-dependency `Chrome Custom Tabs` using standard public Android Extras (`EXTRA_SESSION`, `EXTRA_TOOLBAR_COLOR`, `EXTRA_COLOR_SCHEME`, `EXTRA_TITLE_VISIBILITY`, `EXTRA_SHARE_MENU_ITEM`) and discovers genuine installed browsers dynamically via `PackageManager` (`android.support.customtabs.action.CustomTabsService`) with zero hardcoded commercial browser packages or commercial URLs.
   - Strict URL sanitizer allows `https://` plus loopback/private-LAN `http://` for local testing while rejecting `javascript:`, `file:`, `content:`, `data:`, and empty strings.
   - Deterministic 4-tier routing (`resolveActiveTransport`): `USB > LAN > REMOTE_RELAY > REMOTE_CCT > LOCAL`.
   - `RelayBeaconProtocol` parses `[[EXO_MOBILE_CALL:{...}]]` and returns compact single-line `[[EXO_MOBILE_RESULT:{...}]]` (`data <= 3200` chars) with a strict 5-op physical allowlist (`bg_scroll_collect` clamped to `1..6` pages, `pocket_list`, `pocket_add`, `memory_list`, `status`), blocking unknown ops and financial/password/payment/destructive keywords.
   - `BgBrowserRelayController` guards offscreen browser relay with `detectAuthOrChallengeScreen` (halting immediately on login, 2FA, or CAPTCHA for human handling) and `shouldYieldToForegroundBrowser` (yielding whenever the user is actively using the same browser in the foreground), falling back cleanly to Custom Tabs whenever needed.
3. **Open Mobile Agent Harness (`bg_scroll_collect` & `AutoStealthGuard`)**:
   - Text-first multi-page deduplicated scroll collection (`bg_scroll_collect` / MCP `mobile_scroll_collect`) with bottom detection, `stopKeywords`, and XML fallback without default screenshots.
   - `AutoStealthGuard` uses Android `CATEGORY_GAME`, generic finance/payment/game package/title heuristics, and custom blacklists (zero commercial package hardcoding) while honoring manual stealth lock.
4. **Cortex Two-Way Memory Sync & Streamable-HTTP MCP**:
   - `DualMemoryVault` and `ExoRemoteClient` synchronize `/api/exoskeleton/memory/cards` and `/api/exoskeleton/memory/mark-stale` with graceful 404 fallback to local storage.
   - `MobileCompanionServer` exposes dynamic-port Streamable-HTTP MCP (`/mcp`), `/companion/manifest`, and `/companion/skill.md`; `WirelessAdbPairer` and `SelfAdbReviver` provide pure-Java SPAKE2 + TLS 1.3 on-device wireless ADB pairing and revival.
5. **Source Build**:
   - Build from source with **JDK 17**, **Android SDK 35**, **Gradle 8.7** (zero added third-party dependencies):
     ```bash
     gradle testDebugUnitTest assembleDebug assembleRelease --stacktrace
     ```
   - Sign release builds with your own `.jks` keystore using Android `apksigner` (signing secrets are never committed to the repository).
6. **Engineering Notes & Pitfalls**:
   - See [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md).

</details>

---

## License

[MIT License](LICENSE)
