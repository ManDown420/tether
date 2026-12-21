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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Tether: hold to rope onto the nearest star, swing, release to fling upward.
 * World is 100 units wide; y grows downward, so climbing means y decreasing.
 */
class GameView(context: Context) : View(context) {

    private enum class St { TITLE, PLAY, OVER }
    private enum class AK { NORMAL, MOVER, FRAGILE, BOOST }

    private class Anchor(val bx: Float, val y: Float, val kind: AK, val amp: Float, val spd: Float, val ph: Float) {
        var broken = false
        fun x(t: Float) = if (kind == AK.MOVER) bx + sin(t * spd + ph) * amp else bx
    }

    private class Spark(val x: Float, val y: Float) {
        var taken = false
    }

    private class Particle(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val color: Int)

    companion object {
        const val W = 100f
        const val G = 120f          // gravity
        const val RANGE = 40f       // rope reach
        const val REEL = 10f        // green stars reel you in at 3x this
        const val LMAX = 46f        // longest you can let the rope out
        const val ROPE_SPEED = 90f  // fastest the rope can reel in or out
        const val DRAG_GAIN = 0.9f  // rope units per world unit of finger drag
        const val LMIN = 10f
        const val PUMP = 40f        // swing assist, like pumping your legs on a swing
        const val VMAX = 260f
        const val ZIP_K = 18f       // grapple pull: the farther you grab from, the harder it yanks
        const val ZIP_TIME = 0.7f
        const val STEP = 1f / 240f
        const val ORB_R = 2.6f
        const val FRAGILE_TIME = 1.1f
        const val TRAIL = 40
        val WARM = Color.rgb(255, 179, 71)
        val INK = Color.rgb(246, 240, 230)
        val MUTED = Color.rgb(176, 168, 200)
    }

    private val prefs = context.getSharedPreferences("tether", Context.MODE_PRIVATE)
    private val dp = resources.displayMetrics.density
    private val version: String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private var st = St.TITLE
    private var rnd = Random(1)
    private val anchors = ArrayList<Anchor>()
    private val sparks = ArrayList<Spark>()
    private val particles = ArrayList<Particle>()

    // generation cursor
    private var genX = 50f
    private var genY = -20f

    private var x = 50f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var att: Anchor? = null
    private var attT = 0f
    private var ropeL = 0f
    private var zipTo = 0f       // rope length the grapple yanks toward right after grabbing
    private var camX = 0f
    private var touchY = 0f        // finger position on screen (px)
    private var ctrlY = 0f         // finger y when rope control started
    private var baseL = 0f         // rope length when rope control started
    private var ctrl = false       // true once the grapple yank is over and the finger steers the rope
    private var lastAnchor: Anchor? = null
    private var lastAnchorUntil = 0f
    private var holding = false
    private var boosted = false

    private var t = 0f
    private var acc = 0f
    private var lastNs = 0L
    private var voidY = 120f
    private var best = 0f
    private var sparkCount = 0
    private var camY = -100f
    private var bestEver = 0
    private var deathT = 0f

    private val trail = FloatArray(TRAIL * 2)
    private var trailN = 0
    private var trailHead = 0

    // screen transform: world x 0..100 maps to screen width
    private var sc = 1f

    private val stars = FloatArray(160 * 3).also {
        val r = Random(3)
        for (i in 0 until 160) {
            it[i * 3] = r.nextFloat(); it[i * 3 + 1] = r.nextFloat(); it[i * 3 + 2] = r.nextFloat()
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private var skyShader: Shader? = null
    private var orbGlow: Shader? = null
    private val voidPath = Path()
    private val btnRect = RectF()

    init {
        bestEver = prefs.getInt("best", 0)
        reset()
        st = St.TITLE
    }

    // ------------------------------------------------------------ world

    private fun reset() {
        rnd = Random(System.nanoTime())
        anchors.clear(); sparks.clear(); particles.clear()
        genX = 50f; genY = -20f
        anchors.add(Anchor(50f, -20f, AK.NORMAL, 0f, 0f, 0f))
        x = 50f; y = 0f; vx = 0f; vy = 0f
        att = null; holding = false; lastAnchor = null; boosted = false
        t = 0f; voidY = 130f; best = 0f; sparkCount = 0; camY = -110f; camX = 0f
        trailN = 0
        generate()
    }

    private fun f(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)

    /** Keeps the sky stocked with stars above the player, getting harder with height. */
    private fun generate() {
        while (genY > camY - 400f) {
            val h = -genY
            val gap = f(14f + min(h / 150f, 6f), 22f + min(h / 100f, 8f))
            val dxm = sqrt(max(36f * 36f - gap * gap, 0f))
            val px = genX
            val py = genY
            genX = (genX + f(-dxm, dxm)).coerceIn(10f, 90f)
            genY -= gap
            anchors.add(Anchor(genX, genY, pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f)))
            if (rnd.nextFloat() < 0.35f) {
                anchors.add(Anchor(f(10f, 90f), genY + f(-8f, 8f), pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f)))
            }
            // sparks along the way between stars
            if (rnd.nextFloat() < 0.6f) {
                if (rnd.nextBoolean()) {
                    // well off to the side of the route
                    val u = f(0.3f, 0.7f)
                    val side = if (rnd.nextBoolean()) 1f else -1f
                    val sx = (px + (genX - px) * u + side * f(16f, 28f)).coerceIn(4f, 96f)
                    sparks.add(Spark(sx, py + (genY - py) * u + f(-6f, 6f)))
                } else {
                    // high above a star: needs a real fling to reach
                    sparks.add(Spark((genX + f(-8f, 8f)).coerceIn(4f, 96f), genY - f(16f, 26f)))
                }
            }
        }
        // forget what the void has swallowed
        anchors.removeAll { it.y > voidY + 60f && it !== att }
        sparks.removeAll { it.y > voidY + 60f }
    }

    private fun pickKind(h: Float): AK {
        val r = rnd.nextFloat()
        return when {
            h > 400f && r < 0.08f -> AK.BOOST
            h > 300f && r < 0.08f + min(0.2f, h / 4000f) -> AK.MOVER
            h > 600f && r < 0.16f + min(0.35f, h / 3000f) -> AK.FRAGILE
            else -> AK.NORMAL
        }
    }

    /** The star a held finger would grab: nearby, preferring ones above. */
    private fun target(): Anchor? {
        var pick: Anchor? = null
        var bs = Float.MAX_VALUE
        for (a in anchors) {
            if (a.broken || (a === lastAnchor && t < lastAnchorUntil)) continue
            val ax = a.x(t)
            val d = hypot(ax - x, a.y - y)
            if (d < RANGE && a.y < y + 5f) {
                val s = d + 0.6f * (a.y - y)
                if (s < bs) { bs = s; pick = a }
            }
        }
        return pick
    }

    // ------------------------------------------------------------ simulation

    private fun step(dt: Float) {
        t += dt
        best = max(best, -y)
        voidY -= min(7f + best / 150f, 30f) * dt

        if (holding && att == null) {
            val a = target()
            if (a != null) {
                att = a; attT = 0f; boosted = false
                ropeL = hypot(a.x(t) - x, a.y - y)
                zipTo = max(LMIN, ropeL * 0.45f)
                ctrl = false
                haptic(HapticFeedbackConstants.KEYBOARD_TAP)
            }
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
                // grapple yank: pull grows with how far away you grabbed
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
                // drag up to reel in, drag down to let rope out
                if (a.kind == AK.BOOST) baseL -= REEL * 3f * dt
                val drag = (touchY - ctrlY) / max(sc, 1e-3f) * DRAG_GAIN
                var want = baseL + drag
                if (want < LMIN) { baseL = LMIN - drag; want = LMIN }
                if (want > LMAX) { baseL = LMAX - drag; want = LMAX }
                val stepL = ROPE_SPEED * dt
                ropeL = if (want > ropeL) min(want, ropeL + stepL) else max(want, ropeL - stepL)
            }
            if (y > a.y) {
                var tx = -dy / d
                var ty = dx / d
                if (tx * vx + ty * vy < 0f) { tx = -tx; ty = -ty }
                vx += tx * PUMP * dt
                vy += ty * PUMP * dt
            }
            if (a.kind == AK.FRAGILE && attT > FRAGILE_TIME) {
                a.broken = true
                att = null
                burst(ax, a.y, Color.rgb(255, 140, 90), 18, 18f)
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

        for (s in sparks) if (!s.taken && hypot(s.x - x, s.y - y) < ORB_R + 2.5f) {
            s.taken = true
            sparkCount++
            burst(s.x, s.y, Color.rgb(255, 230, 140), 10, 14f)
            haptic(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        if (y > voidY - ORB_R) die()
    }

    private fun release() {
        holding = false
        val a = att ?: return
        lastAnchor = a
        lastAnchorUntil = t + 0.4f
        att = null
        val k = if (a.kind == AK.BOOST) 1.3f else 1.08f
        vx *= k; vy *= k
        if (a.kind == AK.BOOST) burst(x, y, Color.rgb(120, 255, 170), 14, 20f)
    }

    private fun die() {
        st = St.OVER
        deathT = 0f
        att = null
        holding = false
        burst(x, y, WARM, 40, 30f)
        haptic(HapticFeedbackConstants.LONG_PRESS)
        val score = score()
        if (score > bestEver) {
            bestEver = score
            prefs.edit().putInt("best", bestEver).apply()
        }
    }

    private fun meters() = (best / 5f).toInt()
    private fun score() = meters() + sparkCount * 5

    private fun burst(px: Float, py: Float, c: Int, n: Int, speed: Float) {
        repeat(n) {
            val ang = rnd.nextFloat() * 6.283f
            val s = speed * (0.3f + rnd.nextFloat())
            particles.add(Particle(px, py, cos(ang) * s, sin(ang) * s, 0.4f + rnd.nextFloat() * 0.5f, c))
        }
    }

    private fun haptic(kind: Int) {
        performHapticFeedback(kind)
    }

    private fun update(dt: Float) {
        if (st == St.PLAY) {
            acc += dt
            while (acc >= STEP && st == St.PLAY) {
                acc -= STEP
                step(STEP)
            }
            trail[trailHead * 2] = x
            trail[trailHead * 2 + 1] = y
            trailHead = (trailHead + 1) % TRAIL
            trailN = min(trailN + 1, TRAIL)
            generate()
        } else {
            t += dt
            acc = 0f
            if (st == St.OVER) deathT += dt
        }
        // camera keeps the orb a little below the middle of the screen
        val viewH = if (sc > 0f) height / sc else 200f
        val want = y - viewH * 0.58f
        val k = 1f - kotlin.math.exp(-dt * 5f)
        camY += (want - camY) * k
        // pan sideways only when the orb nears an edge, and drift back to centre otherwise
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
            MotionEvent.ACTION_DOWN -> when (st) {
                St.TITLE -> start()
                St.OVER -> if (deathT > 0.8f && btnRect.contains(e.x, e.y)) start()
                St.PLAY -> { holding = true; touchY = e.y }
            }
            MotionEvent.ACTION_MOVE -> touchY = e.y
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (st == St.PLAY) release()
        }
        return true
    }

    private fun start() {
        reset()
        st = St.PLAY
        vy = -150f // launch
        burst(x, y, WARM, 16, 20f)
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ------------------------------------------------------------ drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sc = w / W
        skyShader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.rgb(11, 30, 46), Color.rgb(26, 22, 58), Color.rgb(42, 18, 64)), null, Shader.TileMode.CLAMP)
        orbGlow = RadialGradient(0f, 0f, ORB_R * 4f,
            intArrayOf(Color.argb(150, 255, 179, 71), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min(0.05f, (now - lastNs) / 1e9f)
        lastNs = now
        update(dt)

        fill.shader = skyShader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null

        // parallax star field
        for (i in 0 until 160) {
            val depth = 0.15f + stars[i * 3 + 2] * 0.35f
            val sy = ((stars[i * 3 + 1] * height - camY * sc * depth) % height + height) % height
            val tw = 0.5f + 0.5f * sin(t * (1f + stars[i * 3 + 2] * 3f) + i)
            fill.color = Color.argb((40 + 120 * stars[i * 3 + 2] * tw).toInt(), 255, 255, 255)
            val sx = ((stars[i * 3] * width - camX * sc * depth) % width + width) % width
            canvas.drawCircle(sx, sy, (0.6f + stars[i * 3 + 2]) * dp * 0.7f, fill)
        }

        canvas.save()
        canvas.scale(sc, sc)
        canvas.translate(-camX, -camY)
        drawWorld(canvas)
        canvas.restore()

        drawHud(canvas)
        when (st) {
            St.TITLE -> drawTitle(canvas)
            St.OVER -> drawOver(canvas)
            else -> Unit
        }
        postInvalidateOnAnimation()
    }

    private fun drawWorld(c: Canvas) {
        val viewH = height / sc
        val top = camY - 10f
        val bottom = camY + viewH + 10f

        // reach ring while holding without a rope
        if (st == St.PLAY && att == null) {
            stroke.strokeWidth = 0.3f
            stroke.color = Color.argb(if (holding) 70 else 28, 255, 220, 160)
            c.drawCircle(x, y, RANGE, stroke)
        }
        val tgt = if (st == St.PLAY && att == null) target() else null

        // anchors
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
            if (a === att && a.kind == AK.FRAGILE) {
                s *= 1f + 0.3f * sin(attT * 40f)
            }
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

        // sparks
        for (s in sparks) {
            if (s.taken || s.y < top || s.y > bottom) continue
            val p = 0.8f + 0.2f * sin(t * 5f + s.x)
            fill.color = Color.argb(70, 255, 220, 120)
            c.drawCircle(s.x, s.y, 2.4f * p, fill)
            fill.color = Color.rgb(255, 230, 150)
            c.drawCircle(s.x, s.y, 1.1f * p, fill)
        }

        // rope
        att?.let {
            stroke.strokeWidth = 0.9f
            stroke.color = Color.argb(90, 255, 200, 120)
            c.drawLine(it.x(t), it.y, x, y, stroke)
            stroke.strokeWidth = 0.35f
            stroke.color = Color.rgb(255, 236, 200)
            c.drawLine(it.x(t), it.y, x, y, stroke)
        }

        // trail
        if (trailN > 1) {
            val start = (trailHead - trailN + TRAIL) % TRAIL
            for (i in 1 until trailN) {
                val p = (start + i - 1) % TRAIL
                val q = (start + i) % TRAIL
                stroke.strokeWidth = 0.3f + 1.6f * i / trailN
                stroke.color = Color.argb(i * 120 / trailN, 255, 179, 71)
                c.drawLine(trail[p * 2], trail[p * 2 + 1], trail[q * 2], trail[q * 2 + 1], stroke)
            }
        }

        // orb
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

        // the rising void
        if (voidY < bottom + 20f) {
            voidPath.reset()
            val left = camX - 4f
            val right = camX + W + 4f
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
            stroke.color = Color.rgb(200, 110, 255)
            c.drawPath(voidPath, stroke)
        }
    }

    private val starPath = Path()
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

    private fun drawHud(c: Canvas) {
        if (st == St.TITLE) return
        val pad = 18 * dp
        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 26 * dp
        text.color = INK
        c.drawText("${meters()} m", pad, 44 * dp, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 14 * dp
        text.color = MUTED
        c.drawText("best ${bestEver}", pad, 64 * dp, text)
        text.textAlign = Paint.Align.RIGHT
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 20 * dp
        text.color = Color.rgb(255, 230, 150)
        c.drawText("✦ $sparkCount", width - pad, 44 * dp, text)

        // warning when the void is close
        val gap = voidY - y
        if (st == St.PLAY && gap < 60f) {
            text.textAlign = Paint.Align.CENTER
            text.textSize = 15 * dp
            text.color = Color.argb((255 * (1f - gap / 60f)).toInt().coerceIn(0, 255), 220, 150, 255)
            c.drawText("the void is rising", width / 2f, height - 28 * dp, text)
        }
    }

    private fun panel(c: Canvas, top: Float, bottom: Float) {
        fill.color = Color.argb(215, 18, 14, 38)
        val left = 24 * dp
        c.drawRoundRect(left, top, width - left, bottom, 24 * dp, 24 * dp, fill)
    }

    private fun drawTitle(c: Canvas) {
        val cx = width / 2f
        val top = height * 0.16f
        panel(c, top, top + 414 * dp)
        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 50 * dp
        text.color = WARM
        c.drawText("Tether", cx, top + 72 * dp, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 16 * dp
        text.color = INK
        val lines = listOf(
            "Hold anywhere to rope onto the",
            "nearest star. Swing. Let go to fling.",
            "While holding, slide up to reel in,",
            "slide down to let rope out.",
            "",
            "Climb as high as you can before",
            "the void catches you.",
            "",
            "Blue stars drift · orange ones snap",
            "green ones reel you in and launch you",
        )
        var ly = top + 112 * dp
        for (l in lines) {
            c.drawText(l, cx, ly, text)
            ly += 22 * dp
        }
        text.textSize = 14 * dp
        text.color = MUTED
        c.drawText("best $bestEver · v$version", cx, top + 364 * dp, text)
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 18 * dp
        text.color = Color.argb((180 + 75 * sin(t * 3f)).toInt().coerceIn(0, 255), 255, 179, 71)
        c.drawText("Tap to launch", cx, top + 394 * dp, text)
    }

    private fun drawOver(c: Canvas) {
        if (deathT < 0.6f) return
        val cx = width / 2f
        val top = height * 0.28f
        panel(c, top, top + 290 * dp)
        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 34 * dp
        text.color = Color.rgb(200, 110, 255)
        c.drawText("Swallowed", cx, top + 56 * dp, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 17 * dp
        text.color = INK
        c.drawText("${meters()} m climbed · ✦ $sparkCount sparks", cx, top + 96 * dp, text)
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 26 * dp
        text.color = WARM
        c.drawText("Score ${score()}", cx, top + 140 * dp, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = 14 * dp
        text.color = MUTED
        c.drawText(if (score() >= bestEver) "New best!" else "Best $bestEver", cx, top + 166 * dp, text)
        btnRect.set(cx - 110 * dp, top + 196 * dp, cx + 110 * dp, top + 252 * dp)
        fill.color = WARM
        c.drawRoundRect(btnRect, 16 * dp, 16 * dp, fill)
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 19 * dp
        text.color = Color.rgb(40, 20, 4)
        c.drawText("Climb again", cx, btnRect.centerY() + 7 * dp, text)
    }
}
