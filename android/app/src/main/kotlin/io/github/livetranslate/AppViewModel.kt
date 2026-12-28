package io.github.livetranslate

import android.Manifest
import android.app.Application
import android.content.Context
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.Utterance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.concurrent.thread

data class Message(val id: Long, val utterance: Utterance, val speaker: Int)

/** Text shown to the user: a string resource with its arguments. */
class UiText(@param:StringRes val id: Int, vararg val args: Any)

sealed interface Screen {
    /** Offers to download [group]. */
    data class Setup(val group: ModelGroup) : Screen

    /** Asks the user to take the network permission away. */
    data object LockNetwork : Screen
    data object Chat : Screen
}

sealed interface EngineState {
    data object Loading : EngineState
    data object Ready : EngineState
    data class Failed(val reason: String) : EngineState
}

class Download(val doneBytes: Long, val running: Boolean = false, val checking: Boolean = false, val error: UiText? = null)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val store = ModelStore(app)

    var screen by mutableStateOf<Screen>(Screen.Setup(ModelGroup.BASE))
        internal set
    var download by mutableStateOf(Download(0))
        private set
    var networkBlocked by mutableStateOf(ModelStore.isNetworkBlocked())
        private set
    var engineState by mutableStateOf<EngineState>(EngineState.Loading)
        internal set
    var listening by mutableStateOf(false)
        private set
    var speechModel by mutableStateOf(
        prefs.getString(PREF_MODEL, null)?.let { name -> SpeechModel.entries.find { it.name == name } } ?: SpeechModel.PARAKEET,
    )
        private set
    var threshold by mutableDoubleStateOf(prefs.getFloat(PREF_THRESHOLD, Diarizer.DEFAULT_THRESHOLD.toFloat()).toDouble())
        private set

    val messages = mutableStateListOf<Message>()
    var live by mutableStateOf<Utterance?>(null)
        private set

    /** Names given by the user; the others are shown as "Speaker 1", "Speaker 2"… */
    val names = mutableStateMapOf<Int, String>()

    /** Speakers in order of appearance. */
    val speakers = mutableStateListOf<Int>()

    var notice by mutableStateOf<UiText?>(null)

    private var downloadJob: Job? = null
    private var microphone: Microphone? = null
    private var loaded: LoadedEngine? = null
    private val loading = Mutex()

    /** Runs on the engine's worker thread. */
    internal val listener = object : EngineListener {
        override fun onPartial(utterance: Utterance) = onMain { live = utterance }

        override fun onFinal(utterance: Utterance?) = onMain {
            live = null
            val speaker = utterance?.speaker ?: return@onMain
            if (speaker !in speakers) speakers += speaker
            messages += Message((messages.lastOrNull()?.id ?: 0) + 1, utterance, speaker)
        }

        override fun onError(error: Throwable) {
            Log.e(TAG, "Sentence failed", error)
            onMain {
                live = null
                notice = UiText(R.string.error_other, error.message ?: error.javaClass.simpleName)
            }
        }

        private fun onMain(action: () -> Unit) {
            viewModelScope.launch { action() }
        }
    }

    // Loading starts here: everything above must be initialised first.
    init {
        if (store.isInstalled(ModelGroup.BASE)) {
            if (!store.isInstalled(speechModel.group)) speechModel = SpeechModel.PARAKEET
            enterChat()
        } else {
            openSetup(ModelGroup.BASE)
        }
    }

    // ---------- download and network permission ----------

    fun totalBytes(group: ModelGroup) = store.totalBytes(group)

    fun isInstalled(model: SpeechModel) = store.isInstalled(model.group)

    private fun openSetup(group: ModelGroup) {
        download = Download(store.downloadedBytes(group))
        screen = Screen.Setup(group)
    }

    /** Called whenever the user comes back to the app, maybe from the system settings. */
    fun refreshNetwork() {
        networkBlocked = ModelStore.isNetworkBlocked()
        if (networkBlocked && screen == Screen.LockNetwork) screen = Screen.Chat
    }

    fun startDownload(group: ModelGroup) {
        if (downloadJob?.isActive == true) return
        download = Download(store.downloadedBytes(group), running = true)
        downloadJob = viewModelScope.launch {
            val error = try {
                store.download(group) { done ->
                    viewModelScope.launch {
                        if (download.running) {
                            download = Download(done ?: download.doneBytes, running = true, checking = done == null)
                        }
                    }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadException.NoSpace) {
                UiText(R.string.error_space, formatBytes(getApplication(), e.needed))
            } catch (_: DownloadException.Corrupt) {
                UiText(R.string.error_corrupt)
            } catch (e: DownloadException.Server) {
                UiText(R.string.error_server, e.code)
            } catch (e: IOException) {
                Log.w(TAG, "Download failed", e)
                UiText(R.string.error_network)
            }
            networkBlocked = ModelStore.isNetworkBlocked()
            download = Download(store.downloadedBytes(group), error = error)
            if (error == null) {
                prefs.edit { remove(PREF_NETWORK_KEPT) }
                if (group == ModelGroup.WHISPER) saveModel(SpeechModel.WHISPER)
                enterChat()
            }
        }
    }

    fun pauseDownload(group: ModelGroup) {
        downloadJob?.cancel()
        download = Download(store.downloadedBytes(group))
    }

    /** Leaves the optional Whisper download. */
    fun leaveSetup() {
        pauseDownload(ModelGroup.WHISPER)
        showChat()
    }

    /** The user keeps the network permission, or the phone cannot remove it. */
    fun keepNetwork() {
        prefs.edit { putBoolean(PREF_NETWORK_KEPT, true) }
        screen = Screen.Chat
    }

    private fun showChat() {
        networkBlocked = ModelStore.isNetworkBlocked()
        screen = if (networkBlocked || prefs.getBoolean(PREF_NETWORK_KEPT, false)) Screen.Chat else Screen.LockNetwork
    }

    private fun enterChat() {
        showChat()
        loadEngine()
    }

    // ---------- engine ----------

    fun loadEngine() {
        stopListening()
        engineState = EngineState.Loading
        val model = speechModel
        viewModelScope.launch {
            loading.withLock {
                if (model != speechModel) return@launch // changed again meanwhile
                val old = loaded
                loaded = null
                engineState = try {
                    loaded = withContext(Dispatchers.IO) {
                        old?.close()
                        LoadedEngine(store.folder, model, threshold, listener)
                    }
                    clearConversation()
                    EngineState.Ready
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot load the models", e)
                    EngineState.Failed(e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    fun chooseModel(model: SpeechModel) {
        if (model == speechModel) return
        if (!store.isInstalled(model.group)) {
            stopListening()
            openSetup(model.group)
            return
        }
        saveModel(model)
        loadEngine()
    }

    private fun saveModel(model: SpeechModel) {
        speechModel = model
        prefs.edit { putString(PREF_MODEL, model.name) }
    }

    // ---------- conversation ----------

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startListening() {
        val engine = loaded?.engine ?: return
        if (listening) return
        microphone = Microphone.open(
            onChunk = engine::feed,
            onLost = {
                viewModelScope.launch {
                    stopListening()
                    notice = UiText(R.string.mic_error)
                }
            },
        )
        listening = microphone != null
        if (!listening) notice = UiText(R.string.mic_error)
    }

    fun stopListening() {
        val mic = microphone ?: return
        microphone = null
        listening = false
        mic.stop()
        loaded?.engine?.flush()
    }

    fun newConversation() {
        loaded?.engine?.newConversation()
        clearConversation()
    }

    private fun clearConversation() {
        messages.clear()
        speakers.clear()
        names.clear()
        live = null
    }

    fun rename(speaker: Int, name: String) {
        if (name.isBlank()) names.remove(speaker) else names[speaker] = name.trim()
    }

    fun merge(src: Int, dst: Int) {
        loaded?.engine?.diarizer?.merge(src, dst)
        for (i in messages.indices) if (messages[i].speaker == src) messages[i] = messages[i].copy(speaker = dst)
        speakers.remove(src)
        names.remove(src)
    }

    fun changeThreshold(value: Double) {
        threshold = value
        loaded?.engine?.diarizer?.threshold = value
        prefs.edit { putFloat(PREF_THRESHOLD, value.toFloat()) }
    }

    override fun onCleared() {
        stopListening()
        // Finishing the current sentence can take a moment: not on the main thread.
        loaded?.let { thread { it.close() } }
    }

    private companion object {
        const val TAG = "LiveTranslate"
        const val PREF_MODEL = "speech_model"
        const val PREF_THRESHOLD = "threshold"
        const val PREF_NETWORK_KEPT = "network_kept"
    }
}
