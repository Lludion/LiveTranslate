package io.github.livetranslate.core

import kotlin.math.exp

/**
 * French or Hungarian, from the recognised text.
 *
 * The desktop app asks Whisper for language probabilities. Parakeet detects the language itself but
 * does not report it, so it is read back from the words. The two languages share almost no function
 * words or letter patterns, which makes this reliable from about three words on.
 */
object LanguageId {
    private val FR_WORDS = words(
        """le la les l un une des du de d et est en que qu qui ne n pas je j tu il elle on nous vous ils
        elles ce c ça cet cette ces se s sa son ses mon ma mes ton ta tes notre votre leur leurs au aux avec
        pour dans sur sous par plus mais ou où donc car si oui non bien très tout tous toute toutes comme
        quand quoi quel quelle comment pourquoi combien aussi alors après avant chez sans être avoir ai as a
        avons avez ont suis es sommes êtes sont était fait faire va vais vas allez aller peut peux veux veut
        dit merci bonjour bonsoir salut accord voilà ici là y rien jamais toujours encore déjà peu beaucoup
        même autre deux trois quatre cinq six sept huit neuf dix m t me te lui moi toi eux
        demain hier matin soir midi jour heure heures lundi mardi mercredi jeudi vendredi samedi dimanche
        pardon désolé excusez monsieur madame""",
    )
    private val HU_WORDS = words(
        """a az és hogy nem is egy ez de van volt meg csak már még ha mi te ő én mit mert vagy majd ki itt
        ott most igen jó jól kell lehet minden nagyon azt ezt ami aki akkor úgy így mint sem se lesz lenne
        volna vagyok vagyunk vannak nincs nincsenek hát talán szerintem köszönöm köszi szia sziasztok
        rendben persze hol mikor miért hogyan hány mennyi melyik milyen kettő két három négy öt hat hét
        nyolc kilenc tíz nekem neked neki nekünk velem veled vele engem téged őt minket titeket ők ti
        el fel le be össze vissza után előtt alatt között szeretnék szeretném tudom tudod tudja kérem
        ma holnap tegnap reggel este délben nap óra órakor hétfő kedd szerda csütörtök péntek szombat vasárnap
        bocsánat elnézést uram legyen olyan ilyen sok kicsit több aztán pedig viszont ezek azok jön megy megyek megyünk""",
    )

    /** Frequent words of the languages Parakeet slips into, when they do not exist in French or Hungarian. */
    private val OTHER_WORDS = words(
        """the and you that it's is this was are not have with for they what your all my we be at so but can do
        there from know like just yeah okay don't i'm he she will would about out up get if when of or by an
        her his him our their been did has had were who how which then them some could want really going
        und ich das ist der nicht wir mit auf für ein eine sie auch aber wenn war sind haben oder wie noch
        och att det jag på som är för av till den har inte med om så här var kan man men
        het een ik van niet dat zijn voor maar ook dit wat heb naar que los las por como para pero
        che per con sono della una il di non più anche questo""",
    ) - FR_WORDS - HU_WORDS
    private val OTHER_LETTERS = Regex("[^\\p{IsLatin}\\P{L}]|[ßåøæñãõłęąćśżźčšžřěđțșăìò]")

    /**
     * True when the text is mostly neither French nor Hungarian: Parakeet cannot be limited to two
     * languages, and slips into others on short phrases.
     */
    fun isForeign(text: String): Boolean {
        if (OTHER_LETTERS.containsMatchIn(text.lowercase())) return true
        val all = Regex("[\\p{L}'’]+").findAll(text.lowercase()).map { it.value.replace('’', '\'') }.toList()
        val other = all.count { it in OTHER_WORDS }
        val ours = all.count { it in FR_WORDS || it in HU_WORDS }
        return other > 0 && other >= ours
    }

    private fun words(s: String) = s.trim().split(Regex("\\s+")).toSet()
    private val TOKEN = Regex("\\p{L}+")

    /** Letter evidence for Hungarian (positive) or French (negative), roughly log-odds per hit. */
    private val HINTS = listOf(
        Regex("[őű]") to 4.0,
        Regex("[áíóúöü]") to 1.6,
        Regex("[çèêœàùîôûâëï]") to -3.0,
        Regex("sz|gy|ny|zs|cs|tt|kk|ll[aáeé]|[bcdfghjlmnpqrstvxz]k|k") to 0.8,
        Regex("(?:ban|ben|nak|nek|val|vel|ból|ből|hoz|hez|höz|ért|tam|tem|tek|tok|unk|ünk|ság|ség|ra|re|nap)$") to 0.8,
        Regex("ou|eau|au|qu|eu|oi|ai|ph|x") to -1.0,
        Regex("(?:tion|ment|ent|ez|er|ais|ait|eux|que|ie|es|e)$") to -0.5,
    )

    /** Probability that [text] is Hungarian (0 = French, 1 = Hungarian, 0.5 = no idea). */
    fun hungarian(text: String): Double {
        var score = 0.0
        for (m in TOKEN.findAll(text.lowercase())) {
            val w = m.value
            val fr = w in FR_WORDS
            val hu = w in HU_WORDS
            score += when {
                hu && !fr -> 2.0
                fr && !hu -> -2.0
                hu -> 0.0 // "a", "de", "le"… exist in both
                else -> HINTS.sumOf { (r, v) -> if (r.containsMatchIn(w)) v else 0.0 }.coerceIn(-4.0, 4.0)
            }
        }
        return 1 / (1 + exp(-score))
    }

    fun probabilities(text: String): Map<String, Double> = hungarian(text).let { mapOf("fr" to 1 - it, "hu" to it) }
}
