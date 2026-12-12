// LineClip.kt
// the sung lyric line cut out of the song as a short .m4a for the Anki card, the same media3 transformer the song share export uses.
// only from audio already on the phone: an imported file, a linked local file, a download, or a song the player has cached whole.
// a pure stream gives no clip rather than quietly downloading the song

package com.mochyy.mochymusic.anki

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.locallink.LocalLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import kotlin.coroutines.resume

object LineClip {
    private const val TAG = "LineClip"

    // a little room either side so the first and last syllables aren't clipped mid-sound
    private const val LeadMs = 150L
    private const val TailMs = 250L
    private const val MaxLengthMs = 15_000L
    private const val TimeoutMs = 30_000L

    /** the line's audio as an .m4a in the anki cache folder, or null for a stream, a failed cut, or a line with no length */
    suspend fun cut(context: Context, line: MiningLine, stamp: Long): File? {
        if (!line.timed || line.endMs <= line.startMs) return null
        val (item, onDisk) = onPhoneItem(context, line) ?: (null to false)
        if (item == null) {
            Timber.tag(TAG).i("No clip for ${line.song.id}: its audio isn't on the phone")
            return null
        }
        val start = (line.startMs - LeadMs).coerceAtLeast(0L)
        val end = (line.endMs + TailMs).coerceAtMost(start + MaxLengthMs)
        if (end <= start) return null
        val clipped = item.buildUpon()
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(end).build(),
            )
            .build()
        // a file is read straight from storage; the player's reader is only for the cache, it wants every request tagged with a song id
        val service = line.service
        val sources: DataSource.Factory = if (onDisk || service == null) DefaultDataSource.Factory(context) else service.shareDataSourceFactory()
        val out = File(MiningNotes.ankiDir(context), "line_$stamp.m4a")
        val done = withTimeoutOrNull(TimeoutMs) { transform(context, clipped, sources, out) } == true
        if (!done || !out.exists() || out.length() == 0L) {
            Timber.tag(TAG).w("No clip for ${line.song.id}: cutting ${start}..$end ms didn't finish")
            out.delete()
            return null
        }
        return out
    }

    // the song as something to read from the phone, and whether it's a file on storage: the imported or linked file itself,
    // or the song id when the cache or a download holds it whole
    private suspend fun onPhoneItem(context: Context, line: MiningLine): Pair<MediaItem, Boolean>? {
        val song = line.song
        // an imported song queued by its id alone has no file in its metadata, the library has it, the same way playback finds it
        val imported = song.localUri ?: if (song.id.startsWith("LOCAL_")) {
            line.service?.let { service -> withContext(Dispatchers.IO) { runCatching { service.database.song(song.id).first()?.song?.localUri }.getOrNull() } }
        } else {
            null
        }
        imported?.let { return MediaItem.Builder().setMediaId(song.id).setUri(it).build() to true }
        if (LocalLinks.isLinked(song.id)) {
            LocalLinks.playableFile(context, song.id, song)?.let {
                return MediaItem.Builder().setMediaId(song.id).setUri(it.uri).build() to true
            }
        }
        val service = line.service ?: return null
        return if (withContext(Dispatchers.IO) { service.holdsWholeSong(song.id) }) song.toMediaItem() to false else null
    }

    // the transformer wants the main thread; video is dropped so only the audio is decoded and written as aac
    private suspend fun transform(context: Context, item: MediaItem, sources: DataSource.Factory, out: File): Boolean =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                // hi-res files (24 or 32 bit flac, float) decode to audio the transformer refuses, it takes only 16 bit;
                // this brings them down to 16 bit and leaves 16 bit audio alone
                val edited = EditedMediaItem.Builder(item)
                    .setRemoveVideo(true)
                    .setEffects(Effects(listOf(ToInt16PcmAudioProcessor()), emptyList()))
                    .build()
                val composition = Composition.Builder(listOf(EditedMediaItemSequence.Builder(edited).build())).build()
                val loaders = DefaultAssetLoaderFactory(
                    context,
                    DefaultDecoderFactory.Builder(context).build(),
                    Clock.DEFAULT,
                    DefaultMediaSourceFactory(sources),
                    DataSourceBitmapLoader(context),
                )
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setAssetLoaderFactory(loaders)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            Timber.tag(TAG).w(exportException, "Couldn't cut the line's audio")
                            if (continuation.isActive) continuation.resume(false)
                        }
                    })
                    .build()
                try {
                    transformer.start(composition, out.path)
                } catch (e: Exception) {
                    Timber.tag(TAG).w(e, "Couldn't start cutting the line's audio")
                    if (continuation.isActive) continuation.resume(false)
                    return@suspendCancellableCoroutine
                }
                // cancel has to run on the main thread too, the timeout may fire from elsewhere
                continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
            }
        }
}
