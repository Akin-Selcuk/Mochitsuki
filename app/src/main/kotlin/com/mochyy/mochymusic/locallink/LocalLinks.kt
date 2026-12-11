// LocalLinks.kt

package com.mochyy.mochymusic.locallink

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.locallink.LocalLinkEntity.Kind
import com.mochyy.mochymusic.models.MediaMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * YouTube Music songs that play from your own file instead of the stream. The song keeps its YouTube id,
 * so lyrics, the animated cover and recommendations work exactly as they do for the stream: only where
 * the sound comes from changes.
 */
object LocalLinks {
    private const val FOLDER_FILE = "linked_music_folder.txt"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    sealed interface ScanState {
        data object Idle : ScanState
        data class Scanning(val done: Int, val total: Int) : ScanState
        data class Done(val files: Int, val newLinks: Int, val truncated: Boolean) : ScanState
        data object Failed : ScanState
    }

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    // song id to the badge's words ("FLAC 24/96"), for the songs playing from a linked file right now
    private val _playing = MutableStateFlow<Map<String, String>>(emptyMap())
    val playing: StateFlow<Map<String, String>> = _playing.asStateFlow()

    // links that failed this session: those songs play the stream until the app restarts or the link changes
    private val broken = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var linkedIds: Set<String> = emptySet()

    @Volatile
    private var watching = false

    private fun dao(context: Context) = LocalLinkDatabase.get(context).dao

    /** keeps [isLinked] up to date; safe to call more than once */
    fun start(context: Context) {
        if (watching) return
        watching = true
        val app = context.applicationContext
        scope.launch { dao(app).linkedSongIds().collect { linkedIds = it.toHashSet() } }
    }

    /** this song has a working link, without opening anything: for offline mode's "can this play" check */
    fun isLinked(songId: String) = songId in linkedIds && songId !in broken

    // ---- the folder ----

    fun folder(context: Context): Uri? = runCatching {
        File(context.filesDir, FOLDER_FILE).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.toUri()
    }.getOrNull()

    fun setFolder(context: Context, tree: Uri, database: MusicDatabase) {
        val app = context.applicationContext
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { File(app.filesDir, FOLDER_FILE).writeText(tree.toString()) }
        rescan(app, database)
    }

    /** reads the folder again and redoes every automatic link; manual picks and unlinks are left as they are */
    fun rescan(context: Context, database: MusicDatabase) {
        if (_scanState.value is ScanState.Scanning) return
        val app = context.applicationContext
        _scanState.value = ScanState.Scanning(0, 0)
        scope.launch {
            _scanState.value = runCatching { scanAndMatch(app, database) }.getOrElse {
                Timber.e(it, "Linked folder scan failed")
                ScanState.Failed
            }
        }
    }

    private suspend fun scanAndMatch(context: Context, database: MusicDatabase): ScanState {
        val dao = dao(context)
        val tree = folder(context)
        var truncated = false
        if (tree != null) {
            val known = dao.files().associateBy { it.uri }
            val result = LocalLinkScanner.scan(context, tree, known) { done, total ->
                _scanState.value = ScanState.Scanning(done, total)
            }
            dao.upsertFiles(result.files)
            if (result.gone.isNotEmpty()) dao.deleteFiles(result.gone)
            truncated = result.truncated
        }
        val files = dao.files()
        // files bucketed by length, so a song is only scored against files within a few seconds of it
        val byLength = files.groupBy { it.durationSec }
        val links = dao.links().associateBy { it.songId }
        val changed = ArrayList<LocalLinkEntity>()
        val dropped = ArrayList<String>()
        var newLinks = 0
        val songs = database.allSongs().first()
        for (song in songs) {
            val entity = song.song
            if (entity.isLocal || entity.id.startsWith("LOCAL_")) continue
            val old = links[entity.id]
            if (old != null && old.linkKind != Kind.Auto) continue
            val query = SongQuery(entity.id, entity.title, song.artists.map { it.name }, entity.duration)
            val near = if (query.durationSec > 0) {
                (query.durationSec - LocalLinkMatcher.MaxDurationDiffSec..query.durationSec + LocalLinkMatcher.MaxDurationDiffSec)
                    .flatMap { byLength[it].orEmpty() }
            } else {
                emptyList()
            }
            val best = LocalLinkMatcher.best(query, near)
            when {
                best == null -> if (old != null) dropped += entity.id
                old != null && old.fileUri == best.file.uri -> if (old.score != best.score) changed += old.copy(score = best.score)
                else -> {
                    changed += LocalLinkEntity(entity.id, best.file.uri, Kind.Auto.name, best.score)
                    if (old == null) newLinks++
                }
            }
        }
        if (changed.isNotEmpty()) dao.upsertLinks(changed)
        if (dropped.isNotEmpty()) dao.deleteLinks(dropped)
        broken.clear()
        return ScanState.Done(files.size, newLinks, truncated)
    }

    // ---- playback ----

    /** where a linked song's sound comes from, and what the badge calls it */
    class Playable(val uri: String, val label: String)

    /**
     * the linked file for [songId] if it has one that opens, else null and the song plays as it always did.
     * a song not looked at yet is matched here from [metadata], so songs first heard after the last scan link too
     */
    suspend fun playableFile(context: Context, songId: String, metadata: MediaMetadata?): Playable? = withContext(Dispatchers.IO) {
        if (songId.startsWith("LOCAL_") || songId in broken) return@withContext null
        val dao = dao(context)
        var link = dao.link(songId)
        if (link == null && metadata != null && metadata.duration > 0 && folder(context) != null) {
            val query = SongQuery(songId, metadata.title, metadata.artists.map { it.name }, metadata.duration)
            val near = dao.filesLasting(query.durationSec - LocalLinkMatcher.MaxDurationDiffSec, query.durationSec + LocalLinkMatcher.MaxDurationDiffSec)
            LocalLinkMatcher.best(query, near)?.let { best ->
                link = LocalLinkEntity(songId, best.file.uri, Kind.Auto.name, best.score).also { dao.upsertLink(it) }
            }
        }
        val fileUri = link?.takeIf { it.linkKind != Kind.Unlinked }?.fileUri ?: return@withContext null
        // checked before playing, so a missing file goes straight to the stream instead of erroring first
        val opens = runCatching {
            context.contentResolver.openFileDescriptor(fileUri.toUri(), "r")?.use { true } ?: false
        }.getOrDefault(false)
        if (!opens) {
            Timber.w("Linked file for $songId is missing or unreadable, playing the stream")
            broken += songId
            return@withContext null
        }
        val label = dao.file(fileUri)?.let(LocalLinkScanner::label) ?: "FILE"
        Playable(fileUri, label)
    }

    fun notePlaying(songId: String, label: String) = _playing.update { it + (songId to label) }

    fun notePlayingElsewhere(songId: String) = _playing.update { if (songId in it) it - songId else it }

    /** the linked file failed mid-play: true if [songId] was playing from one, which is then not used again this session */
    fun giveUpOn(songId: String): Boolean {
        if (songId !in _playing.value) return false
        broken += songId
        notePlayingElsewhere(songId)
        return true
    }

    // ---- choosing by hand ----

    fun link(context: Context, songId: String): Flow<LocalLinkEntity?> = dao(context).linkFlow(songId)

    suspend fun file(context: Context, uri: String): LocalFileEntity? = dao(context).file(uri)

    suspend fun candidates(context: Context, song: SongQuery): List<Candidate> = withContext(Dispatchers.Default) {
        LocalLinkMatcher.top(song, dao(context).files())
    }

    suspend fun choose(context: Context, songId: String, fileUri: String) {
        dao(context).upsertLink(LocalLinkEntity(songId, fileUri, Kind.Manual.name, 1f, reviewed = true))
        broken -= songId
    }

    /** a file from "Browse…": kept readable for good and remembered even though it's outside the folder */
    suspend fun choosePicked(context: Context, songId: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val (size, modified) = LocalLinkScanner.sizeAndDate(context, uri)
        val row = LocalLinkScanner.read(context, uri, LocalFileEntity.PickedByHand, null, size, modified) ?: return@withContext false
        dao(context).upsertFiles(listOf(row))
        choose(context, songId, row.uri)
        true
    }

    /** plays the stream from now on, and rescans won't link it again */
    suspend fun unlink(context: Context, songId: String) {
        dao(context).upsertLink(LocalLinkEntity(songId, null, Kind.Unlinked.name, 0f, reviewed = true))
    }

    /** "Keep" in Review matches: the automatic pick was right */
    suspend fun keep(context: Context, songId: String) {
        val dao = dao(context)
        dao.link(songId)?.let { dao.upsertLink(it.copy(reviewed = true)) }
    }

    fun unsure(context: Context): Flow<List<LocalLinkEntity>> = dao(context).unsure(LocalLinkMatcher.SureAt)

    fun fileCount(context: Context): Flow<Int> = dao(context).fileCount()

    fun linkCount(context: Context): Flow<Int> = dao(context).linkCount()
}
