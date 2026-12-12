// DictionaryDatabase.kt

package com.mochyy.mochymusic.dictionary

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * The imported Yomitan dictionaries, in their own file, dictionaries.db, kept apart from mochy.db on purpose:
 * a dictionary can be hundreds of MB, nothing here can ever touch the library, and if this file is lost
 * the dictionaries are only imported again.
 */

/** one imported dictionary, from its zip's index.json */
@Entity(tableName = "dictionary")
data class DictionaryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val revision: String,
    /** lower comes first, in the popup and when the same word is in two dictionaries */
    val priority: Int,
    val enabled: Boolean = true,
    /** false while the import is still running, a half imported dictionary is never looked up and is cleared on the next start */
    val complete: Boolean = false,
    val termCount: Int = 0,
    val frequencyCount: Int = 0,
    val pitchCount: Int = 0,
    val importedAt: Long = System.currentTimeMillis(),
)

/** one entry of a term bank: a word, its reading and its meanings */
@Entity(
    tableName = "term",
    indices = [Index("expression"), Index("reading"), Index("dictionaryId")],
)
data class TermEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dictionaryId: Long,
    val expression: String,
    /** hiragana, empty when the expression is already kana */
    val reading: String,
    /** the part of speech and other tags, space separated as the dictionary wrote them (n, v1, vt…) */
    val tags: String,
    /** the meanings in [GlossaryFormat], joined by [GlossarySeparator] */
    val glossary: String,
    /** the dictionary's own ranking, higher is more common */
    val score: Int,
)

/** a frequency rank or pitch accent from a term meta bank */
@Entity(
    tableName = "term_meta",
    indices = [Index("expression"), Index("dictionaryId")],
)
data class TermMetaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dictionaryId: Long,
    val expression: String,
    /** the reading it belongs to, empty when it's for every reading */
    val reading: String,
    /** [MetaFrequency] or [MetaPitch] */
    val mode: String,
    /** a frequency's display text, or a pitch's downstep positions joined by commas (0 is flat) */
    val value: String,
)

const val GlossarySeparator = "\u001F"
const val MetaFrequency = "freq"
const val MetaPitch = "pitch"

@Dao
interface DictionaryDao {
    @Query("SELECT * FROM dictionary WHERE complete = 1 ORDER BY priority ASC, id ASC")
    fun dictionaries(): Flow<List<DictionaryEntity>>

    @Query("SELECT * FROM dictionary WHERE complete = 1 AND enabled = 1 ORDER BY priority ASC, id ASC")
    suspend fun enabledDictionaries(): List<DictionaryEntity>

    @Query("SELECT COALESCE(MAX(priority), -1) FROM dictionary")
    suspend fun lastPriority(): Int

    @Query("SELECT COUNT(*) FROM dictionary WHERE complete = 1 AND title = :title AND revision = :revision")
    suspend fun countSame(title: String, revision: String): Int

    @Insert
    suspend fun insertDictionary(dictionary: DictionaryEntity): Long

    @Query(
        "UPDATE dictionary SET title = :title, revision = :revision, complete = 1, termCount = :terms, " +
            "frequencyCount = :frequencies, pitchCount = :pitches WHERE id = :id",
    )
    suspend fun finishDictionary(id: Long, title: String, revision: String, terms: Int, frequencies: Int, pitches: Int)

    @Query("UPDATE dictionary SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE dictionary SET priority = :priority WHERE id = :id")
    suspend fun setPriority(id: Long, priority: Int)

    @Insert
    suspend fun insertTerms(terms: List<TermEntity>)

    @Insert
    suspend fun insertMeta(meta: List<TermMetaEntity>)

    @Query(
        "SELECT * FROM term WHERE (expression IN (:keys) OR reading IN (:keys)) AND dictionaryId IN (:dictionaryIds) LIMIT 400",
    )
    suspend fun termsFor(keys: List<String>, dictionaryIds: List<Long>): List<TermEntity>

    @Query("SELECT * FROM term_meta WHERE expression IN (:expressions) AND dictionaryId IN (:dictionaryIds)")
    suspend fun metaFor(expressions: List<String>, dictionaryIds: List<Long>): List<TermMetaEntity>

    @Query("SELECT id FROM dictionary WHERE complete = 0")
    suspend fun unfinished(): List<Long>

    @Query("DELETE FROM term WHERE dictionaryId = :id")
    suspend fun deleteTerms(id: Long)

    @Query("DELETE FROM term_meta WHERE dictionaryId = :id")
    suspend fun deleteMeta(id: Long)

    @Query("DELETE FROM dictionary WHERE id = :id")
    suspend fun deleteDictionaryRow(id: Long)

    @Transaction
    suspend fun deleteDictionary(id: Long) {
        deleteTerms(id)
        deleteMeta(id)
        deleteDictionaryRow(id)
    }

    // writes the new order in one go so two dictionaries never share a place
    @Transaction
    suspend fun reorder(ids: List<Long>) {
        ids.forEachIndexed { index, id -> setPriority(id, index) }
    }
}

@Database(
    entities = [DictionaryEntity::class, TermEntity::class, TermMetaEntity::class],
    // 2: meanings are stored as GlossaryFormat paragraphs; version 1's plain text is cleared and imported again
    version = 2,
    exportSchema = false,
)
abstract class DictionaryDatabase : RoomDatabase() {
    abstract val dao: DictionaryDao

    companion object {
        const val NAME = "dictionaries.db"

        @Volatile
        private var instance: DictionaryDatabase? = null

        fun get(context: Context): DictionaryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, DictionaryDatabase::class.java, NAME)
                // only imported dictionaries live in this file, so a version it can't read is started over rather than crashing the app
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
                .also { instance = it }
        }
    }
}
