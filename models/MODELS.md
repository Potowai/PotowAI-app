# Mini model list — downloaded & verified

Phone target: Snapdragon 8 Elite (Gen 5), 16 GB RAM, HyperOS, arm64.
Format for all: **GGUF, Q4_K_M** (4-bit, best quality/size balance for llama.cpp on phones),
served by `llama-server --jinja` (jinja templates = tool calling for the agent loop).

| Tier in app | Model | File (this folder) | Size | Source |
|---|---|---|---|---|
| FAST (test only; fallback for both tiers) | Pythia-70M Alpaca — test 49 MB | `pythia-70m-deduped-alpaca-cleaned.q4_k_m.gguf` | 49,481,472 B (~49 MB) | https://huggingface.co/afrideva/pythia-70m-deduped-alpaca-cleaned-GGUF |
| FAST (commands & tools) | LiquidAI LFM3-1.7B-Instruct | `LFM3-1.7B-Q4_K_M.gguf` | 1,099,627,808 B (1.10 GB) | https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF |
| COMPLEX (long / multi-step) | Qwen3.5-4B | `Qwen3.5-4B-Q4_K_M.gguf` | 2,740,937,888 B (2.74 GB) | https://huggingface.co/unsloth/Qwen3.5-4B-GGUF |

SHA-256 (verified byte-for-byte against Hugging Face's recorded hashes, GGUF magic checked):

```
77b37629511d1e753f376b65feb50f6ea971041b595cf37b925520b4ef28cb8c  pythia-70m-deduped-alpaca-cleaned.q4_k_m.gguf
3793e1e6e2266919d6e015287221b41100175a98eddaba92e111aed3b05c93c4  LFM3-1.7B-Q4_K_M.gguf
00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4  Qwen3.5-4B-Q4_K_M.gguf
```

> **Warning — test model only:** `pythia-70m-deduped-alpaca-cleaned.q4_k_m.gguf` (49 MB) is a very weak smoke-test model intended **only** to verify in-app download, SHA-256 integrity checking, and embedded engine chat quickly. Do **not** use it for real Jarvis assistant or tool-calling tasks. When installed without the full tier weights, `ModelStore.fileForTier` uses it as a fallback for both `FAST` (if LFM3-1.7B is missing) and `COMPLEX` (if Qwen3.5-4B is missing).

## Why these two fit your phone without problems

- **RAM (16 GB):** weights 1.1 GB + 2.74 GB. With an 8k context and q8_0 KV cache each
  `llama-server` process uses roughly ~1.8 GB (fast) / ~3.8 GB (complex). Running **both**
  at once ≈ 5.6 GB + Android/HyperOS ≈ 4 GB → well under 16 GB, no swapping.
- **CPU:** both are dense models; llama.cpp's arm64/KleidiAI builds run them CPU-only on
  Snapdragon 8 Elite. Expected rough ranges: 1.7B ≈ 30–60 tok/s, 4B ≈ 15–25 tok/s
  (estimates, not measured on your device — first-token latency is what matters for commands).
- **Tool calling:** both ship jinja chat templates; always start the server with `--jinja`.
- Qwen3.5-4B's GGUF repo is multimodal — you only need the main `.gguf` above for text/tools
  (skip `mmproj-*.gguf`; don't pass `--mmproj`).

## Install them (inside PotowAI — preferred, nothing else needed)

Open the app → **Models** tab → **Download in PotowAI** for a tier. The app
downloads the file, verifies the SHA-256 above, and stores it in its own
storage; the embedded engine then runs it 100% offline. (Internet is only
needed for this one-time download.)

## Run them on the phone (Termux, optional fallback)

Copy the files over first (`adb push models/*.gguf /sdcard/Download/` then in Termux
`mkdir -p ~/models && cp ~/storage/downloads/*.gguf ~/models/`, or USB-copy), install
llama.cpp (`pkg install llama-cpp` in Termux, or build from https://github.com/ggml-org/llama.cpp),
then start one or both servers:

```bash
# FAST tier -> app Settings: http://127.0.0.1:8080/v1 , model: local-fast
llama-server --jinja --temp 0.1 --alias local-fast --host 127.0.0.1 --port 8080 \
  -c 8192 -t 6 --cache-type-k q8_0 --cache-type-v q8_0 \
  -m ~/models/LFM3-1.7B-Q4_K_M.gguf

# COMPLEX tier -> app Settings: http://127.0.0.1:8082/v1 , model: local-complex
llama-server --jinja --temp 0.1 --alias local-complex --host 127.0.0.1 --port 8082 \
  -c 8192 -t 6 --cache-type-k q8_0 --cache-type-v q8_0 \
  -m ~/models/Qwen3.5-4B-Q4_K_M.gguf
```

In the app: **Settings → Complex base URL = http://127.0.0.1:8082/v1**, then *Test LLM connection*.
Running only one server is fine too — point both URLs at its port (the router falls back automatically).

## Not downloaded (optional, larger)

These also run on the phone but were left out of the mini list: disk here was nearly full and
Qwen3.5-4B already covers the complex tier with stronger tool calling.

| Model | GGUF Q4_K_M size | Get it from |
|---|---|---|
| google/gemma-4-E2B-it | 3.11 GB | https://huggingface.co/unsloth/gemma-4-E2B-it-GGUF (`gemma-4-E2B-it-Q4_K_M.gguf`) |
| google/gemma-4-E4B-it | 4.98 GB | https://huggingface.co/unsloth/gemma-4-E4B-it-GGUF (`gemma-4-E4B-it-Q4_K_M.gguf`) |

Note: `models/*.gguf` are intentionally **not** in git (4 GB of binaries) — only this list is.
`sha256sum *.gguf` on your PC/phone should match the hashes above after copying.
