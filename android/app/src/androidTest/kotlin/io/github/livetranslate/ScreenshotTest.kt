package io.github.livetranslate

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.livetranslate.core.Utterance
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opens every screen with sample data (same conversation as desktop/ui_demo.py) and saves pictures. */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun utterance(src: String, speaker: Int?, text: String, translation: String, uncertain: Boolean = false) =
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

            with(vm.listener) {
                onFinal(utterance("fr", 1, "Bonjour ! Tu as bien dormi ?", "Jó reggelt! Jól aludtál?"))
                onFinal(utterance("hu", 2, "Igen, köszönöm. És te?", "Oui, merci. Et toi ?"))
                onFinal(utterance("fr", 1, "Très bien. On part vers huit heures pour la gare ?", "Nagyon jól. Nyolc körül indulunk a pályaudvarra?"))
                onFinal(utterance("hu", 3, "Szerintem jobb lenne fél nyolckor, mert sok a forgalom.",
                    "Je pense qu'il vaudrait mieux à sept heures et demie, parce qu'il y a beaucoup de circulation."))
                onFinal(utterance("hu", 2, "Rendben.", "D'accord.", uncertain = true))
                onPartial(utterance("fr", null, "Et on prend un taxi ou", "És taxit veszünk vagy"))
            }
            shoot("4-chat")

            scenario.onActivity { vm.openSettings() }
            shoot("5-settings")
        }
    }
}
