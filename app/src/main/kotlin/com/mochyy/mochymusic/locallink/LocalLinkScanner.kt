// LocalLinkScanner.kt

package com.mochyy.mochymusic.locallink

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.mochyy.mochymusic.importer.LocalFileNames
import com.mochyy.mochymusic.importer.LocalFolders
import timber.log.Timber
import java.util.Locale

/** reads the linked music folder into [LocalFileEntity] rows; the walk through folders is the importer's own */
internal object LocalLinkScanner {

    class Result(val files: List<LocalFileEntity>, val gone: List<String>, val truncated: Boolean)

    /**
     * every playable file under [tree]; a file whose size and date match [known] keeps its row without being
     * opened again, so a rescan of an unchanged folder is quick
     */
    fun scan(context: Context, tree: Uri, known: Map<String, LocalFileEntity>, onProgress: (Int, Int) -> Unit): Result {
        val scan = LocalFolders.scan(context, tree)
        val treeKey = tree.toString()
        val rows = ArrayList<LocalFileEntity>(scan.files.size)
        scan.files.forEachIndexed { index, file ->
            onProgress(index + 1, scan.files.size)
            val uri = file.uri.toString()
            val (size, modified) = sizeAndDate(context, file.uri)
            val old = known[uri]
            rows += if (old != null && old.size == size && old.lastModified == modified) {
                old
            } else {
                read(context, file.uri, treeKey, file.name, size, modified) ?: return@forEachIndexed
            }
        }
        // a file only counts as gone when its folder was read all the way through
        val folderReadWhole = LocalFolders.treeKey(tree) in scan.readTrees
        val found = rows.mapTo(HashSet()) { it.uri }
        val gone = if (folderReadWhole) {
            known.values.filter { it.treeUri == treeKey && it.uri !in found }.map { it.uri }
        } else {
            emptyList()
        }
        return Result(rows, gone, scan.truncated)
    }

    /** one file's tags and format, without its cover (thousands of covers in memory would be slow) */
    fun read(context: Context, uri: Uri, treeUri: String, name: String?, size: Long, modified: Long): LocalFileEntity? {
        val fileName = name ?: LocalFileNames.of(context, uri)
        val fromName = fileName?.let(LocalFileNames::guess)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            fun tag(key: Int) = retriever.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }
            val title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: fromName?.title ?: return null
            val artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                ?: fromName?.artist.orEmpty()
            val mime = tag(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: context.contentResolver.getType(uri)
            val flac = if (isFlac(mime, fileName)) FlacHeader.read(context, uri) else null
            val sampleRate = flac?.sampleRate ?: if (Build.VERSION.SDK_INT >= 31) {
                tag(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
            } else null
            val bitDepth = flac?.bitDepth ?: if (Build.VERSION.SDK_INT >= 31) {
                tag(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 }
            } else null
            LocalFileEntity(
                uri = uri.toString(),
                treeUri = treeUri,
                name = fileName,
                title = title,
                artist = artist,
                album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationSec = ((tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000).toInt(),
                mimeType = mime,
                sampleRate = sampleRate,
                bitDepth = bitDepth,
                bitrate = tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull(),
                size = size,
                lastModified = modified,
                normTitle = LocalLinkText.title(title),
            )
        } catch (e: Exception) {
            Timber.w(e, "Couldn't read tags of a linked file")
            null
        } finally {
            retriever.release()
        }
    }

    fun sizeAndDate(context: Context, uri: Uri): Pair<Long, Long> = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null, null, null,
        )?.use { if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else null }
    }.getOrNull() ?: (0L to 0L)

    private fun isFlac(mime: String?, name: String?) =
        mime?.contains("flac", ignoreCase = true) == true || name?.endsWith(".flac", ignoreCase = true) == true

    /** "FLAC 24/96", "FLAC 16/44.1", "MP3": what the player's badge says */
    fun label(file: LocalFileEntity): String {
        val format = formatName(file.mimeType, file.name)
        val bits = file.bitDepth ?: return format
        val rate = file.sampleRate?.takeIf { it > 0 } ?: return format
        val khz = if (rate % 1000 == 0) "${rate / 1000}" else String.format(Locale.ROOT, "%.1f", rate / 1000.0)
        return "$format $bits/$khz"
    }

    private fun formatName(mime: String?, name: String?): String {
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        return when {
            "flac" in m -> "FLAC"
            "mpeg" in m || "mp3" in m -> "MP3"
            "opus" in m -> "OPUS"
            "ogg" in m || "vorbis" in m -> "OGG"
            "wav" in m -> "WAV"
            "mp4" in m || "m4a" in m || "aac" in m -> "M4A"
            else -> name?.substringAfterLast('.', "")?.uppercase(Locale.ROOT)?.takeIf { it.length in 2..4 } ?: "FILE"
        }
    }
}

/** bit depth and sample rate straight from a FLAC file's STREAMINFO block, which every FLAC file has */
internal object FlacHeader {
    class Info(val sampleRate: Int, val bitDepth: Int)

    fun read(context: Context, uri: Uri): Info? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            var head = ByteArray(10)
            if (input.readNBytesCompat(head) < 10) return@use null
            // some taggers put an ID3 block in front of the FLAC data; its size is in "syncsafe" 7-bit bytes
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                val skip = ((head[6].toInt() and 0x7f) shl 21) or ((head[7].toInt() and 0x7f) shl 14) or
                    ((head[8].toInt() and 0x7f) shl 7) or (head[9].toInt() and 0x7f)
                input.skipFully(skip.toLong())
                head = ByteArray(0)
            }
            val rest = ByteArray(22 - head.size)
            if (input.readNBytesCompat(rest) < rest.size) return@use null
            parse(head + rest)
        }
    }.getOrNull()

    /** [bytes] starts at "fLaC"; STREAMINFO's data begins 8 bytes in and its rate and depth sit 10 bytes into that */
    fun parse(bytes: ByteArray): Info? {
        if (bytes.size < 22 || String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        fun u(i: Int) = bytes[i].toInt() and 0xff
        val sampleRate = (u(18) shl 12) or (u(19) shl 4) or (u(20) shr 4)
        val bitDepth = (((u(20) and 0x01) shl 4) or (u(21) shr 4)) + 1
        return if (sampleRate > 0) Info(sampleRate, bitDepth) else null
    }

    private fun java.io.InputStream.readNBytesCompat(into: ByteArray): Int {
        var read = 0
        while (read < into.size) {
            val n = read(into, read, into.size - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    private fun java.io.InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) {
                if (read() < 0) return
                left--
            } else {
                left -= skipped
            }
        }
    }
}
