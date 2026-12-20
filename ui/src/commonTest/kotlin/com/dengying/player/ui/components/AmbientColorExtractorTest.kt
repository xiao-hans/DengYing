package com.dengying.player.ui.components

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AmbientColorExtractorTest {

    private val fallbackPri = Color(0xFF123456)
    private val fallbackSec = Color(0xFF654321)

    @Test
    fun emptyOrNeutralSamplesReturnFallback() {
        assertEquals(
            AmbientPair(fallbackPri, fallbackSec),
            extractAmbientPair(intArrayOf(), fallbackPri, fallbackSec),
        )
        val neutrals = intArrayOf(
            0xFF000000.toInt(),
            0xFF101010.toInt(),
            0xFF808080.toInt(),
            0xFFF5F5F5.toInt(),
            0xFFFFFFFF.toInt(),
        )
        assertEquals(
            AmbientPair(fallbackPri, fallbackSec),
            extractAmbientPair(neutrals, fallbackPri, fallbackSec),
        )
    }

    @Test
    fun extractsDistinctPrimaryAndSecondaryForDualToneSamples() {
        // Dominated by crimson red, secondary cobalt blue
        val samples = IntArray(20) { i ->
            if (i < 12) 0xFFE53935.toInt() else 0xFF1E88E5.toInt()
        }
        val pair = extractAmbientPair(samples, fallbackPri, fallbackSec)
        assertTrue(pair.primary.red > pair.primary.blue, "primary should lean red: ${pair.primary}")
        assertTrue(pair.secondary.blue > pair.secondary.red, "secondary should lean blue: ${pair.secondary}")
        assertNotEquals(fallbackPri, pair.primary)
        assertNotEquals(fallbackSec, pair.secondary)
    }

    @Test
    fun monochromaticInputShiftsSecondaryHue() {
        val reds = IntArray(12) { 0xFFD93025.toInt() }
        val pair = extractAmbientPair(reds, fallbackPri, fallbackSec)
        assertNotEquals(pair.primary, pair.secondary)
        // Secondary shifted +38° toward warm orange/amber should have noticeably more green
        assertTrue(
            abs(pair.primary.green - pair.secondary.green) > 0.08f,
            "monochromatic secondary should shift hue: pri=${pair.primary}, sec=${pair.secondary}",
        )
    }

    @Test
    fun outputSaturationAndValueStayClampedToCinemaBounds() {
        val neon = IntArray(10) { 0xFF00FF00.toInt() }
        val pair = extractAmbientPair(neon, fallbackPri, fallbackSec)
        for (c in listOf(pair.primary, pair.secondary)) {
            val max = maxOf(c.red, c.green, c.blue)
            val min = minOf(c.red, c.green, c.blue)
            val sat = if (max <= 1e-5f) 0f else (max - min) / max
            assertTrue(sat in 0.41f..0.79f, "saturation out of bounds: $sat for $c")
            assertTrue(max in 0.47f..0.81f, "value out of bounds: $max for $c")
        }
    }

    @Test
    fun fallbackAmbientForSeedIsDeterministic() {
        val brand = Color(0xFF0060D6)
        val a = fallbackAmbientForSeed("星际穿越", brand)
        val b = fallbackAmbientForSeed("星际穿越", brand)
        assertEquals(a, b)
        assertNotEquals(a.primary, a.secondary)
    }
}
