// YomitanImport.kt
// reads a Yomitan dictionary .zip into dictionaries.db: term banks for meanings, term meta banks for frequency and pitch accent; kanji and tag banks are skipped

package com.mochyy.mochymusic.dictionary

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

object YomitanImport {

    sealed interface State {
        data object Idle : State
        data class Running(val fileName: String, val entries: Int) : State
        data class Done(val title: String) : State
        data class Failed(val problem: Problem) : State
    }

    enum class Problem { NotADictionary, Empty, AlreadyImported, Unreadable }

    private class ImportFailure(val problem: Problem) : Exception(problem.name)

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    // app wide so leaving the settings page doesn't stop a long import halfway
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private const val BatchSize = 2000

    fun start(context: Context, uri: Uri) {
        if (_state.value is State.Running) return
        val app = context.applicationContext
        val fileName = displayName(app, uri) ?: "dictionary.zip"
        _state.value = State.Running(fileName, 0)
        scope.launch {
            _state.value = try {
                State.Done(importZip(app, uri, fileName))
            } catch (e: ImportFailure) {
                State.Failed(e.problem)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(Problem.Unreadable)
            }
        }
    }

    /** clears the result once the settings page has shown it */
    fun acknowledge() {
        if (_state.value !is State.Running) _state.value = State.Idle
    }

    /** drops what an import left behind when the app was closed halfway through it */
    suspend fun clearUnfinished(context: Context) {
        if (_state.value is State.Running) return
        val dao = DictionaryDatabase.get(context).dao
        dao.unfinished().forEach { dao.deleteDictionary(it) }
    }

    private suspend fun importZip(context: Context, uri: Uri, fileName: String): String {
        val dao = DictionaryDatabase.get(context).dao
        // leftovers of an import the app was closed during, this import is the only one running so they're safe to drop
        dao.unfinished().forEach { dao.deleteDictionary(it) }
        val id = dao.insertDictionary(
            DictionaryEntity(title = fileName, revision = "", priority = dao.lastPriority() + 1),
        )
        val counter = Counter(fileName)
        var title: String? = null
        var revision = ""
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw ImportFailure(Problem.Unreadable)
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.substringAfterLast('/')
                    when {
                        name == "index.json" -> {
                            val index = readIndex(jsonReader(zip))
                            title = index.first
                            revision = index.second
                            // index.json usually comes first, so a dictionary that's already here is turned away before its banks are read
                            if (dao.countSame(index.first, index.second) > 0) throw ImportFailure(Problem.AlreadyImported)
                        }
                        name.startsWith("term_bank_") && name.endsWith(".json") ->
                            readTermBank(jsonReader(zip), id, dao, counter)
                        name.startsWith("term_meta_bank_") && name.endsWith(".json") ->
                            readMetaBank(jsonReader(zip), id, dao, counter)
                    }
                }
            }
            val finalTitle = title ?: throw ImportFailure(Problem.NotADictionary)
            if (counter.terms + counter.frequencies + counter.pitches == 0) throw ImportFailure(Problem.Empty)
            if (dao.countSame(finalTitle, revision) > 0) throw ImportFailure(Problem.AlreadyImported)
            dao.finishDictionary(id, finalTitle, revision, counter.terms, counter.frequencies, counter.pitches)
            return finalTitle
        } catch (e: Throwable) {
            // runs even when the import was cancelled, so no half dictionary is left behind
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { dao.deleteDictionary(id) }
            throw e
        }
    }

    private class Counter(val fileName: String) {
        var terms = 0
        var frequencies = 0
        var pitches = 0
        val total get() = terms + frequencies + pitches
    }

    private fun report(counter: Counter) {
        _state.value = State.Running(counter.fileName, counter.total)
    }

    // a reader over the zip's current entry that never closes the zip itself, and skips the byte order mark some dictionaries start with
    private fun jsonReader(zip: ZipInputStream): JsonReader {
        val stream = BufferedInputStream(object : FilterInputStream(zip) {
            override fun close() = Unit
        })
        stream.mark(3)
        val bom = ByteArray(3)
        val read = stream.read(bom)
        if (!(read == 3 && bom[0] == 0xEF.toByte() && bom[1] == 0xBB.toByte() && bom[2] == 0xBF.toByte())) stream.reset()
        return JsonReader(InputStreamReader(stream, Charsets.UTF_8)).apply { isLenient = true }
    }

    private fun readIndex(reader: JsonReader): Pair<String, String> {
        var title: String? = null
        var revision = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "title" -> title = reader.stringOrNull()
                "revision" -> revision = reader.stringOrNull().orEmpty()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return (title?.takeIf { it.isNotBlank() } ?: throw ImportFailure(Problem.NotADictionary)) to revision
    }

    // each row is [expression, reading, definition tags, rules, score, glossary, sequence, term tags]; the old format 1 lists the meanings one by one from the sixth place instead of as one array
    private suspend fun readTermBank(reader: JsonReader, dictionaryId: Long, dao: DictionaryDao, counter: Counter) {
        val batch = ArrayList<TermEntity>(BatchSize)
        reader.beginArray()
        while (reader.hasNext()) {
            reader.beginArray()
            val expression = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            val reading = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            val definitionTags = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            if (reader.hasNext()) reader.skipValue() // rules, for deinflection, kuromoji already gives the dictionary form
            val score = if (reader.hasNext()) reader.intOrZero() else 0
            val glossary = ArrayList<String>()
            if (reader.hasNext()) {
                if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                    reader.beginArray()
                    while (reader.hasNext()) readGlossaryItem(reader)?.let(glossary::add)
                    reader.endArray()
                } else {
                    while (reader.hasNext()) readGlossaryItem(reader)?.let(glossary::add)
                }
            }
            if (reader.hasNext()) reader.skipValue() // sequence
            val termTags = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            while (reader.hasNext()) reader.skipValue()
            reader.endArray()

            if (expression.isEmpty() || glossary.isEmpty()) continue
            batch.add(
                TermEntity(
                    dictionaryId = dictionaryId,
                    expression = expression,
                    reading = reading.takeIf { it != expression }.orEmpty(),
                    tags = listOf(definitionTags, termTags).filter { it.isNotBlank() }.joinToString(" ").trim(),
                    glossary = glossary.joinToString(GlossarySeparator),
                    score = score,
                ),
            )
            counter.terms++
            if (batch.size >= BatchSize) {
                coroutineContext.ensureActive()
                dao.insertTerms(batch)
                batch.clear()
                report(counter)
            }
        }
        reader.endArray()
        if (batch.isNotEmpty()) dao.insertTerms(batch)
        report(counter)
    }

    // each row is [expression, "freq" or "pitch", data]; ipa rows and anything newer are skipped
    private suspend fun readMetaBank(reader: JsonReader, dictionaryId: Long, dao: DictionaryDao, counter: Counter) {
        val batch = ArrayList<TermMetaEntity>(BatchSize)
        reader.beginArray()
        while (reader.hasNext()) {
            reader.beginArray()
            val expression = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            val mode = if (reader.hasNext()) reader.stringOrNull().orEmpty() else ""
            val rows: List<Pair<String, String>> = when {
                !reader.hasNext() -> emptyList()
                mode == MetaFrequency -> listOfNotNull(readFrequency(reader))
                mode == MetaPitch -> readPitch(reader)
                else -> {
                    reader.skipValue()
                    emptyList()
                }
            }
            while (reader.hasNext()) reader.skipValue()
            reader.endArray()

            if (expression.isEmpty()) continue
            for ((reading, value) in rows) {
                batch.add(TermMetaEntity(dictionaryId = dictionaryId, expression = expression, reading = reading, mode = mode, value = value))
                if (mode == MetaFrequency) counter.frequencies++ else counter.pitches++
            }
            if (batch.size >= BatchSize) {
                coroutineContext.ensureActive()
                dao.insertMeta(batch)
                batch.clear()
                report(counter)
            }
        }
        reader.endArray()
        if (batch.isNotEmpty()) dao.insertMeta(batch)
        report(counter)
    }

    // a frequency is a number, a string, {value, displayValue}, or {reading, frequency} with any of those inside; gives (reading, display text)
    private fun readFrequency(reader: JsonReader): Pair<String, String>? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) return reader.scalarText()?.let { "" to it }
        var reading = ""
        var display: String? = null
        var value: String? = null
        var nested: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "reading" -> reading = reader.stringOrNull().orEmpty()
                "displayValue" -> display = reader.scalarText()
                "value" -> value = reader.scalarText()
                "frequency" -> nested = readFrequency(reader)?.second
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        val text = nested ?: display ?: value ?: return null
        return reading to text
    }

    // {reading, pitches: [{position}]}, the position a downstep number or an older "HLL" pattern; gives (reading, positions joined by commas)
    private fun readPitch(reader: JsonReader): List<Pair<String, String>> {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return emptyList()
        }
        var reading = ""
        val positions = ArrayList<Int>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "reading" -> reading = reader.stringOrNull().orEmpty()
                "pitches" -> {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                            reader.skipValue()
                            continue
                        }
                        reader.beginObject()
                        while (reader.hasNext()) {
                            if (reader.nextName() == "position") {
                                when (reader.peek()) {
                                    JsonToken.NUMBER -> positions.add(reader.nextInt())
                                    JsonToken.STRING -> downstepOf(reader.nextString())?.let(positions::add)
                                    else -> reader.skipValue()
                                }
                            } else {
                                reader.skipValue()
                            }
                        }
                        reader.endObject()
                    }
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (positions.isEmpty()) return emptyList()
        return listOf(reading to positions.distinct().joinToString(","))
    }

    // the mora after the last high one before a fall, 0 when it never falls
    private fun downstepOf(pattern: String): Int? {
        val p = pattern.uppercase()
        if (p.isEmpty() || p.any { it != 'H' && it != 'L' }) return null
        for (i in 0 until p.length - 1) if (p[i] == 'H' && p[i + 1] == 'L') return i + 1
        return 0
    }

    // one meaning, stored in [GlossaryFormat]: a plain string, {type: text, text}, or {type: structured-content, content} boiled down to styled paragraphs; images and anything else give null
    private fun readGlossaryItem(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.STRING -> reader.nextString().trim().takeIf { it.isNotEmpty() }?.let(GlossaryFormat::plain)
        JsonToken.BEGIN_OBJECT -> {
            var type: String? = null
            var text: String? = null
            var content: GlossaryFormat.Node? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "type" -> type = reader.stringOrNull()
                    "text" -> text = reader.stringOrNull()
                    "content" -> content = readNode(reader)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            when (type) {
                "text" -> text?.trim()?.takeIf { it.isNotEmpty() }?.let(GlossaryFormat::plain)
                "structured-content" -> content?.let(GlossaryFormat::flatten)?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }
        else -> {
            reader.skipValue()
            null
        }
    }

    // structured content is html-like nodes: a string, a list of nodes, or {tag, data, style, content}; the keys can come in any order so the node is built once all are read
    private fun readNode(reader: JsonReader): GlossaryFormat.Node? = when (reader.peek()) {
        JsonToken.STRING -> GlossaryFormat.Node.Text(reader.nextString())
        JsonToken.BEGIN_ARRAY -> {
            val children = ArrayList<GlossaryFormat.Node>()
            reader.beginArray()
            while (reader.hasNext()) readNode(reader)?.let(children::add)
            reader.endArray()
            GlossaryFormat.Node.Element(tag = null, role = null, cls = null, marker = null, children = children)
        }
        JsonToken.BEGIN_OBJECT -> {
            var tag: String? = null
            var role: String? = null
            var cls: String? = null
            var marker: String? = null
            var content: GlossaryFormat.Node? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "tag" -> tag = reader.stringOrNull()
                    "content" -> content = readNode(reader)
                    "data" -> readStringMap(reader).let {
                        role = it["content"]
                        cls = it["class"]
                    }
                    // a numbered sense says its number as a css list marker, "\"①\""
                    "style" -> marker = readStringMap(reader)["listStyleType"]?.trim('"', '\'', ' ')?.takeIf { it.isNotEmpty() && it != "none" }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            GlossaryFormat.Node.Element(tag, role, cls, marker, listOfNotNull(content))
        }
        else -> {
            reader.skipValue()
            null
        }
    }

    private fun readStringMap(reader: JsonReader): Map<String, String> {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return emptyMap()
        }
        val map = HashMap<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            reader.scalarText()?.let { map[key] = it }
        }
        reader.endObject()
        return map
    }

    private fun JsonReader.stringOrNull(): String? = when (peek()) {
        JsonToken.STRING -> nextString()
        JsonToken.NUMBER -> nextString()
        else -> {
            skipValue()
            null
        }
    }

    private fun JsonReader.scalarText(): String? = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        else -> {
            skipValue()
            null
        }
    }

    private fun JsonReader.intOrZero(): Int = when (peek()) {
        JsonToken.NUMBER, JsonToken.STRING -> nextString().toDoubleOrNull()?.toInt() ?: 0
        else -> {
            skipValue()
            0
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
