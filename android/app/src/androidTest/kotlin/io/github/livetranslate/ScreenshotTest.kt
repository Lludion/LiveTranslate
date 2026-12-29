package io.github.livetranslate

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Sentence
import io.github.livetranslate.core.Utterance
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opens every screen with sample data (same conversation as desktop/ui_demo.py) and saves pictures. */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun utterance(src: String, speaker: Int, text: String, translation: String, uncertain: Boolean = false) =
        Utterance(src, if (src == "fr") "hu" else "fr", text, translation, speaker, uncertain, 0.8)

    private fun shoot(name: String) {
        Thread.sleep(1500)
        val folder = instrumentation.targetContext.getExternalFilesDir("screenshots")!!
        File(folder, "$name.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun screens() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: AppViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
            shoot("1-setup")

            scenario.onActivity { vm.screen = Screen.LockNetwork }
            shoot("2-lock-network")

            scenario.onActivity {
                vm.screen = Screen.Chat
                vm.engineState = EngineState.Ready
            }
            shoot("3-empty")

            fun say(u: Utterance) = vm.listener.onSentence(Sentence(u, FloatArray(SAMPLE_RATE)))
            with(vm.listener) {
                say(utterance("fr", 1, "Bonjour ! Tu as bien dormi ?", "Jó reggelt! Jól aludtál?"))
                say(utterance("hu", 2, "Igen, köszönöm. És te?", "Oui, merci. Et toi ?"))
                say(utterance("fr", 1, "Très bien. On part vers huit heures pour la gare ?", "Nagyon jól. Nyolc körül indulunk a pályaudvarra?"))
                say(utterance("hu", 3, "Szerintem jobb lenne fél nyolckor, mert sok a forgalom.",
                    "Je pense qu'il vaudrait mieux à sept heures et demie, parce qu'il y a beaucoup de circulation."))
                say(utterance("hu", 2, "Rendben.", "D'accord.", uncertain = true))
                onBusy(true)
            }
            shoot("4-chat")

            scenario.onActivity { vm.openSettings() }
            shoot("5-settings")
        }
    }
}
