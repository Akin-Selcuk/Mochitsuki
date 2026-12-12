// AnkiDroid.kt
// everything Mochy asks of AnkiDroid through its add-content api: is it installed, may we use it, its decks, the "Mochy Lyrics Mining" note type,
// which words are already in it, and adding a note with its cover and audio; every call is a trip to another app, so it all runs off the main thread

package com.mochyy.mochymusic.anki

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.ichi2.anki.FlashCardsContract
import com.ichi2.anki.api.AddContentApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

object AnkiDroid {
    const val Package = "com.ichi2.anki"
    const val Permission = AddContentApi.READ_WRITE_PERMISSION
    const val NoDeck = -1L

    private const val TAG = "AnkiDroid"
    const val PlayStoreUrl = "https://play.google.com/store/apps/details?id=com.ichi2.anki"
    const val FDroidUrl = "https://f-droid.org/packages/com.ichi2.anki/"

    enum class Availability { NotInstalled, NeedsPermission, Ready }

    fun availability(context: Context): Availability = when {
        // null when AnkiDroid isn't installed, or its api is switched off in its settings
        runCatching { AddContentApi.getAnkiDroidPackageName(context) }.getOrNull() == null -> Availability.NotInstalled
        ContextCompat.checkSelfPermission(context, Permission) != PackageManager.PERMISSION_GRANTED -> Availability.NeedsPermission
        else -> Availability.Ready
    }

    private fun api(context: Context) = AddContentApi(context.applicationContext)

    /** the decks by id, sorted by name; null when AnkiDroid couldn't be asked */
    suspend fun decks(context: Context): List<Pair<Long, String>>? = io {
        api(context).deckList?.entries?.map { it.key to it.value }?.sortedBy { it.second.lowercase() }
    }

    suspend fun deckName(context: Context, deckId: Long): String? = io { api(context).getDeckName(deckId) }

    /** the "Mochy Lyrics Mining" note type's id when it's already there, never creates it */
    private fun existingModel(api: AddContentApi): Long? {
        val models = api.getModelList(MiningNoteType.Fields.size) ?: return null
        // AnkiDroid doesn't stop two note types sharing a name, so the one with exactly our fields is picked
        return models.entries
            .filter { it.value == MiningNoteType.Name }
            .firstOrNull { api.getFieldList(it.key)?.toList() == MiningNoteType.Fields }
            ?.key
    }

    /** the note type's id, made the first time a word is added; one an older Mochy made gets the current card design */
    private fun model(context: Context, api: AddContentApi, deckId: Long): Long? = existingModel(api)?.also { updateDesign(context, it) } ?: api.addNewCustomModel(
        MiningNoteType.Name,
        MiningNoteType.Fields.toTypedArray(),
        arrayOf(MiningNoteType.CardName),
        arrayOf(MiningNoteType.Front),
        arrayOf(MiningNoteType.Back),
        MiningNoteType.Css,
        deckId,
        0,
    )

    // the card's look and template written over the note type's, only when its css isn't this version's, so cards made before keep up;
    // fields are never touched (AnkiDroid doesn't allow it), a failure here leaves the old look and the note is still added
    private fun updateDesign(context: Context, modelId: Long) {
        runCatching {
            val resolver = context.contentResolver
            val modelUri = Uri.withAppendedPath(FlashCardsContract.Model.CONTENT_URI, modelId.toString())
            val css = resolver.query(modelUri, arrayOf(FlashCardsContract.Model.CSS), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            if (css == MiningNoteType.Css) return
            resolver.update(modelUri, ContentValues().apply { put(FlashCardsContract.Model.CSS, MiningNoteType.Css) }, null, null)
            val templateUri = Uri.withAppendedPath(modelUri, "templates/0")
            resolver.update(
                templateUri,
                ContentValues().apply {
                    put(FlashCardsContract.CardTemplate.QUESTION_FORMAT, MiningNoteType.Front)
                    put(FlashCardsContract.CardTemplate.ANSWER_FORMAT, MiningNoteType.Back)
                },
                null,
                null,
            )
            Timber.tag(TAG).i("Brought the Mochy Lyrics Mining card design up to date")
        }.onFailure { Timber.tag(TAG).w(it, "Couldn't update the card design") }
    }

    /** of [words], the ones already a note's Word, so the popup can mark them; empty when the note type isn't made yet */
    suspend fun alreadyAdded(context: Context, words: List<String>): Set<String> = io {
        if (words.isEmpty()) return@io emptySet()
        val api = api(context)
        val model = existingModel(api) ?: return@io emptySet()
        val found = api.findDuplicateNotes(model, words) ?: return@io emptySet()
        words.filterIndexed { i, _ -> !found.get(i).isNullOrEmpty() }.toSet()
    } ?: emptySet()

    sealed interface AddResult {
        data class Added(val noteId: Long) : AddResult
        data object Failed : AddResult
    }

    /** makes the note type if it's missing and adds one note to [deckId]; the cover and clip go in first so the note can point at them */
    suspend fun add(context: Context, deckId: Long, note: MiningNote, tags: Set<String>): AddResult = io {
        val api = api(context)
        val model = model(context, api, deckId) ?: return@io AddResult.Failed
        val picture = note.coverFile?.let { media(context, api, it, "mochy_cover_${note.mediaName}", "image") }.orEmpty()
        val audio = note.audioFile?.let { media(context, api, it, "mochy_line_${note.mediaName}", "audio") }.orEmpty()
        val fields = note.fields(picture = picture, audio = audio)
        val id = api.addNote(model, deckId, fields, tags) ?: return@io AddResult.Failed
        AddResult.Added(id)
    } ?: AddResult.Failed

    // hands a file to AnkiDroid's media folder through Mochy's file provider, only AnkiDroid may read it and only while it copies;
    // gives back what goes in the field, <img src=…> or [sound:…], or null if AnkiDroid refused it
    private fun media(context: Context, api: AddContentApi, file: File, name: String, kind: String): String? {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
        context.grantUriPermission(Package, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try {
            api.addMediaFromUri(uri, name.replace(Regex("[^A-Za-z0-9_-]"), "_"), kind)
        } finally {
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * opens AnkiDroid's card browser searching for this note (AnkiDroid 2.16.1 and later), or just AnkiDroid if the link isn't understood;
     * AnkiDroid searches inside the deck its browser last showed, so the note is only listed when that's the deck it went into, or "All decks"
     */
    fun openNote(context: Context, noteId: Long) {
        val link = Uri.Builder().scheme("anki").authority("x-callback-url").path("/browser")
            .appendQueryParameter("search", "nid:$noteId")
            .build()
        val browser = Intent(Intent.ACTION_VIEW, link)
            .setPackage(Package)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(browser)
        } catch (_: ActivityNotFoundException) {
            context.packageManager.getLaunchIntentForPackage(Package)?.let {
                context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    fun openStore(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // a refused permission or a busy AnkiDroid throws across the app boundary, that turns into null here instead of a crash;
    // an AnkiDroid that wasn't running answers "not initialized" while it starts up, so that's asked once more a moment later
    private suspend fun <T> io(block: suspend () -> T): T? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            Timber.tag(TAG).i("AnkiDroid is still starting, asking again")
            delay(StartupRetryMs)
            try {
                block()
            } catch (again: CancellationException) {
                throw again
            } catch (again: Exception) {
                Timber.tag(TAG).w(again, "AnkiDroid call failed")
                null
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "AnkiDroid call failed")
            null
        }
    }

    private const val StartupRetryMs = 1_200L
}
