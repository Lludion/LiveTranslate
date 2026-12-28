package io.github.livetranslate

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Utterance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

data class Message(val id: Long, val utterance: Utterance, val speaker: Int)

/** Text shown to the user: a string resource with its arguments. */
class UiText(@param:StringRes val id: Int, vararg val args: Any)

sealed interface Screen {
    /** Offers to download what [model] needs. */
    data class Setup(val model: SpeechModel) : Screen

    /** Asks the user to take the network permission away. */
    data object LockNetwork : Screen
    data object Chat : Screen
    data object Settings : Screen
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

    var screen by mutableStateOf<Screen>(Screen.Setup(SpeechModel.DEFAULT))
        internal set
    var download by mutableStateOf(Download(0))
        private set

    /** The additional model whose download was started but is not complete, if any. */
    var unfinished by mutableStateOf(savedModel(PREF_UNFINISHED)?.takeUnless(store::isInstalled))
        private set

    var networkBlocked by mutableStateOf(ModelStore.isNetworkBlocked())
        private set
    var engineState by mutableStateOf<EngineState>(EngineState.Loading)
        internal set
    var listening by mutableStateOf(false)
        private set
    var speechModel by mutableStateOf(savedModel(PREF_MODEL) ?: SpeechModel.DEFAULT)
        private set
    var settings by mutableStateOf(Tuning.load(prefs))
        private set
    var micMode by mutableStateOf(MicMode.entries.find { it.name == prefs.getString(PREF_MIC, null) } ?: MicMode.SPEECH)
        private set

    val messages = mutableStateListOf<Message>()
    var live by mutableStateOf<Utterance?>(null)
        private set

    /** Names given by the user; the others are shown as "Speaker 1", "Speaker 2"… */
    val names = mutableStateMapOf<Int, String>()

    /** Speakers in order of appearance. */
    val speakers = mutableStateListOf<Int>()

    var notice by mutableStateOf<UiText?>(null)

    private val conversations = ConversationStore(File(app.filesDir, "conversation.json"))
    // One write at a time, in order; not tied to the screen, so that the last write is never cut off.
    private val saver = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private var downloadJob: Job? = null
    private var microphone: Microphone? = null
    private var loaded: LoadedEngine? = null

    /** Kept when the speech model changes, so that people keep their names and colours. */
    private val diarizer = Diarizer({ error("models not loaded") })
    private val loading = Mutex()

    /** Runs on the engine's worker thread. */
    internal val listener = object : EngineListener {
        override fun onPartial(utterance: Utterance) = onMain { live = utterance }

        override fun onFinal(utterance: Utterance?) = onMain {
            live = null
            val speaker = utterance?.speaker ?: return@onMain
            if (speaker !in speakers) speakers += speaker
            messages += Message((messages.lastOrNull()?.id ?: 0) + 1, utterance, speaker)
            saveConversation()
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
        conversations.load()?.let {
            messages += it.messages
            speakers += it.speakers
            names += it.names
            diarizer.restore(it.voices)
        }
        val usable = speechModel.takeIf(store::isInstalled) ?: SpeechModel.entries.find(store::isInstalled)
        if (usable == null) {
            openSetup(speechModel)
        } else {
            speechModel = usable
            enterChat()
            val offer = unfinished // the app was closed during a download: offer to go on with it
                ?: SpeechModel.DEFAULT.takeIf { !store.isInstalled(it) && !prefs.getBoolean(PREF_OFFERED, false) }
            offer?.let(::openSetup)
        }
    }

    private fun savedModel(key: String) = SpeechModel.entries.find { it.name == prefs.getString(key, null) }

    // ---------- download and network permission ----------

    fun totalBytes(model: SpeechModel) = store.totalBytes(model)

    fun missingBytes(model: SpeechModel) = store.totalBytes(model) - store.downloadedBytes(model)

    fun isInstalled(model: SpeechModel) = store.isInstalled(model)

    /** False on the very first start, when there is nothing to go back to. */
    val canTalk get() = SpeechModel.entries.any(store::isInstalled)

    private fun saveUnfinished(model: SpeechModel?) {
        unfinished = model
        prefs.edit { putString(PREF_UNFINISHED, model?.name) }
    }

    fun openSetup(model: SpeechModel) {
        if (!download.running) download = Download(store.downloadedBytes(model))
        screen = Screen.Setup(model)
    }

    /** Called whenever the user comes back to the app, maybe from the system settings. */
    fun refreshNetwork() {
        networkBlocked = ModelStore.isNetworkBlocked()
        if (networkBlocked && screen == Screen.LockNetwork) screen = Screen.Chat
    }

    fun startDownload(model: SpeechModel) {
        if (downloadJob?.isActive == true) return
        download = Download(store.downloadedBytes(model), running = true)
        saveUnfinished(model)
        downloadJob = viewModelScope.launch {
            val error = try {
                store.download(model) { done ->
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
            download = Download(store.downloadedBytes(model), error = error)
            if (error == null) {
                prefs.edit { remove(PREF_NETWORK_KEPT) }
                saveUnfinished(null)
                if (screen is Screen.Setup) {
                    saveModel(model)
                    enterChat()
                } else { // the user went back to talking: do not interrupt
                    notice = UiText(R.string.download_done)
                }
            }
        }
    }

    fun pauseDownload(model: SpeechModel) {
        downloadJob?.cancel()
        download = Download(store.downloadedBytes(model))
    }

    /** Back to the conversation. A running download goes on, and the chat shows its progress. */
    fun leaveSetup() {
        prefs.edit { putBoolean(PREF_OFFERED, true) }
        showChat()
    }

    /** Gives up on an optional download. */
    fun cancelDownload(model: SpeechModel) {
        val job = downloadJob
        viewModelScope.launch {
            job?.cancelAndJoin()
            withContext(Dispatchers.IO) { store.discardPartial(model) }
            download = Download(0)
            saveUnfinished(null)
            showChat()
        }
    }

    /** The user keeps the network permission, or the phone cannot remove it. */
    fun keepNetwork() {
        prefs.edit { putBoolean(PREF_NETWORK_KEPT, true) }
        screen = Screen.Chat
    }

    private fun showChat() {
        networkBlocked = ModelStore.isNetworkBlocked()
        // Never ask to give up network access while a download still needs it.
        screen = if (networkBlocked || unfinished != null || prefs.getBoolean(PREF_NETWORK_KEPT, false)) Screen.Chat else Screen.LockNetwork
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
                        LoadedEngine(store.folder, model, diarizer, settings, listener)
                    }
                    loaded?.engine?.settings = settings // may have changed while loading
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
        if (store.isInstalled(model)) {
            saveModel(model)
            loadEngine()
        } else {
            stopListening()
            openSetup(model)
        }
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
            micMode,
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
        loaded?.engine?.newConversation() ?: diarizer.reset()
        clearConversation()
        saveConversation()
    }

    /** After every change, so that nothing is lost however the app ends. */
    private fun saveConversation() {
        val now = Conversation(messages.toList(), names.toMap(), speakers.toList(), diarizer.snapshot())
        saver.launch { conversations.save(now) }
    }

    private fun clearConversation() {
        messages.clear()
        speakers.clear()
        names.clear()
        live = null
    }

    fun rename(speaker: Int, name: String) {
        if (name.isBlank()) names.remove(speaker) else names[speaker] = name.trim()
        saveConversation()
    }

    fun merge(src: Int, dst: Int) {
        diarizer.merge(src, dst)
        for (i in messages.indices) if (messages[i].speaker == src) messages[i] = messages[i].copy(speaker = dst)
        speakers.remove(src)
        names.remove(src)
        saveConversation()
    }

    // ---------- settings ----------

    fun openSettings() {
        screen = Screen.Settings
    }

    fun closeSettings() {
        screen = Screen.Chat
    }

    fun changeSettings(value: Settings) {
        settings = value
        loaded?.engine?.settings = value
        Tuning.save(prefs, value)
    }

    @SuppressLint("MissingPermission") // only restarts a microphone that was already allowed
    fun chooseMicMode(mode: MicMode) {
        if (mode == micMode) return
        micMode = mode
        prefs.edit { putString(PREF_MIC, mode.name) }
        if (listening) {
            stopListening()
            startListening()
        }
    }

    override fun onCleared() {
        stopListening()
        // Finishing the current sentence can take a moment: not on the main thread.
        loaded?.let { thread { it.close() } }
    }

    private companion object {
        const val TAG = "LiveTranslate"
        const val PREF_MODEL = "speech_model"
        const val PREF_MIC = "microphone"
        const val PREF_OFFERED = "default_model_offered"
        const val PREF_UNFINISHED = "unfinished_download"
        const val PREF_NETWORK_KEPT = "network_kept"
    }
}
