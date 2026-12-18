package com.laud.localtranscript

import android.content.Context
import com.laud.localtranscript.dictation.SharedResource
import org.vosk.Model
import org.vosk.android.StorageService

/**
 * The one speech model of the process, shared by the app screen and the keyboard. The bundled model is
 * large (~128 MB on disk, more once loaded), so it is loaded once, while anyone holds a lease, and closed
 * when the last one lets go. Call from the main thread; callbacks arrive on it.
 */
object ModelHolder {
    private lateinit var appContext: Context

    private val shared = SharedResource<Model>(
        // Unpacks the bundled model from assets to app storage (first launch only), then loads it.
        open = { ready, error ->
            StorageService.unpack(appContext, "model-en-us", "model", { ready(it) }, { error(it) })
        },
        close = { it.close() },
    )

    fun acquire(context: Context, onReady: (Model) -> Unit, onError: (Exception) -> Unit): SharedResource.Lease {
        appContext = context.applicationContext
        return shared.acquire(onReady, onError)
    }
}
