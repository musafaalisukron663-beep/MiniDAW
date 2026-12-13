package com.example.minidaw

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        const val PICK_AUDIO = 42
    }

    private val names = listOf("Kick", "Snare", "Hat", "Clap")
    private val seq = Sequencer(
        listOf(DrumSynth.kick(), DrumSynth.snare(), DrumSynth.hat(), DrumSynth.clap())
    )
    private val handler = Handler(Looper.getMainLooper())
    private val cells = Array(names.size) { arrayOfNulls<View>(STEPS) }

    private var player: ClipPlayer? = null
    private var speed = 1f
    private var userSeeking = false

    private lateinit var playBtn: Button
    private lateinit var songBtn: Button
    private lateinit var songLabel: TextView
    private lateinit var songBar: SeekBar

    private val ticker = object : Runnable {
        override fun run() {
            repaint()
            val p = player
            if (p != null) {
                songBtn.text = if (p.playing) "Pause" else "Play lagu"
                if (!userSeeking && p.totalFrames > 0) {
                    songBar.progress = (p.posFrames.toLong() * 1000 / p.totalFrames).toInt()
                }
            }
            handler.postDelayed(this, 30)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(36), dp(12), dp(24))
        }

        root.addView(TextView(this).apply { text = "Mini DAW"; textSize = 22f })

        // ---------- Sequencer ----------
        val bpmLabel = TextView(this).apply { text = "  120 BPM" }
        playBtn = Button(this).apply {
            text = "Play beat"
            setOnClickListener {
                if (seq.playing) { seq.stop(); text = "Play beat" }
                else { seq.start(); text = "Stop beat" }
            }
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(playBtn)
            addView(bpmLabel)
        })
        root.addView(SeekBar(this).apply {
            max = 140 // 60..200 BPM
            progress = 60
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    seq.bpm = 60 + p
                    bpmLabel.text = "  ${60 + p} BPM"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        for (t in names.indices) {
            root.addView(TextView(this).apply {
                text = names[t]
                setPadding(0, dp(10), 0, dp(4))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (s in 0 until STEPS) {
                val cell = View(this)
                val lp = LinearLayout.LayoutParams(0, dp(34), 1f)
                lp.setMargins(dp(1), 0, dp(1), 0)
                cell.layoutParams = lp
                cell.setOnClickListener {
                    seq.pattern[t][s] = !seq.pattern[t][s]
                    repaint()
                }
                cells[t][s] = cell
                row.addView(cell)
            }
            root.addView(
                row,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        // ---------- Lagu ----------
        root.addView(TextView(this).apply {
            text = "Lagu / Acapella"
            textSize = 18f
            setPadding(0, dp(28), 0, dp(4))
        })
        songLabel = TextView(this).apply { text = "Belum ada lagu" }
        root.addView(Button(this).apply {
            text = "Import lagu"
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(i, PICK_AUDIO)
            }
        })
        root.addView(songLabel)

        songBtn = Button(this).apply {
            text = "Play lagu"
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.playing) p.pause() else p.play()
            }
        }
        root.addView(songBtn)

        songBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val pl = player ?: return
                        pl.seekTo((p.toLong() * pl.totalFrames / 1000).toInt())
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) { userSeeking = true }
                override fun onStopTrackingTouch(s: SeekBar?) { userSeeking = false }
            })
        }
        root.addView(songBar)

        val speedLabel = TextView(this).apply { text = "Kecepatan: 1.00x" }
        root.addView(speedLabel)
        root.addView(SeekBar(this).apply {
            max = 100 // 0.5x .. 1.5x
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    speed = 0.5f + p / 100f
                    player?.speed = speed
                    speedLabel.text = "Kecepatan: " + String.format("%.2f", speed) + "x"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        setContentView(ScrollView(this).apply { addView(root) })
        repaint()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_AUDIO || resultCode != RESULT_OK) return
        val uri = data?.data ?: return

        songLabel.text = "Loading lagu..."
        Thread {
            try {
                val clip = AudioDecoder.decode(this, uri)
                runOnUiThread {
                    player?.pause()
                    player = ClipPlayer(clip).also { it.speed = speed }
                    songLabel.text = "Siap: ${clip.seconds} detik, ${clip.sampleRate} Hz"
                }
            } catch (e: Throwable) {
                runOnUiThread { songLabel.text = "Gagal: ${e.message}" }
            }
        }.start()
    }

    private fun repaint() {
        val cur = seq.currentStep
        for (t in names.indices) for (s in 0 until STEPS) {
            val on = seq.pattern[t][s]
            val color = when {
                on && s == cur -> Color.parseColor("#FFB300")
                on -> Color.parseColor("#FF6D00")
                s == cur -> Color.parseColor("#90A4AE")
                s % 4 == 0 -> Color.parseColor("#546E7A")
                else -> Color.parseColor("#37474F")
            }
            cells[t][s]?.setBackgroundColor(color)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onStop() {
        super.onStop()
        seq.stop()
        player?.pause()
        playBtn.text = "Play beat"
    }
}
