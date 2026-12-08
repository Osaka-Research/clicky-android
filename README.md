# Clicky for Android

**An on-device Android AI screen companion — press and hold a floating bubble to speak, and Clicky sees your screen, answers aloud, and points to (or taps) the exact UI element.**

[![Platform: Android 8.0+](https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026%E2%80%9334)-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![Kotlin 1.9](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white)](build.gradle.kts)
[![Release](https://img.shields.io/github/v/release/Osaka-Research/clicky-android)](https://github.com/Osaka-Research/clicky-android/releases)
[![GitHub stars](https://img.shields.io/github/stars/Osaka-Research/clicky-android?style=social)](https://github.com/Osaka-Research/clicky-android/stargazers)

[Quick Start](#quick-start) · [How It Works](#how-it-works) · [Features](#features) · [Configuration & Permissions](#configuration--permissions) · [Desktop Comparison](#how-it-compares)

```mermaid
flowchart LR
    A["Floating Bubble (Press & Hold)"] -->|"16 kHz PCM16 Audio"| B["AssemblyAI v3 WebSocket"]
    A -->|"Release + MediaProjection Frame"| C["Claude Messages API (SSE)"]
    B -->|"Final Transcript"| C
    C -->|"POINT / CLICK Tag"| D["Claude Computer Use (coordinate)"]
    C -->|"Spoken Reply"| E["ElevenLabs TTS (eleven_flash_v2_5)"]
    D -->|"Animated Blue Dot"| F["Screen Overlay"]
    D -->|"Optional dispatchGesture()"| G["Accessibility Tap"]
    E -->|"In-Memory MP3"| H["MediaPlayer Audio"]
```

An Android port of [Clicky](https://github.com/farzaa/clicky) (macOS) and [clicky_windows](https://github.com/emreyilmaz46/clicky_windows) (Windows). Because Android apps have no global desktop hotkey, Clicky replaces `Ctrl+Shift+Space` with a draggable floating overlay bubble you can press and hold inside any app.

---

## Why Clicky for Android

Most mobile UI agents require a tethered PC running ADB scripts or a cloud VM. Clicky runs directly on your phone as a standalone foreground service (`com.harvest.clicky`), keeps your own API keys in local `SharedPreferences`, and works even if you leave Accessibility disabled (point-only mode).

### How It Compares

| Capability | Clicky Android (this repo) | `clicky_windows` (.NET) | PC / ADB Screen Agents |
|---|---|---|---|
| **Runtime** | Standalone Android APK (`minSdk 26`) | Windows desktop app | Requires host PC + USB/Wi-Fi ADB |
| **Trigger** | Draggable floating overlay bubble | Global `Ctrl+Shift+Space` hotkey | CLI / desktop prompt |
| **Screen Capture** | `MediaProjection` + `ImageReader` (single display) | GDI multi-monitor capture | `adb screencap` over bridge |
| **Voice Input** | `AudioRecord` -> AssemblyAI v3 WebSocket | WASAPI -> AssemblyAI v3 WebSocket | Usually text-only |
| **Element Targeting** | `[POINT]` overlay dot + optional `[CLICK]` tap | `[POINT]` WPF overlay dot | ADB input tap |
| **API Keys** | BYOK in local `SharedPreferences` | BYOK in `settings.json` | Varies |

---

## Features

- **Push-to-talk floating bubble over any app**: Drag the 64 dp bubble anywhere on screen. Color-coded states show live status: blue (`IDLE`), red (`LISTENING`), orange (`PROCESSING`), and pink (`SPEAKING`). Tap/hold while speaking to interrupt TTS immediately.
- **Real-time voice transcription**: Streams 16 kHz PCM16 mono audio in ~100 ms chunks to AssemblyAI's v3 WebSocket (`u3-rt-pro`) and sends `force_end_utterance` on release.
- **Vision + Computer Use coordinate targeting**: Captures a JPEG frame via `MediaProjection` and streams a conversational answer from Claude over SSE. When you ask where something is (`[POINT:x,y:label]`) or ask to tap it (`[CLICK:x,y:label]`), Clicky runs Claude's `computer_20251124` Computer Use tool on a scaled screenshot (`1024x768`, `1280x800`, or `1366x768`) to compute exact screen pixels.
- **Animated pointing dot**: Flies a blue indicator dot (`OvershootInterpolator`) to the detected coordinates with a 3-second floating label.
- **Optional real taps without tree scraping**: Enable `ClickyAccessibilityService` once in Android Settings to dispatch a 60 ms `dispatchGesture()` tap on `[CLICK]` requests. The service reads no accessibility nodes or screen text, and point-only mode works without it.
- **In-memory spoken responses**: Fetches MP3 audio from ElevenLabs (`eleven_flash_v2_5`) and streams it into Android `MediaPlayer` via a custom `MediaDataSource` with no temporary files written to storage.
- **Multilingual & context-aware**: Retains up to 10 plain-text conversation turns (`ConversationHistory`) and replies in whichever language you spoke.

---

## Quick Start

**Prerequisites:** JDK 17, Android SDK (`platforms;android-34`, `build-tools;34.0.0`), Gradle (this repository does not check in a `gradlew` wrapper), and an Android 8.0+ device.

1. **Clone and build the debug APK**
   ```bash
   git clone https://github.com/Osaka-Research/clicky-android.git
   cd clicky-android
   gradle assembleDebug
   ```
   *(If you prefer using the wrapper locally, run `gradle wrapper && ./gradlew assembleDebug`.)*

2. **Install on your Android device**
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

3. **Configure keys, permissions, and start**
   - Open **Clicky**, enter your **Anthropic**, **ElevenLabs**, and **AssemblyAI** API keys, and tap **Save settings**.
   - Grant **Draw over other apps**, **Microphone**, **Notifications** (Android 13+), and optionally **Accessibility** (for real taps on `"click ..."` / `"tap ..."` commands).
   - Tap **Start Clicky**, approve the system screen capture consent dialog, then press and hold the floating bubble to talk.

---

## How It Works

Clicky runs a single foreground service (`ClickyService`, typed `mediaProjection|microphone`) that mirrors the state machine from `clicky_windows`:

1. **Press down (`LISTENING`)** — Opens an OkHttp WebSocket to `wss://streaming.assemblyai.com/v3/ws` and starts `MicCapture` (`AudioRecord` with `VOICE_RECOGNITION`).
2. **Release (`PROCESSING`)** — Stops the mic, grabs one frame from `ScreenCapture` (`MediaProjection` + `ImageReader`), sends `force_end_utterance`, and waits up to 8 seconds (5s + 3s retry) for the final transcript.
3. **Reason & Locate** — Sends the base64 JPEG screenshot and transcript to `ClaudeClient` (`https://api.anthropic.com/v1/messages`). If `[POINT:...]` or `[CLICK:...]` appears in the stream, `ClaudeClient.detectElement()` queries `computer_20251124` and maps the returned coordinates back to physical screen pixels.
4. **Act & Speak (`SPEAKING` -> `IDLE`)** — `OverlayController.pointTo()` animates the dot; if `[CLICK:...]` was requested and `ClickyAccessibilityService` is active, `tapAt()` dispatches a touch gesture. Strips tags and plays ElevenLabs audio via `TtsPlayer`.

<details>
<summary>Project Structure (13 Kotlin source files)</summary>

```text
app/src/main/kotlin/com/harvest/clicky/
├── MainActivity.kt                  # Settings form, permission checks, MediaProjection prompt
├── ClickyService.kt                 # Foreground service & IDLE/LISTENING/PROCESSING/SPEAKING loop
├── OverlayController.kt             # Draggable push-to-talk bubble & animated pointing dot
├── ClickyAccessibilityService.kt    # Optional dispatchGesture() tap executor (no tree reading)
├── audio/
│   ├── MicCapture.kt                # 16 kHz PCM16 mono AudioRecord streamer
│   └── TtsPlayer.kt                 # In-memory ByteArrayDataSource for MediaPlayer
├── capture/
│   └── ScreenCapture.kt             # Single-display MediaProjection + ImageReader capture
├── model/
│   └── Models.kt                    # AppState, PointTarget, ScreenshotResult, ConversationHistory
├── network/
│   ├── AssemblyAiClient.kt          # OkHttp WebSocket client for AssemblyAI v3
│   ├── ClaudeClient.kt              # SSE streaming + Computer Use coordinate detection
│   └── ElevenLabsClient.kt          # ElevenLabs TTS HTTP client
├── settings/
│   └── AppSettings.kt               # SharedPreferences storage ("clicky_settings")
└── util/
    └── CoordinateHelper.kt          # Aspect-ratio matching to Computer Use resolutions
```

</details>

---

## Configuration & Permissions

### In-App Settings (`SharedPreferences`: `clicky_settings`)

| Setting | Default | Required | Description |
|---|---|---|---|
| `anthropic_api_key` | *(empty)* | Yes | Anthropic API key sent via `x-api-key` |
| `claude_model` | `claude-sonnet-4-6` | Yes | Claude model ID for SSE chat and Computer Use |
| `elevenlabs_api_key` | *(empty)* | Yes | ElevenLabs API key sent via `xi-api-key` |
| `elevenlabs_voice_id` | `21m00Tcm4TlvDq8ikWAM` | Yes | ElevenLabs voice ID for `eleven_flash_v2_5` |
| `assemblyai_api_key` | *(empty)* | Yes | AssemblyAI API key for real-time v3 WebSocket |

### Android Permissions & Platform Notes

| Permission | Scope | Purpose |
|---|---|---|
| `SYSTEM_ALERT_WINDOW` | Required | Renders the floating bubble and pointing dot above other apps |
| `RECORD_AUDIO` | Required | Captures push-to-talk voice via `AudioRecord` |
| `POST_NOTIFICATIONS` | Required (API 33+) | Displays the ongoing foreground service notification |
| `MediaProjection` | Required per start | System screen-capture consent prompt on each `Start Clicky` |
| `BIND_ACCESSIBILITY_SERVICE` | Optional | Enables real taps via `dispatchGesture()` on `[CLICK]` commands |

- **Single display**: `ScreenCapture.captureAll()` captures the device's single display (unlike desktop multi-monitor setups).
- **Language behavior**: Unlike the Windows build's Turkish-only prompt, `ClaudeClient` replies in whichever language you speak.

---

If this project saved you time, consider starring the repo so others can find it.
