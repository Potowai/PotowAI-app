# On-device model drop-in points (Phase 2)

Phase 1 runs fully without any files here (localhost HTTP servers).

## Embedded LLM (Phase 2)
`EmbeddedLlamaJniProvider` loads `liblocalassistant_llama.so` (llama.cpp JNI,
Arm KleidiAI build) and GGUF models from app-private storage, e.g.
`filesDir/models/fast.gguf` (LFM3-1.7B / Gemma E2B) and
`filesDir/models/complex.gguf` (Qwen3.5-4B / Gemma E4B).
Until the native lib + models exist, the provider throws
`LlmUnavailableException` and the tiered router falls back to HTTP.

## sherpa-onnx STT / KWS (Phase 2)
`SttEngine` / `WakeWordDetector` are the seams. Drop a sherpa-onnx AAR and
models (Whisper-tiny / Moonshine, or a KWS model) in, then add an
implementation next to `HttpWhisperSttEngine` / `EnergyVadDetector` and
select it in `AppContainer`. Do not fake results without the models.
