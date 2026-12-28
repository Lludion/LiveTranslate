package io.github.livetranslate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Downloads the real models from the GitHub release, with an interruption. Needs the internet. */
@RunWith(AndroidJUnit4::class)
class DownloadTest {
    private val store = ModelStore(InstrumentationRegistry.getInstrumentation().targetContext)

    @After fun cleanUp() {
        store.folder.deleteRecursively()
    }

    @Test fun downloadResumesAfterAnInterruption() = runBlocking {
        assertFalse("this phone allows network access", ModelStore.isNetworkBlocked())
        withTimeoutOrNull(4000) { store.download(ModelGroup.BASE) {} }
        val kept = store.downloadedBytes(ModelGroup.BASE)
        assertTrue("nothing was kept", kept > 0)
        assertFalse(store.isInstalled(ModelGroup.BASE))

        var first: Long? = null
        store.download(ModelGroup.BASE) { if (first == null) first = it }
        println("RESULT download: $kept bytes kept, continued at $first")
        assertTrue("started again from zero", first == null || first!! >= kept)
        assertTrue(store.isInstalled(ModelGroup.BASE))
        assertEquals(store.totalBytes(ModelGroup.BASE), store.downloadedBytes(ModelGroup.BASE))
    }
}
