package com.kanariv.app.auto

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.kanariv.app.KanarivBridge
import com.kanariv.app.data.KanarivStateBus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * AndroidX Media3 [MediaLibraryService] exposing Kanariv's local library, playlists,
 * favorites, and offline FTS5 search to **Android Auto** and Android 14+ Media Controls
 * while routing all playback directly to Kanariv's C++23 engine via [KanarivBridge].
 */
@OptIn(UnstableApi::class)
class KanarivMediaLibraryService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private val json = Json { ignoreUnknownKeys = true }

    private inner class KanarivBridgePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State {
            val snap = KanarivStateBus.state.value
            val commands = Player.Commands.Builder()
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                )
                .build()
            val item = MediaItem.Builder()
                .setMediaId(snap.trackId.toString())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(snap.title.ifBlank { "Kanariv" })
                        .setArtist(snap.artist)
                        .setAlbumTitle(snap.album)
                        .build(),
                )
                .build()
            return State.Builder()
                .setAvailableCommands(commands)
                .setPlayWhenReady(snap.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(if (snap.trackId != 0L) Player.STATE_READY else Player.STATE_IDLE)
                .setPlaylist(listOf(MediaItemData.Builder(snap.trackId).setMediaItem(item).build()))
                .setContentPositionMs((snap.positionSec * 1000.0).toLong().coerceAtLeast(0L))
                .build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (KanarivBridge.isDaemonRunning()) {
                val cmd = if (playWhenReady) """{"type":"Play"}""" else """{"type":"Pause"}"""
                runCatching { KanarivBridge.dispatchJson(cmd) }
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int,
        ): ListenableFuture<*> {
            if (KanarivBridge.isDaemonRunning()) {
                val cmd = when (seekCommand) {
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> """{"type":"Next"}"""
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> """{"type":"Prev"}"""
                    else -> """{"type":"Seek","seconds":${positionMs.coerceAtLeast(0L) / 1000.0}}"""
                }
                runCatching { KanarivBridge.dispatchJson(cmd) }
            }
            return Futures.immediateVoidFuture()
        }
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = browsableItem(ROOT_ID, "Kanariv Library")
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val items = when (parentId) {
                ROOT_ID -> listOf(
                    browsableItem(CAT_RECENT, "Recently Played"),
                    browsableItem(CAT_ALL_TRACKS, "All Songs"),
                    browsableItem(CAT_PLAYLISTS, "Playlists"),
                )
                CAT_RECENT -> queryTracks("""{"type":"LibraryList","limit":50,"sort":"last_played","order":"desc"}""")
                CAT_ALL_TRACKS -> queryTracks("""{"type":"LibraryList","limit":100,"sort":"title","order":"asc"}""")
                CAT_PLAYLISTS -> queryPlaylists()
                else -> emptyList()
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val count = querySearch(query).size
            session.notifySearchResultChanged(browser, query, count, params)
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val results = querySearch(query)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(results), params))
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = KanarivBridgePlayer()
        session = MediaLibrarySession.Builder(this, player, libraryCallback).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private fun browsableItem(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

    private fun queryTracks(commandJson: String): List<MediaItem> {
        if (!KanarivBridge.isDaemonRunning()) return emptyList()
        val raw = runCatching { KanarivBridge.dispatchJson(commandJson) }.getOrNull() ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val tracks = root["tracks"] as? JsonArray ?: return emptyList()
        return tracks.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Track $id" }
            val artist = o["artist"]?.jsonPrimitive?.content.orEmpty()
            MediaItem.Builder()
                .setMediaId("track:$id")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .build(),
                )
                .build()
        }
    }

    private fun queryPlaylists(): List<MediaItem> {
        if (!KanarivBridge.isDaemonRunning()) return emptyList()
        val raw = runCatching { KanarivBridge.dispatchJson("""{"type":"PlaylistList"}""") }.getOrNull()
            ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["playlists"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Playlist $id" }
            browsableItem("playlist:$id", name)
        }
    }

    private fun querySearch(query: String): List<MediaItem> {
        val escaped = query.replace("\\", "\\\\").replace("\"", "\\\"")
        return queryTracks("""{"type":"LibrarySearch","query":"$escaped","limit":25}""")
    }

    companion object {
        private const val ROOT_ID = "kanariv_root"
        private const val CAT_RECENT = "kanariv_recent"
        private const val CAT_ALL_TRACKS = "kanariv_all"
        private const val CAT_PLAYLISTS = "kanariv_playlists"
    }
}
