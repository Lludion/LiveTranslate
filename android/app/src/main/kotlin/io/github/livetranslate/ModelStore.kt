package io.github.livetranslate

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class DownloadException(message: String) : Exception(message) {
    class NoSpace(val needed: Long) : DownloadException("no space")
    class Corrupt(file: String) : DownloadException("bad checksum: $file")
    class Server(val code: Int) : DownloadException("HTTP $code")
}

/**
 * The model files on the phone, and their one-time download.
 *
 * This is the only class that uses the network. The list of files and their SHA-256 is part of the
 * APK (assets/models.json), so a tampered or damaged download is never used.
 */
class ModelStore(context: Context) {
    private class ModelFile(val path: String, val asset: String, val bytes: Long, val sha256: String)

    val folder = File(context.filesDir, "models")

    private val files: List<ModelFile> by lazy {
        val json = context.assets.open("models.json").use { it.readBytes().decodeToString() }
        val list = JSONObject(json).getJSONArray("files")
        List(list.length()) { i ->
            list.getJSONObject(i).run {
                ModelFile(getString("path"), getString("asset"), getLong("bytes"), getString("sha256"))
            }
        }
    }

    /** What [model] needs: its own folders, and the files that every model needs. */
    private fun of(model: SpeechModel): List<ModelFile> {
        val others = SpeechModel.entries.flatMap { it.folders } + UNUSED - model.folders.toSet()
        return files.filter { it.path.substringBefore('/') !in others }
    }

    private fun target(f: ModelFile) = File(folder, f.path)
    private fun part(f: ModelFile) = File(folder, f.path + ".part")

    /** A file only gets its final name once its checksum was right. */
    private fun isInstalled(f: ModelFile) = target(f).length() == f.bytes

    fun isInstalled(model: SpeechModel) = of(model).all(::isInstalled)

    fun totalBytes(model: SpeechModel) = of(model).sumOf { it.bytes }

    fun downloadedBytes(model: SpeechModel) =
        of(model).sumOf { if (isInstalled(it)) it.bytes else part(it).length().coerceAtMost(it.bytes) }

    /** Deletes what an unfinished download left behind. */
    fun discardPartial(model: SpeechModel) = of(model).filter { !isInstalled(it) }.forEach { part(it).delete() }

    /**
     * Downloads what is missing, resuming where it stopped. [onProgress] gets the bytes present so
     * far, or null while a finished file is being checked.
     */
    suspend fun download(model: SpeechModel, onProgress: (Long?) -> Unit) = withContext(Dispatchers.IO) {
        val needed = totalBytes(model) - downloadedBytes(model)
        folder.mkdirs()
        if (folder.usableSpace < needed + SPARE_BYTES) throw DownloadException.NoSpace(needed + SPARE_BYTES)

        for (f in of(model)) {
            if (isInstalled(f)) continue
            target(f).parentFile?.mkdirs()
            var failures = 0
            while (part(f).length() != f.bytes) {
                val before = part(f).length()
                try {
                    fetch(f) { onProgress(downloadedBytes(model)) }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (part(f).length() > before) failures = 0
                    if (++failures > 4) throw e
                    delay(2000L * failures)
                }
            }
            onProgress(null)
            if (sha256(part(f)) != f.sha256) {
                part(f).delete()
                throw DownloadException.Corrupt(f.path)
            }
            if (!part(f).renameTo(target(f))) throw IOException("Cannot write ${f.path}")
        }
    }

    private suspend fun fetch(f: ModelFile, onProgress: () -> Unit) {
        val part = part(f)
        if (part.length() > f.bytes) part.delete()
        val connection = URL("${BuildConfig.MODELS_URL}/${f.asset}").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (part.length() > 0) connection.setRequestProperty("Range", "bytes=${part.length()}-")
            val resumed = when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> true
                HttpURLConnection.HTTP_OK -> false
                in 500..599 -> throw IOException("HTTP $code")
                else -> throw DownloadException.Server(code)
            }
            connection.inputStream.use { input ->
                FileOutputStream(part, resumed).use { output ->
                    val buffer = ByteArray(1 shl 17)
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        val now = System.nanoTime()
                        if (now - lastReport > 200_000_000) {
                            lastReport = now
                            onProgress()
                        }
                    }
                }
            }
            if (part.length() < f.bytes) throw IOException("Connection closed early")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Frees the space of files that only an earlier version of the app needed. */
    fun deleteUnused() = UNUSED.forEach { File(folder, it).deleteRecursively() }

    companion object {
        /** Published for version 0.1.8 only. */
        private val UNUSED = setOf("language")
        private const val SPARE_BYTES = 200_000_000L

        /**
         * True when the system denies this app any network access.
         *
         * GrapheneOS tells apps that the INTERNET permission is still granted after the user removes
         * it, so asking for the permission is useless. Creating a socket does fail, though. The
         * socket is never connected: nothing is sent.
         */
        fun isNetworkBlocked(): Boolean = try {
            Os.close(Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, 0))
            false
        } catch (_: ErrnoException) {
            true
        } catch (_: SecurityException) {
            true
        }
    }
}
