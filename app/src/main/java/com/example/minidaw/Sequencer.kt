package com.example.minidaw

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

const val SR = 44100
const val STEPS = 16

/** Suara drum dibuat dari nol (sintesis), jadi nggak butuh file sample. */
object DrumSynth {
    fun openHat(): FloatArray = FloatArray((SR * 0.3).toInt()) { i ->
        val t = i.toDouble() / SR
        ((Random.nextFloat() * 2 - 1) * exp(-t * 12)).toFloat() * 0.4f
    }

    fun tom(): FloatArray {
        var phase = 0.0
        return FloatArray((SR * 0.3).toInt()) { i ->
            val t = i.toDouble() / SR
            phase += 2 * PI * (110 + 60 * exp(-t * 20)) / SR
            (sin(phase) * exp(-t * 9)).toFloat() * 0.9f
        }
    }

    fun bass808(): FloatArray {
        var phase = 0.0
        return FloatArray((SR * 0.6).toInt()) { i ->
            val t = i.toDouble() / SR
            phase += 2 * PI * (42 + 45 * exp(-t * 28)) / SR
            (Math.tanh(sin(phase) * 1.6) * exp(-t * 4.5)).toFloat() * 0.9f
        }
    }

    fun kick(): FloatArray {
        var phase = 0.0
        return FloatArray((SR * 0.35).toInt()) { i ->
            val t = i.toDouble() / SR
            phase += 2 * PI * (50 + 120 * exp(-t * 30)) / SR
            (sin(phase) * exp(-t * 8)).toFloat()
        }
    }

    fun snare(): FloatArray = FloatArray((SR * 0.2).toInt()) { i ->
        val t = i.toDouble() / SR
        val noise = Random.nextFloat() * 2 - 1
        ((noise * 0.7 + sin(2 * PI * 190 * t) * 0.3) * exp(-t * 20)).toFloat()
    }

    fun hat(): FloatArray = FloatArray((SR * 0.06).toInt()) { i ->
        val t = i.toDouble() / SR
        ((Random.nextFloat() * 2 - 1) * exp(-t * 70)).toFloat() * 0.5f
    }

    fun clap(): FloatArray = FloatArray((SR * 0.25).toInt()) { i ->
        val t = i.toDouble() / SR
        val burst = if (t < 0.03 && (t % 0.01) < 0.005) 1.0 else 0.0
        ((Random.nextFloat() * 2 - 1) * (burst + exp(-t * 25) * 0.6)).toFloat() * 0.6f
    }
}

private class Voice(val data: FloatArray) { var pos = 0 }

class Sequencer(private val sounds: List<FloatArray>) {
    @Volatile var bpm = 120
    @Volatile var playing = false
    @Volatile var currentStep = -1
    val pattern = Array(sounds.size) { BooleanArray(STEPS) }
    val muted = BooleanArray(sounds.size)
    private var thread: Thread? = null

    fun start() {
        if (playing) return
        playing = true
        thread = Thread { loop() }.also { it.start() }
    }

    fun stop() {
        playing = false
        thread?.join()
        currentStep = -1
    }

    private fun loop() {
        val minBuf = AudioTrack.getMinBufferSize(
            SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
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
                    .setSampleRate(SR)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track.play()

        val voices = mutableListOf<Voice>()
        var step = 0
        while (playing) {
            val stepSamples = (SR * 60.0 / bpm / 4).toInt() // 1 step = 1/16 note
            currentStep = step
            for (t in pattern.indices) if (pattern[t][step] && !muted[t]) voices.add(Voice(sounds[t]))

            val mix = FloatArray(stepSamples)
            val iter = voices.iterator()
            while (iter.hasNext()) {
                val v = iter.next()
                val n = min(stepSamples, v.data.size - v.pos)
                for (i in 0 until n) mix[i] += v.data[v.pos + i]
                v.pos += n
                if (v.pos >= v.data.size) iter.remove()
            }
            val out = ShortArray(stepSamples) { i ->
                (mix[i].coerceIn(-1f, 1f) * 0.7f * 32767).toInt().toShort()
            }
            track.write(out, 0, out.size)
            step = (step + 1) % STEPS
        }
        track.stop()
        track.release()
    }
}
