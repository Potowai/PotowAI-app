# Embedded engine + on-device models

PotowAI ships the llama.cpp engine inside the APK
(`app/src/main/jniLibs/arm64-v8a/libpotowai_llama.so` + `libllama.so`,
`libggml*.so`; JNI source in `app/src/main/cpp/jni_bridge.cpp`, rebuild via
`scripts/build-llama-android.sh`).

Model weights are **not** bundled in the APK. The user installs them from
inside the app (Models tab): `ModelStore` downloads the pinned GGUFs from
Hugging Face, verifies their SHA-256, and stores them in app-private
storage (`filesDir/models/`), where the embedded engine loads them.
Catalog, sizes and hashes: `models/MODELS.md` in the repo root
(`ModelCatalog` in `inference/ModelStore.kt` is the in-app source of truth).

sherpa-onnx remains a Phase-2 drop-in behind the same `SttEngine` /
`WakeWordDetector` interfaces — no model files needed for the current build.
