package com.cinemaflow.pro

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteOrder
import kotlin.math.sqrt

fun readClip(context: Context, uri: Uri): Clip? = runCatching {
    val retriever = MediaMetadataRetriever()
    val ms = try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
    } finally {
        retriever.release()
    }
    val name = context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
    Clip(uri.toString(), name ?: "clip", ms)
}.getOrNull()

/** Decodes audio between [fromMs] and [toMs] into RMS windows. Null if there is no audio. */
suspend fun envelope(context: Context, uri: String, fromMs: Long, toMs: Long): FloatArray? =
    withContext(Dispatchers.Default) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, Uri.parse(uri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            } ?: return@withContext null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            extractor.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val size = ((toMs - fromMs) / Magic.WINDOW_MS).toInt()
            val sums = DoubleArray(size)
            val counts = IntArray(size)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false

            while (true) {
                ensureActive()
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val read = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (read < 0 || extractor.sampleTime > toMs * 1000) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(i, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val out = decoder.outputFormat
                    rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val floats = if (isFloat) buffer.asFloatBuffer() else null
                    val shorts = if (isFloat) null else buffer.asShortBuffer()
                    val samples = floats?.remaining() ?: shorts!!.remaining()
                    for (s in 0 until samples) {
                        val us = info.presentationTimeUs + (s / channels) * 1_000_000L / rate
                        val w = Math.floorDiv(us - fromMs * 1000, Magic.WINDOW_MS * 1000).toInt()
                        if (w !in 0 until size) continue
                        val v = floats?.get(s) ?: (shorts!!.get(s) / 32768f)
                        sums[w] += (v * v).toDouble()
                        counts[w]++
                    }
                    decoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            FloatArray(size) { if (counts[it] == 0) 0f else sqrt(sums[it] / counts[it]).toFloat() }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

object Store {
    private fun prefs(context: Context) = context.getSharedPreferences("project", Context.MODE_PRIVATE)

    fun save(context: Context, project: Project) {
        val clips = JSONArray()
        project.clips.forEach {
            clips.put(
                JSONObject()
                    .put("id", it.id).put("uri", it.uri).put("name", it.name)
                    .put("source", it.sourceMs).put("in", it.inMs).put("out", it.outMs)
                    .put("speed", it.speed.toDouble()).put("volume", it.volume.toDouble())
                    .put("look", it.look.name).put("caption", it.caption)
            )
        }
        val json = JSONObject().put("clips", clips).put("aspect", project.aspect.name)
        project.music?.let { json.put("music", it) }
        prefs(context).edit().putString("json", json.toString()).apply()
    }

    fun load(context: Context): Project = runCatching {
        val json = JSONObject(prefs(context).getString("json", null)!!)
        val clips = json.getJSONArray("clips")
        Project(
            clips = List(clips.length()) { i ->
                val c = clips.getJSONObject(i)
                Clip(
                    uri = c.getString("uri"), name = c.getString("name"), sourceMs = c.getLong("source"),
                    inMs = c.getLong("in"), outMs = c.getLong("out"),
                    speed = c.getDouble("speed").toFloat(), volume = c.getDouble("volume").toFloat(),
                    look = Look.valueOf(c.getString("look")), caption = c.getString("caption"),
                    id = c.getString("id")
                )
            },
            music = if (json.has("music")) json.getString("music") else null,
            aspect = Aspect.valueOf(json.getString("aspect"))
        )
    }.getOrDefault(Project())
}
