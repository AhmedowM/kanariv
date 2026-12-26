package com.kanariv.app.data

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * Persists user-watched music folders and mirrors the MediaStore + SAF
 * auto-import pattern used by AIMP and Musicolet (without MANAGE_EXTERNAL_STORAGE).
 *
 * - Default watched folders: public Music and Downloads directories.
 * - Custom folders: added via `ACTION_OPEN_DOCUMENT_TREE` with
 *   `takePersistableUriPermission`.
 * - Live watching: registers a [ContentObserver] on
 *   `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` and invokes [onMediaChanged]
 *   after a short debounce whenever files are added, updated, or removed.
 */
class LibraryWatcher(
    private val context: Context,
    private val onMediaChanged: () -> Unit,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observerRegistered = false

    private val debouncedNotify = Runnable {
        Log.d(TAG, "MediaStore audio change detected; triggering auto-rescan")
        onMediaChanged()
    }

    private val mediaObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            mainHandler.removeCallbacks(debouncedNotify)
            mainHandler.postDelayed(debouncedNotify, DEBOUNCE_MS)
        }
    }

    fun startObserving() {
        if (observerRegistered) return
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver,
            )
            observerRegistered = true
            Log.d(TAG, "registered MediaStore ContentObserver")
        }.onFailure { err ->
            Log.w(TAG, "failed to register ContentObserver", err)
        }
    }

    fun stopObserving() {
        if (!observerRegistered) return
        mainHandler.removeCallbacks(debouncedNotify)
        runCatching {
            context.contentResolver.unregisterContentObserver(mediaObserver)
        }
        observerRegistered = false
    }

    /** Returns all watched filesystem directories (defaults seeded on first read). */
    fun getWatchedFolders(): List<String> {
        val stored = prefs.getStringSet(KEY_WATCHED_FOLDERS, null)
        if (stored == null) {
            val defaults = defaultFolders()
            prefs.edit().putStringSet(KEY_WATCHED_FOLDERS, defaults.toSet()).apply()
            return defaults
        }
        return stored.toList().sorted()
    }

    fun addFolderPath(path: String): Boolean {
        val normalized = path.trimEnd('/')
        if (normalized.isBlank()) return false
        val current = getWatchedFolders().toMutableSet()
        val added = current.add(normalized)
        prefs.edit().putStringSet(KEY_WATCHED_FOLDERS, current).apply()
        return added
    }

    fun removeFolderPath(path: String) {
        val current = getWatchedFolders().toMutableSet()
        if (current.remove(path)) {
            prefs.edit().putStringSet(KEY_WATCHED_FOLDERS, current).apply()
        }
    }

    /**
     * Persists a SAF `OPEN_DOCUMENT_TREE` URI and resolves primary-storage paths
     * so Kanariv's native C++ scanner (`LibraryScan`) can index the directory directly.
     */
    fun addDocumentTreeUri(treeUri: Uri): String? {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val uriSet = prefs.getStringSet(KEY_TREE_URIS, emptySet())?.toMutableSet() ?: mutableSetOf()
        uriSet.add(treeUri.toString())
        prefs.edit().putStringSet(KEY_TREE_URIS, uriSet).apply()

        val resolved = resolveTreeUriToPath(treeUri)
        if (resolved != null) {
            addFolderPath(resolved)
        }
        return resolved
    }

    /**
     * Queries `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` for audio files matching
     * any watched folder prefix (mirrors AIMP/Musicolet `IS_MUSIC` + path filtering).
     */
    @Suppress("DEPRECATION")
    fun queryWatchedAudioPaths(): List<String> {
        val watched = getWatchedFolders()
        val results = LinkedHashSet<String>()
        val projection = arrayOf(
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.IS_MUSIC,
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val musicIdx = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                while (cursor.moveToNext()) {
                    val isMusic = musicIdx < 0 || cursor.getInt(musicIdx) != 0
                    if (!isMusic) continue
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    if (path.isNullOrBlank()) continue
                    if (watched.isEmpty() || watched.any { path.startsWith(it, ignoreCase = true) }) {
                        results.add(path)
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "MediaStore query failed", err)
        }
        return results.toList()
    }

    private fun defaultFolders(): List<String> {
        val candidates = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).absolutePath,
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath,
        )
        return candidates.distinct()
    }

    private fun resolveTreeUriToPath(treeUri: Uri): String? {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val split = docId.split(":", limit = 2)
            val volume = split.getOrNull(0) ?: return null
            val relPath = split.getOrNull(1).orEmpty()
            if (volume.equals("primary", ignoreCase = true)) {
                val base = Environment.getExternalStorageDirectory().absolutePath
                if (relPath.isBlank()) base else "$base/$relPath"
            } else {
                val sd = File("/storage/$volume", relPath)
                if (sd.exists()) sd.absolutePath else null
            }
        }.getOrNull()
    }

    companion object {
        private const val TAG = "LibraryWatcher"
        private const val PREFS_NAME = "kanariv_library"
        private const val KEY_WATCHED_FOLDERS = "watched_folders"
        private const val KEY_TREE_URIS = "watched_tree_uris"
        private const val DEBOUNCE_MS = 1200L
    }
}
