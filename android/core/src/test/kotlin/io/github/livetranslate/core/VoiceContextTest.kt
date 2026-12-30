package io.github.livetranslate.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceContextTest {
    @Test fun everyChunkComesAfterTheEndOfThePreviousOne() {
        val seen = mutableListOf<FloatArray>()
        val voice = VoiceContext({ seen += it; 0.5f }, {})
        val sound = FloatArray(3 * CHUNK) { it.toFloat() + 1 }
        for (i in 0 until 3) assertEquals(0.5f, voice.compute(sound.copyOfRange(i * CHUNK, (i + 1) * CHUNK)))
        assertArrayEquals(FloatArray(VoiceContext.SIZE) + sound.copyOfRange(0, CHUNK), seen[0], 0f)
        assertArrayEquals(sound.copyOfRange(2 * CHUNK - VoiceContext.SIZE, 3 * CHUNK), seen[2], 0f)

        voice.reset()
        voice.compute(sound.copyOfRange(0, CHUNK))
        assertArrayEquals(seen[0], seen[3], 0f)
    }
}
