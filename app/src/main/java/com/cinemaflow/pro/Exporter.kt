package com.cinemaflow.pro

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.SpannableString
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun mediaItem(clip: Clip): MediaItem = MediaItem.Builder()
    .setUri(clip.uri)
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clip.inMs)
            .setEndPositionMs(clip.outMs)
            .build()
    )
    .build()

/** Hardware accelerated export through Media3 Transformer. */
@OptIn(UnstableApi::class)
object Exporter {

    private fun volume(level: Float) = ChannelMixingAudioProcessor().apply {
        for (inputs in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.create(inputs, 2).scaleBy(level))
    }

    private fun edited(clip: Clip, aspect: Aspect): EditedMediaItem {
        val audio = mutableListOf<AudioProcessor>()
        val video = mutableListOf<Effect>()
        if (clip.speed != 1f) {
            audio.add(SonicAudioProcessor().apply { setSpeed(clip.speed) })
            video.add(SpeedChangeEffect(clip.speed))
        }
        audio.add(volume(clip.volume))
        when (clip.look) {
            Look.NONE -> Unit
            Look.CINEMATIC -> video.add(Contrast(0.15f))
            Look.WARM -> video.add(RgbAdjustment.Builder().setRedScale(1.1f).setBlueScale(0.9f).build())
            Look.COOL -> video.add(RgbAdjustment.Builder().setRedScale(0.9f).setBlueScale(1.1f).build())
            Look.MONO -> video.add(RgbFilter.createGrayscaleFilter())
        }
        video.add(Presentation.createForWidthAndHeight(aspect.width, aspect.height, Presentation.LAYOUT_SCALE_TO_FIT))
        if (clip.caption.isNotBlank()) {
            val position = OverlaySettings.Builder().setBackgroundFrameAnchor(0f, -0.7f).build()
            val text = TextOverlay.createStaticTextOverlay(SpannableString(clip.caption), position)
            video.add(OverlayEffect(ImmutableList.of<TextureOverlay>(text)))
        }
        return EditedMediaItem.Builder(mediaItem(clip)).setEffects(Effects(audio, video)).build()
    }

    private fun composition(project: Project): Composition {
        val sequences = mutableListOf(EditedMediaItemSequence(project.clips.map { edited(it, project.aspect) }))
        project.music?.let {
            val music = EditedMediaItem.Builder(MediaItem.fromUri(it))
                .setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(volume(0.6f)), emptyList<Effect>()))
                .build()
            sequences.add(EditedMediaItemSequence(listOf(music), /* isLooping = */ true))
        }
        return Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true) // clips without sound get silence
            .build()
    }

    /** Returns where the video was saved. */
    suspend fun export(context: Context, project: Project, onProgress: (Int) -> Unit): String {
        require(project.clips.isNotEmpty()) { "nothing to export" }
        val temp = File(context.cacheDir, "export.mp4").apply { delete() }
        try {
            withContext(Dispatchers.Main) { transform(context, composition(project), temp, onProgress) }
            return withContext(Dispatchers.IO) { publish(context, temp) }
        } finally {
            temp.delete()
        }
    }

    private suspend fun transform(context: Context, composition: Composition, out: File, onProgress: (Int) -> Unit) =
        kotlinx.coroutines.coroutineScope {
            var transformer: Transformer? = null
            val poll = launch {
                val holder = ProgressHolder()
                while (true) {
                    delay(300)
                    if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress)
                    }
                }
            }
            suspendCancellableCoroutine<Unit> { cont ->
                val t = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            cont.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            cont.resumeWithException(exportException)
                        }
                    })
                    .build()
                transformer = t
                cont.invokeOnCancellation { android.os.Handler(context.mainLooper).post { t.cancel() } }
                t.start(composition, out.absolutePath)
            }
            poll.cancel()
        }

    private fun publish(context: Context, file: File): String {
        val name = "gareeb_${System.currentTimeMillis()}.mp4"
        if (Build.VERSION.SDK_INT < 29) {
            val target = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
            file.copyTo(target)
            return target.absolutePath
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/gareeb")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        try {
            resolver.openOutputStream(uri)!!.use { output -> file.inputStream().use { it.copyTo(output) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return "Movies/gareeb/$name"
    }
}
