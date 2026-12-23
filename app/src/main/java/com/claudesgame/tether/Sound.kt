package com.claudesgame.tether

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Sound effects are synthesized in code at startup. Music: three variations of the theme in res/raw
 *  (menu, climb, and danger, which plays in sync with climb and fades in as the void gets close). */
class Sound(private val context: Context) {
    var enabled = true
        set(v) {
            field = v
            if (!v) rumble(0f)
        }
    var sfxVol = 0.8f
    var musicOn = true
        set(v) { field = v; syncMusic() }
    var musicVol = 0.7f
        set(v) { field = v; applyVolumes() }
    private var menuP: MediaPlayer? = null
    private var climbP: MediaPlayer? = null
    private var dangerP: MediaPlayer? = null
    private var hostPaused = false
    // current (smoothed) and target levels for each track
    private var lvMenu = 0f; private var lvClimb = 0f; private var lvDanger = 0f
    private var tgMenu = 1f; private var tgClimb = 0f; private var tgDanger = 0f
    private var dangerSm = 0f

    private fun make(res: Int) = MediaPlayer.create(context, res)?.apply { isLooping = true; setVolume(0f, 0f) }

    private fun syncMusic() {
        val play = musicOn && !hostPaused
        if (play) {
            if (menuP == null) menuP = make(R.raw.music_menu)
            if (climbP == null) climbP = make(R.raw.music_climb)
            if (dangerP == null) dangerP = make(R.raw.music_danger)
            for (p in listOf(menuP, climbP, dangerP)) p?.let { if (!it.isPlaying) it.start() }
            applyVolumes()
        } else {
            for (p in listOf(menuP, climbP, dangerP)) p?.let { if (it.isPlaying) it.pause() }
        }
    }

    private fun applyVolumes() {
        val v = musicVol
        menuP?.setVolume(lvMenu * v, lvMenu * v)
        climbP?.setVolume(lvClimb * v, lvClimb * v)
        dangerP?.setVolume(lvDanger * v, lvDanger * v)
    }

    /** Every climb starts the climb and danger tracks together from bar 1, so they stay in sync. */
    fun restartRun() {
        if (!musicOn || hostPaused) return
        climbP?.seekTo(0); dangerP?.seekTo(0)
        climbP?.let { if (!it.isPlaying) it.start() }
        dangerP?.let { if (!it.isPlaying) it.start() }
    }

    /** scene: 0 menu, 1 run, 2 pause, 3 game over; danger 0..1. Call every frame. */
    fun musicTick(dt: Float, scene: Int, danger: Float) {
        dangerSm += (danger - dangerSm) * min(1f, dt * 3f)
        val run = when (scene) { 1 -> 1f; 2 -> 0.55f; 3 -> 0.6f; else -> 0f }
        val d = if (scene == 3) 0f else dangerSm
        tgMenu = if (scene == 0) 1f else 0f
        tgClimb = run * (1f - 0.35f * d)
        tgDanger = run * d
        val k = min(1f, dt * 2.5f)
        val nm = lvMenu + (tgMenu - lvMenu) * k
        val nc = lvClimb + (tgClimb - lvClimb) * k
        val nd = lvDanger + (tgDanger - lvDanger) * min(1f, dt * 4f)
        if (abs(nm - lvMenu) + abs(nc - lvClimb) + abs(nd - lvDanger) > 0.002f) {
            lvMenu = nm; lvClimb = nc; lvDanger = nd
            applyVolumes()
        }
    }

    fun startMusic() = syncMusic()
    fun hostPause() { hostPaused = true; syncMusic(); rumble(0f) }
    fun hostResume() { hostPaused = false; syncMusic() }

    private val pool = SoundPool.Builder()
        .setMaxStreams(8)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val ids = HashMap<String, Int>()
    private var rumbleStream = 0
    private val rate = 22050
    private val twoPi = (2 * PI).toFloat()

    init {
        val dir = context.cacheDir
        val noise = Random(9)
        fun sweep(t: Float, d: Float, f0: Float, f1: Float) = sin(twoPi * (f0 * t + (f1 - f0) * t * t / (2f * d)))
        fun n() = noise.nextFloat() * 2f - 1f

        make(dir, "grab", 0.09f) { t -> (sweep(t, 0.09f, 900f, 250f) * 0.6f + n() * 0.25f) * exp(-t * 40f) }
        make(dir, "release", 0.15f) { t -> (n() * 0.22f + sweep(t, 0.15f, 300f, 620f) * 0.18f) * sin(PI.toFloat() * t / 0.15f) }
        make(dir, "spark", 0.35f) { t -> (sin(twoPi * 1318f * t) + 0.6f * sin(twoPi * 1976f * t)) * exp(-t * 9f) * 0.35f }
        make(dir, "snap", 0.16f) { t -> n() * exp(-t * 25f) * 0.7f + sweep(t, 0.16f, 400f, 100f) * 0.3f * exp(-t * 20f) }
        make(dir, "boost", 0.18f) { t -> sweep(t, 0.18f, 300f, 1400f) * (1f - t / 0.18f) * 0.5f }
        make(dir, "death", 0.8f) { t -> sweep(t, 0.8f, 220f, 50f) * exp(-t * 3f) * 0.6f + n() * exp(-t * 4f) * 0.3f }
        make(dir, "milestone", 0.6f) { t -> (sin(twoPi * 880f * t) + 0.5f * sin(twoPi * 1320f * t)) * exp(-t * 5f) * 0.32f }
        make(dir, "click", 0.04f) { t -> sin(twoPi * 1200f * t) * exp(-t * 80f) * 0.4f }
        // one-second loop: whole numbers of cycles so it repeats seamlessly
        make(dir, "rumble", 1.0f) { t ->
            (0.5f * sin(twoPi * 45f * t) + 0.3f * sin(twoPi * 62f * t) + 0.2f * sin(twoPi * 31f * t)) *
                (0.8f + 0.2f * sin(twoPi * 2f * t))
        }
    }

    private fun make(dir: File, name: String, dur: Float, gen: (Float) -> Float) {
        val n = (dur * rate).toInt()
        val pcm = ShortArray(n) { (gen(it.toFloat() / rate).coerceIn(-1f, 1f) * 32767f * 0.85f).toInt().toShort() }
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + n * 2); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(rate); bb.putInt(rate * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(n * 2)
        for (s in pcm) bb.putShort(s)
        val f = File(dir, "snd_$name.wav")
        FileOutputStream(f).use { it.write(bb.array()) }
        ids[name] = pool.load(f.path, 1)
    }

    fun play(name: String, vol: Float = 1f, pitch: Float = 1f) {
        if (!enabled) return
        val id = ids[name] ?: return
        val v = vol * sfxVol
        pool.play(id, v, v, 1, 0, pitch.coerceIn(0.5f, 2f))
    }

    /** Low hum that grows as the void gets close; 0 turns it off. */
    fun rumble(level: Float) {
        val l = if (enabled) level.coerceIn(0f, 1f) else 0f
        if (l > 0.01f) {
            if (rumbleStream == 0) {
                val id = ids["rumble"] ?: return
                rumbleStream = pool.play(id, 0f, 0f, 0, -1, 1f)
            }
            if (rumbleStream != 0) pool.setVolume(rumbleStream, l * sfxVol, l * sfxVol)
        } else if (rumbleStream != 0) {
            pool.stop(rumbleStream)
            rumbleStream = 0
        }
    }

    fun release() {
        for (p in listOf(menuP, climbP, dangerP)) p?.release()
        menuP = null; climbP = null; dangerP = null
        pool.release()
    }
}
