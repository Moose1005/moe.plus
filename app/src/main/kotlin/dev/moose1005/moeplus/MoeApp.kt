package dev.moose1005.moeplus

import android.app.Application
import android.content.Context
import dev.moose1005.moeplus.data.Backups
import dev.moose1005.moeplus.data.Blobs
import dev.moose1005.moeplus.data.Store
import dev.moose1005.moeplus.model.Screen
import dev.moose1005.moeplus.model.initialData
import dev.moose1005.moeplus.net.Http
import dev.moose1005.moeplus.service.AndroidDevice
import dev.moose1005.moeplus.service.Changer
import dev.moose1005.moeplus.service.ColorUpdate
import dev.moose1005.moeplus.service.WorkPrepareScheduler
import dev.moose1005.moeplus.source.Cover
import dev.moose1005.moeplus.source.Folders
import dev.moose1005.moeplus.source.NekosBest
import dev.moose1005.moeplus.source.Pandora
import dev.moose1005.moeplus.source.Pixiv
import dev.moose1005.moeplus.source.Sampler
import dev.moose1005.moeplus.source.Unsplash
import dev.moose1005.moeplus.source.Wallhaven
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

class MoeApp : Application() {
    val graph by lazy { Graph(this) }
}

class Graph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val blobs = Blobs(File(context.filesDir, "blobs"))
    val store = Store(
        File(context.filesDir, "state.json"),
        initialData(context.getString(R.string.kind_nekos_best)),
        blobs,
        scope,
    )
    val folders = Folders(context)
    val nekosBest: NekosBest
    val pandora: Pandora
    val pixiv: Pixiv
    val changer: Changer
    val backups = Backups(store, blobs)
    val colorUpdate = MutableStateFlow<ColorUpdate?>(null)

    init {
        val http = Http()
        nekosBest = NekosBest(http)
        pandora = Pandora(
            http,
            installId = { store.update { if (it.installId.isEmpty()) it.copy(installId = UUID.randomUUID().toString()) else it }.installId },
            screenWidth = { context.resources.displayMetrics.widthPixels },
            locale = { context.resources.configuration.locales[0].toString() },
        )
        pixiv = Pixiv(http, store, language = { context.resources.configuration.locales[0].toLanguageTag() })
        val sampler = Sampler(store, blobs, http, Wallhaven(http), pixiv, Unsplash(http), nekosBest, pandora, folders, cover = { cover(context, it) })
        changer = Changer(store, sampler, scope, AndroidDevice(context), WorkPrepareScheduler(context))
    }

    private suspend fun cover(context: Context, screen: Screen): Cover {
        val metrics = context.resources.displayMetrics
        val long = max(metrics.widthPixels, metrics.heightPixels)
        val short = min(metrics.widthPixels, metrics.heightPixels)
        val wide = if (context.resources.configuration.smallestScreenWidthDp >= LARGE_SCREEN_DP) long else short
        val parallax = if (screen == Screen.HOME) store.current().parallax else 0f
        return Cover((wide * (1f + 2f * parallax)).roundToInt(), long)
    }
}

private const val LARGE_SCREEN_DP = 600
