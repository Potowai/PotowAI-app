package com.assistant.potowai.inference

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One downloadable on-device model (GGUF, Q4_K_M). */
data class ModelEntry(
    val id: String,
    val tier: ModelTier,
    val displayName: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val sourceUrl: String,
    val sourceLabel: String,
    val description: String,
)

/**
 * The mini catalog: the two main tiers the router uses plus an ultra-light
 * smoke-test model (first in the list). Sizes/hashes are pinned so a
 * corrupted or swapped file is detected after download (see models/MODELS.md).
 */
object ModelCatalog {
    val TEST = ModelEntry(
        id = "pythia-70m-test",
        tier = ModelTier.FAST,
        displayName = "Pythia-70M Alpaca — test 49 MB",
        fileName = "pythia-70m-deduped-alpaca-cleaned.q4_k_m.gguf",
        sizeBytes = 49_481_472L,
        sha256 = "77b37629511d1e753f376b65feb50f6ea971041b595cf37b925520b4ef28cb8c",
        sourceUrl = "https://huggingface.co/afrideva/pythia-70m-deduped-alpaca-cleaned-GGUF/resolve/main/pythia-70m-deduped-alpaca-cleaned.q4_k_m.gguf",
        sourceLabel = "afrideva/pythia-70m-deduped-alpaca-cleaned-GGUF (Hugging Face)",
        description = "Test only — very weak 49 MB model to verify engine download and chat quickly. Not for real Jarvis tool use.",
    )

    val FAST = ModelEntry(
        id = "lfm3-1.7b",
        tier = ModelTier.FAST,
        displayName = "LFM3-1.7B — fast",
        fileName = "LFM3-1.7B-Q4_K_M.gguf",
        sizeBytes = 1_099_627_808L,
        sha256 = "3793e1e6e2266919d6e015287221b41100175a98eddaba92e111aed3b05c93c4",
        sourceUrl = "https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-Q4_K_M.gguf",
        sourceLabel = "LiquidAI/LFM3-1.7B-GGUF (Hugging Face)",
        description = "Commands & tool calls. Small, quick first token. ~1.1 GB, ~2 GB RAM.",
    )

    val COMPLEX = ModelEntry(
        id = "qwen3.5-4b",
        tier = ModelTier.COMPLEX,
        displayName = "Qwen3.5-4B — complex",
        fileName = "Qwen3.5-4B-Q4_K_M.gguf",
        sizeBytes = 2_740_937_888L,
        sha256 = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
        sourceUrl = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf",
        sourceLabel = "unsloth/Qwen3.5-4B-GGUF (Hugging Face)",
        description = "Long, multi-step and summarising questions. ~2.7 GB, ~4 GB RAM.",
    )

    val all: List<ModelEntry> = listOf(TEST, FAST, COMPLEX)

    fun byTier(tier: ModelTier): ModelEntry = if (tier == ModelTier.FAST) FAST else COMPLEX
}

enum class DownloadStatus { IDLE, DOWNLOADING, DONE, FAILED }

data class ModelDownloadState(
    val status: DownloadStatus = DownloadStatus.IDLE,
    val progress: Float = 0f,
    val error: String? = null,
)

/**
 * Installs and manages the GGUF models **inside the app's own storage**
 * (`filesDir/models`), which is what the embedded llama.cpp engine loads.
 * Downloads stream from Hugging Face with resume, progress reporting and
 * SHA-256 verification before the file is marked installed — the user
 * never needs Termux or any other app to run the AI.
 */
class ModelStore(
    private val modelsDir: File,
    private val client: OkHttpClient = downloadClient(),
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "models"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()

    private val _states = MutableStateFlow(
        ModelCatalog.all.associate { it.id to ModelDownloadState() },
    )
    val states: StateFlow<Map<String, ModelDownloadState>> = _states.asStateFlow()

    fun fileFor(entry: ModelEntry): File = File(modelsDir, entry.fileName)

    /**
     * Primary model for [tier] if installed, else falls back to [ModelCatalog.TEST]
     * if installed (FAST: LFM else TEST; COMPLEX: Qwen else TEST).
     */
    fun fileForTier(tier: ModelTier): File? {
        val primary = fileFor(ModelCatalog.byTier(tier))
        if (isInstalled(primary)) return primary
        return fileFor(ModelCatalog.TEST).takeIf { isInstalled(it) }
    }

    /** Fast install check: file present with the pinned size. */
    fun isInstalled(entry: ModelEntry): Boolean = isInstalled(fileFor(entry))

    fun isInstalled(file: File): Boolean =
        runCatching { file.exists() && file.length() > 0 }.getOrDefault(false) &&
            // Size pin lives on the catalog entry; for tier files check via entry lookup.
            ModelCatalog.all.any { File(modelsDir, it.fileName) == file && file.length() == it.sizeBytes }

    fun installedBytes(): Long =
        ModelCatalog.all.filter { isInstalled(it) }.sumOf { it.sizeBytes }

    fun isDownloading(entry: ModelEntry): Boolean =
        _states.value[entry.id]?.status == DownloadStatus.DOWNLOADING

    /** Start (or resume) downloading [entry]. Returns the running job. */
    fun downloadAsync(entry: ModelEntry): Job {
        jobs[entry.id]?.takeIf { it.isActive }?.let { return it }
        val job = scope.launch { download(entry) }
        jobs[entry.id] = job
        return job
    }

    fun cancelDownload(entry: ModelEntry) {
        jobs[entry.id]?.cancel()
        setState(entry, ModelDownloadState(status = DownloadStatus.IDLE))
    }

    /** Blocking download (also used by tests via a fake server in principle). */
    suspend fun download(entry: ModelEntry) {
        if (isInstalled(entry)) {
            setState(entry, ModelDownloadState(status = DownloadStatus.DONE, progress = 1f))
            return
        }
        withContext(Dispatchers.IO) {
            modelsDir.mkdirs()
            val target = fileFor(entry)
            val partial = File(modelsDir, entry.fileName + ".part")
            setState(entry, ModelDownloadState(status = DownloadStatus.DOWNLOADING, progress = 0f))
            try {
                val resumeFrom = if (partial.exists()) partial.length() else 0L
                val request = Request.Builder()
                    .url(entry.sourceUrl)
                    .apply { if (resumeFrom > 0) header("Range", "bytes=$resumeFrom-") }
                    .get()
                    .build()
                client.newCall(request).execute().use { resp ->
                    val append = resp.isSuccessful && resp.code == 206 && resumeFrom > 0
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IOException("HTTP ${resp.code} from model server")
                    }
                    val body = resp.body ?: throw IOException("Empty response from model server")
                    val total = if (append) resumeFrom + body.contentLength().coerceAtLeast(0)
                        else entry.sizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    // Seed the digest with any resumed prefix so the final hash covers the whole file.
                    if (append) {
                        partial.inputStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                digest.update(buf, 0, n)
                            }
                        }
                    }
                    var downloaded = if (append) resumeFrom else 0L
                    java.io.FileOutputStream(partial, append).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                downloaded += n
                                val p = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                                setState(entry, ModelDownloadState(status = DownloadStatus.DOWNLOADING, progress = p))
                            }
                        }
                    }
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualSha != entry.sha256) {
                        partial.delete()
                        throw IOException(
                            "Downloaded file failed its integrity check (SHA-256 mismatch). Deleted — please retry."
                        )
                    }
                }
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                setState(entry, ModelDownloadState(status = DownloadStatus.DONE, progress = 1f))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    setState(entry, ModelDownloadState(status = DownloadStatus.IDLE))
                    throw e
                }
                setState(
                    entry,
                    ModelDownloadState(status = DownloadStatus.FAILED, error = e.message ?: "Download failed"),
                )
            } finally {
                jobs.remove(entry.id)
            }
        }
    }

    fun delete(entry: ModelEntry) {
        cancelDownload(entry)
        runCatching { fileFor(entry).delete() }
        runCatching { File(modelsDir, entry.fileName + ".part").delete() }
        setState(entry, ModelDownloadState())
    }

    /** Full SHA-256 verification of an installed file (slow but conclusive). */
    suspend fun verifyInstalled(entry: ModelEntry): Boolean = withContext(Dispatchers.IO) {
        val file = fileFor(entry)
        if (!file.exists()) return@withContext false
        Sha256Hex.compute(file) == entry.sha256
    }

    private fun setState(entry: ModelEntry, state: ModelDownloadState) {
        _states.update { it + (entry.id to state) }
    }

    companion object {
        fun downloadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}

/** Streaming SHA-256 helper (file → lowercase hex), unit-tested. */
object Sha256Hex {
    fun compute(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
