package com.assistant.potowai.inference

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class ModelStoreTest {

    @Test
    fun catalogPinsVerifiedSizesAndHashes() {
        assertEquals(ModelCatalog.TEST, ModelCatalog.all.first())
        assertEquals("pythia-70m-test", ModelCatalog.TEST.id)
        assertEquals(ModelTier.FAST, ModelCatalog.TEST.tier)
        assertEquals(49_481_472L, ModelCatalog.TEST.sizeBytes)
        assertTrue(ModelCatalog.TEST.sizeBytes < 50_000_000L)
        assertEquals(
            "77b37629511d1e753f376b65feb50f6ea971041b595cf37b925520b4ef28cb8c",
            ModelCatalog.TEST.sha256,
        )
        assertTrue(ModelCatalog.TEST.sourceUrl.startsWith("https://huggingface.co/"))

        assertEquals(1_099_627_808L, ModelCatalog.FAST.sizeBytes)
        assertEquals(
            "3793e1e6e2266919d6e015287221b41100175a98eddaba92e111aed3b05c93c4",
            ModelCatalog.FAST.sha256,
        )
        assertEquals(2_740_937_888L, ModelCatalog.COMPLEX.sizeBytes)
        assertEquals(
            "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
            ModelCatalog.COMPLEX.sha256,
        )
        assertEquals(ModelTier.FAST, ModelCatalog.FAST.tier)
        assertEquals(ModelTier.COMPLEX, ModelCatalog.COMPLEX.tier)
        assertEquals(ModelCatalog.FAST, ModelCatalog.byTier(ModelTier.FAST))
        assertEquals(ModelCatalog.COMPLEX, ModelCatalog.byTier(ModelTier.COMPLEX))
        assertTrue(ModelCatalog.FAST.sourceUrl.startsWith("https://huggingface.co/"))
        assertTrue(ModelCatalog.COMPLEX.sourceUrl.startsWith("https://huggingface.co/"))
    }

    @Test
    fun sha256HexMatchesKnownVector() {
        val tmp = File.createTempFile("sha-test", ".bin")
        try {
            tmp.writeText("abc")
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Sha256Hex.compute(tmp),
            )
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun installedDetectionUsesPinnedSize() {
        val dir = Files.createTempDirectory("modelstore").toFile()
        try {
            val store = ModelStore(dir, ModelStore.downloadClient())
            assertFalse(store.isInstalled(ModelCatalog.FAST))
            assertNull(store.fileForTier(ModelTier.FAST))

            // Sparse file with the exact pinned length counts as installed.
            val file = store.fileFor(ModelCatalog.FAST)
            RandomAccessFile(file, "rw").use { it.setLength(ModelCatalog.FAST.sizeBytes) }
            assertTrue(store.isInstalled(ModelCatalog.FAST))
            assertEquals(file, store.fileForTier(ModelTier.FAST))
            assertEquals(ModelCatalog.FAST.sizeBytes, store.installedBytes())

            store.delete(ModelCatalog.FAST)
            assertFalse(store.isInstalled(ModelCatalog.FAST))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fileForTierFallsBackToTestModelWhenPrimaryMissing() {
        val dir = Files.createTempDirectory("modelstore-fallback").toFile()
        try {
            val store = ModelStore(dir, ModelStore.downloadClient())
            val testFile = store.fileFor(ModelCatalog.TEST)
            val fastFile = store.fileFor(ModelCatalog.FAST)
            val complexFile = store.fileFor(ModelCatalog.COMPLEX)

            assertNull(store.fileForTier(ModelTier.FAST))
            assertNull(store.fileForTier(ModelTier.COMPLEX))

            // Only test model installed: both tiers fall back to it.
            RandomAccessFile(testFile, "rw").use { it.setLength(ModelCatalog.TEST.sizeBytes) }
            assertEquals(testFile, store.fileForTier(ModelTier.FAST))
            assertEquals(testFile, store.fileForTier(ModelTier.COMPLEX))

            // Installing LFM switches FAST to primary; COMPLEX still uses test fallback.
            RandomAccessFile(fastFile, "rw").use { it.setLength(ModelCatalog.FAST.sizeBytes) }
            assertEquals(fastFile, store.fileForTier(ModelTier.FAST))
            assertEquals(testFile, store.fileForTier(ModelTier.COMPLEX))

            // Installing Qwen switches COMPLEX to primary as well.
            RandomAccessFile(complexFile, "rw").use { it.setLength(ModelCatalog.COMPLEX.sizeBytes) }
            assertEquals(fastFile, store.fileForTier(ModelTier.FAST))
            assertEquals(complexFile, store.fileForTier(ModelTier.COMPLEX))

            // Deleting primaries restores fallback; deleting test clears both.
            store.delete(ModelCatalog.FAST)
            store.delete(ModelCatalog.COMPLEX)
            assertEquals(testFile, store.fileForTier(ModelTier.FAST))
            assertEquals(testFile, store.fileForTier(ModelTier.COMPLEX))

            store.delete(ModelCatalog.TEST)
            assertNull(store.fileForTier(ModelTier.FAST))
            assertNull(store.fileForTier(ModelTier.COMPLEX))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun embeddedProviderWithoutModelThrowsUnavailable() {
        val provider = EmbeddedLlamaJniProvider(context = android.content.ContextWrapper(null), modelFileProvider = { null })
        assertThrows(LlmUnavailableException::class.java) {
            runBlocking {
                provider.chat(
                    LlmRequest(messages = listOf(ChatMessage(role = "user", content = "hi"))),
                )
            }
        }
    }
}
