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
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputFilter
import android.util.Base64
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
import kotlin.math.abs
import kotlin.math.atan2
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
 *
 * Two modes: Classic (pure skill, original rules) and Ascent (skill tree, skill points,
 * shards and power-ups). Each mode keeps its own scores, checkpoints and ghosts.
 */
class GameView(context: Context) : View(context) {

    private enum class St { MENU, SCORES, SKILLS, DEV, PLAY, PAUSE, OVER }
    private enum class AK { NORMAL, MOVER, FRAGILE, BOOST }

    private class Anchor(val bx: Float, val y: Float, val kind: AK, val amp: Float, val spd: Float, val ph: Float) {
        var broken = false
        var extra = false
        fun x(t: Float) = if (kind == AK.MOVER) bx + sin(t * spd + ph) * amp else bx
    }

    /** kind: 0 spark, 1 shard (skill point), 10+ power-ups. */
    private class Pickup(var x: Float, var y: Float, val kind: Int) {
        var taken = false
    }

    private class Particle(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val color: Int)
    private class Floater(val s: String, val x: Float, var y: Float, var life: Float, val color: Int)
    private class Btn(val r: RectF, val action: () -> Unit)
    private class Diff(val name: String, val voidMul: Float, val gapMul: Float, val hazardMul: Float)
    private class Entry(val score: Int, val meters: Int, val sparks: Int, val startM: Int, val day: Long)

    private class Ghost(val seed: Long, val startM: Int, val score: Int, val meters: Int, val data: FloatArray) {
        val n get() = data.size / 4
    }

    private class Skill(
        val id: String, val branch: Int, val name: String, val desc: String,
        val max: Int, val keystone: Boolean = false, val after: String? = null,
    )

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
        const val GHOST_DT = 1f / 30f
        const val DASH_COOLDOWN = 6f
        // slingshot keystone: slow time, pull back with a second finger, release to launch
        const val SLING_CD = 8f
        const val MIN_SEP = 12f   // minimum gap between anchors
        const val SLING_V = 230f
        const val SLING_PULL = 120f   // dp of pull for full power
        const val SLING_HOLD = 1.5f
        const val SLING_SLOW = 0.2f

        const val SPARK = 0
        const val SHARD = 1
        const val PU_COMET = 10
        const val PU_MAGNET = 11
        const val PU_BUBBLE = 12
        const val PU_SLOW = 13

        val WARM = Color.rgb(255, 179, 71)
        val INK = Color.rgb(246, 240, 230)
        val MUTED = Color.rgb(176, 168, 200)
        val VOID = Color.rgb(200, 110, 255)
        val SHARD_C = Color.rgb(120, 230, 255)
        val PANEL = Color.argb(225, 16, 12, 34)

        private val DIFFS = arrayOf(
            Diff("Easy", 0.7f, 0.9f, 0.5f),
            Diff("Normal", 1.1f, 1f, 1.1f),
            Diff("Hard", 1.3f, 1.1f, 1.6f),
        )

        private val BRANCHES = arrayOf("Rope", "Momentum", "Fortune")

        private val SKILLS = listOf(
            Skill("reach", 0, "Long Reach", "Rope reaches 3 further per rank", 3),
            Skill("reel", 0, "Quick Reel", "Reel in and let out faster", 3),
            Skill("yank", 0, "Hard Yank", "Long grabs pull you in harder", 3),
            Skill("slack", 0, "Featherline", "Let out more rope (+6 per rank)", 2),
            Skill("twin", 0, "Slingshot", "On a rope, a second finger slows time: pull back, let go to launch (8 s cooldown)", 1, true),
            Skill("steady", 0, "Steady Hand", "+0.5 s to aim the Slingshot per rank", 3, after = "twin"),
            Skill("pump", 1, "Power Pump", "Swings build speed faster", 3),
            Skill("fling", 1, "Strong Fling", "+4% fling speed per rank", 3),
            Skill("air", 1, "Air Control", "Slide while airborne to drift", 2),
            Skill("feather", 1, "Featherfall", "Caps how fast you can fall", 2),
            Skill("dash", 1, "Star Dash", "Double-tap mid-air for an upward burst", 1, true),
            Skill("magnet", 2, "Spark Magnet", "Bigger pickup radius", 3),
            Skill("window", 2, "Combo Window", "+0.3 s to chain grabs", 2),
            Skill("cap", 2, "Combo Cap", "Combos climb 1x higher per rank", 2),
            Skill("ward", 2, "Void Ward", "Void starts lower, rises 4% slower", 3),
            Skill("wind", 2, "Second Wind", "Once per run the void spits you back up", 1, true),
        )

        private val PU_NAMES = mapOf(PU_COMET to "Comet", PU_MAGNET to "Magnet", PU_BUBBLE to "Bubble", PU_SLOW to "Slow-mo")
        private val PU_COLORS = mapOf(
            PU_COMET to Color.rgb(255, 120, 80), PU_MAGNET to Color.rgb(255, 220, 90),
            PU_BUBBLE to Color.rgb(140, 220, 255), PU_SLOW to Color.rgb(190, 150, 255),
        )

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
    // Ascent is the main mode; Classic lives in Options. Everyone is moved to Ascent once.
    private var ascent = run {
        if (!prefs.getBoolean("ascentMain", false)) prefs.edit().putBoolean("ascent", true).putBoolean("ascentMain", true).apply()
        prefs.getBoolean("ascent", true)
    }
    private var optionsOpen = false
    private var diff = prefs.getInt("diff", 1).coerceIn(0, 2)
    private var startM = 0
    private var heightOpen = false
    private var scoresTab = diff
    private var skillTab = 0
    private val buttons = ArrayList<Btn>()

    // ---- progression ----
    private var sp = prefs.getInt("sp", 0)
    private val ranks = HashMap<String, Int>()
    private var devFree = prefs.getBoolean("dev_free", false)
    private var devStartPu = prefs.getInt("dev_pu", 0)
    private var titleTaps = 0
    private var titleTapT = 0f

    // ---- world ----
    private var seed = 0L
    private var rnd = Random(1)
    private val fx = Random(System.nanoTime())
    private val anchors = ArrayList<Anchor>()
    private val pickups = ArrayList<Pickup>()
    private val particles = ArrayList<Particle>()
    private val floaters = ArrayList<Floater>()
    private var genX = 50f
    private var genY = -20f
    private var nextShardY = 0f
    private var nextPuY = 0f

    // ---- orb and ropes ----
    private var x = 50f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var att: Anchor? = null
    private var att2: Anchor? = null
    private var rope2L = 0f
    private var attT = 0f
    private var ropeL = 0f
    private var zipTo = 0f
    private var lastAnchor: Anchor? = null
    private var lastAnchorUntil = 0f
    private var holding = false
    private var primaryId = -1
    private var touchX = 0f
    private var touchY = 0f
    private var downX = 0f
    private var ctrlY = 0f
    private var baseL = 0f
    private var ctrl = false
    private var lastDownT = -10f

    // ---- run ----
    private var t = 0f
    private var acc = 0f
    private var lastNs = 0L
    private var voidY = 120f
    private var best = 0f
    private var sparkCount = 0
    private var sparkPts = 0
    private var bonusPts = 0
    private var combo = 0
    private var bestCombo = 0
    private var lastRelease = -10f
    private var airborne = false
    private var nextMilestone = 100
    private var maxAtStart = 0
    private var spRun = 0
    private var lastRank = 0
    private var newBest = false
    private var windLeft = false
    private var shield = false
    private var dashCd = 0f
    private class Sling(val id: Int, val ox: Float, val oy: Float, var px: Float, var py: Float, var rt: Float = 0f)
    private var sling: Sling? = null
    private var slingCd = 0f
    private var cometT = 0f
    private var magnetT = 0f
    private var slowT = 0f

    // ---- per-run stats from skills ----
    private var range = RANGE
    private var ropeSpeed = ROPE_SPEED
    private var dragGain = DRAG_GAIN
    private var zipK = ZIP_K
    private var lmax = LMAX
    private var pump = PUMP
    private var flingMul = 1.08f
    private var airAcc = 0f
    private var fallCap = Float.MAX_VALUE
    private var pickR = 2.5f
    private var comboWin = COMBO_WINDOW
    private var comboCap = 8
    private var voidMulSkill = 1f

    // ---- ghost ----
    private var racing = prefs.getBoolean("race", false)
    private var ghost: Ghost? = null
    private var ghostOn = false
    private var menuGhost: Ghost? = null
    private var rec = FloatArray(4096)
    private var recN = 0
    private var recT = 0f
    private val gs = FloatArray(4)

    // ---- camera & fx ----
    private var camY = -110f
    private var camX = 0f
    private var shake = 0f
    private var sc = 1f
    private val trail = FloatArray(TRAIL * 2)
    private var trailN = 0
    private var trailHead = 0

    private var tut = if (prefs.getBoolean("tutDone", false)) 3 else 0

    // ---- community leaderboard ----
    private class Row(
        val id: Long, val nickname: String, val platform: String, val score: Int,
        val meters: Int, val dev: Boolean, val mode: String, val difficulty: Int,
    )
    private class PendingPost(val s: Int, val m: Int, val dur: Float)
    private var nickname = prefs.getString("nick", "") ?: ""
    private var postScores = prefs.getBoolean("post", true)
    private var devUsed = prefs.getBoolean("devUsed", false)
    private var postMsg = ""
    private var postColor = MUTED
    private var pendingPost: PendingPost? = null
    private var pendingGhost: Ghost? = null
    private var raceName = ""
    private var scoresView = 0          // 0 mine, 1 community
    private var commRange = 2           // 0 today, 1 week, 2 all-time
    private var commMode = 0            // 0 all, 1 classic, 2 ascent
    private var commDiff = -1           // -1 all, else difficulty
    private var commKey = ""
    private var commList: List<Row> = emptyList()
    private var commLoading = false
    private var commError = ""
    private var commSel = -1
    private var devNote = ""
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

    init {
        sound.enabled = prefs.getBoolean("sound", true)
        sound.sfxVol = prefs.getFloat("sfxVol", 0.8f)
        sound.musicVol = prefs.getFloat("musicVol", 0.7f)
        sound.musicOn = prefs.getBoolean("music", true)
        for (s in SKILLS) ranks[s.id] = prefs.getInt("sk_${s.id}", 0)
        menuGhost = loadGhost(diff)
        startM = 0
        setupDemo()
    }

    // ------------------------------------------------------------ persistence

    private fun key(base: String) = if (ascent) "a_$base" else base
    private fun maxReached(d: Int) = prefs.getInt(key("maxM_$d"), 0)
    private fun checkpoints(d: Int): List<Int> = (0..(maxReached(d) / 100)).map { it * 100 }
    private fun maxStart() = checkpoints(diff).last()

    private fun loadScores(d: Int): MutableList<Entry> {
        val raw = prefs.getString(key("scores_$d"), "") ?: ""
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
        prefs.edit().putString(key("scores_$diff"),
            top.joinToString(";") { "${it.score}|${it.meters}|${it.sparks}|${it.startM}|${it.day}" }).apply()
        val rank = top.indexOf(e)
        return if (rank >= 0) rank + 1 else 0
    }

    private fun bestScore(d: Int) = loadScores(d).firstOrNull()?.score ?: 0

    private fun ghostFile(d: Int) = File(context.filesDir, if (ascent) "ghost_a_$d.bin" else "ghost_$d.bin")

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
            // a missing ghost is not worth interrupting the game
        }
    }

    private fun record() {
        if (recN + 4 > rec.size) rec = rec.copyOf(rec.size * 2)
        val a = att
        rec[recN] = x; rec[recN + 1] = y
        rec[recN + 2] = a?.x(t) ?: Float.NaN; rec[recN + 3] = a?.y ?: Float.NaN
        recN += 4
    }

    // ------------------------------------------------------------ community leaderboard

    private val nickRe = Regex("^[A-Za-z0-9 _.-]{2,16}$")

    private fun floatsToB64(f: FloatArray): String {
        val bb = ByteBuffer.allocate(f.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in f) bb.putFloat(v)
        return Base64.encodeToString(bb.array(), Base64.NO_WRAP)
    }

    private fun b64ToFloats(s: String): FloatArray {
        val bb = ByteBuffer.wrap(Base64.decode(s, Base64.DEFAULT)).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bb.remaining() / 4) { bb.float }
    }

    private fun askNick(then: () -> Unit) {
        val input = EditText(context).apply {
            setText(nickname)
            filters = arrayOf(InputFilter.LengthFilter(16))
            setSingleLine()
        }
        AlertDialog.Builder(context)
            .setTitle("Community nickname")
            .setMessage("2-16 letters, numbers, spaces, dots, dashes or underscores")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val v = input.text.toString().trim()
                if (nickRe.matches(v)) {
                    nickname = v
                    prefs.edit().putString("nick", v).apply()
                    then()
                } else {
                    postMsg = "That nickname won't work"; postColor = Color.rgb(255, 150, 150)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun sinceFor(r: Int): String {
        if (r == 2) return "-infinity"
        val cal = java.util.Calendar.getInstance()
        if (r == 0) {
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
        } else {
            cal.add(java.util.Calendar.DAY_OF_YEAR, -7)
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        return fmt.format(cal.time)
    }

    /** Community board with optional mode and difficulty filters; keeps each player's best run. */
    private fun fetchBoard(force: Boolean) {
        val k = "${commMode}_${commDiff}_$commRange"
        if (!force && commKey == k) return
        commKey = k; commList = emptyList(); commLoading = true; commError = ""; commSel = -1
        val q = StringBuilder("scores?select=id,created_at,nickname,mode,difficulty,platform,score,meters,dev_tools&order=score.desc&limit=400")
        if (commMode > 0) q.append("&mode=eq.").append(if (commMode == 1) "classic" else "ascent")
        if (commDiff >= 0) q.append("&difficulty=eq.").append(commDiff)
        if (commRange < 2) q.append("&created_at=gte.").append(java.net.URLEncoder.encode(sinceFor(commRange), "UTF-8"))
        Net.request(q.toString(), null) { res, err ->
            if (commKey != k) return@request
            commLoading = false
            if (err != null) { commError = err; return@request }
            try {
                val arr = JSONArray(res ?: "[]")
                // each player's top 3 runs make the board
                val count = HashMap<String, Int>()
                val out = ArrayList<Row>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val nick = o.getString("nickname")
                    val c = count[nick] ?: 0
                    if (c >= 3) continue
                    count[nick] = c + 1
                    out.add(Row(o.getLong("id"), nick, o.getString("platform"), o.getInt("score"), o.getInt("meters"),
                        o.optBoolean("dev_tools"), o.getString("mode"), o.getInt("difficulty")))
                }
                commList = out
            } catch (e: Exception) {
                commError = "Unexpected reply from server"
            }
        }
    }

    private fun submitRun(s0: Int, m0: Int, dur: Float, interactive: Boolean) {
        pendingPost = null
        if (!postScores) return
        // runs from a checkpoint count only what was climbed above it
        val s = s0 - startM
        val m = m0 - startM
        if (s <= 0) return
        // post any run that makes this player's top 3 for the mode and difficulty
        val mk = if (ascent) "a" else "c"
        val tk = "postedTop_${mk}_$diff"
        val saved = prefs.getString(tk, null)
        val top: List<Int> = if (saved != null) saved.split(",").mapNotNull { it.toIntOrNull() }
            else prefs.getInt("postedBest_${mk}_$diff", 0).let { if (it > 0) listOf(it) else emptyList() }
        if (top.size >= 3 && s <= top.min()) { postMsg = "Community: your top 3 are ${top.joinToString(", ")}"; postColor = MUTED; return }
        if (nickname.isEmpty()) {
            pendingPost = PendingPost(s0, m0, dur)
            if (interactive) askNick { submitRun(s0, m0, dur, true) }
            else { postMsg = "Tap Post score to join the community board"; postColor = SHARD_C }
            return
        }
        postMsg = "Posting to community board…"; postColor = MUTED
        val ghostB64: Any = if (startM == 0 && recN <= 100000) floatsToB64(rec.copyOf(recN)) else JSONObject.NULL
        val body = JSONObject()
            .put("p_nickname", nickname).put("p_mode", if (ascent) "ascent" else "classic")
            .put("p_difficulty", diff).put("p_platform", "android")
            .put("p_score", s).put("p_meters", m).put("p_sparks", sparkCount).put("p_best_combo", bestCombo)
            .put("p_duration_s", max(0.1f, dur).toDouble()).put("p_seed", seed).put("p_version", version)
            .put("p_dev_tools", ascent && devUsed).put("p_ghost", ghostB64)
        Net.request("rpc/submit_score", body.toString()) { _, err ->
            if (err == null) {
                prefs.edit().putString(tk, (top + s).sortedDescending().take(3).joinToString(",")).apply()
                postMsg = if (startM > 0) "Posted $s (climb above $startM m) as $nickname" else "Posted to the community board as $nickname"
                postColor = SHARD_C
                commKey = ""
            } else {
                postMsg = "Couldn't post: $err"; postColor = Color.rgb(255, 150, 150)
            }
        }
    }

    private fun raceCommunity(row: Row) {
        devNote = "Downloading ghost…"
        Net.request("scores?id=eq.${row.id}&select=ghost,seed", null) { res, err ->
            if (err != null) { devNote = "Couldn't download ghost: $err"; return@request }
            try {
                val o = JSONArray(res ?: "[]").getJSONObject(0)
                val data = b64ToFloats(o.getString("ghost"))
                pendingGhost = Ghost(o.getLong("seed"), 0, row.score, row.meters, data)
                raceName = row.nickname
                devNote = ""
                ascent = row.mode == "ascent"
                diff = row.difficulty.coerceIn(0, 2)
                refreshMode()
                startRun()
            } catch (e: Exception) {
                devNote = "That run has no ghost"
            }
        }
    }

    // ------------------------------------------------------------ skills

    private fun rank(id: String) = ranks[id] ?: 0
    private fun sk(id: String) = if (ascent) rank(id) else 0
    private fun skill(id: String) = SKILLS.first { it.id == id }
    private fun cost(s: Skill, next: Int) = if (devFree) 0 else if (s.keystone) 5 else next

    // advanced skills need their parent; keystones need one rank in every regular skill of the branch
    private fun unlocked(s: Skill): Boolean {
        val parent = s.after
        if (parent != null) return rank(parent) >= 1
        return !s.keystone || SKILLS.filter { it.branch == s.branch && !it.keystone && it.after == null }.all { rank(it.id) >= 1 }
    }
    private fun slingHold() = SLING_HOLD + 0.5f * sk("steady")

    private fun setRank(id: String, r: Int) {
        ranks[id] = r
        prefs.edit().putInt("sk_$id", r).apply()
    }

    private fun addSp(n: Int) {
        sp = max(0, sp + n)
        prefs.edit().putInt("sp", sp).apply()
    }

    private fun buy(s: Skill) {
        val r = rank(s.id)
        if (r >= s.max || !unlocked(s)) return
        val c = cost(s, r + 1)
        if (sp < c) return
        addSp(-c)
        setRank(s.id, r + 1)
        sound.play("milestone", 0.6f, 1.2f)
    }

    private fun spentOn(s: Skill): Int {
        var total = 0
        for (r in 1..rank(s.id)) total += if (s.keystone) 5 else r
        return total
    }

    private fun respec() {
        var refund = 0
        for (s in SKILLS) {
            refund += spentOn(s)
            setRank(s.id, 0)
        }
        addSp(refund)
    }

    private fun applySkills() {
        range = RANGE + 3f * sk("reach")
        ropeSpeed = ROPE_SPEED * (1f + 0.3f * sk("reel"))
        dragGain = DRAG_GAIN * (1f + 0.15f * sk("reel"))
        zipK = ZIP_K * (1f + 0.2f * sk("yank"))
        lmax = LMAX + 6f * sk("slack")
        pump = PUMP * (1f + 0.25f * sk("pump"))
        flingMul = 1.08f + 0.04f * sk("fling")
        airAcc = 35f * sk("air")
        fallCap = if (sk("feather") > 0) 170f - 35f * sk("feather") else Float.MAX_VALUE
        pickR = 2.5f + 2.5f * sk("magnet")
        comboWin = COMBO_WINDOW + 0.3f * sk("window")
        comboCap = 8 + 4 * sk("cap")
        voidMulSkill = 1f - 0.04f * sk("ward")
    }

    // ------------------------------------------------------------ world

    private fun resetWorld(fromM: Int, worldSeed: Long = System.nanoTime()) {
        seed = worldSeed
        rnd = Random(seed)
        recN = 0; recT = 0f
        applySkills()
        anchors.clear(); pickups.clear(); particles.clear(); floaters.clear()
        val y0 = -fromM * UNITS_PER_M
        genX = 50f; genY = y0 - 20f
        nextShardY = y0 - 500f
        nextPuY = y0 - 450f
        anchors.add(Anchor(50f, genY, AK.NORMAL, 0f, 0f, 0f))
        x = 50f; y = y0; vx = 0f; vy = 0f
        att = null; att2 = null; holding = false; lastAnchor = null; ctrl = false
        t = 0f; voidY = y0 + 130f + 20f * sk("ward"); best = -y0
        sparkCount = 0; sparkPts = 0; bonusPts = 0; combo = 0; bestCombo = 0; spRun = 0
        lastRelease = -10f; airborne = false
        nextMilestone = fromM / 100 * 100 + 100
        windLeft = sk("wind") > 0
        shield = false; dashCd = 0f; cometT = 0f; magnetT = 0f; slowT = 0f; sling = null; slingCd = 0f
        camY = y0 - 110f; camX = 0f
        trailN = 0
        generate()
    }

    private fun setupDemo() {
        resetWorld(0)
        val a = anchors[0]
        att = a; attT = ZIP_TIME; ctrl = true
        ropeL = 22f; baseL = 22f
        x = a.bx + 14f; y = a.y + 17f; vx = 40f
    }

    private fun f(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)

    // anchors never overlap: keep MIN_SEP between them, counting how far movers sway
    private fun swayOf(a: Anchor) = if (a.kind == AK.MOVER) a.amp else 0f
    private fun tooClose(a: Anchor, c: Anchor): Boolean {
        val dy = abs(a.y - c.y)
        if (dy >= MIN_SEP) return false
        return hypot(max(0f, abs(a.bx - c.bx) - swayOf(a) - swayOf(c)), dy) < MIN_SEP
    }
    private fun crowded(c: Anchor): Boolean {
        for (i in anchors.size - 1 downTo max(0, anchors.size - 10)) if (tooClose(anchors[i], c)) return true
        return false
    }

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
            // the main path anchor always goes in: drop any optional anchor in its way, and stop it swaying into a neighbour
            var m = Anchor(genX, genY, pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f))
            val n0 = anchors.size
            for (i in n0 - 1 downTo max(0, n0 - 10)) if (anchors[i].extra && tooClose(anchors[i], m)) anchors.removeAt(i)
            if (m.kind == AK.MOVER && crowded(m)) m = Anchor(m.bx, m.y, AK.NORMAL, m.amp, m.spd, m.ph)
            anchors.add(m)
            // an optional side anchor: up to 4 tries to find a clear spot, otherwise skip it
            if (rnd.nextFloat() < 0.35f) {
                for (k in 0 until 4) {
                    val e = Anchor(f(10f, 90f), genY + f(-8f, 8f), pickKind(h), f(8f, 16f), f(0.8f, 1.6f), f(0f, 6.28f))
                    if (!crowded(e)) { e.extra = true; anchors.add(e); break }
                }
            }
            if (rnd.nextFloat() < 0.6f) {
                if (rnd.nextBoolean()) {
                    val u = f(0.3f, 0.7f)
                    val side = if (rnd.nextBoolean()) 1f else -1f
                    val sx = (px + (genX - px) * u + side * f(16f, 28f)).coerceIn(4f, 96f)
                    pickups.add(Pickup(sx, py + (genY - py) * u + f(-6f, 6f), SPARK))
                } else {
                    pickups.add(Pickup((genX + f(-8f, 8f)).coerceIn(4f, 96f), genY - f(16f, 26f), SPARK))
                }
            }
            // Ascent extras use the same seeded generator, so ghost races stay identical
            if (ascent) {
                if (genY < nextShardY) {
                    nextShardY -= f(600f, 900f)
                    val sx = if (rnd.nextBoolean()) f(3f, 10f) else f(90f, 97f)
                    pickups.add(Pickup(sx, genY + f(-10f, 10f), SHARD))
                }
                if (genY < nextPuY) {
                    nextPuY -= f(550f, 950f)
                    val kind = PU_COMET + rnd.nextInt(4)
                    pickups.add(Pickup((genX + f(-14f, 14f)).coerceIn(6f, 94f), genY - f(6f, 12f), kind))
                }
            }
        }
        anchors.removeAll { it.y > voidY + 60f && it !== att && it !== att2 }
        pickups.removeAll { it.y > voidY + 60f }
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

    private fun target(exclude: Anchor? = null): Anchor? {
        var pick: Anchor? = null
        var bs = Float.MAX_VALUE
        for (a in anchors) {
            if (a.broken || a === exclude || (a === lastAnchor && t < lastAnchorUntil)) continue
            val d = hypot(a.x(t) - x, a.y - y)
            if (d < range && a.y < y + 5f) {
                val s = d + 0.6f * (a.y - y)
                if (s < bs) { bs = s; pick = a }
            }
        }
        return pick
    }

    private fun meters() = (best / UNITS_PER_M).toInt()
    private fun mult() = 1f + 0.25f * min(combo, comboCap)
    private fun score() = meters() + sparkPts + bonusPts

    private fun floater(s: String, c: Int) {
        floaters.add(Floater(s, x, y - 5f, 1.4f, c))
    }

    // ------------------------------------------------------------ simulation

    private fun constrain(a: Anchor, len: Float) {
        val ax = a.x(t)
        val dx = x - ax
        val dy = y - a.y
        val d = hypot(dx, dy)
        if (d > len) {
            val nx = dx / d
            val ny = dy / d
            x = ax + nx * len
            y = a.y + ny * len
            val vr = vx * nx + vy * ny
            if (vr > 0f) { vx -= vr * nx; vy -= vr * ny }
        }
    }

    private fun step(dt: Float, demo: Boolean) {
        t += dt
        if (!demo) {
            best = max(best, -y)
            voidY -= min(7f + best / 150f, 30f) * DIFFS[diff].voidMul * voidMulSkill * dt
            if (airborne && t - lastRelease > comboWin && combo > 0) combo = 0
            if (cometT > 0f) cometT -= dt
            if (magnetT > 0f) magnetT -= dt
            if (dashCd > 0f) dashCd -= dt
            if (slingCd > 0f) slingCd -= dt
        }

        if (holding && att == null && cometT <= 0f) {
            val a = target()
            if (a != null) grab(a)
        }

        val aiming = !demo && sling != null
        if (aiming) {
            vx = 0f; vy = 0f   // the ball holds still while you aim
        } else if (cometT > 0f) {
            att = null; att2 = null
            vy = min(vy, -170f)
            vx *= 1f - 2f * dt
        } else {
            vy += G * dt
        }
        val a = if (aiming) null else att
        if (a != null) {
            attT += dt
            val ax = a.x(t)
            val dx = x - ax
            val dy = y - a.y
            val d = max(hypot(dx, dy), 1e-4f)
            if (!ctrl && attT < ZIP_TIME && d > zipTo + 1f) {
                val pull = zipK * (d - zipTo)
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
                val drag = if (demo) 0f else (touchY - ctrlY) / max(sc, 1e-3f) * dragGain
                var want = baseL + drag
                if (want < LMIN) { baseL = LMIN - drag; want = LMIN }
                if (want > lmax) { baseL = lmax - drag; want = lmax }
                val s = ropeSpeed * dt
                ropeL = if (want > ropeL) min(want, ropeL + s) else max(want, ropeL - s)
            }
            if (y > a.y) {
                var tx = -dy / d
                var ty = dx / d
                if (tx * vx + ty * vy < 0f) { tx = -tx; ty = -ty }
                vx += tx * pump * dt
                vy += ty * pump * dt
            }
            if (!demo && attT > 3f) combo = 0
            if (!demo && a.kind == AK.FRAGILE && attT > FRAGILE_TIME) {
                a.broken = true
                att = null
                if (att2 == null) { airborne = true; lastRelease = t }
                burst(ax, a.y, Color.rgb(255, 140, 90), 18, 18f)
                sound.play("snap")
                shake = max(shake, 1.2f)
                haptic(HapticFeedbackConstants.LONG_PRESS)
            }
        } else if (!demo && !aiming && holding && airAcc > 0f && att2 == null && cometT <= 0f) {
            // air control: slide sideways to drift
            val steer = ((touchX - downX) / (60f * dp)).coerceIn(-1f, 1f)
            vx += steer * airAcc * dt
        }
        if (!demo && att2?.broken == true) att2 = null

        x += vx * dt
        y += vy * dt
        att?.let { constrain(it, ropeL) }
        att2?.let { constrain(it, rope2L) }
        if (fallCap < Float.MAX_VALUE && vy > fallCap) vy = fallCap
        val sp0 = hypot(vx, vy)
        if (sp0 > VMAX) { vx *= VMAX / sp0; vy *= VMAX / sp0 }
        if (demo) {
            val k = 1f - 0.8f * dt
            vx *= k; vy *= k
            return
        }

        // pickups
        val reach = ORB_R + pickR
        for (p in pickups) {
            if (p.taken) continue
            var dx = x - p.x
            var dy = y - p.y
            var d = hypot(dx, dy)
            if (magnetT > 0f && d < 32f && d > 0.01f) {
                p.x += dx / d * 120f * dt
                p.y += dy / d * 120f * dt
                dx = x - p.x; dy = y - p.y; d = hypot(dx, dy)
            }
            if (d < reach) collect(p)
        }

        recT += dt
        while (recT >= GHOST_DT) {
            recT -= GHOST_DT
            record()
        }
        if (meters() >= nextMilestone) {
            sound.play("milestone", 0.7f)
            if (ascent && nextMilestone > maxAtStart) {
                val pts = if (diff == 2) 2 else 1
                addSp(pts); spRun += pts
                floater("+$pts skill point${if (pts > 1) "s" else ""}", SHARD_C)
            }
            nextMilestone += 100
        }
        if (y > voidY - ORB_R) {
            when {
                shield -> { shield = false; rescue("Bubble popped!") }
                windLeft -> { windLeft = false; rescue("Second Wind!") }
                else -> die()
            }
        }
    }

    private fun rescue(msg: String) {
        sling = null
        att = null; att2 = null
        vy = -210f
        // bounce back toward the middle of the play field, never away from it
        vx = ((W / 2f - x) * 1.6f).coerceIn(-80f, 80f)
        voidY = y + 70f
        burst(x, y, SHARD_C, 30, 26f)
        shake = 2f
        sound.play("boost")
        haptic(HapticFeedbackConstants.LONG_PRESS)
        floater(msg, SHARD_C)
    }

    private fun collect(p: Pickup) {
        p.taken = true
        when (p.kind) {
            SPARK -> {
                sparkCount++
                sparkPts += (5 * mult()).toInt()
                burst(p.x, p.y, Color.rgb(255, 230, 140), 10, 14f)
                sound.play("spark", 0.9f, 1f + 0.05f * min(combo, 8))
            }
            SHARD -> {
                addSp(1); spRun++
                burst(p.x, p.y, SHARD_C, 24, 22f)
                sound.play("milestone", 0.9f, 1.3f)
                floater("+1 skill point", SHARD_C)
            }
            else -> activate(p.kind)
        }
        haptic(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun activate(kind: Int) {
        when (kind) {
            PU_COMET -> cometT = 3f
            PU_MAGNET -> magnetT = 10f
            PU_BUBBLE -> shield = true
            PU_SLOW -> slowT = 5f
        }
        val c = PU_COLORS[kind] ?: WARM
        burst(x, y, c, 20, 20f)
        sound.play("boost", 0.8f, 1.2f)
        floater(PU_NAMES[kind] ?: "", c)
    }

    private fun grab(a: Anchor) {
        val dist = hypot(a.x(t) - x, a.y - y)
        if (st == St.PLAY) {
            if (airborne && t - lastRelease < comboWin) {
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

    // aim: pull direction and power, with a wobble that grows with power (the wobble is real)
    private fun slingAim(s: Sling): Pair<Float, Float> {
        val dx = s.ox - s.px
        val dy = s.oy - s.py
        val power = min(1f, hypot(dx, dy) / (SLING_PULL * dp))
        val wob = power * power * 0.38f * (sin(stT * 23f) * 0.6f + sin(stT * 37f + 1.3f) * 0.4f)
        return power to (atan2(dy, dx) + wob)
    }

    private fun fireSling() {
        val s = sling ?: return
        val (power, ang) = slingAim(s)
        if (power < 0.12f) { sling = null; return }
        sling = null
        slingCd = SLING_CD
        val v = SLING_V * (0.35f + 0.65f * power)
        vx = cos(ang) * v; vy = sin(ang) * v
        att?.let { lastAnchor = it; lastAnchorUntil = t + 0.4f }
        att = null; att2 = null
        holding = false
        airborne = true
        lastRelease = t
        burst(x, y, Color.rgb(255, 200, 120), 22, 30f)
        sound.play("boost", 0.9f, 1.2f)
        shake = max(shake, 1f)
        haptic(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun cancelSling(timedOut: Boolean) {
        sling = null
        if (timedOut) { slingCd = SLING_CD * 0.5f; floater("Slingshot slipped", MUTED) }
    }

    private fun release() {
        holding = false
        att2 = null
        val a = att ?: return
        lastAnchor = a
        lastAnchorUntil = t + 0.4f
        att = null
        airborne = true
        lastRelease = t
        val k = if (a.kind == AK.BOOST) flingMul + 0.22f else flingMul
        vx *= k; vy *= k
        if (a.kind == AK.BOOST) {
            burst(x, y, Color.rgb(120, 255, 170), 14, 20f)
            sound.play("boost")
        } else {
            sound.play("release", 0.6f)
        }
        if (tut == 2) finishTutorial()
    }

    private fun dash() {
        dashCd = DASH_COOLDOWN
        vy = min(vy, 0f) - 140f
        vx *= 0.7f
        burst(x, y, Color.rgb(255, 230, 150), 16, 20f)
        sound.play("boost", 0.8f, 1.4f)
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun finishTutorial() {
        tut = 3
        prefs.edit().putBoolean("tutDone", true).apply()
    }

    private fun die() {
        go(St.OVER)
        att = null; att2 = null
        holding = false
        burst(x, y, WARM, 40, 30f)
        shake = 2.5f
        sound.rumble(0f)
        sound.play("death")
        haptic(HapticFeedbackConstants.LONG_PRESS)
        val m = meters()
        if (m > maxReached(diff)) prefs.edit().putInt(key("maxM_$diff"), m).apply()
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
        postMsg = ""
        submitRun(s, m, t, false)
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
        if (s != St.PLAY) sling = null
        if (s != St.MENU) optionsOpen = false
    }

    private fun startRun() {
        sound.restartRun()   // every climb starts the music from bar 1
        prefs.edit().putInt("diff", diff).putBoolean("ascent", ascent).apply()
        maxAtStart = maxReached(diff)
        val pg = pendingGhost
        if (pg != null) {
            pendingGhost = null
            ghost = pg
            ghostOn = true
            startM = 0
            resetWorld(0, pg.seed)
        } else {
            raceName = ""
            ghost = loadGhost(diff)
            val g = ghost
            ghostOn = racing && g != null
            if (ghostOn && g != null) {
                startM = g.startM
                resetWorld(startM, g.seed)
            } else {
                resetWorld(startM)
            }
        }
        go(St.PLAY)
        vy = -150f
        if (ascent && devStartPu > 0) activate(PU_COMET + devStartPu - 1)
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

    private fun refreshMode() {
        menuGhost = loadGhost(diff)
        startM = startM.coerceAtMost(maxStart())
        scoresTab = diff
    }

    fun onHostPause() {
        if (st == St.PLAY) {
            holding = false
            go(St.PAUSE)
        }
        sound.rumble(0f)
        sound.hostPause()
    }

    fun onHostResume() = sound.hostResume()

    fun onBack(): Boolean = when (st) {
        St.PLAY -> { holding = false; go(St.PAUSE); sound.rumble(0f); true }
        St.PAUSE -> { go(St.PLAY); true }
        St.SCORES, St.OVER, St.SKILLS, St.DEV -> { toMenu(); true }
        St.MENU -> if (optionsOpen) { optionsOpen = false; true } else false
    }

    fun releaseSound() = sound.release()

    private fun update(dt: Float) {
        stT += dt
        titleTapT += dt
        shake = max(0f, shake - dt * 4f)
        when (st) {
            St.PLAY -> {
                sling?.let { it.rt += dt; if (it.rt > slingHold()) cancelSling(true) }
                val simDt = (if (slowT > 0f) dt * 0.5f else dt) * (if (sling != null) SLING_SLOW else 1f)
                if (slowT > 0f) slowT -= dt
                acc += simDt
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
            St.MENU, St.SCORES, St.SKILLS, St.DEV -> {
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
        val scene = when (st) { St.PLAY -> 1; St.PAUSE -> 2; St.OVER -> 3; else -> 0 }
        sound.musicTick(dt, scene, if (st == St.PLAY) ((140f - (voidY - y)) / 90f).coerceIn(0f, 1f) else 0f)
        val pit = particles.iterator()
        while (pit.hasNext()) {
            val p = pit.next()
            p.x += p.vx * dt; p.y += p.vy * dt; p.life -= dt
            if (p.life <= 0f) pit.remove()
        }
        val fit = floaters.iterator()
        while (fit.hasNext()) {
            val f = fit.next()
            f.y -= 8f * dt; f.life -= dt
            if (f.life <= 0f) fit.remove()
        }
    }

    // ------------------------------------------------------------ input

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                primaryId = e.getPointerId(0)
                if (st == St.PLAY) {
                    val hit = buttons.firstOrNull { it.r.contains(e.x, e.y) }
                    if (hit != null) {
                        hit.action()
                    } else {
                        // Star Dash: double-tap while flying
                        if (sk("dash") > 0 && att == null && dashCd <= 0f && t - lastDownT < 0.3f) dash()
                        lastDownT = t
                        holding = true
                        touchX = e.x; touchY = e.y; downX = e.x
                    }
                } else if (st == St.MENU && optionsOpen && sliders.firstOrNull { it.r.contains(e.x, e.y) }?.also { dragSlider = it } != null) {
                    dragSlider?.set?.invoke(e.x)
                } else if (stT > 0.25f) {
                    buttons.firstOrNull { it.r.contains(e.x, e.y) }?.let {
                        sound.play("click")
                        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
                        it.action()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Slingshot: a second finger slows time and loads a shot
                if (st == St.PLAY && sk("twin") > 0 && att != null && sling == null && slingCd <= 0f && cometT <= 0f) {
                    val i = e.actionIndex
                    sling = Sling(e.getPointerId(i), e.getX(i), e.getY(i), e.getX(i), e.getY(i))
                    sound.play("grab", 0.7f, 0.7f)
                    haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (st == St.PLAY) {
                    if (id == primaryId) {
                        if (sling != null) cancelSling(false)
                        release()
                        primaryId = -1
                    } else if (sling?.id == id) {
                        fireSling()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(primaryId)
                if (i >= 0) { touchX = e.getX(i); touchY = e.getY(i) }
                if (i >= 0) dragSlider?.set?.invoke(e.getX(i))
                sling?.let { s ->
                    val j = e.findPointerIndex(s.id)
                    if (j >= 0) { s.px = e.getX(j); s.py = e.getY(j) }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragSlider = null
                if (st == St.PLAY) release()
            }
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
            St.SKILLS -> fade(canvas, 0f) { drawSkills(it) }
            St.DEV -> fade(canvas, 0f) { drawDev(it) }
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

        if (st == St.PLAY && att == null && cometT <= 0f) {
            stroke.strokeWidth = 0.3f
            stroke.color = Color.argb(if (holding) 70 else 28, 255, 220, 160)
            c.drawCircle(x, y, range, stroke)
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

        if (inRun) for (p in pickups) {
            if (p.taken || p.y < top || p.y > bottom) continue
            when (p.kind) {
                SPARK -> {
                    val q = 0.8f + 0.2f * sin(t * 5f + p.x)
                    fill.color = Color.argb(70, 255, 220, 120)
                    c.drawCircle(p.x, p.y, 2.4f * q, fill)
                    fill.color = Color.rgb(255, 230, 150)
                    c.drawCircle(p.x, p.y, 1.1f * q, fill)
                }
                SHARD -> {
                    // a slowly spinning crystal
                    val q = 1f + 0.15f * sin(t * 4f)
                    fill.color = Color.argb(70, 120, 230, 255)
                    c.drawCircle(p.x, p.y, 4.5f * q, fill)
                    c.save()
                    c.rotate(t * 60f, p.x, p.y)
                    starPath.reset()
                    starPath.moveTo(p.x, p.y - 2.6f * q)
                    starPath.lineTo(p.x + 1.5f * q, p.y)
                    starPath.lineTo(p.x, p.y + 2.6f * q)
                    starPath.lineTo(p.x - 1.5f * q, p.y)
                    starPath.close()
                    fill.color = SHARD_C
                    c.drawPath(starPath, fill)
                    c.restore()
                }
                else -> {
                    val col = PU_COLORS[p.kind] ?: WARM
                    val q = 1f + 0.12f * sin(t * 6f)
                    fill.color = Color.argb(70, Color.red(col), Color.green(col), Color.blue(col))
                    c.drawCircle(p.x, p.y, 3.8f * q, fill)
                    stroke.strokeWidth = 0.5f
                    stroke.color = col
                    c.drawCircle(p.x, p.y, 2.4f * q, stroke)
                    text.textAlign = Paint.Align.CENTER
                    text.typeface = Typeface.DEFAULT_BOLD
                    text.textSize = 2.6f
                    text.color = col
                    val letter = when (p.kind) {
                        PU_COMET -> "C"
                        PU_MAGNET -> "M"
                        PU_BUBBLE -> "B"
                        else -> "S"
                    }
                    c.drawText(letter, p.x, p.y + 0.9f, text)
                }
            }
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
        att2?.let {
            stroke.strokeWidth = 0.8f
            stroke.color = Color.argb(90, 120, 230, 255)
            c.drawLine(it.x(t), it.y, x, y, stroke)
            stroke.strokeWidth = 0.3f
            stroke.color = Color.rgb(200, 245, 255)
            c.drawLine(it.x(t), it.y, x, y, stroke)
        }

        if (trailN > 1) {
            val start = (trailHead - trailN + TRAIL) % TRAIL
            val hot = combo >= 2
            for (i in 1 until trailN) {
                val p = (start + i - 1) % TRAIL
                val q = (start + i) % TRAIL
                stroke.strokeWidth = 0.3f + 1.6f * i / trailN
                stroke.color = when {
                    cometT > 0f -> Color.argb(i * 160 / trailN, 255, 120, 80)
                    hot -> Color.argb(i * 140 / trailN, 255, 120, 200)
                    else -> Color.argb(i * 120 / trailN, 255, 179, 71)
                }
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
            if (shield) {
                stroke.strokeWidth = 0.4f
                stroke.color = Color.argb(180, 140, 220, 255)
                c.drawCircle(0f, 0f, ORB_R * 2.1f + 0.3f * sin(t * 6f), stroke)
            }
            if (magnetT > 0f) {
                stroke.strokeWidth = 0.25f
                stroke.color = Color.argb(60, 255, 220, 90)
                c.drawCircle(0f, 0f, 32f * ((t * 0.8f) % 1f), stroke)
            }
            val ring = ORB_R * 1.9f
            if (inRun && sk("twin") > 0 && slingCd > 0f && sling == null) {
                stroke.strokeWidth = 0.45f
                stroke.color = Color.argb(140, 255, 200, 120)
                c.drawArc(RectF(-ring, -ring, ring, ring), -90f, 360f * (1f - slingCd / SLING_CD), false, stroke)
            }
            sling?.let { s ->
                val (power, ang) = slingAim(s)
                // aim arrow: dark outline under a bright shaft and head, longer and redder with power
                val len = 10f + 34f * power
                val cg = (225 - 165 * power).toInt()
                val cb = (110 - 80 * power).toInt()
                val ca = cos(ang)
                val sa = sin(ang)
                val x0 = ca * ORB_R * 1.3f
                val y0 = sa * ORB_R * 1.3f
                val tx = ca * len
                val ty = sa * len
                val hl = 4.2f
                val hw = 2.6f
                val bx = tx - ca * hl
                val by = ty - sa * hl
                val head = Path().apply {
                    moveTo(tx, ty); lineTo(bx - sa * hw, by + ca * hw); lineTo(bx + sa * hw, by - ca * hw); close()
                }
                val oldCap = stroke.strokeCap
                val oldJoin = stroke.strokeJoin
                stroke.strokeCap = Paint.Cap.ROUND
                stroke.strokeJoin = Paint.Join.ROUND
                stroke.strokeWidth = 0.4f
                stroke.color = Color.argb(150, 255, 235, 200)
                c.drawLine(0f, 0f, -ca * 7f * power, -sa * 7f * power, stroke)
                stroke.strokeWidth = 2.3f
                stroke.color = Color.argb(180, 10, 6, 24)
                c.drawLine(x0, y0, bx, by, stroke)
                stroke.strokeWidth = 1.2f
                c.drawPath(head, stroke)
                stroke.strokeWidth = 1.15f
                stroke.color = Color.rgb(255, cg, cb)
                c.drawLine(x0, y0, bx, by, stroke)
                fill.color = Color.rgb(255, cg, cb)
                c.drawPath(head, fill)
                stroke.strokeCap = oldCap
                stroke.strokeJoin = oldJoin
                val r2 = ORB_R * 2.2f
                stroke.strokeWidth = 0.55f
                stroke.color = Color.argb(215, 255, cg, cb)
                c.drawArc(RectF(-r2, -r2, r2, r2), -90f, 360f * (1f - s.rt / slingHold()), false, stroke)
            }
            c.restore()
        }

        for (p in particles) {
            fill.color = p.color
            fill.alpha = (min(1f, p.life * 2f) * 255).toInt()
            c.drawCircle(p.x, p.y, 0.6f, fill)
        }

        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = 3.4f
        for (f in floaters) {
            text.color = f.color
            text.alpha = (min(1f, f.life) * 255).toInt()
            c.drawText(f.s, f.x.coerceIn(camX + 15f, camX + W - 15f), f.y, text)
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

    private fun dim(c: Canvas, a: Int) {
        fill.color = Color.argb(a, 6, 4, 16)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
    }

    // ------------------------------------------------------------ screens

    private fun drawMenu(c: Canvas) {
        dim(c, 90)
        val cx = width / 2f
        val pad = 28 * dp
        val bw = width - pad * 2
        var yy = max(height * 0.08f, 64 * dp)
        label(c, "Tether", cx, yy, 54f, WARM, bold = true)
        // options (Classic mode lives here), top left
        button(c, RectF(16 * dp, 20 * dp, 108 * dp, 60 * dp), "Options", false, size = 14f) { optionsOpen = true }
        yy += 26 * dp
        label(c, "a one-thumb climb", cx, yy, 14f, MUTED)
        yy += 22 * dp
        label(c, if (ascent) "Ascent · skills, skill points and power-ups" else "Classic mode · pure skill, the original rules",
            cx, yy, 13f, if (ascent) SHARD_C else WARM)
        val half = (bw - 10 * dp) / 2f
        yy += 2 * dp

        // difficulty
        yy += 14 * dp
        val segW = (bw - 16 * dp) / 3f
        for (i in 0..2) {
            val l = pad + i * (segW + 8 * dp)
            button(c, RectF(l, yy, l + segW, yy + 44 * dp), DIFFS[i].name, false, selected = i == diff, size = 15f) {
                diff = i
                prefs.edit().putInt("diff", diff).apply()
                refreshMode()
            }
        }

        // start height, behind its own button (everyone starts at 0 m by default)
        val g = menuGhost
        val race = racing && g != null
        yy += 44 * dp + 14 * dp
        val shownM = if (race && g != null) g.startM else startM
        button(c, RectF(pad, yy, width - pad, yy + 44 * dp), "Start height: $shownM m ${if (heightOpen) "▴" else "▾"}", false,
            selected = heightOpen, size = 14f) { heightOpen = !heightOpen }
        yy += 54 * dp
        if (heightOpen) {
            val cps = checkpoints(diff)
            val idx = cps.indexOf(startM).coerceAtLeast(0)
            val arrowW = 56 * dp
            button(c, RectF(pad, yy, pad + arrowW, yy + 44 * dp), "‹", false, enabled = !race && idx > 0, size = 24f) {
                startM = cps[idx - 1]
            }
            button(c, RectF(width - pad - arrowW, yy, width - pad, yy + 44 * dp), "›", false,
                enabled = !race && idx < cps.size - 1, size = 24f) {
                startM = cps[idx + 1]
            }
            label(c, "$shownM m", cx, yy + 30 * dp, 21f, INK, bold = true)
            yy += 44 * dp + 20 * dp
            val hint = when {
                race -> "Racing the ghost starts where it started"
                cps.size == 1 -> "Reach 100 m to unlock checkpoints"
                else -> "Checkpoints unlock every 100 m you reach"
            }
            label(c, hint, cx, yy, 12f, MUTED)
            yy += 12 * dp
        }

        // ghost toggle
        if (g == null) {
            button(c, RectF(pad, yy, width - pad, yy + 44 * dp), "Ghost: set a best score to record one", false,
                enabled = false, size = 13f) {}
        } else {
            val txt = if (racing) "Racing ghost of best (${g.score} pts, ${g.meters} m)" else "Race ghost of best: off"
            button(c, RectF(pad, yy, width - pad, yy + 44 * dp), txt, false, selected = racing, size = 13f) {
                racing = !racing
                prefs.edit().putBoolean("race", racing).apply()
            }
        }

        // actions
        yy += 44 * dp + 16 * dp
        button(c, RectF(pad, yy, width - pad, yy + 58 * dp), "Climb", true, size = 21f) { startRun() }
        yy += 68 * dp
        button(c, RectF(pad, yy, pad + half, yy + 48 * dp), "High scores", false, size = 15f) {
            scoresTab = diff
            go(St.SCORES)
        }
        button(c, RectF(width - pad - half, yy, width - pad, yy + 48 * dp),
            if (sp > 0) "Skills · $sp SP" else "Skills", false, selected = sp > 0 && ascent, size = 15f) {
            go(St.SKILLS)
        }
        label(c, "best ${bestScore(diff)} · ${if (ascent) "Ascent" else "Classic"} ${DIFFS[diff].name} · v$version",
            cx, height - 20 * dp, 12f, MUTED)
        if (optionsOpen) drawOptions(c)
    }

    private class Slider(val r: RectF, val set: (Float) -> Unit)
    private val sliders = ArrayList<Slider>()
    private var dragSlider: Slider? = null

    private fun slider(c: Canvas, l: Float, t0: Float, w: Float, v: Float, on: Boolean, set: (Float) -> Unit) {
        val h = 44 * dp
        val cy = t0 + h / 2f
        val inset = 12 * dp
        val track = w - inset * 2
        fill.color = Color.argb(46, 255, 255, 255)
        c.drawRoundRect(l + inset, cy - 4 * dp, l + inset + track, cy + 4 * dp, 4 * dp, 4 * dp, fill)
        fill.color = if (on) WARM else Color.argb(90, 255, 179, 71)
        c.drawRoundRect(l + inset, cy - 4 * dp, l + inset + max(8 * dp, track * v), cy + 4 * dp, 4 * dp, 4 * dp, fill)
        fill.color = if (on) Color.rgb(255, 236, 200) else Color.rgb(150, 140, 160)
        c.drawCircle(l + inset + track * v, cy, 11 * dp, fill)
        sliders.add(Slider(RectF(l, t0, l + w, t0 + h)) { x -> set(((x - l - inset) / track).coerceIn(0f, 1f)) })
    }

    private fun drawOptions(c: Canvas) {
        buttons.clear()   // the overlay takes every tap
        sliders.clear()
        dim(c, 205)
        val pad = 20 * dp
        val ph = 450 * dp
        val top = max(20 * dp, (height - ph) / 2f)
        val bot = top + ph
        val cx = width / 2f
        val lx = pad + 18 * dp
        val inner = width - pad * 2 - 36 * dp
        fill.color = Color.rgb(22, 17, 44)
        c.drawRoundRect(pad, top, width - pad, bot, 24 * dp, 24 * dp, fill)
        stroke.strokeWidth = 1.5f * dp
        stroke.color = Color.argb(115, 255, 179, 71)
        c.drawRoundRect(pad, top, width - pad, bot, 24 * dp, 24 * dp, stroke)
        label(c, "Options", cx, top + 42 * dp, 26f, WARM, bold = true)
        var yy = top + 66 * dp
        fun row(name: String, on: Boolean, toggle: () -> Unit, vol: Float, setVol: (Float) -> Unit) {
            label(c, name, lx, yy + 27 * dp, 16f, INK, bold = true, align = Paint.Align.LEFT)
            label(c, "${(vol * 100).toInt()}%", lx + inner - 102 * dp, yy + 27 * dp, 14f, MUTED, align = Paint.Align.RIGHT)
            button(c, RectF(lx + inner - 88 * dp, yy, lx + inner, yy + 40 * dp), if (on) "On" else "Off", false, selected = on, size = 15f) { toggle() }
            yy += 44 * dp
            slider(c, lx - 12 * dp, yy, inner + 24 * dp, vol, on, setVol)
            yy += 54 * dp
        }
        row("Sound effects", sound.enabled, {
            sound.enabled = !sound.enabled; prefs.edit().putBoolean("sound", sound.enabled).apply()
        }, sound.sfxVol) { v -> sound.sfxVol = v; prefs.edit().putFloat("sfxVol", v).apply() }
        row("Music", sound.musicOn, {
            sound.musicOn = !sound.musicOn; prefs.edit().putBoolean("music", sound.musicOn).apply()
        }, sound.musicVol) { v -> sound.musicVol = v; prefs.edit().putFloat("musicVol", v).apply() }
        button(c, RectF(lx, yy, lx + inner, yy + 48 * dp), "Classic mode: ${if (ascent) "off" else "on"}", false, selected = !ascent, size = 16f) {
            ascent = !ascent; prefs.edit().putBoolean("ascent", ascent).apply(); refreshMode()
        }
        label(c, "The original rules: no skills, skill points", cx, yy + 70 * dp, 13f, MUTED)
        label(c, "or power-ups. Scores are kept separately.", cx, yy + 88 * dp, 13f, MUTED)
        button(c, RectF(lx, bot - 64 * dp, lx + inner, bot - 16 * dp), "Done", true, size = 17f) {
            optionsOpen = false
        }
        // taps on the panel do nothing; taps outside it close the overlay (first match wins)
        buttons.add(Btn(RectF(pad, top, width - pad, bot)) {})
        buttons.add(Btn(RectF(0f, 0f, width.toFloat(), height.toFloat())) { optionsOpen = false })
    }

    private fun drawSkills(c: Canvas) {
        dim(c, 150)
        val pad = 16 * dp
        val cx = width / 2f
        var yy = 50 * dp
        label(c, "Skill tree", pad + 4 * dp, yy, 28f, WARM, bold = true, align = Paint.Align.LEFT)
        label(c, "$sp SP${if (devFree) " · free" else ""}", width - pad - 4 * dp, yy, 20f, SHARD_C, bold = true, align = Paint.Align.RIGHT)
        yy += 22 * dp
        label(c, "Skills only apply in Ascent mode", pad + 4 * dp, yy, 12f, MUTED, align = Paint.Align.LEFT)
        yy += 14 * dp
        val segW = (width - pad * 2 - 16 * dp) / 3f
        for (i in 0..2) {
            val l = pad + i * (segW + 8 * dp)
            button(c, RectF(l, yy, l + segW, yy + 42 * dp), BRANCHES[i], false, selected = i == skillTab, size = 15f) {
                skillTab = i
            }
        }
        yy += 42 * dp + 14 * dp

        val list = SKILLS.filter { it.branch == skillTab }
        val footer = 64 * dp
        val cardH = min(92 * dp, (height - yy - footer - 12 * dp) / list.size - 8 * dp)
        for ((i, s) in list.withIndex()) {
            val top = yy + i * (cardH + 8 * dp)
            val r = rank(s.id)
            val open = unlocked(s)
            // connecting line down the tree
            if (i > 0) {
                stroke.strokeWidth = 3 * dp
                stroke.color = if (rank(list[i - 1].id) > 0) Color.argb(160, 255, 179, 71) else Color.argb(60, 255, 255, 255)
                c.drawLine(pad + 28 * dp, top - 8 * dp, pad + 28 * dp, top, stroke)
            }
            fill.color = if (s.keystone) Color.argb(235, 40, 26, 64) else PANEL
            c.drawRoundRect(pad, top, width - pad, top + cardH, 16 * dp, 16 * dp, fill)
            if (s.keystone) {
                stroke.strokeWidth = 1.5f * dp
                stroke.color = Color.argb(if (r > 0) 255 else 120, 255, 179, 71)
                c.drawRoundRect(pad, top, width - pad, top + cardH, 16 * dp, 16 * dp, stroke)
            }
            val nameCol = if (!open) MUTED else if (r > 0) WARM else INK
            label(c, (if (s.keystone) "★ " else "") + s.name, pad + 16 * dp, top + 26 * dp, 16f, nameCol, bold = true, align = Paint.Align.LEFT)
            label(c, if (open) s.desc else if (s.after != null) "Needs ${SKILLS.first { it.id == s.after }.name}" else "Needs 1 rank in every other ${BRANCHES[s.branch]} skill",
                pad + 16 * dp, top + 46 * dp, 12f, MUTED, align = Paint.Align.LEFT)
            // rank pips
            for (k in 0 until s.max) {
                fill.color = if (k < r) WARM else Color.argb(60, 255, 255, 255)
                c.drawCircle(pad + 22 * dp + k * 16 * dp, top + cardH - 16 * dp, 5 * dp, fill)
            }
            val bx = width - pad - 92 * dp
            val br = RectF(bx, top + cardH / 2f - 20 * dp, width - pad - 12 * dp, top + cardH / 2f + 20 * dp)
            if (r >= s.max) {
                label(c, "Maxed", br.centerX(), br.centerY() + 5 * dp, 14f, WARM, bold = true)
            } else {
                val cst = cost(s, r + 1)
                val can = open && sp >= cst
                button(c, br, if (cst == 0) "Free" else "$cst SP", can, enabled = can, size = 14f) { buy(s) }
            }
        }

        val by = height - footer
        val half = (width - pad * 2 - 10 * dp) / 2f
        button(c, RectF(pad, by, pad + half, by + 48 * dp), "Back", false) { toMenu() }
        button(c, RectF(width - pad - half, by, width - pad, by + 48 * dp), "Reset (refund)", false, size = 15f) { respec() }
    }

    private fun drawDev(c: Canvas) {
        dim(c, 170)
        val pad = 20 * dp
        var yy = 52 * dp
        label(c, "Developer menu", pad, yy, 26f, Color.rgb(255, 120, 120), bold = true, align = Paint.Align.LEFT)
        yy += 22 * dp
        label(c, "Testing tools · $sp SP", pad, yy, 13f, MUTED, align = Paint.Align.LEFT)
        yy += 16 * dp
        val bh = 46 * dp
        val gap = 8 * dp
        val half = (width - pad * 2 - 10 * dp) / 2f
        fun row(l: String, la: () -> Unit, r: String, ra: () -> Unit) {
            button(c, RectF(pad, yy, pad + half, yy + bh), l, false, size = 14f, action = la)
            button(c, RectF(width - pad - half, yy, width - pad, yy + bh), r, false, size = 14f, action = ra)
            yy += bh + gap
        }
        fun wide(s: String, sel: Boolean = false, a: () -> Unit) {
            button(c, RectF(pad, yy, width - pad, yy + bh), s, false, selected = sel, size = 14f, action = a)
            yy += bh + gap
        }
        val used = { devUsed = true; prefs.edit().putBoolean("devUsed", true).apply() }
        row("+1 skill point", { used(); addSp(1) }, "+10 skill points", { used(); addSp(10) })
        row("Remove all SP", { addSp(-sp) }, "Max all skills", { used(); for (s in SKILLS) setRank(s.id, s.max) })
        wide("Reset all skills (no refund)") { for (s in SKILLS) setRank(s.id, 0) }
        wide(if (devFree) "Free upgrades: ON" else "Free upgrades: off", devFree) {
            devFree = !devFree
            if (devFree) used()
            prefs.edit().putBoolean("dev_free", devFree).apply()
        }
        val puName = if (devStartPu == 0) "none" else PU_NAMES[PU_COMET + devStartPu - 1]
        wide("Start Ascent runs with: $puName", devStartPu > 0) {
            devStartPu = (devStartPu + 1) % 5
            if (devStartPu > 0) used()
            prefs.edit().putInt("dev_pu", devStartPu).apply()
        }
        val modeName = if (ascent) "Ascent" else "Classic"
        wide("Unlock checkpoints to 1000 m ($modeName ${DIFFS[diff].name})") {
            prefs.edit().putInt(key("maxM_$diff"), max(1000, maxReached(diff))).apply()
        }
        wide("Clear scores & ghost ($modeName ${DIFFS[diff].name})") {
            prefs.edit().remove(key("scores_$diff")).remove(key("maxM_$diff")).apply()
            ghostFile(diff).delete()
            refreshMode()
            startM = 0
        }
        wide("Replay tutorial") {
            tut = 0
            prefs.edit().putBoolean("tutDone", false).apply()
        }
        row("Test leaderboard", {
            devNote = "Testing…"
            val body = JSONObject().put("p_mode", "classic").put("p_difficulty", 1).put("p_limit", 1)
            Net.request("rpc/get_board", body.toString()) { res, err ->
                devNote = if (err != null) "Leaderboard error: $err"
                else "Leaderboard OK (${if ((res ?: "[]").trim() == "[]") "no scores yet" else "has scores"})"
            }
        }, "Reset Ascent + dev flag", {
            for (s in SKILLS) setRank(s.id, 0)
            addSp(-sp)
            devFree = false; devStartPu = 0; devUsed = false
            prefs.edit().putBoolean("dev_free", false).putInt("dev_pu", 0).putBoolean("devUsed", false).apply()
            devNote = "Ascent progress reset; scores no longer marked as dev"
        })
        if (devNote.isNotEmpty()) label(c, devNote, width / 2f, yy + 14 * dp, 13f, SHARD_C)
        button(c, RectF(pad, height - 72 * dp, width - pad, height - 24 * dp), "Back", true) { toMenu() }
    }

    private fun drawScores(c: Canvas) {
        dim(c, 120)
        val pad = 20 * dp
        val cx = width / 2f
        panel(c, pad, height * 0.06f, width - pad, height - 20 * dp)
        var yy = height * 0.06f + 44 * dp
        label(c, "High scores", cx, yy, 26f, WARM, bold = true)
        yy += 18 * dp
        label(c, if (scoresView == 1) "Everyone's best runs" else if (ascent) "Your Ascent runs" else "Your Classic runs", cx, yy, 13f, MUTED)
        yy += 10 * dp
        val inner = width - pad * 4
        val half = (inner - 8 * dp) / 2f
        button(c, RectF(pad * 2, yy, pad * 2 + half, yy + 38 * dp), "Mine", false, selected = scoresView == 0, size = 14f) { scoresView = 0 }
        button(c, RectF(pad * 2 + half + 8 * dp, yy, pad * 2 + inner, yy + 38 * dp), "Community", false,
            selected = scoresView == 1, size = 14f) { scoresView = 1; fetchBoard(false) }
        yy += 46 * dp
        val segW = (inner - 16 * dp) / 3f
        if (scoresView == 0) {
            for (i in 0..2) {
                val l = pad * 2 + i * (segW + 8 * dp)
                button(c, RectF(l, yy, l + segW, yy + 38 * dp), DIFFS[i].name, false, selected = i == scoresTab, size = 14f) {
                    scoresTab = i
                }
            }
            yy += 46 * dp
        } else {
            val modes = arrayOf("All modes", "Classic", "Ascent")
            for (i in 0..2) {
                val l = pad * 2 + i * (segW + 8 * dp)
                button(c, RectF(l, yy, l + segW, yy + 32 * dp), modes[i], false, selected = i == commMode, size = 13f) {
                    commMode = i
                    fetchBoard(false)
                }
            }
            yy += 38 * dp
            val s4 = (inner - 24 * dp) / 4f
            val dn = arrayOf("All", "Easy", "Normal", "Hard")
            for (i in 0..3) {
                val l = pad * 2 + i * (s4 + 8 * dp)
                button(c, RectF(l, yy, l + s4, yy + 32 * dp), dn[i], false, selected = i - 1 == commDiff, size = 13f) {
                    commDiff = i - 1
                    fetchBoard(false)
                }
            }
            yy += 38 * dp
        }
        val lx = pad * 2
        val rx = width - pad * 2
        val bottomBtns = height - 20 * dp - 70 * dp
        if (scoresView == 1) {
            val names = arrayOf("Today", "This week", "All-time")
            for (i in 0..2) {
                val l = pad * 2 + i * (segW + 8 * dp)
                button(c, RectF(l, yy, l + segW, yy + 32 * dp), names[i], false, selected = i == commRange, size = 13f) {
                    commRange = i
                    fetchBoard(false)
                }
            }
            yy += 58 * dp
            fetchBoard(false)
            when {
                commLoading -> label(c, "Loading…", cx, yy + 10 * dp, 15f, MUTED)
                commError.isNotEmpty() -> {
                    label(c, "Couldn't load the board:", cx, yy + 10 * dp, 14f, Color.rgb(255, 150, 150))
                    label(c, commError.take(48), cx, yy + 32 * dp, 12f, MUTED)
                }
                commList.isEmpty() -> label(c, "No scores here yet. Be the first!", cx, yy + 10 * dp, 15f, MUTED)
                else -> {
                    val rowH = 32 * dp
                    val maxRows = max(1, ((bottomBtns - 60 * dp - yy) / rowH).toInt())
                    for ((i, e) in commList.take(maxRows).withIndex()) {
                        val ry = yy + i * rowH
                        if (i == commSel) {
                            fill.color = Color.argb(46, 255, 179, 71)
                            c.drawRoundRect(lx - 8 * dp, ry - 21 * dp, rx + 8 * dp, ry - 21 * dp + rowH - 2 * dp, 10 * dp, 10 * dp, fill)
                        }
                        val mine = e.nickname == nickname
                        val col = if (i == 0) WARM else if (mine) SHARD_C else INK
                        label(c, "${i + 1}", lx, ry, 14f, col, bold = i == 0, align = Paint.Align.LEFT)
                        label(c, e.nickname + if (e.dev) " (dev)" else "", lx + 28 * dp, ry, 15f, col, bold = true, align = Paint.Align.LEFT)
                        val tag = (if (commMode > 0) "" else if (e.mode == "ascent") "Asc " else "Cls ") +
                            (if (commDiff >= 0) "" else DIFFS[e.difficulty.coerceIn(0, 2)].name.take(1) + " · ")
                        label(c, "$tag${e.meters} m · ${if (e.platform == "android") "app" else "web"}", rx - 58 * dp, ry, 12f, MUTED, align = Paint.Align.RIGHT)
                        label(c, "${e.score}", rx, ry, 16f, col, bold = true, align = Paint.Align.RIGHT)
                        val idx = i
                        buttons.add(Btn(RectF(lx - 8 * dp, ry - 22 * dp, rx + 8 * dp, ry - 22 * dp + rowH)) { commSel = idx })
                    }
                    val sel = commList.getOrNull(commSel)
                    if (sel != null) {
                        val can = sel.platform == "android"
                        val txt = if (can) "Race ${sel.nickname}'s ghost" else "Ghost is from the web version"
                        button(c, RectF(pad * 2, bottomBtns - 52 * dp, pad * 2 + inner, bottomBtns - 8 * dp), txt, can,
                            enabled = can, size = 15f) { raceCommunity(sel) }
                    }
                }
            }
            if (devNote.isNotEmpty()) label(c, devNote, cx, bottomBtns - 62 * dp, 12f, SHARD_C)
            label(c, if (nickname.isNotEmpty()) "You post as $nickname${if (postScores) "" else " (posting off)"}"
                else "You'll pick a nickname when you first post", cx, bottomBtns - 2 * dp, 12f, MUTED)
        } else {
            yy += 20 * dp
            val list = loadScores(scoresTab)
            if (list.isEmpty()) {
                label(c, "No climbs yet on ${DIFFS[scoresTab].name}", cx, yy + 20 * dp, 16f, MUTED)
            } else {
                label(c, "#", lx, yy, 12f, MUTED, align = Paint.Align.LEFT)
                label(c, "score", lx + 34 * dp, yy, 12f, MUTED, align = Paint.Align.LEFT)
                label(c, "height · sparks", cx + 20 * dp, yy, 12f, MUTED)
                label(c, "date", rx, yy, 12f, MUTED, align = Paint.Align.RIGHT)
                yy += 30 * dp
                val rowH = min(40 * dp, (bottomBtns - yy - 10 * dp) / 10f)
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
        }
        val b3 = (inner - 16 * dp) / 3f
        val by = bottomBtns + 10 * dp
        button(c, RectF(pad * 2, by, pad * 2 + b3, by + 46 * dp), "Back", false) { toMenu() }
        button(c, RectF(pad * 2 + b3 + 8 * dp, by, pad * 2 + b3 * 2 + 8 * dp, by + 46 * dp),
            if (nickname.isNotEmpty()) "Nickname" else "Set name", false, size = 14f) { askNick { } }
        button(c, RectF(pad * 2 + (b3 + 8 * dp) * 2, by, pad * 2 + inner, by + 46 * dp),
            if (postScores) "Posting: on" else "Posting: off", false, selected = postScores, size = 13f) {
            postScores = !postScores
            prefs.edit().putBoolean("post", postScores).apply()
        }
    }

    private fun drawHud(c: Canvas) {
        val pad = 18 * dp
        label(c, "${meters()} m", pad, 44 * dp, 26f, INK, bold = true, align = Paint.Align.LEFT)
        val modeTag = if (ascent) "Ascent " else ""
        label(c, "$modeTag${DIFFS[diff].name} · best ${maxReached(diff)} m", pad, 64 * dp, 13f, MUTED, align = Paint.Align.LEFT)
        val pr = RectF(width - pad - 44 * dp, 22 * dp, width - pad, 66 * dp)
        fill.color = Color.argb(50, 255, 255, 255)
        c.drawRoundRect(pr, 12 * dp, 12 * dp, fill)
        fill.color = INK
        c.drawRect(pr.centerX() - 7 * dp, pr.centerY() - 8 * dp, pr.centerX() - 3 * dp, pr.centerY() + 8 * dp, fill)
        c.drawRect(pr.centerX() + 3 * dp, pr.centerY() - 8 * dp, pr.centerX() + 7 * dp, pr.centerY() + 8 * dp, fill)
        if (st == St.PLAY) buttons.add(Btn(pr) { holding = false; go(St.PAUSE); sound.rumble(0f) })
        label(c, "✦ $sparkCount", width - pad - 56 * dp, 50 * dp, 20f, Color.rgb(255, 230, 150), bold = true, align = Paint.Align.RIGHT)
        if (ascent && spRun > 0) {
            label(c, "+$spRun SP", width - pad - 56 * dp, 70 * dp, 13f, SHARD_C, bold = true, align = Paint.Align.RIGHT)
        }

        var row = 104 * dp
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
            if (alive) {
                val syG = (gs[1] - camY) * sc
                val sxG = ((gs[0] - camX) * sc).coerceIn(20 * dp, width - 20 * dp)
                val edge = when {
                    syG < 0f -> 96 * dp
                    syG > height -> height - 60 * dp
                    else -> -1f
                }
                if (edge > 0f) {
                    val pth = Path()
                    val h = if (syG < 0f) -10 * dp else 10 * dp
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
            label(c, "combo ×${"%.2f".format(mult())}", width / 2f, row, 18f * pulse, Color.rgb(255, 140, 210), bold = true)
            row += 24 * dp
        }
        // active power-ups and cooldowns
        val active = ArrayList<Pair<String, Int>>()
        if (cometT > 0f) active.add("Comet ${"%.1f".format(cometT)}s" to (PU_COLORS[PU_COMET] ?: WARM))
        if (magnetT > 0f) active.add("Magnet ${"%.1f".format(magnetT)}s" to (PU_COLORS[PU_MAGNET] ?: WARM))
        if (slowT > 0f) active.add("Slow-mo ${"%.1f".format(slowT)}s" to (PU_COLORS[PU_SLOW] ?: WARM))
        if (shield) active.add("Bubble" to (PU_COLORS[PU_BUBBLE] ?: WARM))
        if (windLeft) active.add("Second Wind ready" to SHARD_C)
        if (sk("dash") > 0) active.add((if (dashCd > 0f) "Dash ${"%.1f".format(dashCd)}s" else "Dash ready") to Color.rgb(255, 230, 150))
        if (sk("twin") > 0) active.add((if (slingCd > 0f) "Sling ${"%.1f".format(slingCd)}s" else "Sling ready") to Color.rgb(255, 200, 120))
        if (active.isNotEmpty() && (st == St.PLAY || st == St.PAUSE)) {
            label(c, active.joinToString("   ") { it.first }, width / 2f, row, 13f, active[0].second, bold = true)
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
        val fx0 = width / 2f
        val fy = cy + 36 * dp + (if (tut == 1) sin(t * 3f) * 12f * dp else 0f)
        val press = when (tut) {
            0 -> 0.5f + 0.5f * sin(t * 4f)
            2 -> 1f - (t % 1.2f) / 1.2f
            else -> 1f
        }
        fill.color = Color.argb((90 + 120 * press).toInt(), 255, 220, 170)
        c.drawCircle(fx0, fy, (10f + 4f * press) * dp, fill)
        stroke.strokeWidth = 2 * dp
        stroke.color = Color.argb((160 * press).toInt(), 255, 220, 170)
        c.drawCircle(fx0, fy, (18f + 6f * (1f - press)) * dp, stroke)
    }

    private fun drawPause(c: Canvas) {
        dim(c, 140)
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
        val top = height * 0.2f
        val extra = (if (ascent) 26 * dp else 0f) + (if (postMsg.isNotEmpty()) 24 * dp else 0f)
        panel(c, pad, top, width - pad, top + 380 * dp + extra)
        val cx = width / 2f
        label(c, "Swallowed", cx, top + 56 * dp, 34f, VOID, bold = true)
        val modeTag = if (ascent) "Ascent · " else ""
        label(c, "$modeTag${DIFFS[diff].name}${if (startM > 0) " · from $startM m" else ""}", cx, top + 82 * dp, 14f, MUTED)
        label(c, "${score()}", cx, top + 146 * dp, 54f, WARM, bold = true)
        val rival = ghost
        val note = when {
            raceName.isNotEmpty() && rival != null && score() > rival.score -> "You beat $raceName!"
            raceName.isNotEmpty() -> "$raceName scored ${rival?.score ?: 0}"
            newBest && ghostOn -> "You beat your ghost! New best"
            newBest -> "New best!"
            lastRank > 0 -> "High score #$lastRank"
            else -> "Best ${bestScore(diff)}"
        }
        label(c, note, cx, top + 174 * dp, 15f, if (newBest || lastRank > 0) WARM else MUTED, bold = newBest)
        label(c, "${meters()} m · ✦ $sparkCount · best combo $bestCombo", cx, top + 210 * dp, 14f, INK)
        if (ascent) {
            label(c, if (spRun > 0) "+$spRun skill point${if (spRun > 1) "s" else ""} · $sp to spend" else "$sp skill points to spend",
                cx, top + 236 * dp, 14f, SHARD_C, bold = spRun > 0)
        }
        var ly = top + 236 * dp + (if (ascent) 26 * dp else 0f)
        if (postMsg.isNotEmpty()) label(c, postMsg.take(52), cx, ly, 13f, postColor)
        val pp = pendingPost
        if (pp != null) {
            button(c, RectF(width - pad - 20 * dp - 120 * dp, top + 18 * dp, width - pad - 20 * dp, top + 54 * dp), "Post score", false,
                selected = true, size = 13f) { submitRun(pp.s, pp.m, pp.dur, true) }
        }
        button(c, RectF(pad + 20 * dp, top + 240 * dp + extra, width - pad - 20 * dp, top + 296 * dp + extra), "Climb again", true) { startRun() }
        button(c, RectF(pad + 20 * dp, top + 306 * dp + extra, width - pad - 20 * dp, top + 356 * dp + extra), "Menu", false) { toMenu() }
    }
}
