# Clicky for Android

An Android port of [Clicky](https://github.com/farzaa/clicky) (macOS) / [clicky_windows](https://github.com/emreyilmaz46/clicky_windows) (Windows) — an AI screen companion that sees your screen, hears your voice, and points to what you're asking about.

## What it does

Press-and-hold the floating bubble, speak a question or command. Clicky captures your screen, transcribes your voice, sends everything to Claude, and:

- **Speaks back** a conversational answer via ElevenLabs TTS
- **Points to the exact element** on screen you asked about — a blue dot flies there, using Claude's Computer Use API for pixel-accurate targeting
- **Optionally taps it for real** — ask "click the X" / "tap Y" (vs. "where is X" / "show me Y") and, if you've granted the Accessibility permission, Clicky sends an actual tap to that coordinate via `dispatchGesture`. Skipped silently if that permission isn't granted — everything else still works point-only.

There's no global system hotkey on Android, so the Windows build's `Ctrl+Shift+Space` push-to-talk becomes a **draggable floating bubble** you press-and-hold instead — same push-to-talk semantics, touch-native trigger.

## Architecture (mirrors the Windows/.NET build 1:1 where Android allows it)

| Windows (`clicky_windows`) | Android (this repo) |
|---|---|
| `HotkeyService` (global `Ctrl+Shift+Space`) | `OverlayController` floating bubble, press-and-hold |
| `ScreenCaptureService` (GDI, multi-monitor) | `ScreenCapture` (`MediaProjection` + `ImageReader`, single display) |
| `AudioCaptureService` (WASAPI) | `MicCapture` (`AudioRecord`, PCM16 16kHz mono) |
| `AssemblyAIService` (WebSocket v3) | `AssemblyAiClient` (OkHttp WebSocket, same protocol) |
| `ClaudeService` (SSE + Computer Use) | `ClaudeClient` (OkHttp SSE + Computer Use, same JSON) |
| `ElevenLabsService` (NAudio) | `ElevenLabsClient` + `TtsPlayer` (`MediaPlayer` off an in-memory `MediaDataSource`, no temp file) |
| `CompanionManager` (state machine) | `ClickyService` (foreground service, same state machine) |
| `OverlayWindow` (WPF blue dot) | `OverlayController` pointing-dot overlay |

## Setup

1. **Build**: `./gradlew assembleDebug` (needs Android SDK `platforms;android-34`, `build-tools;34.0.0`, JDK 17).
2. **Install** the APK, open Clicky.
3. **Enter your API keys** in the app (Anthropic, ElevenLabs + voice ID, AssemblyAI) and tap **Save settings**.
4. **Grant permissions**: draw-over-other-apps, microphone, notifications.
5. Tap **Start Clicky** — you'll get one MediaProjection ("start recording or casting your screen") consent prompt; approve it. The floating bubble appears.
6. **Press and hold the bubble**, speak, release. Clicky answers and, if you asked it to locate something, a blue dot flies to it.

## Notes / Android-specific differences from the Windows build

- **One display, not multi-monitor** — `ScreenCapture.captureAll()` always returns a single screenshot.
- **MediaProjection consent** is required once per service start (Android privacy requirement) — there's no way around the system dialog.
- **Foreground service** (`mediaProjection|microphone` type) keeps capture/mic alive while the bubble is up; a persistent notification is required by Android while this runs.
- System prompt drops the Windows build's hardcoded "always answer in Turkish" — Clicky replies in whichever language you spoke in.
- No `settings.json` file — keys live in Android `SharedPreferences`, entered once through the in-app form.
