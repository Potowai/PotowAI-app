package com.assistant.potowai.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioHelpersTest {

    @Test
    fun wavHeaderIsWellFormed() {
        val pcm = ByteArray(3200) // 100 ms of 16 kHz 16-bit audio
        val wav = WavWriter.encodePcm16(pcm, 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun rmsDetectsSilenceVsSpeech() {
        val silence = ShortArray(1600) { 0 }
        val loud = ShortArray(1600) { if (it % 2 == 0) 8000 else -8000 }
        assertEquals(0.0, PcmVad.rms(silence), 0.001)
        assertTrue(PcmVad.rms(loud) > 7000)
        assertFalse(PcmVad.isSpeech(silence))
        assertTrue(PcmVad.isSpeech(loud))
    }
}
