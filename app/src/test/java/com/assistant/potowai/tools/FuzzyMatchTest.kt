package com.assistant.potowai.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyMatchTest {

    @Test
    fun exactAndContains() {
        assertEquals(1.0, FuzzyMatch.score("WhatsApp", "WhatsApp"), 0.001)
        assertTrue(FuzzyMatch.score("whatsap", "WhatsApp") > 0.8)
        assertTrue(FuzzyMatch.score("camera", "Camera") > 0.8)
    }

    @Test
    fun typoTolerance() {
        assertTrue(FuzzyMatch.score("alram clok", "Alarm Clock") > 0.5)
        assertTrue(FuzzyMatch.score("mom", "Mom") > 0.5)
    }

    @Test
    fun unrelatedScoresLow() {
        assertTrue(FuzzyMatch.score("calculator", "WhatsApp") < 0.45)
    }

    @Test
    fun normalizeStripsAccentsAndPunctuation() {
        assertEquals("pokemon go", FuzzyMatch.normalize("Pokémon GO!"))
    }

    @Test
    fun bestRanksClosestFirst() {
        val apps = listOf("WhatsApp", "Calendar", "Camera", "Clock")
        val hits = FuzzyMatch.best("whatsap", apps, { it })
        assertEquals("WhatsApp", hits.first())
    }
}
