# ShellMind

An Android AI assistant for phones and tablets that needs no root, shows no ads, and keeps your data on your device. Type or speak to control device settings, check apps in a background screen, or link wirelessly with your PC.

[Try Live Web Demo (No Install)](https://weiqiluo-hias.github.io/ShellMind/) ｜ [Download Android App (.apk)](https://github.com/WeiQiLuo-HIAS/ShellMind/releases/latest) ｜ [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) ｜ [中文版](./README.md)

New to GitHub? Open **Releases** on the right side of this page (or scroll down on mobile) and download the latest `.apk` file to install. Do not click green `Code -> Download ZIP` — that is source code for developers and cannot be installed on a phone.

## No Long Manuals Required — Just Ask the Built-in AI

Right on the home screen, ShellMind tells you that you can ask it anything about how the app works, how to link your PC, or which permissions to turn on. Even before you enter a model key or pair a PC, tap the built-in starter question ("What can you do? How do I connect my PC?") and it will walk you through each button in plain words.

## What ShellMind Can Do on Your Phone

- Type or talk to get things done: Tap the mic next to the input box or open the edge floating bubble to chat, ask about photos, save pickup codes and short-term memos, or use hands-free continuous voice mode.
- Toggle phone settings with undo: Say "turn on flashlight", "lower brightness", "mute", or "turn on Do Not Disturb". ShellMind checks real permissions and verifies the result after changing a setting; if a permission is missing, it tells you honestly and opens the right settings screen. Tap the bottom-left `↩` button to undo.
- Check apps on a background screen: When you ask it to compare prices or look up info inside another app, it opens a small background screen without interrupting what you are doing on your main screen, reports honest real execution results with step-by-step wakeup guidance if inactive, and always pauses before any login, captcha, or final payment button to hand control back to you.
- Summarize links and short videos: Paste an article link, screenshot, or shared short-video link to get a quick summary from its text, images, or key video frames.
- Link wirelessly to your PC: Put your phone and PC on the same Wi-Fi (or turn on your phone's hotspot for your PC), open the **PC Link** tab, and connect with a 1-tap Allow popup or a 6-digit timed code. Once linked, you can chat using your PC's AI for free without buying a phone API key, send tasks or camera photos straight to your PC preview window, approve sensitive PC actions from a phone alert, or let your PC check phone apps in the background.
- Adapts to phones, tablets, split-screen & voice layout edits: Layout is calculated live from your current window size and real on-device text size—staying compact on phones, opening a side-by-side chat + tools workspace on landscape tablets (and falling back to a single column when large system fonts need more room), with full multi-window and external keyboard support including HarmonyOS tablets. You can also just tell the built-in AI which module to put on the right pane, hide, or reset.

## How It Compares to Built-in Phone Assistants

| Built-in Voice Assistants (Siri / XiaoAi, etc.) | ShellMind |
| :--- | :--- |
| Often says "not supported" or takes over your main screen | Runs app lookups on a background screen without interrupting you |
| Locked to one vendor model with no PC link | Pick your own phone model or use your PC's AI wirelessly, send photos, and control either side |
| Forgets multi-step tasks and resets when switching phone brands | Saves separate chat sessions and remembers working app shortcuts across Android phones |
| Closed vendor cloud | Local-first privacy, pauses before payments, and can even trigger your phone's built-in assistant when needed |

## Get Started in 3 Steps

1. Go to **Releases** on the right and download the latest `.apk` file to install on your Android phone or tablet (including Huawei HarmonyOS tablets). When upgrading later, install directly over the old version without uninstalling so your chats and settings stay intact.
2. Open the app and try the flashlight or health-check starter button. If you want the floating bubble, mic input, or Do Not Disturb toggle, open **Health Check** and tap the blue shortcut buttons to open the right Android settings pages.
3. Choose how you want AI replies:
   - Link to your PC (no phone key needed): Run the companion [DSH Desktop Workbench](https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton) on your PC, open **PC Link** on your phone, tap auto-discover, and either confirm the 4-digit "Allow" popup or enter the 6-digit timed code. No QR scanner or 32-character key copying required; USB cable links stay separate from your saved Wi-Fi/LAN address, and on cellular data it settles to "offline" in under 2 seconds without bogus local-connection popups; before gaming or banking, turn on Stealth Mode under **Quick Ops**.
   - Use standalone on your phone: Tap the settings gear in the top-right corner and enter your own model key (stored only on your device).
4. Optional: To enable the background screen for silent app lookups, Android 11+ devices can pair wireless debugging right on the phone using a 6-digit code in **Quick Ops**. Ask the built-in AI or read the [Beginner Guide (ZH)](./docs/BEGINNER_GUIDE_ZH.md) for step-by-step instructions.

## Guides & Companion Project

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
|                   ShellMind Android APK (v3.4.1)                      |
|                                                                       |
|  [Floating Pod / MainActivity (🎙/🖼)] -> [FastNluEngine (<1ms ops)]  |
|             |                             [AI Onboarding Card]        |
|             v                                                         |
|  [CommandCoordinator + HarnessSessionStore (index.json/timeline)]     |
|     |                         |                          |            |
|     v                         v                          v            |
|  [AiRouterClient]     [BgVirtualDisplayManager]   [ExoRemoteClient]   |
|  (OpenAI/Provider     (PUBLIC VirtualDisplay +     (Dynamic port/mDNS/|
|   Compatible +         PackageManager/RecipeVault   UDP hub discovery |
|   0-API WAV Voice +    + bg_catalog + 0-node        + multi hubUrls   |
|   2x2 Video Frames)    vision fallback + RedLine)   + 4-tier routing) |
|                               |                          ^            |
|                               v                          |            |
|  [WirelessAdbPairer (SPAKE2)  -> [ShellUserService]  [MobileCompanion |
|   & SelfAdbReviver (TLS1.3)]      (uid=2000 Hub)      Server]         |
|                                                       (Dynamic port   |
|                                                        /mcp           |
|                                                        /companion/*)  |
+-----------------------------------------------------------------------+
             ^                                             ^
             | Standard Streamable-HTTP MCP                | 6-Digit Pair
             v                                             v
   [Any MCP-Compatible AI Client]         [DSH Workbench: dsh-exoskeleton]
```

1. **Universal Streamable-HTTP MCP (`/mcp`) & Self-Describing Endpoints**:
   - `MobileCompanionServer` binds an available port (falling back to OS-assigned `port 0` whenever busy) and advertises the active port over UDP discovery (`DSH_EXOSKELETON_DISCOVER` / `DSH_EXOSKELETON_FIND_HUB` / `SHELLMIND_DISCOVER`) and `_shellmind._tcp.` mDNS (`CHANGE_WIFI_MULTICAST_STATE`).
   - Serves JSON-RPC 2.0 MCP at `POST /mcp` (`initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`) and metadata at `GET /mcp`, authenticated via `Authorization: Bearer`, `X-Companion-Token`, or `?token=`.
   - Exposes 8 flat-schema MCP tools (`mobile_search`, `mobile_open`, `mobile_act`, `mobile_snapshot`, `mobile_recipe`, `mobile_handoff`, `mobile_catalog`, `mobile_close`), detaching `image/jpeg` blocks from text JSON payloads.
   - Provides `GET /companion/manifest` and `GET /companion/skill.md` returning live reachable URLs, active dynamic port, saved recipe counts, and safety boundaries.
2. **Pure-Java On-Device SPAKE2 Wireless Debugging (`WirelessAdbPairer`)**:
   - Implements Twisted Edwards Ed25519 SPAKE2 + TLS 1.3 Keying Material Exporter (`"adb-label\0"`) + HKDF-SHA256 AES-128-GCM matching AOSP `adbd` pairing wire format, paired with `_adb-tls-pairing._tcp.` mDNS and notification `RemoteInput`.
3. **Zero-Hardcode Device-Native Resolution, 0-Node Vision Fallback & 2×2 Video Frames**:
   - `BgVirtualDisplayManager` resolves natural app display names dynamically via device `PackageManager`, `DeviceAssetCard`, on-demand `bg_catalog`, and `AppRecipeVault` entries (`id` / `recipeId`, `displayName`, `aliases`, `delete`), attaching a screenshot when UI trees have 0 nodes.
   - `ShareLinkResolver` extracts video streams, embedded captions, and `MediaMetadataRetriever` 2×2 keyframe storyboards; `StockAssistantScaffold` supervises OEM assistant reply read-back.
4. **Two-Way Symmetric Pairing, Event-Driven Single-Source Probing & Reverse Relay**:
   - Symmetric 1-tap pairing: Direction A (`POST /companion/pair/request` + `GET /companion/pair/status` with 4-digit verify code, 60s expiry, queue cap & rate limit) and Direction B (`POST /remote/mobile/pair/request` + `GET /remote/mobile/pair/status` / `POST /remote/mobile/pair/code`), plus symmetric 6-digit timed pair codes (5-min TTL, auto-rotation after 5 wrong attempts); 32-char `hubToken` tucked inside advanced manual settings.
   - Event-driven single-source probing (`probeLiveConnectionWithAutoHeal`) with separated USB/wireless candidate lists, <2s fast-offline settlement on pure 4G cellular (preserving `127.0.0.1` USB tunnel and Tailscale `100.64.0.0/10`), zero-traffic stealth guard, and `:8953` reverse relay across all 6 business routes (`/remote/command`, `/remote/approve`, `/remote/mobile/artifact`, `/remote/dialogue`, `/remote/replies`, `/remote/state`).
   - Pinned real-time safety approval push (`/companion/progress` + `approvalId`), 3-stage `handoff_required` foreground launch & resume, atomic photo upload + `coordinatorWoken` honest receipt, strict `requestId` reply idempotency, 80 ms post-write DND double-readback check for Android 14, and built-in `SelfExplainGuide` for zero-config onboarding.
5. **Measured-Font Adaptive Layout, Tablet Multi-Window & Live Module Mounting (v3.4.0)**:
   - `ScreenLayoutSpec.computeFromMetrics` derives tab columns, dual-pane eligibility, card grid columns, compact top-bar mode, and single-column chat max width directly from live window pixels, `density`, `fontScale`, and `TextPaint.measureText("汉")` without hardcoded device breakpoints.
   - `WorkspaceLayoutConfig`, the `configure_workspace` tool, and native `ModuleCraneAnimator` let the assistant mount, hide, reorder modules, or toggle single/dual panes live; `UiLayoutInspector` verifies all 6 tabs for text clipping; `AndroidManifest.xml` declares `resizeableActivity="true"`, `android.max_aspect`, and keyboard/density/fontScale `configChanges` for HarmonyOS/Android tablets.
6. **Thinking-Model Tool Stability & Connection Guardrails (v3.4.1)**:
   - `AiRouterClient` and `CommandCoordinator` preserve active-turn `reasoning_content` for DeepSeek thinking models, strip orphan `tool_calls`/`tool` pairs, roll back failed mid-turn tool loops while preserving the user's prompt, and format HTTP 400 / socket errors into plain sanitized messages.
   - `bg_app_session` auditing honors the real `ok` flag and readable failure details; `SelfExplainGuide` adds offline background-screen wakeup guidance; `ConfigManager` and `ExoRemoteClient` keep ephemeral USB `127.0.0.1` tunnels separate from persistent LAN `hubUrl` and prevent bogus local failover on 4xx or cellular-offline states.
7. **Source Build**:
   - Build from source with **JDK 17**, **Android SDK 35**, **Gradle 8.7**:
     ```bash
     gradle testDebugUnitTest assembleDebug assembleRelease --stacktrace
     ```
   - Sign release builds with your own `.jks` keystore using Android `apksigner` (signing secrets are never committed to the repository).
8. **Engineering Notes & Pitfalls**:
   - See [`docs/KNOWLEDGE_BASE.md`](./docs/KNOWLEDGE_BASE.md).

</details>

---

## License

[MIT License](LICENSE)
