package io.github.livetranslate

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.Sentence
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Unwritten
import io.github.livetranslate.core.Utterance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** [audio] is only there for the last sentences, to write them again in the other language. */
data class Message(val id: Long, val utterance: Utterance, val speaker: Int, val audio: FloatArray? = null)

/** Text shown to the user: a string resource with its arguments. */
class UiText(@param:StringRes val id: Int, vararg val args: Any)

sealed interface Screen {
    /** The download of the models: all that is needed to start, or [extra], chosen in the settings. */
    data class Setup(val extra: SpeechModel? = null) : Screen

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

    var screen by mutableStateOf<Screen>(Screen.Setup())
        internal set
    /** The speech model of each language. */
    var models by mutableStateOf(savedModels())
        private set

    var download by mutableStateOf(Download(store.downloadedBytes(models.folders)))
        private set

    /** "fr" or "hu" when only that language is spoken, null to detect it. Back to null at every start. */
    var language by mutableStateOf<String?>(null)
        private set

    /** The last thing heard that gave no text, until the next sentence. */
    var unwritten by mutableStateOf<Unwritten?>(null)
        private set

    /** Changes whenever files were added or deleted: read it to be redrawn. */
    var storeVersion by mutableIntStateOf(0)
        private set

    var networkBlocked by mutableStateOf(ModelStore.isNetworkBlocked())
        private set
    var engineState by mutableStateOf<EngineState>(EngineState.Loading)
        internal set
    var listening by mutableStateOf(false)
        private set
    var settings by mutableStateOf(Tuning.load(prefs))
        private set
    var micMode by mutableStateOf(MicMode.entries.find { it.name == prefs.getString(PREF_MIC, null) } ?: MicMode.SPEECH)
        private set

    val messages = mutableStateListOf<Message>()

    /** True while somebody speaks or a sentence is being written. */
    var busy by mutableStateOf(false)
        internal set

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

    private val diarizer = Diarizer({ error("models not loaded") })
    private val loading = Mutex()

    /** Runs on the engine's worker thread. */
    internal val listener = object : EngineListener {
        override fun onBusy(busy: Boolean) = onMain { this@AppViewModel.busy = busy }

        override fun onSentence(sentence: Sentence) = onMain {
            unwritten = null
            val speaker = sentence.utterance.speaker
            if (speaker !in speakers) speakers += speaker
            messages += Message((messages.lastOrNull()?.id ?: 0) + 1, sentence.utterance, speaker, sentence.audio)
            val old = messages.lastIndex - KEPT_AUDIO
            if (old >= 0) messages[old] = messages[old].copy(audio = null)
            saveConversation()
        }

        override fun onUnwritten(what: Unwritten) = onMain { unwritten = what }

        override fun onRedone(id: Long, utterance: Utterance?) = onMain {
            val i = messages.indexOfFirst { it.id == id }
            when {
                i < 0 -> Unit
                utterance == null -> notice = UiText(R.string.redo_failed)
                else -> {
                    messages[i] = messages[i].copy(utterance = utterance)
                    saveConversation()
                }
            }
        }

        override fun onError(error: Throwable) {
            Log.e(TAG, "Sentence failed", error)
            onMain { notice = UiText(R.string.error_other, error.message ?: error.javaClass.simpleName) }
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
        store.deleteUnused()
        if (store.isInstalled(models.folders)) {
            enterChat()
            // The app was closed during a download, or by the system when the network permission changed.
            SpeechModel.entries.find { it.name == prefs.getString(PREF_WANTED, null) }?.let(::chooseModel)
        }
    }

    // ---------- download and network permission ----------

    private fun savedModels(): SpeechModel.Choice {
        val names = listOf(PREF_FRENCH, PREF_HUNGARIAN).map { prefs.getString(it, null) }
        return SpeechModel.entries.filter { it.name in names }.fold(SpeechModel.DEFAULTS) { choice, m -> choice.with(m) }
    }

    /** The models that the screen [setup] is about, in use once they are there. */
    private fun wanted(setup: Screen.Setup) = setup.extra?.let(models::with) ?: models

    fun totalBytes(setup: Screen.Setup) = store.totalBytes(wanted(setup).folders)

    fun size(groups: Collection<String>) = store.size(groups)

    fun present(groups: Collection<String>) = store.present(groups)

    /** Uses [model] from now on, after downloading it if necessary. */
    fun chooseModel(model: SpeechModel) {
        val choice = models.with(model)
        if (choice == models) return
        if (!store.isInstalled(choice.folders)) {
            download = Download(store.downloadedBytes(choice.folders))
            screen = Screen.Setup(model)
            prefs.edit { putString(PREF_WANTED, model.name) } // starts the download, now or once it is allowed
            refreshNetwork()
            return
        }
        useModels(choice)
        loadEngine()
    }

    private fun useModels(choice: SpeechModel.Choice) {
        models = choice
        prefs.edit {
            putString(PREF_FRENCH, choice.french.name).putString(PREF_HUNGARIAN, choice.hungarian.name).remove(PREF_WANTED)
        }
    }

    /** Frees the space of a model that is not in use. */
    fun deleteModel(model: SpeechModel) {
        if (model.folder in models.folders) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.delete(model.folder) }
            storeVersion++
        }
    }

    /** Back to the settings without the additional model. What is already there of it is kept. */
    fun leaveSetup() {
        pauseDownload()
        storeVersion++
        screen = Screen.Settings
    }

    /**
     * Called whenever the user comes back to the app, maybe from the system settings. A model the user tapped
     * starts downloading as soon as the network may be used.
     */
    fun refreshNetwork() {
        networkBlocked = ModelStore.isNetworkBlocked()
        if (networkBlocked && screen == Screen.LockNetwork) screen = Screen.Chat
        val extra = (screen as? Screen.Setup)?.extra
        if (!networkBlocked && extra != null && extra.name == prefs.getString(PREF_WANTED, null)) startDownload()
    }

    fun startDownload() {
        if (downloadJob?.isActive == true) return
        val setup = screen as? Screen.Setup ?: return
        val choice = wanted(setup)
        setup.extra?.let { prefs.edit { putString(PREF_WANTED, it.name) } }
        download = Download(store.downloadedBytes(choice.folders), running = true)
        downloadJob = viewModelScope.launch {
            val error = try {
                store.download(choice.folders) { done ->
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
            download = Download(store.downloadedBytes(choice.folders), error = error)
            if (error != null && error.id != R.string.error_network) prefs.edit { remove(PREF_WANTED) }
            if (error == null) {
                prefs.edit { remove(PREF_NETWORK_KEPT) }
                useModels(choice)
                storeVersion++
                enterChat()
            }
        }
    }

    fun pauseDownload() {
        downloadJob?.cancel()
        prefs.edit { remove(PREF_WANTED) }
        (screen as? Screen.Setup)?.let { download = Download(store.downloadedBytes(wanted(it).folders)) }
    }

    /** The user keeps the network permission, or the phone cannot remove it. */
    fun keepNetwork() {
        prefs.edit { putBoolean(PREF_NETWORK_KEPT, true) }
        screen = Screen.Chat
    }

    private fun enterChat() {
        networkBlocked = ModelStore.isNetworkBlocked()
        screen = if (networkBlocked || prefs.getBoolean(PREF_NETWORK_KEPT, false)) Screen.Chat else Screen.LockNetwork
        if (prefs.getInt(PREF_LOADING, 0) >= 2) {
            // The system closed the app twice while it was loading these models. A third time would not help.
            prefs.edit { remove(PREF_LOADING) }
            engineState = EngineState.Failed(getApplication<Application>().getString(R.string.error_memory))
            notice = UiText(R.string.error_memory)
        } else {
            loadEngine()
        }
    }

    // ---------- engine ----------

    fun loadEngine() {
        stopListening()
        engineState = EngineState.Loading
        viewModelScope.launch {
            loading.withLock {
                val old = loaded
                val choice = models
                loaded = null
                // Written at once: the system does not warn before it closes an app that takes too much memory.
                prefs.edit(commit = true) { putInt(PREF_LOADING, prefs.getInt(PREF_LOADING, 0) + 1) }
                engineState = try {
                    loaded = withContext(Dispatchers.IO) {
                        old?.close()
                        LoadedEngine(getApplication<Application>().assets, store.folder, choice, diarizer, settings, listener)
                    }
                    // May have changed while loading.
                    loaded?.settings = settings
                    loaded?.language = language
                    EngineState.Ready
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot load the models", e)
                    EngineState.Failed(e.message ?: e.javaClass.simpleName)
                }
                prefs.edit { remove(PREF_LOADING) }
            }
        }
    }

    // ---------- conversation ----------

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startListening() {
        val engine = loaded ?: return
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
        loaded?.flush()
    }

    fun chooseLanguage(value: String?) {
        language = value
        loaded?.language = value
    }

    /** The app took a sentence for the wrong language: writes it again in the other one. */
    fun redo(message: Message) {
        val audio = message.audio ?: return
        val engine = loaded ?: return
        engine.redo(message.id, audio, message.utterance.tgt, message.speaker)
    }

    fun newConversation() {
        unwritten = null
        loaded?.newConversation() ?: diarizer.reset()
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
        loaded?.settings = value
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
        const val PREF_MIC = "microphone"
        const val PREF_NETWORK_KEPT = "network_kept"
        const val PREF_FRENCH = "french_model"
        const val PREF_HUNGARIAN = "hungarian_model"

        /** The model the user asked for, until it is downloaded. */
        const val PREF_WANTED = "wanted_model"

        /** How many times in a row loading the models began without ending. */
        const val PREF_LOADING = "loading"

        /** Sentences whose sound stays in memory: about 25 MB at most. */
        const val KEPT_AUDIO = 30
    }
}
