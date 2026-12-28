package io.github.livetranslate.core

import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageIdTest {
    private val french = listOf(
        "Bonjour ! Tu as bien dormi ?", "Très bien. On part vers huit heures pour la gare ?",
        "Je ne comprends pas.", "Merci beaucoup.", "Et on prend un taxi ou", "D'accord.", "Où sont les toilettes ?",
        "Il fait froid ce matin.", "Combien ça coûte ?", "Pierre habite à Lyon depuis longtemps.",
    )
    private val hungarian = listOf(
        "Igen, köszönöm. És te?", "Szerintem jobb lenne fél nyolckor, mert sok a forgalom.", "Rendben.",
        "Nem értem.", "Mennyibe kerül?", "Hol van a mosdó?", "Jó reggelt! Jól aludtál?",
        "Holnap reggel indulunk Budapestre.", "Kérek egy kávét.", "Anna Szegeden lakik.",
    )

    @Test fun sureOnEverydaySentences() {
        for (t in french) assertTrue("$t ${LanguageId.hungarian(t)}", LanguageId.hungarian(t) < 0.2)
        for (t in hungarian) assertTrue("$t ${LanguageId.hungarian(t)}", LanguageId.hungarian(t) > 0.8)
    }

    /** Real slips of Parakeet on short French and Hungarian phrases. */
    @Test fun noticesOtherLanguages() {
        for (t in listOf("But all they will need is", "Really I just like", "On the grade shop.", "Yeah, what's the final?",
            "Det här är så rätt.", "А шпактру машик опікав.", "It's uh the huh", "Did I visit the fit?", "So you have a fair fee.",
            "Und am Brachtmann abschlagen.")) assertTrue(t, LanguageId.isForeign(t))
        for (t in french + hungarian) assertTrue(t, !LanguageId.isForeign(t))
    }

    @Test fun unsureWhenThereIsNothingToGoOn() {
        for (t in listOf("", "12", "a", "OK")) assertTrue(t, LanguageId.hungarian(t) in 0.2..0.8)
    }
}
