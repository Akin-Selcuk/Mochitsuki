// LocalLinkDatabase.kt

package com.mochyy.mochymusic.locallink

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Its own small file, local_links.db, kept apart from mochy.db on purpose: nothing here can ever touch the
 * library, and if this file is ever lost the automatic links come back with a rescan.
 */

/** one audio file found in the linked music folder, or picked by hand with "Browse…" */
@Entity(tableName = "local_file", indices = [Index("durationSec")])
data class LocalFileEntity(
    @PrimaryKey val uri: String,
    /** the folder it was found in, or [PickedByHand] for a file chosen on its own */
    val treeUri: String,
    val name: String?,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int,
    val mimeType: String?,
    val sampleRate: Int?,
    val bitDepth: Int?,
    val bitrate: Int?,
    val size: Long,
    val lastModified: Long,
    /** [LocalLinkText.title] of [title], stored so matching doesn't redo it for every song */
    val normTitle: String,
) {
    companion object {
        const val PickedByHand = "picked"
    }
}

/** which file a YouTube Music song plays from; one row per song */
@Entity(tableName = "local_link")
data class LocalLinkEntity(
    @PrimaryKey val songId: String,
    /** null only for [Kind.Unlinked] */
    val fileUri: String?,
    /** a [Kind] name */
    val kind: String,
    /** the match score 0 to 1, 1 for a manual pick */
    val score: Float,
    /** "Keep" was pressed on it in Review matches */
    val reviewed: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    /** Auto links are redone on every rescan; Manual and Unlinked are the user's and never are */
    enum class Kind { Auto, Manual, Unlinked }

    val linkKind: Kind get() = runCatching { Kind.valueOf(kind) }.getOrDefault(Kind.Auto)
}

@Dao
interface LocalLinkDao {
    @Query("SELECT * FROM local_file")
    suspend fun files(): List<LocalFileEntity>

    @Query("SELECT * FROM local_file WHERE uri = :uri")
    suspend fun file(uri: String): LocalFileEntity?

    @Query("SELECT * FROM local_file WHERE durationSec BETWEEN :from AND :to")
    suspend fun filesLasting(from: Int, to: Int): List<LocalFileEntity>

    @Query("SELECT COUNT(*) FROM local_file")
    fun fileCount(): Flow<Int>

    @Upsert
    suspend fun upsertFiles(files: List<LocalFileEntity>)

    @Query("DELETE FROM local_file WHERE uri IN (:uris)")
    suspend fun deleteFiles(uris: List<String>)

    @Query("SELECT * FROM local_link WHERE songId = :songId")
    suspend fun link(songId: String): LocalLinkEntity?

    @Query("SELECT * FROM local_link WHERE songId = :songId")
    fun linkFlow(songId: String): Flow<LocalLinkEntity?>

    @Query("SELECT * FROM local_link")
    suspend fun links(): List<LocalLinkEntity>

    @Query("SELECT songId FROM local_link WHERE kind != 'Unlinked'")
    fun linkedSongIds(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM local_link WHERE kind != 'Unlinked'")
    fun linkCount(): Flow<Int>

    /** automatic links not sure enough to trust without a look, worst first */
    @Query("SELECT * FROM local_link WHERE kind = 'Auto' AND reviewed = 0 AND score < :below ORDER BY score ASC")
    fun unsure(below: Float): Flow<List<LocalLinkEntity>>

    @Upsert
    suspend fun upsertLink(link: LocalLinkEntity)

    @Upsert
    suspend fun upsertLinks(links: List<LocalLinkEntity>)

    @Query("DELETE FROM local_link WHERE songId IN (:songIds)")
    suspend fun deleteLinks(songIds: List<String>)
}

@Database(entities = [LocalFileEntity::class, LocalLinkEntity::class], version = 1, exportSchema = false)
abstract class LocalLinkDatabase : RoomDatabase() {
    abstract val dao: LocalLinkDao

    companion object {
        const val NAME = "local_links.db"

        @Volatile
        private var instance: LocalLinkDatabase? = null

        fun get(context: Context): LocalLinkDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LocalLinkDatabase::class.java, NAME)
                // only links live in this file, so a version it can't read is started over rather than crashing the app
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
                .also { instance = it }
        }
    }
}
