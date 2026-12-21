package com.claudesgame.tether

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Tether: hold to rope onto the nearest star, swing, release to fling upward.
 * World is 100 units wide; y grows downward, so climbing means y decreasing. 5 units = 1 m.
 */
class GameView(context: Context) : View(context) {

    private enum class St { MENU, SCORES, PLAY, PAUSE, OVER }
    private enum class AK { NORMAL, MOVER, FRAGILE, BOOST }

    private class Anchor(val bx: Float, val y: Float, val kind: AK, val amp: Float, val spd: Float, val ph: Float) {
        var broken = false
        fun x(t: Float) = if (kind == AK.MOVER) bx + sin(t * spd + ph) * amp else bx
    }

    private class Spark(val x: Float, val y: Float) {
        var taken = false
    }

    private class Particle(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val color: Int)
    private class Btn(val r: RectF, val action: () -> Unit)
    private class Diff(val name: String, val voidMul: Float, val gapMul: Float, val hazardMul: Float)
    private class Entry(val score: Int, val meters: Int, val sparks: Int, val startM: Int, val day: Long)

    /** A recorded run: seed + start rebuild the same sky; data holds x, y, ropeX, ropeY per sample. */
    private class Ghost(val seed: Long, val startM: Int, val score: Int, val meters: Int, val data: FloatArray) {
        val n get() = data.size / 4
    }

    companion object {
        const val W = 100f
        const val G = 120f
        const val RANGE = 40f
        const val REEL = 10f
        const val LMIN = 10f
        const val LMAX = 46f
        const val ROPE_SPEED = 90f
        const val DRAG_GAIN = 0.9f
        const val PUMP = 40f
        const val VMAX = 260f
        const val ZIP_K = 18f
        const val ZIP_TIME = 0.7f
        const val STEP = 1f / 240f
        const val ORB_R = 2.6f
        const val FRAGILE_TIME = 1.1f
        const val TRAIL = 40
        const val UNITS_PER_M = 5f
        const val COMBO_WINDOW = 1.3f
        const val GHOST_DT = 1f / 30f   // ghost sample interval

        val WARM = Color.rgb(255, 179, 71)
        val INK = Color.rgb(246, 240, 230)
        val MUTED = Color.rgb(176, 168, 200)
        val VOID = Color.rgb(200, 110, 255)
        val PANEL = Color.argb(225, 16, 12, 34)

        private val DIFFS = arrayOf(
            Diff("Easy", 0.7f, 0.9f, 0.5f),
            Diff("Normal", 1f, 1f, 1f),
            Diff("Hard", 1.3f, 1.1f, 1.6f),
        )

        // sky colours (top, middle, bottom) by height in metres
        private val SKY_M = floatArrayOf(0f, 200f, 450f, 800f)
        private val SKY = arrayOf(
            intArrayOf(Color.rgb(24, 28, 70), Color.rgb(90, 50, 110), Color.rgb(210, 110, 90)),
            intArrayOf(Color.rgb(8, 22, 40), Color.rgb(22, 26, 60), Color.rgb(40, 20, 62)),
            intArrayOf(Color.rgb(4, 16, 26), Color.rgb(10, 30, 40), Color.rgb(20, 18, 48)),
            intArrayOf(Color.rgb(2, 2, 8), Color.rgb(12, 6, 26), Color.rgb(26, 8, 40)),
        )
    }

    private val prefs = context.getSharedPreferences("tether", Context.MODE_PRIVATE)
    private val dp = resources.displayMetrics.density
    private val sound = Sound(context)
    private val version: String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private var st = St.MENU
    private var stT = 0f
    private var diff = prefs.getInt("diff", 1).coerceIn(0, 2)
    private var startM = 0
    private var scoresTab = diff
    private var seed = 0L
    private var rnd = Random(1)          // world generation only, so a seed always rebuilds the same sky
    private val fx = Random(System.nanoTime()) // particles and shake
    private var racing = false           // menu toggle: race the best run's ghost
    private var ghost: Ghost? = null
    private var ghostOn = false          // this run is racing a ghost
    private var rec = FloatArray(4096)
    private var recN = 0
    private var recT = 0f
    private val anchors = ArrayList<Anchor>()
    private val sparks = ArrayList<Spark>()
    private val particles = ArrayList<Particle>()
    private val buttons = ArrayList<Btn>()

    private var genX = 50f
    private var genY = -20f

    // orb and rope
    private var x = 50f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var att: Anchor? = null
    private var attT = 0f
    private var ropeL = 0f
    private var zipTo = 0f
    private var lastAnchor: Anchor? = null
    private var lastAnchorUntil = 0f
    private var holding = false
    private var touchY = 0f
    private var ctrlY = 0f
    private var baseL = 0f
    private var ctrl = false

    // run state
    private var t = 0f
    private var acc = 0f
    private var lastNs = 0L
    private var voidY = 120f
    private var best = 0f          // highest point this run, in world units (positive = up)
    private var sparkCount = 0
    private var sparkPts = 0
    private var bonusPts = 0
    private var combo = 0
    private var bestCombo = 0
    private var lastRelease = -10f
    private var airborne = false
    private var nextMilestone = 100
    private var lastRank = 0
    private var newBest = false

    // camera and effects
    private var camY = -110f
    private var camX = 0f
    private var shake = 0f
    private var sc = 1f
    private val trail = FloatArray(TRAIL * 2)
    private var trailN = 0
    private var trailHead = 0

    // tutorial: 0 hold, 1 slide, 2 let go, 3 done
    private var tut = if (prefs.getBoolean("tutDone", false)) 3 else 0
    private var tutT = 0f

    private val stars = FloatArray(200 * 3).also {
        val r = Random(3)
        for (i in 0 until 200) {
            it[i * 3] = r.nextFloat(); it[i * 3 + 1] = r.nextFloat(); it[i * 3 + 2] = r.nextFloat()
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private var orbGlow: Shader? = null
    private val voidPath = Path()
    private val starPath = Path()
    private val bandPath = Path()
    private val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())

    private var menuGhost: Ghost? = null

    init {
        sound.enabled = prefs.getBoolean("sound", true)
        racing = prefs.getBoolean("race", false)
        menuGhost = loadGhost(diff)
        startM = maxStart()
        setupDemo()
    }

    // ------------------------------------------------------------ persistence

    private fun maxReached(d: Int) = prefs.getInt("maxM_$d", 0)
    private fun checkpoints(d: Int): List<Int> = (0..(maxReached(d) / 100)).map { it * 100 }
    private fun maxStart() = checkpoints(diff).last()

    private fun loadScores(d: Int): MutableList<Entry> {
        val raw = prefs.getString("scores_$d", "") ?: ""
        return raw.split(";").filter { it.isNotBlank() }.mapNotNull {
            val p = it.split("|")
            if (p.size < 5) null else try {
                Entry(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toLong())
            } catch (e: NumberFormatException) {
                null
            }
        }.toMutableList()
    }

    private fun saveScore(e: Entry): Int {
        val list = loadScores(diff)
        list.add(e)
        list.sortByDescending { it.score }
        val top = list.take(10)
        prefs.edit().putString("scores_$diff",
            top.joinToString(";") { "${it.score}|${it.meters}|${it.sparks}|${it.startM}|${it.day}" }).apply()
        val rank = top.indexOf(e)
        return if (rank >= 0) rank + 1 else 0
    }

    private fun bestScore(d: Int) = loadScores(d).firstOrNull()?.score ?: 0

    private fun ghostFile(d: Int) = File(context.filesDir, "ghost_$d.bin")

    private fun loadGhost(d: Int): Ghost? = try {
        DataInputStream(BufferedInputStream(FileInputStream(ghostFile(d)))).use { inp ->
            val sd = inp.readLong()
            val sm = inp.readInt()
            val sco = inp.readInt()
            val met = inp.readInt()
            val n = inp.readInt()
            val data = FloatArray(n) { inp.readFloat() }
            Ghost(sd, sm, sco, met, data)
        }
    } catch (e: Exception) {
        null
    }

    private fun saveGhost(d: Int, g: Ghost) {
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(ghostFile(d)))).use { out ->
                out.writeLong(g.seed); out.writeInt(g.startM); out.writeInt(g.score); out.writeInt(g.meters)
                out.writeInt(g.data.size)
                for (v in g.data) out.writeFloat(v)
            }
        } catch (e: Exception) {
            // a missing ghost is not worth interrupting the game over
        }
    }

    private fun record() {
        if (recN + 4 > rec.size) rec = rec.copyOf(rec.size * 2)
        val a = att
        rec[recN] = x; rec[recN + 1] = y
        rec[recN + 2] = a?.x(t) ?: Float.NaN; rec[recN + 3] = a?.y ?: Float.NaN
        recN += 4
    }

    // ------------------------------------------------------------ world

    private fun resetWorld(fromM: Int, worldSeed: Long = System.nanoTime()) {
        seed = worldSeed
        rnd = Random(seed)
        recN = 0; recT = 0f
        anchors.clear(); sparks.clear(); particles.clear()
        val y0 = -fromM * UNITS_PER_M
        genX = 50f; genY = y0 - 20f
        anchors.add(Anchor(50f, genY, AK.NORMAL, 0f, 0f, 0f))
        x = 50f; y = y0; vx = 0f; vy = 0f
        att = null; holding = false; lastAnchor = null; ctrl = false
        t = 0f; voidY = y0 + 130f; best = -y0
        sparkCount = 0; sparkPts = 0; bonusPts = 0; combo = 0; bestCombo = 0
        lastRelease = -10f; airborne = false
        nextMilestone = fromM / 100 * 100 + 100
        camY = y0 - 110f; camX = 0f
        trailN = 0
        generate()
    }

    /** Menu background: the orb idly swinging from the first star. */
    private fun setupDemo() {
        resetWorld(0)
        val a = anchors[0]
        att = a; attT = ZIP_TIME; ctrl = true
        ropeL = 22f; baseL = 22f
        x = a.bx + 14f; y = a.y + 17f; vx = 40f
    }

    private fun f(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)

    private fun generate() {
        val d = DIFFS[diff]
        while (genY > camY - 400f) {
            val h = -genY
            val gap = f(14f + min(h / 150f, 6f), 22f + min(h / 100f, 8f)) * d.gapMul
            val dxm = sqrt(max(36f * 36f - gap * gap, 0f))
            val px = genX
            val py = genY
            genX = (genX + f(-dxm, dxm)).coerceIn(10f, 90f)
            genY -= gap
            anchors.add(Anchor(genX, genY, pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f)))
            if (rnd.nextFloat() < 0.35f) {
                anchors.add(Anchor(f(10f, 90f), genY + f(-8f, 8f), pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f)))
            }
            if (rnd.nextFloat() < 0.6f) {
                if (rnd.nextBoolean()) {
                    val u = f(0.3f, 0.7f)
                    val side = if (rnd.nextBoolean()) 1f else -1f
                    val sx = (px + (genX - px) * u + side * f(16f, 28f)).coerceIn(4f, 96f)
                    sparks.add(Spark(sx, py + (genY - py) * u + f(-6f, 6f)))
                } else {
                    sparks.add(Spark((genX + f(-8f, 8f)).coerceIn(4f, 96f), genY - f(16f, 26f)))
                }
            }
        }
        anchors.removeAll { it.y > voidY + 60f && it !== att }
        sparks.removeAll { it.y > voidY + 60f }
    }

    private fun pickKind(h: Float): AK {
        val hm = DIFFS[diff].hazardMul
        val r = rnd.nextFloat()
        return when {
            h > 400f && r < 0.08f -> AK.BOOST
            h > 300f && r < 0.08f + min(0.2f, h / 4000f) * hm -> AK.MOVER
            h > 600f && r < 0.16f + min(0.35f, h / 3000f) * hm -> AK.FRAGILE
            else -> AK.NORMAL
        }
    }

    private fun target(): Anchor? {
        var pick: Anchor? = null
        var bs = Float.MAX_VALUE
        for (a in anchors) {
            if (a.broken || (a === lastAnchor && t < lastAnchorUntil)) continue
            val d = hypot(a.x(t) - x, a.y - y)
            if (d < RANGE && a.y < y + 5f) {
                val s = d + 0.6f * (a.y - y)
                if (s < bs) { bs = s; pick = a }
            }
        }
        return pick
    }

    private fun meters() = (best / UNITS_PER_M).toInt()
    private fun mult() = 1f + 0.25f * min(combo, 8)
    private fun score() = meters() + sparkPts + bonusPts

    // ------------------------------------------------------------ simulation

    private fun step(dt: Float, demo: Boolean) {
        t += dt
        if (!demo) {
            best = max(best, -y)
            voidY -= min(7f + best / 150f, 30f) * DIFFS[diff].voidMul * dt
            if (airborne && t - lastRelease > COMBO_WINDOW && combo > 0) combo = 0
        }

        if (holding && att == null) {
            val a = target()
            if (a != null) grab(a)
        }

        vy += G * dt
        val a = att
        if (a != null) {
            attT += dt
            val ax = a.x(t)
            val dx = x - ax
            val dy = y - a.y
            val d = max(hypot(dx, dy), 1e-4f)
            if (!ctrl && attT < ZIP_TIME && d > zipTo + 1f) {
                val pull = ZIP_K * (d - zipTo)
                vx -= dx / d * pull * dt
                vy -= dy / d * pull * dt
                ropeL = min(ropeL, d)
            } else {
                if (!ctrl) {
                    ctrl = true
                    baseL = ropeL
                    ctrlY = touchY
                }
                if (a.kind == AK.BOOST) baseL -= REEL * 3f * dt
                val drag = if (demo) 0f else (touchY - ctrlY) / max(sc, 1e-3f) * DRAG_GAIN
                var want = baseL + drag
                if (want < LMIN) { baseL = LMIN - drag; want = LMIN }
                if (want > LMAX) { baseL = LMAX - drag; want = LMAX }
                val s = ROPE_SPEED * dt
                ropeL = if (want > ropeL) min(want, ropeL + s) else max(want, ropeL - s)
            }
            if (y > a.y) {
                var tx = -dy / d
                var ty = dx / d
                if (tx * vx + ty * vy < 0f) { tx = -tx; ty = -ty }
                vx += tx * PUMP * dt
                vy += ty * PUMP * dt
            }
            if (!demo && attT > 3f) combo = 0
            if (!demo && a.kind == AK.FRAGILE && attT > FRAGILE_TIME) {
                a.broken = true
                att = null
                airborne = true
                lastRelease = t
                burst(ax, a.y, Color.rgb(255, 140, 90), 18, 18f)
                sound.play("snap")
                shake = max(shake, 1.2f)
                haptic(HapticFeedbackConstants.LONG_PRESS)
            }
        }
        x += vx * dt
        y += vy * dt
        val b = att
        if (b != null) {
            val ax = b.x(t)
            val dx = x - ax
            val dy = y - b.y
            val d = hypot(dx, dy)
            if (d > ropeL) {
                val nx = dx / d
                val ny = dy / d
                x = ax + nx * ropeL
                y = b.y + ny * ropeL
                val vr = vx * nx + vy * ny
                if (vr > 0f) { vx -= vr * nx; vy -= vr * ny }
            }
        }
        val sp = hypot(vx, vy)
        if (sp > VMAX) { vx *= VMAX / sp; vy *= VMAX / sp }
        if (demo) {
            // gentle air drag so the menu swing settles into a calm rhythm
            val k = 1f - 0.8f * dt
            vx *= k; vy *= k
            return
        }

        for (s in sparks) if (!s.taken && hypot(s.x - x, s.y - y) < ORB_R + 2.5f) {
            s.taken = true
            sparkCount++
            sparkPts += (5 * mult()).toInt()
            burst(s.x, s.y, Color.rgb(255, 230, 140), 10, 14f)
            sound.play("spark", 0.9f, 1f + 0.05f * min(combo, 8))
            haptic(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        recT += dt
        while (recT >= GHOST_DT) {
            recT -= GHOST_DT
            record()
        }
        if (meters() >= nextMilestone) {
            sound.play("milestone", 0.7f)
            nextMilestone += 100
        }
        if (y > voidY - ORB_R) die()
    }

    private fun grab(a: Anchor) {
        val dist = hypot(a.x(t) - x, a.y - y)
        if (st == St.PLAY) {
            if (airborne && t - lastRelease < COMBO_WINDOW) {
                combo++
                bestCombo = max(bestCombo, combo)
                if (combo >= 2) bonusPts += combo
            } else {
                combo = 0
            }
        }
        att = a; attT = 0f; ctrl = false; airborne = false
        ropeL = dist
        zipTo = max(LMIN, ropeL * 0.45f)
        if (dist > 28f) shake = max(shake, (dist - 28f) / 12f)
        sound.play("grab", 0.8f, 0.8f + dist / 80f)
        haptic(HapticFeedbackConstants.KEYBOARD_TAP)
        if (tut == 0) { tut = 1; tutT = 0f }
    }

    private fun release() {
        holding = false
        val a = att ?: return
        lastAnchor = a
        lastAnchorUntil = t + 0.4f
        att = null
        airborne = true
        lastRelease = t
        val k = if (a.kind == AK.BOOST) 1.3f else 1.08f
        vx *= k; vy *= k
        if (a.kind == AK.BOOST) {
            burst(x, y, Color.rgb(120, 255, 170), 14, 20f)
            sound.play("boost")
        } else {
            sound.play("release", 0.6f)
        }
        if (tut == 2) finishTutorial()
    }

    private fun finishTutorial() {
        tut = 3
        prefs.edit().putBoolean("tutDone", true).apply()
    }

    private fun die() {
        go(St.OVER)
        att = null
        holding = false
        burst(x, y, WARM, 40, 30f)
        shake = 2.5f
        sound.rumble(0f)
        sound.play("death")
        haptic(HapticFeedbackConstants.LONG_PRESS)
        val m = meters()
        if (m > maxReached(diff)) prefs.edit().putInt("maxM_$diff", m).apply()
        val prevBest = bestScore(diff)
        val s = score()
        newBest = s > prevBest
        lastRank = saveScore(Entry(s, m, sparkCount, startM, System.currentTimeMillis()))
        if (newBest) {
            record()
            val g = Ghost(seed, startM, s, m, rec.copyOf(recN))
            saveGhost(diff, g)
            ghost = g
        }
    }

    private fun burst(px: Float, py: Float, c: Int, n: Int, speed: Float) {
        repeat(n) {
            val ang = fx.nextFloat() * 6.283f
            val s = speed * (0.3f + fx.nextFloat())
            particles.add(Particle(px, py, cos(ang) * s, sin(ang) * s, 0.4f + fx.nextFloat() * 0.5f, c))
        }
    }

    private fun haptic(kind: Int) {
        performHapticFeedback(kind)
    }

    private fun go(s: St) {
        st = s
        stT = 0f
    }

    private fun startRun() {
        prefs.edit().putInt("diff", diff).apply()
        ghost = loadGhost(diff)
        val g = ghost
        ghostOn = racing && g != null
        if (ghostOn && g != null) {
            startM = g.startM
            resetWorld(startM, g.seed)
        } else {
            resetWorld(startM)
        }
        go(St.PLAY)
        vy = -150f
        burst(x, y, WARM, 16, 20f)
        sound.play("boost", 0.7f)
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun toMenu() {
        sound.rumble(0f)
        menuGhost = loadGhost(diff)
        startM = startM.coerceAtMost(maxStart())
        setupDemo()
        go(St.MENU)
    }

    /** Called by the activity when the app goes to the background. */
    fun onHostPause() {
        if (st == St.PLAY) {
            holding = false
            go(St.PAUSE)
        }
        sound.rumble(0f)
    }

    /** Android back button. Returns false to let the app close. */
    fun onBack(): Boolean = when (st) {
        St.PLAY -> { holding = false; go(St.PAUSE); sound.rumble(0f); true }
        St.PAUSE -> { go(St.PLAY); true }
        St.SCORES, St.OVER -> { toMenu(); true }
        St.MENU -> false
    }

    fun releaseSound() = sound.release()

    private fun update(dt: Float) {
        stT += dt
        shake = max(0f, shake - dt * 4f)
        when (st) {
            St.PLAY -> {
                acc += dt
                while (acc >= STEP && st == St.PLAY) {
                    acc -= STEP
                    step(STEP, false)
                }
                trail[trailHead * 2] = x
                trail[trailHead * 2 + 1] = y
                trailHead = (trailHead + 1) % TRAIL
                trailN = min(trailN + 1, TRAIL)
                generate()
                val gap = voidY - y
                sound.rumble(if (st == St.PLAY && gap < 80f) (1f - gap / 80f) * 0.8f else 0f)
                if (tut == 1) {
                    tutT += dt
                    if (tutT > 3.5f) { tut = 2; tutT = 0f }
                }
            }
            St.MENU, St.SCORES -> {
                acc += dt
                while (acc >= STEP) {
                    acc -= STEP
                    step(STEP, true)
                }
                trailN = 0
            }
            else -> {
                acc = 0f
                if (st == St.OVER) t += dt
            }
        }
        val viewH = if (sc > 0f) height / sc else 200f
        val want = y - viewH * 0.58f
        val k = 1f - exp(-dt * 5f)
        camY += (want - camY) * k
        val wantX = 0f.coerceIn(x - W * 0.82f, x - W * 0.18f)
        camX += (wantX - camX) * k
        val pit = particles.iterator()
        while (pit.hasNext()) {
            val p = pit.next()
            p.x += p.vx * dt; p.y += p.vy * dt; p.life -= dt
            if (p.life <= 0f) pit.remove()
        }
    }

    // ------------------------------------------------------------ input

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (st == St.PLAY) {
                    val hit = buttons.firstOrNull { it.r.contains(e.x, e.y) }
                    if (hit != null) {
                        hit.action()
                    } else {
                        holding = true
                        touchY = e.y
                    }
                } else if (stT > 0.25f) {
                    buttons.firstOrNull { it.r.contains(e.x, e.y) }?.let {
                        sound.play("click")
                        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                        it.action()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> touchY = e.y
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (st == St.PLAY) release()
        }
        return true
    }

    // ------------------------------------------------------------ drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sc = w / W
        orbGlow = RadialGradient(0f, 0f, ORB_R * 4f,
            intArrayOf(Color.argb(150, 255, 179, 71), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    }

    private fun lerpColor(a: Int, b: Int, u: Float): Int {
        val v = u.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * v).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * v).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * v).toInt(),
        )
    }

    private fun smooth(e0: Float, e1: Float, v: Float): Float {
        val u = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min(0.05f, (now - lastNs) / 1e9f)
        lastNs = now
        update(dt)
        buttons.clear()

        drawSky(canvas)

        canvas.save()
        if (shake > 0f) canvas.translate((fx.nextFloat() - 0.5f) * shake * 6f * dp, (fx.nextFloat() - 0.5f) * shake * 6f * dp)
        canvas.scale(sc, sc)
        canvas.translate(-camX, -camY)
        drawWorld(canvas)
        canvas.restore()

        when (st) {
            St.PLAY -> { drawHud(canvas); drawTutorial(canvas) }
            St.PAUSE -> { drawHud(canvas); fade(canvas, 0f) { drawPause(it) } }
            St.OVER -> if (stT > 0.6f) fade(canvas, 0.6f) { drawOver(it) }
            St.MENU -> fade(canvas, 0f) { drawMenu(it) }
            St.SCORES -> fade(canvas, 0f) { drawScores(it) }
        }
        postInvalidateOnAnimation()
    }

    private fun fade(c: Canvas, delay: Float, block: (Canvas) -> Unit) {
        val a = (((stT - delay) / 0.25f).coerceIn(0f, 1f) * 255).toInt()
        if (a >= 255) {
            block(c)
        } else {
            c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), a)
            block(c)
            c.restore()
        }
    }

    private fun drawSky(c: Canvas) {
        val m = -camY / UNITS_PER_M
        var i = 0
        while (i < SKY_M.size - 2 && m > SKY_M[i + 1]) i++
        val u = ((m - SKY_M[i]) / (SKY_M[i + 1] - SKY_M[i])).coerceIn(0f, 1f)
        val cols = IntArray(3) { lerpColor(SKY[i][it], SKY[i + 1][it], u) }
        fill.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), cols, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null

        // aurora bands between roughly 350 and 900 m
        val aur = smooth(330f, 470f, m) * (1f - smooth(750f, 950f, m))
        if (aur > 0.01f) {
            for (k in 0..2) {
                bandPath.reset()
                val base = height * (0.18f + k * 0.13f)
                var px = 0f
                bandPath.moveTo(0f, base)
                while (px <= width) {
                    bandPath.lineTo(px, base + sin(px / width * 6f + t * (0.4f + k * 0.15f) + k) * 30f * dp)
                    px += 12f * dp
                }
                stroke.strokeWidth = (26f - k * 6f) * dp
                stroke.color = if (k == 1) Color.argb((40 * aur).toInt(), 190, 110, 255) else Color.argb((45 * aur).toInt(), 90, 255, 170)
                c.drawPath(bandPath, stroke)
            }
        }
        // nebula glow in deep space
        val neb = smooth(700f, 1000f, m)
        if (neb > 0.01f) {
            fill.shader = RadialGradient(width * 0.7f, height * 0.3f, width * 0.6f,
                intArrayOf(Color.argb((60 * neb).toInt(), 140, 60, 200), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
            fill.shader = null
        }

        val starBoost = 0.5f + 0.5f * smooth(100f, 600f, m)
        for (k in 0 until 200) {
            val depth = 0.15f + stars[k * 3 + 2] * 0.35f
            val sy = ((stars[k * 3 + 1] * height - camY * sc * depth) % height + height) % height
            val sx = ((stars[k * 3] * width - camX * sc * depth) % width + width) % width
            val tw = 0.5f + 0.5f * sin(t * (1f + stars[k * 3 + 2] * 3f) + k)
            fill.color = Color.argb(((40 + 150 * stars[k * 3 + 2] * tw) * starBoost).toInt().coerceIn(0, 255), 255, 255, 255)
            c.drawCircle(sx, sy, (0.6f + stars[k * 3 + 2]) * dp * 0.7f, fill)
        }
    }

    private fun drawWorld(c: Canvas) {
        val viewH = height / sc
        val top = camY - 10f
        val bottom = camY + viewH + 10f
        val inRun = st == St.PLAY || st == St.PAUSE || st == St.OVER

        // 100 m markers and the best-height line
        if (inRun) {
            text.textAlign = Paint.Align.LEFT
            text.typeface = Typeface.DEFAULT
            text.textSize = 3f
            var mm = (((-bottom) / UNITS_PER_M).toInt() / 100) * 100
            while (mm * UNITS_PER_M < -top) {
                val my = -mm * UNITS_PER_M
                if (mm > 0 && my in top..bottom) {
                    stroke.strokeWidth = 0.25f
                    stroke.color = Color.argb(45, 255, 255, 255)
                    var sx = camX
                    while (sx < camX + W) { c.drawLine(sx, my, sx + 2f, my, stroke); sx += 4f }
                    text.color = Color.argb(90, 255, 255, 255)
                    c.drawText("$mm m", camX + 2f, my - 1f, text)
                }
                mm += 100
            }
            val bm = maxReached(diff)
            if (bm > 0) {
                val by = -bm * UNITS_PER_M
                if (by in top..bottom) {
                    stroke.strokeWidth = 0.4f
                    stroke.color = Color.argb(150, 255, 179, 71)
                    c.drawLine(camX, by, camX + W, by, stroke)
                    text.color = WARM
                    text.textAlign = Paint.Align.RIGHT
                    c.drawText("best $bm m", camX + W - 2f, by - 1f, text)
                }
            }
        }

        if (st == St.PLAY && att == null) {
            stroke.strokeWidth = 0.3f
            stroke.color = Color.argb(if (holding) 70 else 28, 255, 220, 160)
            c.drawCircle(x, y, RANGE, stroke)
        }
        val tgt = if (st == St.PLAY && att == null) target() else null

        for (a in anchors) {
            if (a.y < top || a.y > bottom || a.broken) continue
            val ax = a.x(t)
            val col = when (a.kind) {
                AK.NORMAL -> Color.WHITE
                AK.MOVER -> Color.rgb(140, 210, 255)
                AK.FRAGILE -> Color.rgb(255, 150, 100)
                AK.BOOST -> Color.rgb(120, 255, 170)
            }
            if (a.kind == AK.MOVER) {
                stroke.strokeWidth = 0.25f
                stroke.color = Color.argb(40, 140, 210, 255)
                c.drawLine(a.bx - a.amp, a.y, a.bx + a.amp, a.y, stroke)
            }
            var s = 1.6f + 0.25f * sin(t * 3f + a.y)
            if (a === att && a.kind == AK.FRAGILE) s *= 1f + 0.3f * sin(attT * 40f)
            fill.color = Color.argb(60, Color.red(col), Color.green(col), Color.blue(col))
            c.drawCircle(ax, a.y, s * 2.4f, fill)
            fill.color = col
            drawStar(c, ax, a.y, s)
            if (a === tgt) {
                stroke.strokeWidth = 0.4f
                stroke.color = Color.argb(200, 255, 230, 170)
                c.drawCircle(ax, a.y, 3.6f + 0.5f * sin(t * 8f), stroke)
            }
        }

        if (inRun) for (s in sparks) {
            if (s.taken || s.y < top || s.y > bottom) continue
            val p = 0.8f + 0.2f * sin(t * 5f + s.x)
            fill.color = Color.argb(70, 255, 220, 120)
            c.drawCircle(s.x, s.y, 2.4f * p, fill)
            fill.color = Color.rgb(255, 230, 150)
            c.drawCircle(s.x, s.y, 1.1f * p, fill)
        }

        att?.let {
            val taut = if (ctrl) 1f else 0.6f
            stroke.strokeWidth = 0.9f
            stroke.color = Color.argb((90 * taut).toInt(), 255, 200, 120)
            c.drawLine(it.x(t), it.y, x, y, stroke)
            stroke.strokeWidth = 0.35f
            stroke.color = Color.rgb(255, 236, 200)
            c.drawLine(it.x(t), it.y, x, y, stroke)
        }

        if (trailN > 1) {
            val start = (trailHead - trailN + TRAIL) % TRAIL
            val hot = combo >= 2
            for (i in 1 until trailN) {
                val p = (start + i - 1) % TRAIL
                val q = (start + i) % TRAIL
                stroke.strokeWidth = 0.3f + 1.6f * i / trailN
                stroke.color = if (hot) Color.argb(i * 140 / trailN, 255, 120, 200) else Color.argb(i * 120 / trailN, 255, 179, 71)
                c.drawLine(trail[p * 2], trail[p * 2 + 1], trail[q * 2], trail[q * 2 + 1], stroke)
            }
        }

        if (inRun) drawGhost(c)

        if (st != St.OVER) {
            c.save()
            c.translate(x, y)
            fill.shader = orbGlow
            c.drawCircle(0f, 0f, ORB_R * 4f, fill)
            fill.shader = null
            fill.color = WARM
            c.drawCircle(0f, 0f, ORB_R, fill)
            fill.color = Color.rgb(255, 241, 201)
            c.drawCircle(-0.7f, -0.7f, ORB_R * 0.45f, fill)
            c.restore()
        }

        for (p in particles) {
            fill.color = p.color
            fill.alpha = (min(1f, p.life * 2f) * 255).toInt()
            c.drawCircle(p.x, p.y, 0.6f, fill)
        }

        if (inRun && voidY < bottom + 20f) {
            val left = camX - 4f
            val right = camX + W + 4f
            voidPath.reset()
            voidPath.moveTo(left, bottom + 40f)
            var wx = left
            while (wx <= right) {
                val wy = voidY + sin(wx * 0.15f + t * 2f) * 2.2f + sin(wx * 0.05f - t * 1.3f) * 3f
                voidPath.lineTo(wx, wy)
                wx += 2f
            }
            voidPath.lineTo(right, bottom + 40f)
            voidPath.close()
            fill.color = Color.argb(70, 170, 60, 255)
            c.save(); c.translate(0f, -4f); c.drawPath(voidPath, fill); c.restore()
            fill.color = Color.argb(235, 40, 8, 60)
            c.drawPath(voidPath, fill)
            stroke.strokeWidth = 0.6f
            stroke.color = VOID
            c.drawPath(voidPath, stroke)
        }
    }

    private val gs = FloatArray(4)

    /** Ghost state at time tt into gs; false once the ghost's run has ended. */
    private fun ghostAt(tt: Float): Boolean {
        val g = ghost ?: return false
        if (g.n < 2) return false
        val fi = tt / GHOST_DT
        val i = fi.toInt()
        if (i >= g.n - 1) {
            for (k in 0..3) gs[k] = g.data[(g.n - 1) * 4 + k]
            return false
        }
        val u = fi - i
        for (k in 0..3) {
            val a = g.data[i * 4 + k]
            val b = g.data[(i + 1) * 4 + k]
            gs[k] = if (a.isNaN() || b.isNaN()) a else a + (b - a) * u
        }
        return true
    }

    private fun drawGhost(c: Canvas) {
        if (!ghostOn) return
        val alive = ghostAt(t)
        val gx = gs[0]
        val gy = gs[1]
        if (alive) {
            if (!gs[2].isNaN()) {
                stroke.strokeWidth = 0.3f
                stroke.color = Color.argb(90, 150, 220, 255)
                c.drawLine(gs[2], gs[3], gx, gy, stroke)
            }
            fill.color = Color.argb(50, 150, 220, 255)
            c.drawCircle(gx, gy, ORB_R * 2.2f, fill)
            fill.color = Color.argb(150, 190, 235, 255)
            c.drawCircle(gx, gy, ORB_R, fill)
        } else {
            stroke.strokeWidth = 0.35f
            stroke.color = Color.argb(120, 150, 220, 255)
            c.drawLine(gx - 2f, gy - 2f, gx + 2f, gy + 2f, stroke)
            c.drawLine(gx - 2f, gy + 2f, gx + 2f, gy - 2f, stroke)
            text.textAlign = Paint.Align.CENTER
            text.typeface = Typeface.DEFAULT
            text.textSize = 3f
            text.color = Color.argb(140, 170, 225, 255)
            c.drawText("ghost fell", gx, gy - 3f, text)
        }
    }

    private fun drawStar(c: Canvas, cx: Float, cy: Float, s: Float) {
        starPath.reset()
        for (i in 0 until 8) {
            val r = if (i % 2 == 0) s * 1.6f else s * 0.45f
            val ang = i * 0.7854f - 1.5708f
            val px = cx + cos(ang) * r
            val py = cy + sin(ang) * r
            if (i == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
        c.drawPath(starPath, fill)
    }

    // ------------------------------------------------------------ UI helpers

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
                      bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER) {
        text.textAlign = align
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.textSize = size * dp
        text.color = color
        c.drawText(s, x, y, text)
    }

    private fun button(c: Canvas, r: RectF, s: String, primary: Boolean, selected: Boolean = false,
                       enabled: Boolean = true, size: Float = 17f, action: () -> Unit) {
        val rad = 14 * dp
        when {
            primary -> {
                fill.color = if (enabled) WARM else Color.argb(80, 255, 179, 71)
                c.drawRoundRect(r, rad, rad, fill)
            }
            selected -> {
                fill.color = Color.argb(70, 255, 179, 71)
                c.drawRoundRect(r, rad, rad, fill)
                stroke.strokeWidth = 2 * dp
                stroke.color = WARM
                c.drawRoundRect(r, rad, rad, stroke)
            }
            else -> {
                fill.color = Color.argb(40, 255, 255, 255)
                c.drawRoundRect(r, rad, rad, fill)
            }
        }
        val col = when {
            primary -> Color.rgb(40, 20, 4)
            !enabled -> Color.argb(90, 246, 240, 230)
            else -> INK
        }
        label(c, s, r.centerX(), r.centerY() + size * 0.36f * dp, size, col, bold = primary || selected)
        if (enabled) buttons.add(Btn(RectF(r), action))
    }

    private fun panel(c: Canvas, l: Float, t0: Float, r: Float, b: Float) {
        fill.color = PANEL
        c.drawRoundRect(l, t0, r, b, 24 * dp, 24 * dp, fill)
    }

    // ------------------------------------------------------------ screens

    private fun drawMenu(c: Canvas) {
        fill.color = Color.argb(90, 6, 4, 16)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        val cx = width / 2f
        val pad = 28 * dp
        val bw = width - pad * 2
        var yy = max(height * 0.1f, 70 * dp)
        label(c, "Tether", cx, yy, 58f, WARM, bold = true)
        yy += 30 * dp
        label(c, "a one-thumb climb", cx, yy, 15f, MUTED)

        // difficulty
        yy += 44 * dp
        label(c, "Difficulty", cx, yy, 14f, MUTED)
        yy += 12 * dp
        val segW = (bw - 16 * dp) / 3f
        for (i in 0..2) {
            val l = pad + i * (segW + 8 * dp)
            button(c, RectF(l, yy, l + segW, yy + 48 * dp), DIFFS[i].name, false, selected = i == diff, size = 16f) {
                diff = i
                prefs.edit().putInt("diff", diff).apply()
                startM = startM.coerceAtMost(maxStart())
                scoresTab = diff
                menuGhost = loadGhost(diff)
            }
        }

        // start height (fixed to the ghost's start when racing)
        val g = menuGhost
        val race = racing && g != null
        yy += 48 * dp + 40 * dp
        label(c, "Start height", cx, yy, 14f, MUTED)
        yy += 12 * dp
        val cps = checkpoints(diff)
        val idx = cps.indexOf(startM).coerceAtLeast(0)
        val arrowW = 56 * dp
        button(c, RectF(pad, yy, pad + arrowW, yy + 48 * dp), "‹", false, enabled = !race && idx > 0, size = 24f) {
            startM = cps[idx - 1]
        }
        button(c, RectF(width - pad - arrowW, yy, width - pad, yy + 48 * dp), "›", false,
            enabled = !race && idx < cps.size - 1, size = 24f) {
            startM = cps[idx + 1]
        }
        label(c, "${if (race && g != null) g.startM else startM} m", cx, yy + 32 * dp, 22f, INK, bold = true)
        yy += 48 * dp + 24 * dp
        val hint = when {
            race -> "Racing the ghost starts where it started"
            cps.size == 1 -> "Reach 100 m to unlock checkpoints"
            else -> "Checkpoints unlock every 100 m you reach"
        }
        label(c, hint, cx, yy, 13f, MUTED)

        // ghost toggle
        yy += 18 * dp
        if (g == null) {
            button(c, RectF(pad, yy, width - pad, yy + 48 * dp), "Ghost: set a best score to record one", false,
                enabled = false, size = 14f) {}
        } else {
            val txt = if (racing) "Racing ghost of best (${g.score} pts, ${g.meters} m)" else "Race ghost of best: off"
            button(c, RectF(pad, yy, width - pad, yy + 48 * dp), txt, false, selected = racing, size = 14f) {
                racing = !racing
                prefs.edit().putBoolean("race", racing).apply()
            }
        }

        // actions
        yy += 48 * dp + 22 * dp
        button(c, RectF(pad, yy, width - pad, yy + 60 * dp), "Climb", true, size = 21f) { startRun() }
        yy += 72 * dp
        val half = (bw - 10 * dp) / 2f
        button(c, RectF(pad, yy, pad + half, yy + 50 * dp), "High scores", false) {
            scoresTab = diff
            go(St.SCORES)
        }
        button(c, RectF(width - pad - half, yy, width - pad, yy + 50 * dp),
            if (sound.enabled) "Sound: on" else "Sound: off", false) {
            sound.enabled = !sound.enabled
            prefs.edit().putBoolean("sound", sound.enabled).apply()
        }
        label(c, "best ${bestScore(diff)} on ${DIFFS[diff].name} · v$version", cx, height - 24 * dp, 13f, MUTED)
    }

    private fun drawScores(c: Canvas) {
        fill.color = Color.argb(120, 6, 4, 16)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        val pad = 20 * dp
        panel(c, pad, height * 0.08f, width - pad, height - 24 * dp)
        val cx = width / 2f
        var yy = height * 0.08f + 52 * dp
        label(c, "High scores", cx, yy, 30f, WARM, bold = true)
        yy += 22 * dp
        val inner = width - pad * 4
        val segW = (inner - 16 * dp) / 3f
        for (i in 0..2) {
            val l = pad * 2 + i * (segW + 8 * dp)
            button(c, RectF(l, yy, l + segW, yy + 44 * dp), DIFFS[i].name, false, selected = i == scoresTab, size = 15f) {
                scoresTab = i
            }
        }
        yy += 76 * dp
        val list = loadScores(scoresTab)
        val lx = pad * 2
        val rx = width - pad * 2
        if (list.isEmpty()) {
            label(c, "No climbs yet on ${DIFFS[scoresTab].name}", cx, yy + 20 * dp, 16f, MUTED)
        } else {
            label(c, "#", lx, yy, 12f, MUTED, align = Paint.Align.LEFT)
            label(c, "score", lx + 34 * dp, yy, 12f, MUTED, align = Paint.Align.LEFT)
            label(c, "height · sparks", cx + 20 * dp, yy, 12f, MUTED)
            label(c, "date", rx, yy, 12f, MUTED, align = Paint.Align.RIGHT)
            yy += 30 * dp
            val rowH = min(42 * dp, (height * 0.62f) / 10f)
            for ((i, e) in list.withIndex()) {
                val col = if (i == 0) WARM else INK
                label(c, "${i + 1}", lx, yy, 16f, col, bold = i == 0, align = Paint.Align.LEFT)
                label(c, "${e.score}", lx + 34 * dp, yy, 18f, col, bold = true, align = Paint.Align.LEFT)
                val from = if (e.startM > 0) " (from ${e.startM})" else ""
                label(c, "${e.meters} m$from · ✦${e.sparks}", cx + 20 * dp, yy, 13f, MUTED)
                label(c, dateFmt.format(Date(e.day)), rx, yy, 13f, MUTED, align = Paint.Align.RIGHT)
                yy += rowH
            }
        }
        val by = height - 24 * dp - 76 * dp
        button(c, RectF(pad * 2, by, width - pad * 2, by + 52 * dp), "Back", false) { toMenu() }
    }

    private fun drawHud(c: Canvas) {
        val pad = 18 * dp
        label(c, "${meters()} m", pad, 44 * dp, 26f, INK, bold = true, align = Paint.Align.LEFT)
        label(c, "${DIFFS[diff].name} · best ${maxReached(diff)} m", pad, 64 * dp, 13f, MUTED, align = Paint.Align.LEFT)
        val pr = RectF(width - pad - 44 * dp, 22 * dp, width - pad, 66 * dp)
        fill.color = Color.argb(50, 255, 255, 255)
        c.drawRoundRect(pr, 12 * dp, 12 * dp, fill)
        fill.color = INK
        c.drawRect(pr.centerX() - 7 * dp, pr.centerY() - 8 * dp, pr.centerX() - 3 * dp, pr.centerY() + 8 * dp, fill)
        c.drawRect(pr.centerX() + 3 * dp, pr.centerY() - 8 * dp, pr.centerX() + 7 * dp, pr.centerY() + 8 * dp, fill)
        if (st == St.PLAY) buttons.add(Btn(pr) { holding = false; go(St.PAUSE); sound.rumble(0f) })
        label(c, "✦ $sparkCount", width - pad - 56 * dp, 50 * dp, 20f, Color.rgb(255, 230, 150), bold = true, align = Paint.Align.RIGHT)

        if (ghostOn && (st == St.PLAY || st == St.PAUSE)) {
            val alive = ghostAt(t)
            val gm = (-gs[1] / UNITS_PER_M).toInt()
            val mine = (-y / UNITS_PER_M).toInt()
            val msg: String
            val col: Int
            if (!alive) {
                msg = "ghost fell at ${ghost?.meters ?: gm} m"
                col = Color.rgb(170, 225, 255)
            } else if (mine >= gm) {
                msg = "ghost  +${mine - gm} m ahead"
                col = Color.rgb(130, 255, 180)
            } else {
                msg = "ghost  ${mine - gm} m behind"
                col = Color.rgb(255, 150, 190)
            }
            label(c, msg, width / 2f, 80 * dp, 15f, col, bold = true)
            // pointer at the screen edge when the ghost is out of view
            if (alive) {
                val syG = (gs[1] - camY) * sc
                val sxG = ((gs[0] - camX) * sc).coerceIn(20 * dp, width - 20 * dp)
                val edge = when {
                    syG < 0f -> 96 * dp
                    syG > height -> height - 60 * dp
                    else -> -1f
                }
                if (edge > 0f) {
                    val up = syG < 0f
                    val pth = Path()
                    val h = if (up) -10 * dp else 10 * dp
                    pth.moveTo(sxG, edge + h)
                    pth.lineTo(sxG - 9 * dp, edge)
                    pth.lineTo(sxG + 9 * dp, edge)
                    pth.close()
                    fill.color = Color.argb(200, 170, 225, 255)
                    c.drawPath(pth, fill)
                }
            }
        }
        if (combo >= 2 && st == St.PLAY) {
            val pulse = 1f + 0.08f * sin(t * 10f)
            label(c, "combo ×${"%.2f".format(mult())}", width / 2f, 104 * dp, 18f * pulse, Color.rgb(255, 140, 210), bold = true)
        }
        val gap = voidY - y
        if (st == St.PLAY && gap < 60f) {
            label(c, "the void is rising", width / 2f, height - 28 * dp, 15f,
                Color.argb((255 * (1f - gap / 60f)).toInt().coerceIn(0, 255), 220, 150, 255))
        }
    }

    private fun drawTutorial(c: Canvas) {
        if (tut >= 3) return
        val msg = when (tut) {
            0 -> "Hold anywhere to grab a star"
            1 -> "Keep holding: slide up to reel in, down to let out"
            else -> "Let go near the top of a swing to fling upward"
        }
        val cy = height * 0.82f
        fill.color = Color.argb(170, 10, 8, 24)
        c.drawRoundRect(24 * dp, cy - 34 * dp, width - 24 * dp, cy + 70 * dp, 18 * dp, 18 * dp, fill)
        label(c, msg, width / 2f, cy, 15f, INK, bold = true)
        val fx = width / 2f
        val fy = cy + 36 * dp + (if (tut == 1) sin(t * 3f) * 12f * dp else 0f)
        val press = when (tut) {
            0 -> 0.5f + 0.5f * sin(t * 4f)
            2 -> 1f - (t % 1.2f) / 1.2f
            else -> 1f
        }
        fill.color = Color.argb((90 + 120 * press).toInt(), 255, 220, 170)
        c.drawCircle(fx, fy, (10f + 4f * press) * dp, fill)
        stroke.strokeWidth = 2 * dp
        stroke.color = Color.argb((160 * press).toInt(), 255, 220, 170)
        c.drawCircle(fx, fy, (18f + 6f * (1f - press)) * dp, stroke)
    }

    private fun drawPause(c: Canvas) {
        fill.color = Color.argb(140, 6, 4, 16)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        val pad = 32 * dp
        val top = height * 0.3f
        panel(c, pad, top, width - pad, top + 250 * dp)
        label(c, "Paused", width / 2f, top + 60 * dp, 34f, INK, bold = true)
        label(c, "${meters()} m · score ${score()}", width / 2f, top + 92 * dp, 15f, MUTED)
        button(c, RectF(pad + 20 * dp, top + 116 * dp, width - pad - 20 * dp, top + 170 * dp), "Resume", true) { go(St.PLAY) }
        button(c, RectF(pad + 20 * dp, top + 180 * dp, width - pad - 20 * dp, top + 230 * dp), "Quit to menu", false) { toMenu() }
    }

    private fun drawOver(c: Canvas) {
        val pad = 28 * dp
        val top = height * 0.22f
        panel(c, pad, top, width - pad, top + 380 * dp)
        val cx = width / 2f
        label(c, "Swallowed", cx, top + 56 * dp, 34f, VOID, bold = true)
        label(c, "${DIFFS[diff].name}${if (startM > 0) " · from $startM m" else ""}", cx, top + 82 * dp, 14f, MUTED)
        label(c, "${score()}", cx, top + 146 * dp, 54f, WARM, bold = true)
        val note = when {
            newBest && ghostOn -> "You beat your ghost! New best"
            newBest -> "New best!"
            lastRank > 0 -> "High score #$lastRank"
            else -> "Best ${bestScore(diff)}"
        }
        label(c, note, cx, top + 174 * dp, 15f, if (newBest || lastRank > 0) WARM else MUTED, bold = newBest)
        label(c, "${meters()} m · ✦ $sparkCount · best combo $bestCombo", cx, top + 210 * dp, 14f, INK)
        button(c, RectF(pad + 20 * dp, top + 240 * dp, width - pad - 20 * dp, top + 296 * dp), "Climb again", true) { startRun() }
        button(c, RectF(pad + 20 * dp, top + 306 * dp, width - pad - 20 * dp, top + 356 * dp), "Menu", false) { toMenu() }
    }
}
