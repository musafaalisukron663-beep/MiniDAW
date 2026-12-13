package com.example.minidaw

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        const val PICK_AUDIO = 42
    }

    private val names = listOf("Kick", "Snare", "Hat", "Open Hat", "Clap", "Tom", "808")
    private val accents = intArrayOf(
        Color.parseColor("#FF6D00"), Color.parseColor("#FFCA28"),
        Color.parseColor("#26C6DA"), Color.parseColor("#00E5A0"),
        Color.parseColor("#EC407A"), Color.parseColor("#7C4DFF"),
        Color.parseColor("#FF5252")
    )
    private val seq = Sequencer(
        listOf(
            DrumSynth.kick(), DrumSynth.snare(), DrumSynth.hat(), DrumSynth.openHat(),
            DrumSynth.clap(), DrumSynth.tom(), DrumSynth.bass808()
        )
    )
    private val handler = Handler(Looper.getMainLooper())
    private val cells = Array(names.size) { arrayOfNulls<View>(STEPS) }

    private val matchP = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrapP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val grey = Color.parseColor("#8B949E")

    private var player: ClipPlayer? = null
    private var speed = 1f
    private var songBpm = 0
    private var userSeeking = false
    private var lastDrawn = -2
    private var original: AudioClip? = null
    private var vocalClip: AudioClip? = null
    private var instClip: AudioClip? = null

    private lateinit var playBtn: Button
    private lateinit var songBtn: Button
    private lateinit var songLabel: TextView
    private lateinit var songBpmLabel: TextView
    private lateinit var songBar: SeekBar
    private lateinit var bpmBar: SeekBar
    private lateinit var bpmLabel: TextView
    private lateinit var speedBar: SeekBar
    private lateinit var speedLabel: TextView
    private lateinit var modeLabel: TextView

    private val ticker = object : Runnable {
        override fun run() {
            val cur = seq.currentStep
            if (cur != lastDrawn) {
                lastDrawn = cur
                repaintAll()
            }
            val p = player
            if (p != null) {
                songBtn.text = if (p.playing) "Pause lagu" else "Play lagu"
                if (!userSeeking && p.totalFrames > 0) {
                    songBar.progress = (p.posFrames.toLong() * 1000 / p.totalFrames).toInt()
                }
            }
            handler.postDelayed(this, 30)
        }
    }

    // ---------- helper tampilan ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun params(w: Int, h: Int, weight: Float = 0f, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }

    private fun makeButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(color, 10)
        setOnClickListener { onClick() }
    }

    private fun makeCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.parseColor("#1E2228"), 14)
        setPadding(dp(12), dp(12), dp(12), dp(14))
    }

    private fun makeText(s: String, size: Float = 14f, color: Int = Color.parseColor("#C9D1D9")) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
        }

    private fun listener(
        onStart: () -> Unit = {},
        onStop: () -> Unit = {},
        onUser: (Int) -> Unit
    ) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
            if (fromUser) onUser(p)
        }
        override fun onStartTrackingTouch(s: SeekBar?) = onStart()
        override fun onStopTrackingTouch(s: SeekBar?) = onStop()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- layar ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(36), dp(12), dp(24))
        }
        root.addView(makeText("Mini DAW", 26f, Color.WHITE))
        root.addView(makeText("Beat maker + mashup", 13f, grey))

        // ===== Kartu beat =====
        val beatCard = makeCard()
        root.addView(beatCard, params(matchP, wrapP, top = 14))
        beatCard.addView(makeText("BEAT", 12f, grey))

        playBtn = makeButton("Play beat", Color.parseColor("#2E7D32")) { toggleBeat() }
        val clearBtn = makeButton("Hapus pola", Color.parseColor("#455A64")) { clearPattern() }
        val ctrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrlRow.addView(playBtn, params(0, wrapP, 1f))
        ctrlRow.addView(clearBtn, params(0, wrapP, 1f))
        beatCard.addView(ctrlRow, params(matchP, wrapP, top = 6))

        bpmLabel = makeText("120 BPM", 16f, Color.WHITE)
        beatCard.addView(bpmLabel, params(matchP, wrapP, top = 10))
        bpmBar = SeekBar(this).apply {
            max = 140 // 60..200 BPM
            setOnSeekBarChangeListener(listener { p -> setBeatBpm(60 + p) })
        }
        beatCard.addView(bpmBar)

        beatCard.addView(
            makeText("Tap nama track = mute", 11f, Color.parseColor("#6E7681")),
            params(matchP, wrapP, top = 6)
        )
        for (t in names.indices) {
            val label = makeText(names[t], 13f, accents[t]).apply {
                setPadding(0, dp(10), 0, dp(4))
            }
            label.setOnClickListener {
                seq.muted[t] = !seq.muted[t]
                label.alpha = if (seq.muted[t]) 0.35f else 1f
            }
            beatCard.addView(label)

            val trackRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (s in 0 until STEPS) {
                val cell = View(this)
                cell.background = rounded(Color.parseColor("#2B2F36"), 4)
                cell.layoutParams = LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                    setMargins(dp(1), 0, dp(1), 0)
                }
                cell.setOnClickListener {
                    seq.pattern[t][s] = !seq.pattern[t][s]
                    paintCell(t, s, seq.currentStep)
                }
                cells[t][s] = cell
                trackRow.addView(cell)
            }
            beatCard.addView(trackRow, params(matchP, wrapP))
        }

        // ===== Kartu lagu =====
        val songCard = makeCard()
        root.addView(songCard, params(matchP, wrapP, top = 12))
        songCard.addView(makeText("LAGU / MASHUP", 12f, grey))
        songCard.addView(
            makeButton("Import lagu", Color.parseColor("#1565C0")) { pickSong() },
            params(matchP, wrapP, top = 6)
        )
        songLabel = makeText("Belum ada lagu", 13f)
        songCard.addView(songLabel, params(matchP, wrapP, top = 6))

        songBtn = makeButton("Play lagu", Color.parseColor("#2E7D32")) { toggleSong() }
        songCard.addView(songBtn, params(matchP, wrapP, top = 6))

        songBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(
                listener(onStart = { userSeeking = true }, onStop = { userSeeking = false }) { p ->
                    val pl = player
                    if (pl != null) pl.seekTo((p.toLong() * pl.totalFrames / 1000).toInt())
                }
            )
        }
        songCard.addView(songBar)

        speedLabel = makeText("Kecepatan: 1.00x", 13f)
        songCard.addView(speedLabel, params(matchP, wrapP, top = 8))
        speedBar = SeekBar(this).apply {
            max = 100 // 0.5x .. 1.5x
            setOnSeekBarChangeListener(listener { p -> setSpeed(0.5f + p / 100f) })
        }
        songCard.addView(speedBar)

        songBpmLabel = makeText("BPM lagu: -", 16f, Color.WHITE)
        val bpmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        bpmRow.addView(songBpmLabel, params(0, wrapP, 1f))
        bpmRow.addView(makeButton("½", Color.parseColor("#455A64")) { adjustSongBpm(0.5) })
        bpmRow.addView(makeButton("×2", Color.parseColor("#455A64")) { adjustSongBpm(2.0) })
        songCard.addView(bpmRow, params(matchP, wrapP, top = 10))

        modeLabel = makeText("Sumber: Asli", 13f)
        songCard.addView(modeLabel, params(matchP, wrapP, top = 12))
        songCard.addView(
            makeButton("Pisahin vokal", Color.parseColor("#AD1457")) { separateVocal() },
            params(matchP, wrapP, top = 4)
        )
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modeRow.addView(makeButton("Asli", Color.parseColor("#37474F")) { switchMode(0) }, params(0, wrapP, 1f))
        modeRow.addView(makeButton("Acapella", Color.parseColor("#37474F")) { switchMode(1) }, params(0, wrapP, 1f))
        modeRow.addView(makeButton("Instrumental", Color.parseColor("#37474F")) { switchMode(2) }, params(0, wrapP, 1f))
        songCard.addView(modeRow, params(matchP, wrapP, top = 4))

        val syncRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        syncRow.addView(
            makeButton("Beat ikut lagu", Color.parseColor("#6A1B9A")) { beatFollowSong() },
            params(0, wrapP, 1f)
        )
        syncRow.addView(
            makeButton("Lagu ikut beat", Color.parseColor("#6A1B9A")) { songFollowBeat() },
            params(0, wrapP, 1f)
        )
        songCard.addView(syncRow, params(matchP, wrapP, top = 6))

        songCard.addView(
            makeButton("Play beat + lagu", Color.parseColor("#E65100")) { playAll() },
            params(matchP, wrapP, top = 6)
        )

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D1117"))
            addView(root)
        })

        setBeatBpm(120)
        setSpeed(1f)
        repaintAll()
    }

    // ---------- aksi ----------

    private fun setBeatBpm(v: Int) {
        val b = v.coerceIn(60, 200)
        seq.bpm = b
        bpmBar.progress = b - 60
        bpmLabel.text = "$b BPM"
    }

    private fun setSpeed(v: Float) {
        speed = v.coerceIn(0.5f, 1.5f)
        player?.speed = speed
        speedBar.progress = Math.round((speed - 0.5f) * 100)
        speedLabel.text = "Kecepatan: " + String.format("%.2f", speed) + "x"
    }

    private fun toggleBeat() {
        if (seq.playing) {
            seq.stop()
            playBtn.text = "Play beat"
        } else {
            seq.start()
            playBtn.text = "Stop beat"
        }
    }

    private fun clearPattern() {
        for (t in names.indices) for (s in 0 until STEPS) seq.pattern[t][s] = false
        repaintAll()
    }

    private fun toggleSong() {
        val p = player
        if (p == null) {
            toast("Import lagu dulu")
            return
        }
        if (p.playing) p.pause() else p.play()
    }

    private fun playAll() {
        val p = player
        if (p == null) {
            toast("Import lagu dulu")
            return
        }
        if (!seq.playing) {
            seq.start()
            playBtn.text = "Stop beat"
        }
        if (!p.playing) p.play()
    }

    private fun pickSong() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        startActivityForResult(i, PICK_AUDIO)
    }

    private fun updateSongBpmLabel() {
        songBpmLabel.text = if (songBpm > 0) "BPM lagu: $songBpm" else "BPM lagu: -"
    }

    private fun adjustSongBpm(factor: Double) {
        if (songBpm <= 0) {
            toast("BPM lagu belum kedeteksi")
            return
        }
        songBpm = Math.round(songBpm * factor).toInt().coerceIn(40, 300)
        updateSongBpmLabel()
    }

    private fun beatFollowSong() {
        if (songBpm <= 0) {
            toast("BPM lagu belum kedeteksi")
            return
        }
        setBeatBpm(songBpm)
        if (songBpm < 60 || songBpm > 200) toast("BPM beat dibatasi 60 sampai 200")
    }

    private fun songFollowBeat() {
        if (songBpm <= 0) {
            toast("BPM lagu belum kedeteksi")
            return
        }
        val target = seq.bpm.toFloat() / songBpm
        setSpeed(target)
        if (target < 0.5f || target > 1.5f) toast("Kecepatan dibatasi 0.5x sampai 1.5x")
    }

    private fun separateVocal() {
        val clip = original
        if (clip == null) {
            toast("Import lagu dulu")
            return
        }
        if (clip.channels != 2) {
            toast("Lagu harus stereo")
            return
        }
        modeLabel.text = "Memisahkan vokal..."
        Thread {
            try {
                val res = splitVocal(clip) { pct ->
                    runOnUiThread { modeLabel.text = "Memisahkan vokal... $pct%" }
                }
                runOnUiThread {
                    if (original === clip) {
                        vocalClip = res.vocal
                        instClip = res.instrumental
                        modeLabel.text = "Selesai. Pilih sumber: Asli / Acapella / Instrumental"
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { modeLabel.text = "Gagal pisahin: ${e.message}" }
            }
        }.start()
    }

    private fun switchMode(m: Int) {
        val clip = when (m) {
            0 -> original
            1 -> vocalClip
            else -> instClip
        }
        if (clip == null) {
            toast(if (original == null) "Import lagu dulu" else "Pisahin vokal dulu")
            return
        }
        val old = player
        val wasPlaying = old != null && old.playing
        old?.pause()
        val pos = old?.posFrames ?: 0
        val np = ClipPlayer(clip)
        np.speed = speed
        np.seekTo(pos)
        player = np
        modeLabel.text = "Sumber: " + listOf("Asli", "Acapella", "Instrumental")[m]
        if (wasPlaying) np.play()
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
                    original = clip
                    vocalClip = null
                    instClip = null
                    modeLabel.text = "Sumber: Asli"
                    songBpm = 0
                    updateSongBpmLabel()
                    songLabel.text = "Siap: ${clip.seconds} detik. Menghitung BPM..."
                }
                val bpm = detectBpm(clip)
                runOnUiThread {
                    songBpm = bpm
                    updateSongBpmLabel()
                    songLabel.text = "Siap: ${clip.seconds} detik, ${clip.sampleRate} Hz"
                    if (bpm == 0) toast("BPM nggak kedeteksi")
                }
            } catch (e: Throwable) {
                runOnUiThread { songLabel.text = "Gagal: ${e.message}" }
            }
        }.start()
    }

    // ---------- gambar kotak step ----------

    private fun paintCell(t: Int, s: Int, cur: Int) {
        val on = seq.pattern[t][s]
        val color = when {
            on && s == cur -> Color.WHITE
            on -> accents[t]
            s == cur -> Color.parseColor("#6B7684")
            s % 4 == 0 -> Color.parseColor("#3A4049")
            else -> Color.parseColor("#2B2F36")
        }
        (cells[t][s]?.background as? GradientDrawable)?.setColor(color)
    }

    private fun repaintAll() {
        val cur = seq.currentStep
        for (t in names.indices) for (s in 0 until STEPS) paintCell(t, s, cur)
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
