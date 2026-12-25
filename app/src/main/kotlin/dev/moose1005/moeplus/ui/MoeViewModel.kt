package dev.moose1005.moeplus.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.moose1005.moeplus.MoeApp
import dev.moose1005.moeplus.R
import dev.moose1005.moeplus.model.AppData
import dev.moose1005.moeplus.model.Appearance
import dev.moose1005.moeplus.model.Frequency
import dev.moose1005.moeplus.model.Image
import dev.moose1005.moeplus.model.MotionPolicy
import dev.moose1005.moeplus.model.Placement
import dev.moose1005.moeplus.model.Recipe
import dev.moose1005.moeplus.model.Screen
import dev.moose1005.moeplus.model.Source
import dev.moose1005.moeplus.model.blobs
import dev.moose1005.moeplus.model.placing
import dev.moose1005.moeplus.model.withActiveFeed
import dev.moose1005.moeplus.model.withAppearance
import dev.moose1005.moeplus.model.withCopy
import dev.moose1005.moeplus.model.withFavorite
import dev.moose1005.moeplus.model.withFavoriteAt
import dev.moose1005.moeplus.model.withFavoriteOrder
import dev.moose1005.moeplus.model.withFeed
import dev.moose1005.moeplus.model.withMotion
import dev.moose1005.moeplus.model.withPixiv
import dev.moose1005.moeplus.model.withSource
import dev.moose1005.moeplus.model.withSourceOrder
import dev.moose1005.moeplus.model.withoutSource
import dev.moose1005.moeplus.service.MoeWallpaperService
import dev.moose1005.moeplus.service.Sharing
import dev.moose1005.moeplus.source.Failure
import dev.moose1005.moeplus.source.Pandora
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class Storage(val shown: Long, val favorites: Long, val ready: Long)

sealed interface Message {
    data class Note(@StringRes val text: Int) : Message

    data class ChangeFailed(val screen: Screen, val failure: Failure) : Message
}

class MoeViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = (application as MoeApp).graph
    private val sharing = Sharing(application, graph.blobs)
    private val activeState = MutableStateFlow(MoeWallpaperService.isActive(application))

    val data: StateFlow<AppData?> = graph.store.data
    val status = graph.changer.status
    val active: StateFlow<Boolean> = activeState
    val messages = Channel<Message>(Channel.BUFFERED)
    private val unfavorited = HashMap<String, Image>()

    init {
        viewModelScope.launch {
            graph.changer.missed.collect { messages.send(Message.ChangeFailed(it.screen, it.failure)) }
        }
    }

    val storage: StateFlow<Storage?> = data.filterNotNull()
        .map { data ->
            val favorites = data.favorites.mapTo(HashSet(), Image::blob)
            val shown = (data.shown.values.map { it.image.blob } + data.history.map(Image::blob)).toSet() - favorites
            val saved = data.states.values.flatMap { state -> state.saved.map { it.image.blob } }
            val ready = (saved + data.prepared.values.flatten().map(Image::blob)).toSet() - shown - favorites
            Storage(graph.blobs.size(shown), graph.blobs.size(favorites), graph.blobs.size(ready))
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun refreshActive() {
        activeState.value = MoeWallpaperService.isActive(getApplication())
    }

    fun file(image: Image): File = graph.blobs.file(image.motion?.poster ?: image.blob)

    fun media(image: Image): File = graph.blobs.file(image.blob)

    fun images(ids: List<String>, data: AppData): List<Image> {
        val known = (data.favorites + data.shown.values.map { it.image } + data.history).associateBy(Image::id) + unfavorited
        return ids.mapNotNull(known::get)
    }

    fun changeNow(screen: Screen) {
        graph.changer.changeNow(screen)
    }

    fun chooseSource(screen: Screen, sourceId: String) = write {
        graph.store.update { it.withActiveFeed(screen) { feed -> feed.copy(sourceId = sourceId) } }
        graph.changer.start()
    }

    fun saveSource(source: Source) = edit { it.withSource(source) }

    fun place(sourceId: String, placement: Placement) = write {
        graph.store.update { it.placing(sourceId, placement) }
        graph.changer.start()
    }

    fun copySource(id: String) = edit { it.withCopy(id, UUID.randomUUID().toString()) }

    fun deleteSource(id: String) = edit { it.withoutSource(id) }

    fun orderSources(ids: List<String>) = edit { it.withSourceOrder(ids) }

    fun setFrequency(screen: Screen, frequency: Frequency) =
        edit { it.withActiveFeed(screen) { feed -> feed.copy(frequency = frequency) } }

    fun setAppearance(screen: Screen, appearance: Appearance) = edit { it.withAppearance(screen, appearance) }

    fun setMotion(screen: Screen, policy: MotionPolicy) = edit { it.withMotion(screen, policy) }

    fun setParallax(parallax: Float) = edit { it.copy(parallax = parallax.coerceIn(AppData.PARALLAX)) }

    fun setLockSeparate(separate: Boolean) = edit { it.withFeed(Screen.LOCK, if (separate) it.lock ?: it.home else null) }

    fun setUnmeteredOnly(enabled: Boolean) = edit { it.copy(unmeteredOnly = enabled) }

    fun setWallhavenKey(key: String) = edit { it.copy(wallhavenKey = key.trim()) }

    fun pixivLoginUrl(verifier: String): String = graph.pixiv.loginUrl(verifier)

    suspend fun signInToPixiv(code: String, verifier: String): Boolean {
        val account = load { graph.pixiv.signIn(code, verifier) }
        if (account == null) {
            messages.send(Message.Note(R.string.message_sign_in_failed))
            return false
        }
        return try {
            graph.store.update { it.withPixiv(account) }
            graph.changer.start()
            messages.send(Message.Note(R.string.message_signed_in))
            true
        } catch (e: IOException) {
            messages.send(Message.Note(R.string.message_save_failed))
            false
        }
    }

    fun signOutOfPixiv() = write {
        graph.store.update { it.withPixiv(null) }
        CookieManager.getInstance().removeAllCookies(null)
    }

    fun setFavorite(image: Image, favorite: Boolean, index: Int = 0) {
        if (!favorite) unfavorited[image.id] = image
        edit { if (favorite) it.withFavoriteAt(image, index) else it.withFavorite(image, false) }
    }

    fun orderFavorites(ids: List<String>) = edit { it.withFavoriteOrder(ids) }

    fun clearHistory() = edit { it.copy(history = emptyList()) }

    fun show(screen: Screen, image: Image) = write {
        graph.changer.show(screen, image)
        messages.send(Message.Note(R.string.message_wallpaper_set))
    }

    fun notify(@StringRes text: Int) {
        messages.trySend(Message.Note(text))
    }

    fun shareIntent(image: Image): Intent = sharing.shareIntent(image)

    fun saveToGallery(image: Image) {
        viewModelScope.launch {
            val text = try {
                if (sharing.saveToGallery(image)) R.string.gallery_save_success else R.string.gallery_save_already_saved
            } catch (e: IOException) {
                R.string.gallery_save_failure
            }
            messages.send(Message.Note(text))
        }
    }

    fun export(target: Uri) = report(R.string.message_export_done, R.string.message_export_failed) {
        val output = getApplication<Application>().contentResolver.openOutputStream(target, "wt") ?: throw IOException("The file cannot be written")
        graph.backups.export(output)
    }

    fun import(source: Uri) = report(R.string.message_import_done, R.string.message_import_failed) {
        val input = getApplication<Application>().contentResolver.openInputStream(source) ?: throw IOException("The file cannot be read")
        graph.backups.import(input)
        graph.changer.start()
    }

    fun folder(tree: Uri, recipe: Recipe.Folder): Recipe.Folder {
        graph.folders.keep(tree)
        return recipe.copy(treeUri = tree.toString(), label = graph.folders.label(tree))
    }

    suspend fun channels(): List<Pandora.Listing>? = load { graph.pandora.channels() }

    suspend fun categories(): List<String>? = load { graph.nekosBest.categories() }

    private fun edit(transform: (AppData) -> AppData) = write { graph.store.update(transform = transform) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: IOException) {
                messages.send(Message.Note(R.string.message_save_failed))
            }
        }
    }

    private fun report(@StringRes done: Int, @StringRes failed: Int, block: suspend () -> Unit) {
        viewModelScope.launch {
            val message = try {
                block()
                done
            } catch (e: IOException) {
                failed
            } catch (e: SecurityException) {
                failed
            }
            messages.send(Message.Note(message))
        }
    }

    private suspend fun <T> load(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
