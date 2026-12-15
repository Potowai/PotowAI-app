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
    fun embeddedProviderWithoutModelThrowsUnavailable() {
        val provider = EmbeddedLlamaJniProvider(modelFileProvider = { null })
        assertThrows(LlmUnavailableException::class.java) {
            runBlocking {
                provider.chat(
                    LlmRequest(messages = listOf(ChatMessage(role = "user", content = "hi"))),
                )
            }
        }
    }
}
