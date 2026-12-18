# ShellMind

A minimalist Android AI assistant for phones and tablets — no root, no ads, local-first privacy, and a clean single-canvas interface that adapts to light and dark modes. Type or speak to save pickup codes, toggle phone settings, read apps silently on a background screen with minimal data, sync memories with your PC at home, or reach your official remote AI web page directly on 4G/5G without renting a server.

[Try Live Web Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/) ｜ [Download Android App (.apk)](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [Serverless Remote Channel Guide (ZH)](./docs/REMOTE_CHANNEL_KIT.md) ｜ [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [中文版](./README.md)

New to GitHub? Open **Releases** on the right side of this page (or scroll down on mobile) and download the latest `.apk` file to install. Do not click green `Code -> Download ZIP` — that is source code for developers and cannot be installed on a phone.

## No Long Manuals Required — Just Ask the Built-in AI

ShellMind opens to one clean screen: a slim status bar at the top, your conversation in the middle, and a single input bar at the bottom. Whenever you are unsure how a feature works, how to pair your PC, or which permission to enable, just ask directly in the chat — even before adding an API key or connecting a PC, the built-in offline guide walks you through every step in plain words.

## What ShellMind Can Do on Your Phone

- **Minimalist single canvas with visible-but-mistake-proof gates**: No cluttered bottom bars or legacy split-style screens. One unified state engine drives the top status pill, honest input hint, voice permission button, and attachment tiles — capabilities with unmet prerequisites stay visible yet physically disabled with clear unlock notes instead of throwing errors on tap. Light and dark themes follow your system automatically or toggle with one tap, and tablets expand into a persistent left rail plus on-demand right preview pane.
- **Offline save & recall for pickup codes, plus local quick controls**: Say "save pickup code: Station 4-2-1088" to file it straight into Temporary Notes with zero network or API key, then ask "what is my pickup code?" or "what did I just save?" anytime for instant offline recall (and active notes are injected into AI prompts when online). Flashlight, brightness, mute, and Do Not Disturb run locally with post-write permission verification and undo.
- **Privacy-safe background screen & two-tier stealth for banking and games**: When reading another app on the background screen, ShellMind collects deduplicated text first and never falls back to dumping your main screen (`Display 0`) when a virtual display has no accessibility tree. Stealth protection works in two honest tiers: **Tier 1 (zero extra permissions)** lets you tap **Instant Stealth** in Settings or the Quick Settings tile anytime to turn off accessibility, background display, and debugging switches and restore them on exit; **Tier 2 (optional automatic guard)** stays visibly gated until you grant system **Usage Access (`PACKAGE_USAGE_STATS`)**, after which a lightweight watcher detects banking, payment, and game apps without relying on accessibility services.
- **True two-way memory sync with effective "mark outdated"**: When linked with [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton), remote memory cards persist locally across restarts, new preferences remembered on your phone sync upstream to your desktop memory, and marking any card outdated in the drawer genuinely filters it out of future model prompts (with confirmation for core `canon/` cards).
- **Smart Wi-Fi / 4G connection sheet & one-tap passwordless remote browser**: Your 6-digit LAN pairing code is precomputed and visible immediately. On Wi-Fi, Home LAN Direct stays on top; on 4G/5G without Wi-Fi, Serverless Remote Connection moves to the primary card while LAN controls stay gently locked with a one-tap "Open Wi-Fi" shortcut. Both forward and reverse pairing preserve `bootstrapBundle` and `remoteWebUrl`, and tapping **Open Remote Page** launches your official `https://` remote URL passwordlessly in your phone's real browser. See [Serverless Remote Channel Guide](./docs/REMOTE_CHANNEL_KIT.md).
- **True press-and-hold voice & text-only model safety**: After granting microphone access, the voice pill supports genuine press-to-record, release-to-send, and slide-up-to-cancel interaction. For text-only endpoints such as DeepSeek, ShellMind prioritizes on-device speech recognition instead of sending invalid `/audio/transcriptions` requests, and gives a clear fallback hint when local speech recognition is unavailable. Share text or images from any app to save notes or organize bullet points offline, or send straight to AI when connected.

## How It Compares to Built-in Phone Assistants

| Built-in Voice Assistants (Siri / XiaoAi, etc.) | ShellMind 4.1 |
| :--- | :--- |
| Often says "not supported" or takes over your main screen | Collects text cleanly on a background screen without interrupting you |
| Locked to one vendor model with no PC or remote workflow | Uses USB/LAN PC link at home and switches smoothly to your official remote web channel on 4G/5G |
| Memory is opaque and resets across phone brands | Transparent memory cards with one-tap "mark outdated" and sanitized backup export |
| Closed vendor cloud | Local-first privacy, auto-stealth for banking/games, and hard stops before login or payment |

## Get Started in 3 Steps

1. Go to **Releases** on the right and download the latest `.apk` file to install on your Android phone or tablet (including HarmonyOS tablets). Later upgrades install directly over the old version without losing chats or memories.
2. Open the app and try saving a pickup code, organizing notes, or opening system settings. Swipe from the left edge and tap **Settings** for 5 everyday controls; expand **Advanced (Geek Mode)** for 4 unified 4.1 dialogs (Standalone Model & Key, Background Screen & Wireless Debugging, Device Health Check, and Diagnostic Logs).
3. Pick any connection mode (ShellMind automatically picks the best active route):
   - **Home PC Link**: Run [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) on your PC, tap the top status pill to see your precomputed 6-digit code, confirm with 1 tap or enter the PC's 6-digit code (auto-submits on the 6th digit) — no phone API key needed.
   - **Out-and-About 4G/5G Remote Channel (No Server)**: On 4G, **Remote Connection (No Server)** automatically rises to the top card. Paste your official `https://` remote URL (auto-sniffed from clipboard) and save to open passwordlessly in your phone's real browser.
   - **Standalone Phone Mode**: Open the left drawer -> **Settings** -> **Advanced (Geek Mode)** -> **Standalone Model & Key**. Paste your key to auto-detect the matching provider endpoint (`AIza...`, `sk-or-...`, `sk-...`) and test-save locally.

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
|                   ShellMind Android APK (v4.1.0)                      |
|                                                                       |
|  [Single Canvas + Drawer + Tablet Preview] -> [FastNluEngine (<1ms)]  |
|             |                                  [DualMemoryVault]      |
|             v                                                         |
|  [CommandCoordinator + 4-Tier Transport Router]                       |
|     | USB / LAN          | 4G Remote Channel        | Local Fallback  |
|     v                    v                          v                 |
|  [ExoRemoteClient]   [RemoteWebChannelManager]  [AiRouterClient]      |
|  (USB/LAN/Hotspot    (Zero-dep Custom Tabs +    (OpenAI/Provider      |
|   + My Memory           BgBrowserRelayController   Compatible)          |
|   Sync + MCP Hub)     + RelayBeaconProtocol)                          |
|                               |                                       |
|                               v                                       |
|  [BgVirtualDisplayManager (bg_scroll_collect) + AutoStealthGuard]     |
+-----------------------------------------------------------------------+
```

1. **ShellMind 4.1 Single-Truth State Engine & Unified Theme UI**:
   - `ConnectionStateEngine` evaluates physical Wi-Fi/hotspot/USB/pairing/remote/local-model/background-display/permission truth into immutable capability gates (`READY` / `LOCKED_VISIBLE`), driving the top pill, input hint, attachment grid, Wi-Fi/4G primary card promotion, and split-screen wireless debugging wizard (`WirelessAdbPairer.launchSplitScreenPairing`).
   - `ThemeManager` ships deterministic Light/Dark palettes (`#FFFFFF`/`#F7F7F8`/`#111214` and `#111215`/`#181A1F`/`#F2F3F5`) with system `uiMode` tracking; `MonoIcons` renders 25+ monochrome 1.5dp vector icons with a zero-color-emoji regression guard. All settings and advanced modals use unified 4.1 rounded dialogs with zero legacy 3.x tabs.
   - `ScreenLayoutSpec.computeFromMetrics` computes single-canvas mobile drawer vs. tablet split + right preview pane from live pixels, `density`, `fontScale`, and measured glyph width.
2. **BYOT Serverless Remote Web Channel (Passwordless Real Browser Direct)**:
   - `RemoteWebChannelManager` implements pure-Java, zero-dependency `Chrome Custom Tabs` using standard public Android Extras (`EXTRA_SESSION`, `EXTRA_TOOLBAR_COLOR`, `EXTRA_COLOR_SCHEME`, `EXTRA_TITLE_VISIBILITY`, `EXTRA_SHARE_MENU_ITEM`) and discovers genuine installed browsers dynamically via `PackageManager` (`android.support.customtabs.action.CustomTabsService`) with zero hardcoded commercial browser packages or commercial URLs.
   - Strict URL sanitizer allows `https://` plus loopback/private-LAN `http://` for local testing while rejecting `javascript:`, `file:`, `content:`, `data:`, and empty strings.
   - `MobileCompanionServer` preserves `bootstrapBundle` and `remoteWebUrl` on both `/companion/pair` and `/companion/pair/request` reverse pairing flows.
3. **Open Mobile Agent Harness (Main-Screen-Safe Collection & Two-Tier Stealth)**:
   - `BgVirtualDisplayManager` (`bg_scroll_collect` / MCP `mobile_scroll_collect`) collects deduplicated text across pages and strictly blocks `uiautomator dump` fallback on virtual displays (`displayId > 0`) so your main screen (`Display 0`) is never captured by mistake.
   - `AutoStealthGuard` implements two-tier stealth: Tier 1 (`enterTrueStealth` / `exitTrueStealth`) disables accessibility, virtual display, and debugging switches manually with zero extra permissions and restores prior state on exit; Tier 2 (`UsageStatsForegroundWatcher`) monitors foreground apps independently of accessibility services once the user explicitly grants `PACKAGE_USAGE_STATS`, using Android `CATEGORY_GAME` and generic finance/game heuristics with zero commercial package hardcoding.
4. **Two-Way Memory Sync & Streamable-HTTP MCP**:
   - `DualMemoryVault` and `ExoRemoteClient` cache remote `/api/exoskeleton/memory/cards` locally, filter stale entries out of `getFrozenUserMarkdown` system prompts, sync new mobile preferences upstream via `/api/exoskeleton/memory/propose`, and write back `/api/exoskeleton/memory/mark-stale` (with confirmation and `confirmed: true, actor: "human"` for `canon/` cards).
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
