package io.github.rtsblood.disbox

import android.app.Application
import io.github.rtsblood.disbox.extension.BridgeBlobStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class DisboxApplication : Application() {
    /** Work that must finish even when a page or Activity goes away (deleting partial files). */
    val cleanupScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val blobStore: BridgeBlobStore by lazy { BridgeBlobStore(File(cacheDir, "extension-bridge")) }

    /** Shared connection pool for the extension's Discord fetches. Redirects are followed manually. */
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        val startedAt = System.currentTimeMillis()
        cleanupScope.launch { blobStore.deleteUntrackedFiles(olderThan = startedAt) }
    }
}
