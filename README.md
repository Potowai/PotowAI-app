# PotowAI — 100% offline voice assistant (Android/Kotlin)

A merged architecture in one cohesive Kotlin app (target Android 15 / API 35, minSdk 26):

1. **System overlay / default assistant** — `VoiceInteractionService` + session service,
   lock-screen assistant activity (`showWhenLocked` + `turnScreenOn`), wake-word foreground service.
2. **Local inference** — PotowAI itself is the server: an embedded llama.cpp engine
   (JNI, arm64) runs GGUF models installed **from inside the app** (Models tab:
   download → SHA-256 verify → `filesDir/models`). Nothing ever leaves the device
   after that one-time download. An OpenAI-compatible HTTP provider
   (`127.0.0.1` llama-server) remains only as a fallback.
3. **Device-control agent** — bounded tool-calling loop (max 4 iterations) over a real
   Android tool registry with a confirmation gate for sensitive actions.

```
Wake word / assist gesture / power button
  -> AssistantActivity (lock-screen overlay, Compose)
  -> STT (Android offline recognizer  OR  http://127.0.0.1:8081 whisper)
  -> AgentLoop (device context + <1200-token tool schemas, temp 0.1)
  -> TieredLlmRouter  FAST  (LFM3-1.7B)  |  COMPLEX (Qwen3.5-4B)
       embedded llama.cpp JNI in PotowAI  (primary, models from Models tab)
       http://127.0.0.1:8080/v1/chat/completions  (fallback only)
  -> plain text  -> Offline TTS (barge-in supported)
  -> JSON tool_calls -> ConfirmationGate -> Android Tool Registry -> tool result -> LLM speaks
```

## Running AI models — nothing external to install

Open the **Models** tab in PotowAI and download a tier (one-time, needs internet):
the app fetches the GGUF from Hugging Face, verifies its SHA-256, and stores it
in its own private storage. The embedded engine then runs it fully offline.
See `models/MODELS.md` for the pinned mini-list and hashes.

Optional fallback only — run llama-server yourself (Termux or `adb forward`):

```bash
# LLM — fast tier (e.g. LFM3-1.7B / Gemma E2B GGUF). --jinja enables tool calling.
llama-server --jinja --temp 0.1 --port 8080 -m fast.gguf -c 8192

# Optional second tier — 4B model (Qwen3.5-4B / Gemma E4B), then set
# "Complex base URL" = http://127.0.0.1:8082/v1 in Settings.
llama-server --jinja --temp 0.1 --port 8082 -m complex.gguf -c 8192

# Optional STT — whisper.cpp server (otherwise the Android offline recognizer is used):
whisper-server --port 8081 --model ggml-base.bin
```

If the servers run on a PC instead, forward the ports:
`adb forward tcp:8080 tcp:8080` (loopback-only cleartext is allowed by
`network_security_config.xml`; everything else stays HTTPS-only).

## Build

```bash
# needs JDK 17 + Android SDK platform 35 / build-tools 35
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # 25 unit tests (agent loop, JSON recovery, wire format, ...)
./gradlew :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> Builds were verified on an ARM64 Linux host where the x86_64 SDK binaries
> (`aapt2`) run under `qemu-user` + amd64 libc. On a normal x86_64 dev machine
> or the phone's Termux with the Android SDK, no emulation is needed.

## First-run checklist (in-app **Readiness** tab)

1. Set as **Default digital assistant** (opens `ACTION_VOICE_INPUT_SETTINGS`).
2. **Battery: ignore optimisations** — on HyperOS additionally set battery saver
   = *No restrictions*, allow *Display pop-up windows while running in the
   background*, and enable autostart for PotowAI.
3. Grant runtime permissions: mic, contacts, SMS, phone, calendar (read/write), notifications.
4. Enable **Notification access** (read/reply notifications) and the
   **Accessibility service** (only needed for `ui_automate` screen control).
5. Optional: turn on the **wake-word listener**.
6. In **Settings**: verify LLM endpoints, test the connection, pick STT engine.

## Tools (all permission-checked, executed locally)

| Tool | Confirm | Locked? | Notes |
|---|---|---|---|
| `set_alarm` / `set_timer` | no | safe | `AlarmClock` intents with `EXTRA_SKIP_UI` |
| `toggle_flashlight` | no | safe | `CameraManager.setTorchMode` |
| `launch_app` | no | safe | fuzzy match over launcher apps |
| `search_contacts` | no | safe* | fuzzy match, top numbers (*contacts are private; still requires the permission) |
| `send_sms` | **yes** | unlock first | contact resolution → `SmsManager` |
| `make_call` | **yes** | unlock first | contact resolution → `ACTION_CALL` |
| `calendar_manage` | read no / create **yes** | create unlocks | `CalendarContract` |
| `read_notifications` | no | safe | last 20, in-memory ring buffer only |
| `reply_notification` | **yes** | unlock first | RemoteInput action of the cached notification |
| `ui_automate` | dump no / click+type **yes** | writes unlock | AccessibilityService node dump (≤80 nodes) + click/set-text by id |

**Confirmation gate:** sensitive calls suspend until you tap *Yes* or say
"yes" (30 s timeout = deny). If the keyguard is locked it is dismissed first
via `KeyguardManager.requestDismissKeyguard`; safe actions never wait for unlock.
Tool errors (including hallucinated tool names from small models) are fed back
to the LLM as `role:"tool"` messages instead of crashing.

**Small-model defences:** temperature clamped ≤ 0.3 (0.1 default), `<think>`
stripping, markdown-fence/JSON-bloc recovery, inline-JSON tool-call recovery,
type-coercing argument accessors, 10-turn history window, tool schemas kept terse.

## Honest limitations (Phase 1)

- **Wake word is a VAD gate in Phase 1, not keyword spotting.** `EnergyVadDetector`
  listens in a foreground service and opens the assistant on sustained speech
  (pausing during calls/camera). True "hey assistant" spotting is Phase 2:
  drop a sherpa-onnx KWS / openWakeWord ONNX model behind `WakeWordDetector` —
  no other code changes. See `app/src/main/assets/models/README.md`.
- **Embedded LLM is primary, but first-device verification is pending.**
  `EmbeddedLlamaJniProvider` runs the bundled llama.cpp engine
  (`libpotowai_llama.so`, source in `app/src/main/cpp/jni_bridge.cpp`, rebuild
  with `scripts/build-llama-android.sh`) over models installed from the Models
  tab. The identical bridge was smoke-tested on a host build (text + tool-call
  JSON from LFM3-1.7B), but the arm64 Android .so still needs its first on-device
  run. If the engine/model is unavailable it throws `LlmUnavailableException`
  and the router falls back to HTTP localhost — it never fabricates output.
- **STT** defaults to the framework recognizer with `EXTRA_PREFER_OFFLINE`
  (works with no server if an offline voice pack is installed); the whisper
  HTTP engine is fully implemented and chained as fallback either way.
- `ui_automate` node ids are positional per dump; re-dump after screen changes.

## File tree

```
app/src/main/java/com/assistant/potowai/
  PotowAIApp.kt            Application + DI root
  MainActivity.kt                 Assistant / Readiness / Settings tabs
  di/AppContainer.kt              Manual DI (providers, registry, gate, engines)
  data/SettingsRepository.kt      Endpoints/models/engine prefs (StateFlow)
  inference/
    LlmProvider.kt                ChatMessage / ToolCall / LlmProvider contract
    LocalHttpLlmProvider.kt       OkHttp -> 127.0.0.1 llama-server (fallback, temp 0.1)
    EmbeddedLlamaJniProvider.kt   Embedded llama.cpp via JNI (primary backend)
    EmbeddedLlamaNative.kt        JNI bridge loader (libpotowai_llama.so)
    ModelStore.kt                 In-app GGUF installer (download/SHA-256/verify/delete)
    TieredLlmRouter.kt            FAST vs COMPLEX routing + fallback chain
    JsonExtraction.kt             Fence/think stripping, balanced-object recovery
  voice/
    AudioRecorder.kt              16 kHz PCM16, VAD endpointing, WAV writer
    SttEngine.kt                  AndroidSpeechSttEngine + HttpWhisperSttEngine
    TtsEngine.kt                  AndroidTtsEngine (barge-in, utterance futures)
    WakeWordDetector.kt           WakeWordDetector seam + EnergyVadDetector (Phase 1)
    WakeWordService.kt            Foreground mic service, call/focus pause, wake lock
  agent/
    AssistantTool.kt              Tool contract, schema builder, arg coercion
    ToolRegistry.kt               Defs for the model, gated dispatch
    ConfirmationGate.kt           Suspend-until-yes/no, keyguard dismissal, timeout-deny
    DeviceContextProvider.kt      Date/time, battery, foreground app per turn
    AgentLoop.kt                  Bounded ReAct loop (max 4), history, step events
  tools/                          Alarm+Timer+Flashlight, LaunchApp, Contacts,
                                  SMS, Call, Calendar, Notifications, UiAutomate, FuzzyMatch
  system/
    AssistantVoiceService.kt      VoiceInteractionService + session service/session
    AssistantRecognitionService.kt RecognitionService -> offline recognizer
    AssistantActivity.kt          showWhenLocked overlay + keyguard dismissal wiring
    AssistantNotificationListener.kt  Last-20 ring buffer + RemoteInput replies
    AssistantAccessibilityService.kt  UI-tree dump / click / set-text bridge
    BootReceiver.kt               Restart wake listener after reboot (if enabled)
  ui/
    AssistantViewModel.kt         Voice/typed turns, barge-in, STT fallback, gate UI state
    overlay/AssistantScreen.kt    Shared conversation UI + confirmation card
    onboarding/Onboarding+Readiness.kt  Permission/role/battery checklist
    models/ModelsScreen.kt       In-app AI installation (download/verify/delete)
    settings/SettingsScreen.kt   Endpoints (fallback), tier routing, STT/TTS options
    theme/Theme.kt
app/src/main/cpp/jni_bridge.cpp  JNI bridge to llama.cpp (see scripts/build-llama-android.sh)
app/src/main/jniLibs/arm64-v8a/  Prebuilt llama.cpp engine .so files (committed)
app/src/test/...                  JVM unit tests (no device needed)
```

## Roadmap

1. sherpa-onnx: Whisper/Moonshine STT engine + KWS wake-word engine behind
   `SttEngine` / `WakeWordDetector`; Piper/Kokoro behind `TtsEngine`.
2. KleidiAI-optimised / Vulkan or Adreno OpenCL ggml backend builds in
   `scripts/build-llama-android.sh` for faster Snapdragon inference.
3. Hilt migration (optional — manual DI container is intentionally swappable).
