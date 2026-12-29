package io.github.livetranslate.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as desktop/tests/test_text.py. */
class TextFixTest {
    @Test fun whisperSentenceLoop() {
        val raw = "Mais, alors, on ne peut pas le Internet, on ne peut pas le Internet. " +
            "On ne peut pas le Internet. ".repeat(5)
        assertTrue(TextFix.compressionRatio(raw) > TextFix.COMPRESSION_MAX)
        assertEquals("Mais, alors, on ne peut pas le Internet.", TextFix.collapseRepeats(raw))
    }

    @Test fun phraseLoop() {
        val raw = "De akkor nem használhatjuk az internetet, " + "nem használhatjuk az internetet, ".repeat(4)
        assertEquals("De akkor nem használhatjuk az internetet.", TextFix.collapseRepeats(raw.trim(',', ' ') + "."))
    }

    @Test fun keepsNormalText() {
        for (t in listOf("Le 15 Pro. Non, c'est le 13.", "Oui, oui, oui.", "Il n'y a pas de choix en fait.")) {
            assertEquals(t, TextFix.collapseRepeats(t))
        }
    }

    @Test fun subtitleDash() {
        assertEquals("Van iPhone-otok?", TextFix.cleanTranslation("- Van iPhone-otok?"))
        assertEquals("Szia!", TextFix.cleanTranslation("- Szia!"))
    }

    @Test fun twoAlternatives() = assertEquals("Köszönjük.", TextFix.cleanTranslation("- Köszönjük. - Köszönöm."))

    @Test fun keepsRealDashes() {
        for (t in listOf("Ez egy 2017-16-os modell - azt hiszem, nem tudom.", "Igen - nem.")) {
            assertEquals(t, TextFix.cleanTranslation(t))
        }
    }

    @Test fun hallucinations() {
        assertTrue(TextFix.isHallucination("Sous-titrage Société Radio-Canada"))
        assertTrue(TextFix.isHallucination("Köszönöm a figyelmet!"))
        assertFalse(TextFix.isHallucination("Merci."))
    }

    @Test fun internalCodes() = assertTrue(TextFix.isHallucination("<|startoftranscript|><|startoftranscript|>"))

    @Test fun splitsSentences() =
        assertEquals(listOf("Oui.", "Et toi ?", "Bien"), TextFix.splitSentences("Oui. Et toi ? Bien"))

    @Test fun markup() {
        for (piece in listOf("___", "▁_", "BAR", "▁<", "▁#1", "♪", "&")) assertTrue(piece, TextFix.isMarkup(piece))
        for (piece in listOf("▁bar", "▁Bar", "'", "▁–", "%", "-", "▁(", "ő")) assertFalse(piece, TextFix.isMarkup(piece))
    }
}
