package com.example.minidaw

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.PlaybackParams
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Hasil decode satu lagu: PCM 16-bit mentah (interleaved kalau stereo). */
class AudioClip(val pcm: ShortArray, val sampleRate: Int, val channels: Int) {
    val totalFrames: Int get() = pcm.size / channels
    val seconds: Int get() = totalFrames / sampleRate
}

object AudioDecoder {
    /** Baca mp3/m4a/wav/ogg/dll jadi PCM. Panggil dari thread background. */
    fun decode(ctx: Context, uri: Uri): AudioClip {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)

        var idx = -1
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) { idx = i; break }
        }
        require(idx >= 0) { "Bukan file audio" }

        ex.selectTrack(idx)
        val fmt = ex.getTrackFormat(idx)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()

        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var out = ShortArray(1 shl 20)
        var len = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        while (!outputDone) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o >= 0) {
                val buf = codec.getOutputBuffer(o)!!
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                val n = sb.remaining()
                if (len + n > out.size) out = out.copyOf(max(out.size * 2, len + n))
                sb.get(out, len, n)
                len += n
                codec.releaseOutputBuffer(o, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat
                sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        codec.stop()
        codec.release()
        ex.release()
        return AudioClip(out.copyOf(len), sr, ch)
    }
}

/** Pemutar lagu: play/pause, seek, dan ubah kecepatan (pitch tetap). */
class ClipPlayer(private val clip: AudioClip) {
    @Volatile var playing = false
    @Volatile var posFrames = 0
    @Volatile var speed = 1f
    private var thread: Thread? = null

    val totalFrames get() = clip.totalFrames

    fun play() {
        if (playing) return
        if (posFrames >= totalFrames) posFrames = 0
        playing = true
        thread = Thread { loop() }.also { it.start() }
    }

    fun pause() {
        playing = false
        thread?.join()
    }

    fun seekTo(frame: Int) {
        posFrames = frame.coerceIn(0, totalFrames)
    }

    private fun loop() {
        val mask = if (clip.channels == 1) AudioFormat.CHANNEL_OUT_MONO
        else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(
            clip.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(clip.sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(mask)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, 16384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()

        var lastSpeed = -1f
        val chunk = 2048 * clip.channels
        while (playing && posFrames < totalFrames) {
            if (speed != lastSpeed) {
                try {
                    track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
                } catch (_: Exception) {
                }
                lastSpeed = speed
            }
            val start = posFrames * clip.channels
            val n = min(chunk, clip.pcm.size - start)
            track.write(clip.pcm, start, n)
            posFrames += n / clip.channels
        }
        track.pause()
        track.flush()
        track.release()
        playing = false
    }
}
