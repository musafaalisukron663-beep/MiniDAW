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

/** Perkiraan BPM lagu (0 kalau gagal). Panggil dari thread background. */
fun detectBpm(clip: AudioClip): Int {
    val ch = clip.channels
    val frames = clip.totalFrames
    val hop = 512
    val fps = clip.sampleRate.toDouble() / hop
    val startFrame = (frames * 0.2).toInt()
    val endFrame = min(frames, startFrame + clip.sampleRate * 90)
    val n = (endFrame - startFrame) / hop
    if (n < 300) return 0

    // 1) energi per potongan kecil
    val env = DoubleArray(n)
    for (i in 0 until n) {
        var sum = 0.0
        for (k in 0 until hop) {
            val base = (startFrame + i * hop + k) * ch
            var m = 0.0
            for (c in 0 until ch) m += clip.pcm[base + c]
            m /= ch * 32768.0
            sum += m * m
        }
        env[i] = Math.sqrt(sum / hop)
    }

    // 2) deteksi "pukulan" (kenaikan energi)
    val onset = DoubleArray(n)
    for (i in 1 until n) onset[i] = max(0.0, env[i] - env[i - 1])
    val mean = onset.average()
    for (i in onset.indices) onset[i] -= mean

    // 3) cari jarak pukulan yang paling sering berulang (autokorelasi)
    var bestScore = Double.NEGATIVE_INFINITY
    var bestBpm = 0.0
    var b = 70.0
    while (b <= 180.0) {
        val lag = 60.0 * fps / b
        val l0 = lag.toInt()
        val frac = lag - l0
        var s = 0.0
        for (i in 0 until n - l0 - 1) {
            s += onset[i] * (onset[i + l0] * (1 - frac) + onset[i + l0 + 1] * frac)
        }
        val octaves = Math.log(b / 120.0) / Math.log(2.0) / 0.8
        val prior = Math.exp(-0.5 * octaves * octaves)
        val score = s / (n - l0) * prior
        if (score > bestScore) {
            bestScore = score
            bestBpm = b
        }
        b += 0.5
    }
    return Math.round(bestBpm).toInt()
}

// ---------------------------------------------------------------
// Pemisah vokal kasar (tanpa AI): ambil bagian TENGAH stereo di
// rentang suara manusia (150 Hz - 6 kHz). Bass & kick tetap ada
// di instrumental.
// ---------------------------------------------------------------

class SplitResult(val vocal: AudioClip, val instrumental: AudioClip)

class Biquad(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a1: Double, private val a2: Double
) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x
        y2 = y1; y1 = y
        return y
    }

    companion object {
        fun lowpass(f: Double, sr: Int): Biquad {
            val w0 = 2 * Math.PI * f / sr
            val c = Math.cos(w0)
            val alpha = Math.sin(w0) / (2 * 0.7071)
            val a0 = 1 + alpha
            return Biquad(
                (1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0,
                -2 * c / a0, (1 - alpha) / a0
            )
        }

        fun highpass(f: Double, sr: Int): Biquad {
            val w0 = 2 * Math.PI * f / sr
            val c = Math.cos(w0)
            val alpha = Math.sin(w0) / (2 * 0.7071)
            val a0 = 1 + alpha
            return Biquad(
                (1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0,
                -2 * c / a0, (1 - alpha) / a0
            )
        }
    }
}

private fun toShort(v: Double): Short =
    v.coerceIn(-32768.0, 32767.0).toInt().toShort()

/** Harus stereo. Panggil dari thread background. */
fun splitVocal(clip: AudioClip, onProgress: (Int) -> Unit = {}): SplitResult {
    require(clip.channels == 2) { "Lagu harus stereo" }
    val sr = clip.sampleRate
    val frames = clip.totalFrames
    val hp = listOf(Biquad.highpass(150.0, sr), Biquad.highpass(150.0, sr))
    val lp = listOf(Biquad.lowpass(6000.0, sr), Biquad.lowpass(6000.0, sr))

    val vocal = ShortArray(frames)
    val inst = ShortArray(frames * 2)
    for (i in 0 until frames) {
        val l = clip.pcm[2 * i].toDouble()
        val r = clip.pcm[2 * i + 1].toDouble()
        var v = (l + r) * 0.5
        for (f in hp) v = f.process(v)
        for (f in lp) v = f.process(v)
        vocal[i] = toShort(v)
        inst[2 * i] = toShort(l - v)
        inst[2 * i + 1] = toShort(r - v)
        if (i % 500_000 == 0) onProgress((i.toLong() * 100 / frames).toInt())
    }
    return SplitResult(AudioClip(vocal, sr, 1), AudioClip(inst, sr, 2))
}
