package com.ryu.survivorhunter

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import com.ryu.survivorhunter.ui.AppTheme
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// ============================ Sound engine ============================
// Runtime-generated tones via AudioTrack. No external assets. All playback
// runs on a dedicated background thread; main thread only enqueues requests.

private class SoundEngine {
    @Volatile var muted = false

    private val sr = 22050
    private var thread: Thread? = null
    @Volatile private var alive = true
    private val queue = java.util.concurrent.ArrayBlockingQueue<FloatArray>(16)
    // throttle for the shoot sound so rapid fire doesn't machine-gun the speaker
    @Volatile private var lastShoot = 0L

    fun start() {
        if (thread != null) return
        alive = true
        thread = Thread {
            while (alive) {
                try {
                    val data = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    playBlocking(data)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                    // swallow — audio must never crash the game
                }
            }
        }.apply { isDaemon = true; name = "sh-audio"; start() }
    }

    fun release() {
        alive = false
        queue.clear()
        thread?.interrupt()
        thread = null
    }

    // ---- tone builders (mono float -1..1) ----
    private fun tone(
        freq: Float, ms: Int, vol: Float,
        freq2: Float = freq, harmonic: Boolean = false
    ): FloatArray {
        val n = (sr * ms / 1000)
        val out = FloatArray(n)
        var i = 0
        val twoPiOverSr = (2.0 * PI / sr).toFloat()
        while (i < n) {
            val t = i.toFloat() / n
            val f = freq + (freq2 - freq) * t
            // simple attack/decay envelope
            val env = when {
                t < 0.06f -> t / 0.06f
                t > 0.7f -> (1f - t) / 0.3f
                else -> 1f
            }.coerceIn(0f, 1f)
            var s = sin(twoPiOverSr * f * i)
            if (harmonic) s += 0.4f * sin(twoPiOverSr * f * 2f * i)
            out[i] = (s * env * vol).coerceIn(-1f, 1f)
            i++
        }
        return out
    }

    private fun concat(vararg parts: FloatArray): FloatArray {
        var total = 0
        for (p in parts) total += p.size
        val out = FloatArray(total)
        var off = 0
        for (p in parts) { System.arraycopy(p, 0, out, off, p.size); off += p.size }
        return out
    }

    private fun enqueue(data: FloatArray) {
        if (muted) return
        queue.offer(data) // non-blocking; drops if full
    }

    fun shoot() {
        if (muted) return
        val now = System.currentTimeMillis()
        if (now - lastShoot < 90L) return
        lastShoot = now
        enqueue(tone(680f, 55, 0.18f, 540f))
    }

    fun hit() = enqueue(tone(320f, 40, 0.16f, 240f))
    fun defeat() = enqueue(tone(440f, 70, 0.2f, 660f, harmonic = true))
    fun levelUp() = enqueue(concat(tone(523f, 90, 0.22f), tone(659f, 90, 0.22f), tone(784f, 130, 0.24f)))
    fun pickup() = enqueue(concat(tone(700f, 60, 0.2f), tone(940f, 80, 0.2f)))
    fun playerHit() = enqueue(tone(180f, 120, 0.26f, 90f))
    fun leader() = enqueue(concat(tone(150f, 140, 0.28f, 220f, harmonic = true), tone(110f, 180, 0.28f)))
    fun gameOver() = enqueue(concat(tone(440f, 160, 0.24f, 330f), tone(294f, 180, 0.24f), tone(196f, 280, 0.26f)))
    fun explode() = enqueue(tone(220f, 90, 0.22f, 70f, harmonic = true))
    fun skill() = enqueue(concat(tone(180f, 90, 0.26f, 520f, harmonic = true), tone(520f, 120, 0.24f, 180f)))
    fun event() = enqueue(concat(tone(620f, 80, 0.22f), tone(820f, 80, 0.22f), tone(1040f, 110, 0.22f)))
    fun boomerang() = enqueue(tone(420f, 70, 0.18f, 300f))
    fun chain() = enqueue(concat(tone(900f, 40, 0.2f, 1300f, harmonic = true), tone(1300f, 40, 0.18f, 700f)))
    fun fireZone() = enqueue(tone(140f, 110, 0.2f, 260f, harmonic = true))
    fun evolve() = enqueue(concat(tone(523f, 90, 0.24f), tone(784f, 90, 0.24f), tone(1046f, 110, 0.26f), tone(1318f, 160, 0.26f, harmonic = true)))
    fun bossDash() = enqueue(tone(90f, 200, 0.3f, 200f, harmonic = true))
    fun buy() = enqueue(concat(tone(700f, 60, 0.2f), tone(1050f, 90, 0.22f)))

    private fun playBlocking(data: FloatArray) {
        val pcm = ShortArray(data.size)
        var i = 0
        while (i < data.size) { pcm[i] = (data[i] * 32767f).toInt().toShort(); i++ }
        val minBuf = android.media.AudioTrack.getMinBufferSize(
            sr,
            android.media.AudioFormat.CHANNEL_OUT_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = max(minBuf, pcm.size * 2)
        var track: android.media.AudioTrack? = null
        try {
            track = android.media.AudioTrack(
                android.media.AudioManager.STREAM_MUSIC,
                sr,
                android.media.AudioFormat.CHANNEL_OUT_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
                android.media.AudioTrack.MODE_STATIC
            )
            track.write(pcm, 0, pcm.size)
            track.play()
            // wait roughly the clip duration so STATIC track isn't released early
            val ms = (pcm.size * 1000L / sr) + 30L
            Thread.sleep(ms)
        } catch (_: Throwable) {
            // ignore — never crash on audio
        } finally {
            try { track?.stop() } catch (_: Throwable) {}
            try { track?.release() } catch (_: Throwable) {}
        }
    }
}

// ============================ Game model ============================

private const val ENEMY_CAP = 100
private const val PART_CAP = 420
private const val DMG_CAP = 60
private const val RING_CAP = 16
private const val EXPLO_CAP = 10
private const val ORB_CAP = 8
private const val BOOM_CAP = 10       // active boomerangs
private const val BOLT_CAP = 24       // chain-lightning segment visuals
private const val ZONE_CAP = 6        // fire zones on the ground
private const val SKILL_CD = 20f      // active skill cooldown (seconds)

private class Player {
    var x = 0f; var y = 0f; var r = 0f
    var hp = 100f; var maxhp = 100f
    var spd = 0f; var fireInt = 540f; var dmg = 14f; var proj = 1
    var range = 0f; var regen = 0f; var crit = 0f; var pickR = 0f
    var face = 0f; var step = 0f
    var fireFlash = 0f      // bow draw animation 0..1
    var invuln = 0f         // invulnerability timer after taking damage
    var hurt = 0f           // red edge pulse timer
    // ---- new combat stats ----
    var pierce = 0          // extra creatures a shot can pass through
    var critMul = 2f        // critical hit damage multiplier
    var splash = false      // explosive arrows enabled
    var splashR = 0f        // splash explosion radius (set when splash gained)
    var splashDmg = 0f      // splash explosion damage
    var lifesteal = 0f      // hp restored per kill
    var orbs = 0            // number of orbiting blade orbs
    var orbAng = 0f         // current orbit rotation angle
    // ---- v1.3 new weapons ----
    var boomerang = 0       // boomerang weapon level (0 = none)
    var boomT = 0f          // boomerang throw timer (ms)
    var chain = 0           // chain-lightning level (0 = none)
    var chainT = 0f         // chain-lightning timer (ms)
    var fireZone = 0        // fire-zone (화염 장판) level (0 = none)
    var zoneT = 0f          // fire-zone drop timer (ms)
    var goldMul = 1f        // gold gain multiplier (meta shop)
    // ---- v1.3 evolutions ----
    var orbsEvolved = false     // 오비탈 스톰
    var pierceEvolved = false   // 관통 폭발
}

private class Enemy(
    var x: Float, var y: Float, var r: Float,
    var hp: Float, var max: Float, var spd: Float,
    val kind: String, val boss: Int, var wob: Float
) {
    var flash = 0f          // white hit-flash timer
    var knock = 0f          // knockback wobble timer
    var knockX = 0f; var knockY = 0f
    var telegraph = 0f      // leader wind-up telegraph 0..1 cycle
    var arriveT = 0.6f      // spawn pop-in scale animation
    var elite = false       // elite event creature: glow + crown + bonus drops
    var glow = 0f           // elite pulsing glow phase
    // ---- v1.3 boss behavior ----
    var actT = 0f           // time until next boss action (charge / summon)
    var dashT = 0f          // remaining dash time (lunge toward last target)
    var dashX = 0f; var dashY = 0f   // dash direction (normalized)
    var windup = 0f         // telegraph wind-up before a dash (0 = none)
    var pattern = 0         // 0 = dasher, 1 = summoner (assigned at spawn)
}

private class Explosion(
    var x: Float, var y: Float, var life: Float, val maxLife: Float, val maxR: Float
)

private class Chest(
    var x: Float, var y: Float, var r: Float, var life: Float
) {
    var bob = Random.nextFloat() * 6.28f
}

// 부메랑: flies out, decelerates, then returns to the player; damages on both legs.
private class Boomerang(
    var x: Float, var y: Float, var vx: Float, var vy: Float,
    var r: Float, var dmg: Float, val ox: Float, val oy: Float
) {
    var t = 0f              // lifetime
    var returning = false   // outbound vs return leg
    var spin = 0f           // visual spin angle
    val recentHit = HashMap<Enemy, Float>() // enemy -> cooldown so a pass doesn't multi-hit per frame
}

// 체인 라이트닝: instantaneous bolt rendered as a short-lived poly-line between chained creatures.
private class Bolt(
    val pts: List<Offset>, var life: Float, val maxLife: Float
)

// 화염 장판: ground zone dealing damage-over-time within its radius.
private class FireZone(
    var x: Float, var y: Float, val r: Float, var life: Float, val maxLife: Float,
    val dps: Float
) {
    var tickT = 0f          // accumulator for periodic DoT application
    var phase = Random.nextFloat() * 6.28f
}

private class Shot(
    var x: Float, var y: Float, var vx: Float, var vy: Float,
    var r: Float, var dmg: Float, var crit: Boolean, var life: Float
) {
    var px = x; var py = y  // previous position for motion trail
    var pierce = 0          // remaining creatures this shot can pass through
    var splash = false      // explodes on hit
    val hitIds = HashSet<Enemy>() // enemies already damaged by this shot (no double-hit)
}

private class Gem(var x: Float, var y: Float, var r: Float) {
    var spark = Random.nextFloat() * 6.28f
    var streaming = false
}

private class Pickup(
    var x: Float, var y: Float, var r: Float, val kind: String, var life: Float
)

private class Part(
    var x: Float, var y: Float, var vx: Float, var vy: Float,
    var life: Float, val maxLife: Float, val col: Color, val sz: Float
)

private class Ring(
    var x: Float, var y: Float, var life: Float, val maxLife: Float,
    val maxR: Float, val col: Color
)

private class DmgNum(
    var x: Float, var y: Float, val v: Int, var life: Float,
    val big: Boolean, val crit: Boolean
)

private data class Upgrade(val t: String, val d: String, val icon: String, val f: (Player) -> Unit)

// ---- v1.3 character (hunter) definitions ----
private data class Hunter(
    val id: Int, val name: String, val desc: String,
    val dmgMul: Float, val hpAdd: Float, val fireMul: Float,
    val spdMul: Float, val rangeMul: Float, val startPierce: Int
)

private val HUNTERS = listOf(
    Hunter(0, "궁수", "균형 잡힌 기본 사수", 1f, 0f, 1f, 1f, 1f, 0),
    Hunter(1, "광전사", "공격력·체력↑, 공속·사거리↓", 1.35f, 40f, 1.18f, 1f, 0.82f, 0),
    Hunter(2, "마법사", "공속↑·관통1, 체력↓", 1f, -30f, 0.78f, 1.05f, 1.1f, 1)
)

// ---- v1.3 meta shop definitions (permanent, gold-bought, leveled) ----
private data class ShopItem(
    val key: String, val name: String, val desc: String,
    val maxLv: Int, val basePrice: Int, val priceStep: Int
) {
    fun price(lv: Int): Int = basePrice + priceStep * lv
}

private val SHOP_ITEMS = listOf(
    ShopItem("hp", "시작 체력 +20", "레벨당 시작 최대 체력 +20", 8, 60, 40),
    ShopItem("dmg", "시작 공격력 +10%", "레벨당 시작 공격력 +10%", 6, 80, 60),
    ShopItem("gold", "골드 획득 +15%", "레벨당 골드 획득 +15%", 5, 100, 80),
    ShopItem("spd", "시작 이속 +8%", "레벨당 시작 이동속도 +8%", 5, 70, 50),
    ShopItem("skill", "스킬 시작 충전", "시작 시 필살기 즉시 사용 가능", 1, 120, 0)
)

// Enemy base color map (matches ETYPES + boss colors)
private val COL_SLIME = Color(0xFFFF5A6E)
private val COL_RUNNER = Color(0xFFA86BFF)
private val COL_TANK = Color(0xFF5FCF80)
private val COL_MINIBOSS = Color(0xFF5B9BFF)
private val COL_BIGBOSS = Color(0xFFFFB02E)
private val COL_GEM = Color(0xFFFFD166)

private fun enemyColor(e: Enemy): Color = when {
    e.boss == 2 -> COL_BIGBOSS
    e.boss == 1 -> COL_MINIBOSS
    e.kind == "runner" -> COL_RUNNER
    e.kind == "tank" -> COL_TANK
    else -> COL_SLIME
}

private fun fmtTime(sec: Float): String {
    val s = sec.toInt()
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

private fun lerpCol(a: Color, b: Color, t: Float): Color {
    val tt = t.coerceIn(0f, 1f)
    return Color(
        a.red + (b.red - a.red) * tt,
        a.green + (b.green - a.green) * tt,
        a.blue + (b.blue - a.blue) * tt,
        a.alpha + (b.alpha - a.alpha) * tt
    )
}

// ============================ Game state holder ============================

private class Game(
    val vw: Float,
    val vh: Float,
    val prefs: android.content.SharedPreferences,
    val sound: SoundEngine
) {
    // world
    val ww = vw * 2.4f
    val wh = vh * 2.4f

    var state = "ready" // ready, play, paused, upgrade, over
    var best = prefs.getInt("survivor-best", 0)

    // ---- v1.3 meta progression (persistent) ----
    var bankGold = prefs.getInt("sh_gold", 0)           // banked gold spendable in shop
    var hunterId = prefs.getInt("sh_hunter", 0).coerceIn(0, HUNTERS.size - 1)
    fun shopLv(key: String): Int = prefs.getInt("sh_shop_$key", 0)
    var stage = 0           // current map/background theme index

    lateinit var player: Player
    val enemies = ArrayList<Enemy>()
    val shots = ArrayList<Shot>()
    val gems = ArrayList<Gem>()
    val pickups = ArrayList<Pickup>()
    val parts = ArrayList<Part>()
    val rings = ArrayList<Ring>()
    val dmgs = ArrayList<DmgNum>()
    val explos = ArrayList<Explosion>()   // expanding splash explosions (visual + AoE applied on birth)
    val chests = ArrayList<Chest>()        // treasure chests from random events
    val booms = ArrayList<Boomerang>()     // active boomerangs
    val bolts = ArrayList<Bolt>()          // chain-lightning bolt visuals
    val zones = ArrayList<FireZone>()      // fire zones on the ground

    var camX = 0f; var camY = 0f
    // movement direction (joystick) — normalized vector source
    var moveX = 0f; var moveY = 0f
    var moving = false

    var spawnT = 0f; var fireT = 0f; var gameT = 0f
    var kills = 0; var gold = 0; var level = 1; var xp = 0; var xpNext = 5
    var nextMini = 28f; var nextBoss = 70f
    var shake = 0f; var flash = 0f; var banner = ""; var bannerT = 0f
    var freeze = 0f         // level-up time-freeze flash

    // ---- active skill (정화 폭발) ----
    var skillCd = 0f        // remaining cooldown (0 = ready)

    // ---- random events ----
    var nextEvent = 26f     // gameT at which the next random event fires
    var goldRush = 0f       // remaining seconds of the gold-rush bonus window

    var upChoices: List<Upgrade> = emptyList()

    fun reset() {
        val u = vw * 0.022f
        val hunter = HUNTERS[hunterId.coerceIn(0, HUNTERS.size - 1)]
        // meta-shop bonuses
        val metaHp = shopLv("hp") * 20f
        val metaDmg = 1f + shopLv("dmg") * 0.10f
        val metaGold = 1f + shopLv("gold") * 0.15f
        val metaSpd = 1f + shopLv("spd") * 0.08f
        val baseHp = (100f + hunter.hpAdd + metaHp).coerceAtLeast(40f)
        player = Player().apply {
            x = ww / 2; y = wh / 2; r = u
            hp = baseHp; maxhp = baseHp
            spd = vw * 0.0046f * hunter.spdMul * metaSpd
            fireInt = 540f * hunter.fireMul
            dmg = 14f * hunter.dmgMul * metaDmg
            proj = 1
            range = vw * 0.46f * hunter.rangeMul
            regen = 0f; crit = 0f; pickR = vw * 0.06f
            face = 0f; step = 0f; fireFlash = 0f; invuln = 0f; hurt = 0f
            pierce = hunter.startPierce; critMul = 2f; splash = false; splashR = 0f; splashDmg = 0f
            lifesteal = 0f; orbs = 0; orbAng = 0f
            boomerang = 0; boomT = 0f; chain = 0; chainT = 0f; fireZone = 0; zoneT = 0f
            goldMul = metaGold
            orbsEvolved = false; pierceEvolved = false
        }
        enemies.clear(); shots.clear(); gems.clear(); pickups.clear()
        parts.clear(); rings.clear(); dmgs.clear(); explos.clear(); chests.clear()
        booms.clear(); bolts.clear(); zones.clear()
        camX = player.x - vw / 2; camY = player.y - vh / 2
        moveX = 0f; moveY = 0f; moving = false
        spawnT = 0f; fireT = 0f; gameT = 0f
        kills = 0; gold = 0; level = 1; xp = 0; xpNext = 5
        nextMini = 28f; nextBoss = 70f; shake = 0f; flash = 0f
        banner = ""; bannerT = 0f; freeze = 0f
        // skill begins on half cooldown by default; "스킬 시작 충전" shop perk starts it ready
        skillCd = if (shopLv("skill") > 0) 0f else SKILL_CD * 0.5f
        nextEvent = 26f; goldRush = 0f
        stage = 0
        upChoices = emptyList()
    }

    // ---- v1.3: bank run gold into persistent total & save best ----
    private fun bankRun() {
        bankGold += gold
        prefs.edit().putInt("sh_gold", bankGold).apply()
    }

    // returns true on success
    fun buyShop(item: ShopItem): Boolean {
        val lv = shopLv(item.key)
        if (lv >= item.maxLv) return false
        val cost = item.price(lv)
        if (bankGold < cost) return false
        bankGold -= cost
        prefs.edit()
            .putInt("sh_gold", bankGold)
            .putInt("sh_shop_${item.key}", lv + 1)
            .apply()
        sound.buy()
        return true
    }

    fun selectHunter(id: Int) {
        hunterId = id.coerceIn(0, HUNTERS.size - 1)
        prefs.edit().putInt("sh_hunter", hunterId).apply()
    }

    private fun spawnAt(): Pair<Float, Float> {
        val ang = Random.nextFloat() * Math.PI.toFloat() * 2f
        val rad = hypot(vw, vh) / 2f + vw * 0.08f
        return Pair(player.x + cos(ang) * rad, player.y + sin(ang) * rad)
    }

    private fun spawnEnemy() {
        if (enemies.size >= ENEMY_CAP) return
        val (px, py) = spawnAt()
        val tough = min(8f, 1f + gameT / 38f)
        var kind = "slime"; var hp = 8f; var spd = 0.0013f; var rr = 0.020f
        val roll = Random.nextFloat()
        if (roll < 0.22f && gameT > 20f) { kind = "runner"; hp = 5f; spd = 0.0022f; rr = 0.016f }
        else if (roll > 0.85f && gameT > 40f) { kind = "tank"; hp = 22f; spd = 0.0008f; rr = 0.028f }
        enemies.add(
            Enemy(
                px, py,
                vw * rr * (0.9f + Random.nextFloat() * 0.3f),
                hp * tough, hp * tough,
                vw * spd * (1f + gameT / 95f),
                kind, 0, Random.nextFloat() * 7f
            )
        )
    }

    // a small minion summoned next to a boss
    private fun spawnMinion(nearX: Float, nearY: Float) {
        if (enemies.size >= ENEMY_CAP) return
        val tough = min(8f, 1f + gameT / 38f)
        val a = Random.nextFloat() * 6.28f
        val rad = vw * 0.07f
        enemies.add(
            Enemy(
                nearX + cos(a) * rad, nearY + sin(a) * rad,
                vw * 0.018f, 6f * tough, 6f * tough,
                vw * 0.0024f, "runner", 0, Random.nextFloat() * 7f
            ).apply { arriveT = 0.8f }
        )
    }

    private fun spawnBoss(big: Boolean) {
        val (px, py) = spawnAt()
        val mult = if (big) 16 else 6
        enemies.add(
            Enemy(
                px, py,
                vw * (if (big) 0.06f else 0.042f),
                60f * mult, 60f * mult,
                vw * 0.0009f * (if (big) 0.8f else 1.05f),
                if (big) "kingboss" else "miniboss",
                if (big) 2 else 1, 0f
            ).apply {
                arriveT = 1.0f
                pattern = if (big) Random.nextInt(2) else 0  // mini = dasher; king = dash or summon
                actT = 3.5f + Random.nextFloat() * 2f
            }
        )
        banner = if (big) "보스 등장!" else "미니보스 출현"
        bannerT = 2.2f
        shake = max(shake, if (big) 13f else 7f)
        sound.leader()
    }

    private fun nearest(): Enemy? {
        var d = 1e12f; var t: Enemy? = null
        for (e in enemies) {
            val dx = e.x - player.x; val dy = e.y - player.y
            val dd = dx * dx + dy * dy
            if (dd < d) { d = dd; t = e }
        }
        return if (d < player.range * player.range) t else null
    }

    private fun fire() {
        val t = nearest() ?: return
        val base = atan2(t.y - player.y, t.x - player.x)
        player.face = base
        player.fireFlash = 1f
        for (i in 0 until player.proj) {
            val ang = base + (i - (player.proj - 1) / 2f) * 0.16f
            val crit = Random.nextFloat() < player.crit
            shots.add(
                Shot(
                    player.x, player.y,
                    cos(ang) * vw * 0.014f, sin(ang) * vw * 0.014f,
                    vw * 0.008f, player.dmg * (if (crit) player.critMul else 1f), crit, 1.3f
                ).apply {
                    pierce = player.pierce
                    splash = player.splash
                }
            )
        }
        sound.shoot()
    }

    // ---- 부메랑: throw N blades outward; they decelerate and return ----
    private fun throwBoomerang() {
        if (player.boomerang <= 0) return
        if (booms.size >= BOOM_CAP) return
        val count = min(3, 1 + (player.boomerang - 1) / 2)  // 1..3 blades by level
        val dmg = (player.dmg * 0.8f + player.boomerang * 3f)
        val baseAng = if (moving && (moveX != 0f || moveY != 0f)) atan2(moveY, moveX) else player.face
        for (k in 0 until count) {
            if (booms.size >= BOOM_CAP) break
            val ang = baseAng + (k - (count - 1) / 2f) * 0.5f
            val sp = vw * 0.016f
            booms.add(
                Boomerang(
                    player.x, player.y, cos(ang) * sp, sin(ang) * sp,
                    player.r * 0.6f, dmg, player.x, player.y
                )
            )
        }
        sound.boomerang()
    }

    // ---- 체인 라이트닝: strike nearest, then chain to nearest unhit neighbors ----
    private fun fireChain() {
        if (player.chain <= 0) return
        val maxJumps = 2 + player.chain          // total creatures hit
        val chainRange = vw * 0.28f
        val dmg = player.dmg * 0.7f + player.chain * 4f
        var cur: Enemy? = nearest() ?: return
        val hit = HashSet<Enemy>()
        val pts = ArrayList<Offset>()
        pts.add(Offset(player.x, player.y))
        var jumps = 0
        while (jumps < maxJumps && cur != null) {
            val e = cur
            hit.add(e)
            pts.add(Offset(e.x, e.y))
            e.hp -= dmg
            e.flash = 0.2f
            dmgNum(e.x, e.y - e.r, dmg, false, false)
            burst(e.x, e.y, ACCENT2, 3, sz = 2.5f)
            // find nearest unhit neighbor within chain range
            var best: Enemy? = null; var bd = chainRange * chainRange
            for (o in enemies) {
                if (hit.contains(o)) continue
                val dd = (o.x - e.x) * (o.x - e.x) + (o.y - e.y) * (o.y - e.y)
                if (dd < bd) { bd = dd; best = o }
            }
            cur = best
            jumps++
        }
        if (pts.size >= 2) {
            if (bolts.size >= BOLT_CAP) bolts.removeAt(0)
            bolts.add(Bolt(pts, 0.22f, 0.22f))
            sound.chain()
        }
    }

    // ---- 화염 장판: drop a ground fire zone near the player / toward movement ----
    private fun dropFireZone() {
        if (player.fireZone <= 0) return
        if (zones.size >= ZONE_CAP) zones.removeAt(0)
        val rad = vw * (0.12f + player.fireZone * 0.015f)
        val dps = player.dmg * (0.6f + player.fireZone * 0.15f)
        val ang = if (moving && (moveX != 0f || moveY != 0f)) atan2(moveY, moveX) else Random.nextFloat() * 6.28f
        val dist = vw * 0.12f
        val zx = (player.x + cos(ang) * dist).coerceIn(player.r, ww - player.r)
        val zy = (player.y + sin(ang) * dist).coerceIn(player.r, wh - player.r)
        zones.add(FireZone(zx, zy, rad, 4.5f, 4.5f, dps))
        sound.fireZone()
    }

    private fun burst(x: Float, y: Float, col: Color, n: Int, speed: Float = 0.006f, sz: Float = 3f) {
        var i = 0
        while (i < n && parts.size < PART_CAP) {
            val a = Random.nextFloat() * 7f
            val s = Random.nextFloat() * vw * speed
            val life = 0.4f + Random.nextFloat() * 0.4f
            parts.add(Part(x, y, cos(a) * s, sin(a) * s, life, life, col, sz))
            i++
        }
    }

    private fun ring(x: Float, y: Float, maxR: Float, col: Color, life: Float = 0.5f) {
        if (rings.size >= RING_CAP) rings.removeAt(0)
        rings.add(Ring(x, y, life, life, maxR, col))
    }

    private fun dmgNum(x: Float, y: Float, v: Float, big: Boolean, crit: Boolean) {
        if (dmgs.size >= DMG_CAP) dmgs.removeAt(0)
        dmgs.add(DmgNum(x, y, v.roundToInt(), 0.7f, big, crit))
    }

    private fun dropPickup(x: Float, y: Float, boss: Int) {
        val r = Random.nextFloat()
        var kind: String? = null
        if (boss != 0) {
            kind = if (Random.nextFloat() < 0.5f) "heart" else "bomb"
        } else if (r < 0.03f) kind = "heart"
        else if (r < 0.06f) kind = "magnet"
        else if (r < 0.08f) kind = "bomb"
        if (kind != null) pickups.add(Pickup(x, y, vw * 0.014f, kind, 14f))
    }

    private fun setHp(v: Float) {
        player.hp = max(0f, min(player.maxhp, v))
    }

    // ---- splash / explosion AoE (from explosive arrows) ----
    private fun explosion(x: Float, y: Float, maxR: Float) {
        if (explos.size >= EXPLO_CAP) explos.removeAt(0)
        explos.add(Explosion(x, y, 0.34f, 0.34f, maxR))
        ring(x, y, maxR, Color(0xFFFF9A3C), life = 0.34f)
        burst(x, y, Color(0xFFFFB04A), 8, speed = 0.009f, sz = 4f)
        sound.explode()
    }

    private fun splashAt(x: Float, y: Float, origin: Enemy) {
        val rad = player.splashR
        val sd = player.splashDmg
        explosion(x, y, rad)
        for (e in enemies) {
            if (e === origin) continue
            if (hypot(e.x - x, e.y - y) < rad + e.r) {
                e.hp -= sd
                e.flash = 0.16f
                dmgNum(e.x, e.y - e.r, sd, false, false)
            }
        }
    }

    // ---- active skill: 정화 폭발 (screen-wide shockwave + knockback) ----
    fun useSkill() {
        if (state != "play") return
        if (skillCd > 0f) return
        skillCd = SKILL_CD
        flash = 0.7f
        shake = max(shake, 14f)
        ring(player.x, player.y, vw * 1.1f, ACCENT, life = 0.7f)
        ring(player.x, player.y, vw * 0.7f, Color.White, life = 0.5f)
        val dmg = player.dmg * 3f + 40f
        for (e in enemies) {
            e.hp -= dmg
            e.flash = 0.25f
            // knockback away from player
            val dx = e.x - player.x; val dy = e.y - player.y
            val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
            e.knock = 0.4f
            e.knockX = dx / d; e.knockY = dy / d
            burst(e.x, e.y, ACCENT, 4)
        }
        sound.skill()
    }

    // ---- random events ----
    private fun spawnElite() {
        val (px, py) = spawnAt()
        val tough = min(8f, 1f + gameT / 38f)
        enemies.add(
            Enemy(
                px, py, vw * 0.038f,
                90f * tough, 90f * tough,
                vw * 0.0012f * (1f + gameT / 160f),
                "elite", 0, Random.nextFloat() * 7f
            ).apply { elite = true; arriveT = 1.0f }
        )
    }

    private fun spawnChest() {
        val ang = Random.nextFloat() * Math.PI.toFloat() * 2f
        val rad = hypot(vw, vh) / 3.4f
        chests.add(
            Chest(
                (player.x + cos(ang) * rad).coerceIn(player.r * 2, ww - player.r * 2),
                (player.y + sin(ang) * rad).coerceIn(player.r * 2, wh - player.r * 2),
                vw * 0.02f, 22f
            )
        )
    }

    private fun triggerEvent() {
        // space events out, randomized
        nextEvent = gameT + 25f + Random.nextFloat() * 15f
        when (Random.nextInt(4)) {
            0 -> { // 엘리트 출현
                spawnElite()
                banner = "엘리트 출현!"; bannerT = 2.4f
                shake = max(shake, 6f)
            }
            1 -> { // 보물 상자
                spawnChest()
                banner = "보물 상자 발견!"; bannerT = 2.4f
            }
            2 -> { // 골드 러시
                goldRush = 10f
                banner = "골드 러시!"; bannerT = 2.4f
            }
            else -> { // 무리 습격
                banner = "무리 습격!"; bannerT = 2.4f
                shake = max(shake, 8f)
                val n = 10 + Random.nextInt(8)
                for (k in 0 until n) spawnEnemy()
            }
        }
        sound.event()
    }

    private val pool = listOf(
        Upgrade("공격 속도 +20%", "더 자주 발사", "rate") { it.fireInt *= 0.8f },
        Upgrade("투사체 +1", "한 번에 더 많이", "proj") { it.proj++ },
        Upgrade("공격력 +30%", "적을 더 빨리", "dmg") { it.dmg *= 1.3f },
        Upgrade("이동 속도 +15%", "더 빠르게 회피", "spd") { it.spd *= 1.15f },
        Upgrade("최대 체력 +25", "+25 즉시 회복", "hp") { it.maxhp += 25f; it.hp = min(it.maxhp, it.hp + 25f) },
        Upgrade("사정거리 +20%", "더 멀리 조준", "range") { it.range *= 1.2f },
        Upgrade("치명타 +12%", "2배 데미지 확률", "crit") { it.crit = min(0.8f, it.crit + 0.12f) },
        Upgrade("수집 범위 +40%", "경험치 흡수 넓게", "mag") { it.pickR *= 1.4f },
        Upgrade("체력 재생 +1/s", "초당 회복", "regen") { it.regen += 1f },
        // ---- new upgrades (v1.2) ----
        Upgrade("관통 +1", "화살이 적을 꿰뚫음", "pierce") { it.pierce += 1 },
        Upgrade("폭발 화살", "명중 시 폭발·범위 피해", "splash") {
            if (!it.splash) {
                it.splash = true
                it.splashR = vw * 0.13f
                it.splashDmg = it.dmg * 0.6f
            } else {
                it.splashR *= 1.3f
                it.splashDmg += it.dmg * 0.3f
            }
        },
        Upgrade("폭발 반경 +30%", "더 넓은 폭발", "splashR") {
            if (!it.splash) { it.splash = true; it.splashR = vw * 0.13f; it.splashDmg = it.dmg * 0.6f }
            else { it.splashR *= 1.3f; it.splashDmg += it.dmg * 0.2f }
        },
        Upgrade("치명타 배율 +0.5", "치명타 더 아프게", "critmul") { it.critMul += 0.5f },
        Upgrade("흡혈", "처치 시 체력 소량 회복", "lifesteal") { it.lifesteal += 3f },
        Upgrade("회전 보호막 +1", "주위를 도는 칼날", "orb") { it.orbs = min(ORB_CAP, it.orbs + 1) },
        // ---- new weapons (v1.3) ----
        Upgrade("부메랑", "날아갔다 돌아오는 칼날", "boom") { it.boomerang = min(5, it.boomerang + 1) },
        Upgrade("체인 라이트닝", "적 사이로 튀는 번개", "chain") { it.chain = min(5, it.chain + 1) },
        Upgrade("화염 장판", "바닥에 불 장판 생성", "zone") { it.fireZone = min(5, it.fireZone + 1) }
    )

    // ---- v1.3 weapon evolution thresholds ----
    private fun checkEvolutions() {
        // 관통 MAX(>=5) → 관통 폭발: pierce shots also explode on each hit
        if (!player.pierceEvolved && player.pierce >= 5) {
            player.pierceEvolved = true
            if (!player.splash) {
                player.splash = true
                player.splashR = vw * 0.11f
                player.splashDmg = player.dmg * 0.5f
            }
            triggerEvolveBanner("관통 폭발!")
        }
        // 회전 보호막 MAX(>=ORB_CAP) → 오비탈 스톰: bigger, faster blades + contact explosions
        if (!player.orbsEvolved && player.orbs >= ORB_CAP) {
            player.orbsEvolved = true
            triggerEvolveBanner("오비탈 스톰!")
        }
    }

    private fun triggerEvolveBanner(text: String) {
        banner = "진화! $text"
        bannerT = 2.6f
        flash = 0.5f
        shake = max(shake, 8f)
        ring(player.x, player.y, vw * 0.5f, COL_GEM, life = 0.7f)
        sound.evolve()
    }

    private fun openLevelUp() {
        level++
        xp -= xpNext
        xpNext = (xpNext * 1.45f).toInt() + 2
        state = "upgrade"
        flash = 0.6f
        freeze = 0.45f
        // level-up world flourish: dual expanding pulse rings + golden spark burst
        ring(player.x, player.y, vw * 0.9f, XPC, life = 0.7f)
        ring(player.x, player.y, vw * 0.55f, Color.White, life = 0.5f)
        burst(player.x, player.y, XPC, 16, speed = 0.011f, sz = 4f)
        sound.levelUp()
        val idx = pool.indices.toMutableList()
        val pick = ArrayList<Upgrade>()
        for (i in 0 until 3) {
            val k = idx.removeAt(Random.nextInt(idx.size))
            pick.add(pool[k])
        }
        upChoices = pick
    }

    fun chooseUpgrade(u: Upgrade) {
        u.f(player)
        checkEvolutions()
        upChoices = emptyList()
        state = "play"
    }

    private fun gameOver() {
        state = "over"
        sound.gameOver()
        if (gameT > best) {
            best = gameT.toInt()
            prefs.edit().putInt("survivor-best", best).apply()
        }
        bankRun()   // deposit this run's gold into the persistent bank
    }

    fun update(dtIn: Float) {
        var dt = dtIn
        if (dt > 0.05f) dt = 0.05f
        gameT += dt
        // map/background theme cycles every 45s (capped at last theme)
        stage = min(3, (gameT / 45f).toInt())
        if (shake > 0f) shake = max(0f, shake - dt * 30f)
        if (flash > 0f) flash = max(0f, flash - dt * 1.6f)
        if (freeze > 0f) freeze = max(0f, freeze - dt * 2.4f)
        if (bannerT > 0f) bannerT -= dt
        if (player.fireFlash > 0f) player.fireFlash = max(0f, player.fireFlash - dt * 6f)
        if (player.invuln > 0f) player.invuln = max(0f, player.invuln - dt)
        if (player.hurt > 0f) player.hurt = max(0f, player.hurt - dt * 2.2f)
        if (player.regen != 0f) setHp(player.hp + player.regen * dt)
        if (skillCd > 0f) skillCd = max(0f, skillCd - dt)
        if (goldRush > 0f) goldRush = max(0f, goldRush - dt)
        player.orbAng += dt * 3.4f

        // random events
        if (gameT >= nextEvent) triggerEvent()

        // movement via joystick direction
        if (moving && (moveX != 0f || moveY != 0f)) {
            val m = hypot(moveX, moveY)
            if (m > 0.0001f) {
                val nx = moveX / m; val ny = moveY / m
                player.x += nx * player.spd * dt * 60f
                player.y += ny * player.spd * dt * 60f
                player.step += dt * 10f
            }
        }
        player.x = max(player.r, min(ww - player.r, player.x))
        player.y = max(player.r, min(wh - player.r, player.y))

        // camera follow (clamped)
        camX = max(0f, min(ww - vw, player.x - vw / 2))
        camY = max(0f, min(wh - vh, player.y - vh / 2))

        // spawn
        spawnT -= dt
        val rate = max(0.26f, 1.0f - gameT / 80f)
        if (spawnT <= 0f) {
            spawnT = rate
            spawnEnemy()
            if (gameT > 25f && Random.nextFloat() < 0.5f) spawnEnemy()
            if (gameT > 70f && Random.nextFloat() < 0.4f) spawnEnemy()
        }
        if (gameT >= nextMini) { nextMini += 28f; spawnBoss(false) }
        if (gameT >= nextBoss) { nextBoss += 70f; spawnBoss(true) }

        fireT -= dt * 1000f
        if (fireT <= 0f) { fireT = player.fireInt; fire() }

        // ---- new weapon timers (v1.3) ----
        if (player.boomerang > 0) {
            player.boomT -= dt * 1000f
            if (player.boomT <= 0f) {
                player.boomT = max(900f, 2400f - player.boomerang * 200f)
                throwBoomerang()
            }
        }
        if (player.chain > 0) {
            player.chainT -= dt * 1000f
            if (player.chainT <= 0f) {
                player.chainT = max(700f, 1800f - player.chain * 180f)
                fireChain()
            }
        }
        if (player.fireZone > 0) {
            player.zoneT -= dt * 1000f
            if (player.zoneT <= 0f) {
                player.zoneT = max(1600f, 3200f - player.fireZone * 200f)
                dropFireZone()
            }
        }

        // shots
        var i = shots.size - 1
        while (i >= 0) {
            val s = shots[i]
            s.px = s.x; s.py = s.y
            s.x += s.vx * dt * 60f
            s.y += s.vy * dt * 60f
            s.life -= dt
            if (s.life <= 0f) { shots.removeAt(i); i--; continue }
            var consumed = false
            for (e in enemies) {
                if (s.hitIds.contains(e)) continue
                if (hypot(e.x - s.x, e.y - s.y) < e.r + s.r) {
                    e.hp -= s.dmg
                    e.flash = 0.18f
                    e.knock = 0.25f
                    val kd = hypot(s.vx, s.vy).let { if (it == 0f) 1f else it }
                    e.knockX = s.vx / kd; e.knockY = s.vy / kd
                    dmgNum(s.x, s.y - e.r, s.dmg, e.boss != 0, s.crit)
                    burst(s.x, s.y, if (s.crit) COL_GEM else Color(0xFFFFD98A), if (s.crit) 6 else 3, sz = if (s.crit) 4f else 3f)
                    sound.hit()
                    // explosive arrow: AoE splash on this enemy
                    if (s.splash) splashAt(s.x, s.y, e)
                    s.hitIds.add(e)
                    if (s.pierce > 0) {
                        s.pierce--   // keep flying through to the next creature
                    } else {
                        shots.removeAt(i)
                        consumed = true
                    }
                    break
                }
            }
            if (consumed) { i--; continue }
            i--
        }

        // enemies
        i = enemies.size - 1
        while (i >= 0) {
            val e = enemies[i]
            if (e.arriveT > 0f) e.arriveT = max(0f, e.arriveT - dt * 2.2f)
            if (e.flash > 0f) e.flash = max(0f, e.flash - dt * 3.5f)
            if (e.boss != 0) e.telegraph += dt
            val dx = player.x - e.x; val dy = player.y - e.y
            val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
            var step = e.spd * dt * 60f

            // ---- boss behaviors (dash / summon) ----
            if (e.boss != 0) {
                if (e.windup > 0f) {
                    // telegraph wind-up: barely move and pulse, then launch dash
                    e.windup = max(0f, e.windup - dt)
                    if (e.windup <= 0f) {
                        e.dashT = 0.55f
                        e.dashX = dx / d; e.dashY = dy / d
                        sound.bossDash()
                    }
                    e.x += dx / d * step * 0.1f
                    e.y += dy / d * step * 0.1f
                } else if (e.dashT > 0f) {
                    // dashing: lunge fast along stored direction
                    e.dashT = max(0f, e.dashT - dt)
                    val ds = e.spd * dt * 60f * 7f
                    e.x += e.dashX * ds
                    e.y += e.dashY * ds
                    if (Random.nextFloat() < 0.5f) burst(e.x, e.y, enemyColor(e), 1, sz = 3f)
                } else {
                    // normal chase + action scheduling
                    e.x += dx / d * step
                    e.y += dy / d * step
                    e.actT -= dt
                    if (e.actT <= 0f) {
                        e.actT = 4.5f + Random.nextFloat() * 2.5f
                        if (e.pattern == 1) {
                            // summoner: spawn a few minions
                            val n = 2 + Random.nextInt(2)
                            for (k in 0 until n) spawnMinion(e.x, e.y)
                            ring(e.x, e.y, e.r * 2.4f, COL_MINIBOSS, life = 0.6f)
                            sound.leader()
                        } else {
                            // dasher: begin telegraphed charge
                            e.windup = 0.7f
                        }
                    }
                }
                // clamp boss inside world
                e.x = max(e.r, min(ww - e.r, e.x))
                e.y = max(e.r, min(wh - e.r, e.y))
            } else {
                e.x += dx / d * step
                e.y += dy / d * step
            }
            // knockback wobble offset
            if (e.knock > 0f) {
                e.knock = max(0f, e.knock - dt * 4f)
                e.x -= e.knockX * step * 1.4f * e.knock
                e.y -= e.knockY * step * 1.4f * e.knock
            }
            e.wob += dt * 8f
            if (e.hp <= 0f) {
                enemies.removeAt(i)
                kills++
                var g = if (e.boss != 0) (if (e.boss == 2) 50 else 15) else 1
                if (e.elite) g += 25
                if (goldRush > 0f) g *= 3
                gold += (g * player.goldMul).roundToInt()
                if (player.lifesteal > 0f) setHp(player.hp + player.lifesteal)
                val xpd = if (e.boss != 0) (if (e.boss == 2) 40 else 14) else if (e.elite) 18 else (if (e.kind == "tank") 3 else 1)
                for (gi in 0 until xpd) {
                    gems.add(
                        Gem(
                            e.x + (Random.nextFloat() - 0.5f) * e.r,
                            e.y + (Random.nextFloat() - 0.5f) * e.r,
                            vw * 0.009f
                        )
                    )
                }
                // defeat: particle burst + fade + coin/gem pop ring
                burst(e.x, e.y, if (e.boss != 0) COL_GEM else enemyColor(e), if (e.boss != 0) 26 else 9, speed = if (e.boss != 0) 0.01f else 0.006f, sz = if (e.boss != 0) 5f else 3f)
                ring(e.x, e.y, e.r * (if (e.boss != 0) 4f else 2.4f), if (e.boss != 0) COL_GEM else Color(0xFFFFD98A))
                // elite: guaranteed item drop (treated like a boss drop)
                dropPickup(e.x, e.y, if (e.elite) 1 else e.boss)
                if (e.elite) shake = max(shake, 5f)
                sound.defeat()
                if (e.boss != 0) shake = max(shake, if (e.boss == 2) 12f else 6f)
                i--
                continue
            }
            if (d < e.r + player.r) {
                if (player.invuln <= 0f) {
                    // 시간 경과로 점점 아프게 + 한 번 부딪힐 때 묵직하게(고정 청크). 후반엔 가만히 못 버팀.
                    val timeScale = 1f + gameT / 50f
                    val dmg = (if (e.boss != 0) 12f else if (e.kind == "tank") 9f else 6f) * timeScale
                    setHp(player.hp - dmg)
                    shake = max(shake, if (e.boss != 0) 6f else 3.5f)
                    player.hurt = 0.6f
                    player.invuln = 0.45f
                    sound.playerHit()
                    if (player.hp <= 0f) { gameOver(); return }
                }
            }
            i--
        }

        // orbiting blades — contact damage to enemies near each orb
        if (player.orbs > 0) {
            val storm = player.orbsEvolved
            val orbDist = player.r * (if (storm) 3.3f else 2.6f)
            val orbR = player.r * (if (storm) 0.72f else 0.5f)
            val orbDmg = (player.dmg * (if (storm) 0.75f else 0.5f) + 4f) * dt * 6f
            for (k in 0 until player.orbs) {
                val a = player.orbAng + k * (2f * PI.toFloat() / player.orbs)
                val ox = player.x + cos(a) * orbDist
                val oy = player.y + sin(a) * orbDist
                for (e in enemies) {
                    if (hypot(e.x - ox, e.y - oy) < e.r + orbR) {
                        e.hp -= orbDmg
                        e.flash = 0.12f
                        if (Random.nextFloat() < 0.3f) burst(ox, oy, ACCENT2, 2, sz = 2f)
                        // 오비탈 스톰: occasional contact explosion
                        if (storm && Random.nextFloat() < 0.04f) {
                            explosion(ox, oy, player.r * 2.2f)
                            for (o in enemies) {
                                if (hypot(o.x - ox, o.y - oy) < player.r * 2.2f + o.r) {
                                    o.hp -= player.dmg * 0.6f; o.flash = 0.14f
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---- 부메랑 update: outbound, decelerate, return; damage on contact ----
        var bi = booms.size - 1
        while (bi >= 0) {
            val b = booms[bi]
            b.t += dt
            b.spin += dt * 18f
            if (!b.returning) {
                // decelerate; once slow enough, switch to return leg
                b.vx *= 0.95f; b.vy *= 0.95f
                b.x += b.vx * dt * 60f
                b.y += b.vy * dt * 60f
                if (hypot(b.vx, b.vy) < vw * 0.004f || b.t > 1.4f) b.returning = true
            } else {
                // home back to player
                val dx = player.x - b.x; val dy = player.y - b.y
                val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
                val sp = vw * 0.02f
                b.x += dx / d * sp * dt * 60f
                b.y += dy / d * sp * dt * 60f
                if (d < player.r + b.r) { booms.removeAt(bi); bi--; continue }
            }
            // decay hit cooldowns
            val it2 = b.recentHit.entries.iterator()
            while (it2.hasNext()) {
                val ent = it2.next()
                val nv = ent.value - dt
                if (nv <= 0f) it2.remove() else ent.setValue(nv)
            }
            for (e in enemies) {
                if (b.recentHit.containsKey(e)) continue
                if (hypot(e.x - b.x, e.y - b.y) < e.r + b.r) {
                    e.hp -= b.dmg
                    e.flash = 0.16f
                    dmgNum(e.x, e.y - e.r, b.dmg, false, false)
                    burst(b.x, b.y, Color(0xFFBFE9FF), 3, sz = 2.5f)
                    b.recentHit[e] = 0.4f
                }
            }
            if (b.t > 4f) { booms.removeAt(bi); bi--; continue }
            bi--
        }

        // ---- chain lightning bolt visuals fade ----
        bi = bolts.size - 1
        while (bi >= 0) {
            bolts[bi].life -= dt
            if (bolts[bi].life <= 0f) bolts.removeAt(bi)
            bi--
        }

        // ---- 화염 장판 update: DoT to creatures inside, periodic ticks ----
        bi = zones.size - 1
        while (bi >= 0) {
            val z = zones[bi]
            z.life -= dt
            z.phase += dt * 6f
            z.tickT += dt
            if (z.tickT >= 0.25f) {
                val tickDmg = z.dps * z.tickT
                for (e in enemies) {
                    if (hypot(e.x - z.x, e.y - z.y) < z.r + e.r) {
                        e.hp -= tickDmg
                        e.flash = max(e.flash, 0.08f)
                    }
                }
                if (parts.size < PART_CAP) {
                    val a = Random.nextFloat() * 6.28f
                    val rr = Random.nextFloat() * z.r
                    parts.add(Part(z.x + cos(a) * rr, z.y + sin(a) * rr, 0f, -vw * 0.003f, 0.4f, 0.4f, Color(0xFFFF7A1F), 3f))
                }
                z.tickT = 0f
            }
            if (z.life <= 0f) { zones.removeAt(bi); bi--; continue }
            bi--
        }

        // explosions (visual lifetime; AoE already applied on birth)
        i = explos.size - 1
        while (i >= 0) {
            val ex = explos[i]
            ex.life -= dt
            if (ex.life <= 0f) explos.removeAt(i)
            i--
        }

        // chests — touch to grant gold/heal/xp burst
        i = chests.size - 1
        while (i >= 0) {
            val c = chests[i]
            c.life -= dt
            c.bob += dt * 4f
            if (c.life <= 0f) { chests.removeAt(i); i--; continue }
            if (hypot(player.x - c.x, player.y - c.y) < player.r + c.r) {
                gold += ((30 + Random.nextInt(40)) * player.goldMul).roundToInt()
                setHp(player.hp + 30f)
                ring(c.x, c.y, c.r * 5f, COL_GEM, life = 0.6f)
                burst(c.x, c.y, COL_GEM, 14, speed = 0.01f, sz = 4f)
                for (gi in 0 until 8) {
                    gems.add(
                        Gem(
                            c.x + (Random.nextFloat() - 0.5f) * c.r * 2,
                            c.y + (Random.nextFloat() - 0.5f) * c.r * 2,
                            vw * 0.009f
                        )
                    )
                }
                sound.pickup()
                chests.removeAt(i)
                i--
                continue
            }
            i--
        }

        // gems
        i = gems.size - 1
        while (i >= 0) {
            val gm = gems[i]
            gm.spark += dt * 7f
            val dx = player.x - gm.x; val dy = player.y - gm.y
            val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
            if (d < player.pickR) {
                gm.streaming = true
                val pull = vw * 0.03f * (1f + (player.pickR - d) / player.pickR)
                gm.x += dx / d * pull
                gm.y += dy / d * pull
            } else gm.streaming = false
            if (d < player.r + gm.r) {
                gems.removeAt(i)
                xp++
                if (xp >= xpNext) { openLevelUp(); return }
                i--
                continue
            }
            i--
        }

        // pickups
        i = pickups.size - 1
        while (i >= 0) {
            val p = pickups[i]
            p.life -= dt
            if (p.life <= 0f) { pickups.removeAt(i); i--; continue }
            if (hypot(player.x - p.x, player.y - p.y) < player.r + p.r) {
                when (p.kind) {
                    "heart" -> {
                        setHp(player.hp + 35f)
                        ring(player.x, player.y, player.r * 3.2f, Color(0xFFFF5A8A))
                        burst(player.x, player.y, Color(0xFFFF8AB0), 10, sz = 3f)
                    }
                    "magnet" -> {
                        ring(player.x, player.y, player.r * 6f, ACCENT2, life = 0.7f)
                        for (gm in gems) {
                            gm.streaming = true
                            val dx = player.x - gm.x; val dy = player.y - gm.y
                            val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
                            gm.x += dx / d * 9999f
                            gm.y += dy / d * 9999f
                        }
                    }
                    "bomb" -> {
                        shake = max(shake, 11f)
                        flash = 0.6f
                        ring(player.x, player.y, vw * 0.7f, COL_GEM, life = 0.7f)
                        for (e in enemies) {
                            e.hp -= 80f; e.flash = 0.2f
                            burst(e.x, e.y, COL_GEM, 6)
                        }
                    }
                }
                sound.pickup()
                pickups.removeAt(i)
                i--
                continue
            }
            i--
        }

        // particles
        i = parts.size - 1
        while (i >= 0) {
            val p = parts[i]
            p.x += p.vx * dt * 60f
            p.y += p.vy * dt * 60f
            p.vx *= 0.94f; p.vy *= 0.94f
            p.life -= dt
            if (p.life <= 0f) parts.removeAt(i)
            i--
        }

        // rings
        i = rings.size - 1
        while (i >= 0) {
            val rg = rings[i]
            rg.life -= dt
            if (rg.life <= 0f) rings.removeAt(i)
            i--
        }

        // damage numbers
        i = dmgs.size - 1
        while (i >= 0) {
            val dn = dmgs[i]
            dn.y -= dt * vw * 0.03f
            dn.life -= dt
            if (dn.life <= 0f) dmgs.removeAt(i)
            i--
        }
    }
}

// ============================ Activity ============================

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0C1020)) {
                    GameScreen()
                }
            }
        }
    }
}

// ============================ UI colors ============================

private val BG = Color(0xFF0C1020)
private val SURFACE = Color(0xFF161D34)
private val LINE = Color(0xFF2A3458)
private val TEXT = Color(0xFFEAF0FF)
private val MUTED = Color(0xFF93A0C8)
private val ACCENT = Color(0xFF36E0A0)
private val ACCENT2 = Color(0xFF5B9BFF)
private val HP = Color(0xFFFF5A6E)
private val XPC = Color(0xFFFFD166)
private val WORLD_BG = Color(0xFF070A16)

// ---- v1.3 map/stage themes (초원→동굴→마계→심연) ----
private data class Theme(val name: String, val bg: Color, val grid: Color, val border: Color)
private val THEMES = listOf(
    Theme("초원", Color(0xFF081A12), Color(0x2138C07A), Color(0x8036E0A0)),
    Theme("동굴", Color(0xFF0B0C18), Color(0x215B6BA0), Color(0x805B9BFF)),
    Theme("마계", Color(0xFF170810), Color(0x21A0405A), Color(0x80FF5A6E)),
    Theme("심연", Color(0xFF0A0716), Color(0x216B4FA0), Color(0x80A86BFF))
)

// ============================ Game screen ============================

@Composable
private fun GameScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("survivor", Context.MODE_PRIVATE) }
    val sound = remember { SoundEngine().apply { muted = prefs.getBoolean("survivor-mute", false); start() } }

    var game by remember { mutableStateOf<Game?>(null) }
    var tick by remember { mutableStateOf(0L) }
    var canvasW by remember { mutableStateOf(0f) }
    var canvasH by remember { mutableStateOf(0f) }
    var muted by remember { mutableStateOf(sound.muted) }

    LaunchedEffect(canvasW, canvasH) {
        if (game == null && canvasW > 0f && canvasH > 0f) {
            val ng = Game(canvasW, canvasH, prefs, sound)
            ng.reset()
            game = ng
        }
    }

    // Lifecycle: auto-pause on background
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                game?.let { g ->
                    if (g.state == "play") {
                        g.state = "paused"
                        g.moving = false
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // release sound engine on dispose
    DisposableEffect(Unit) {
        onDispose { sound.release() }
    }

    // game loop
    LaunchedEffect(game) {
        val g = game ?: return@LaunchedEffect
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (last == 0L) last = now
            val dt = (now - last) / 1_000_000_000f
            last = now
            if (g.state == "play") {
                g.update(dt)
            }
            tick = now
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BG)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        val g = game
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("서바이벌 헌터", color = ACCENT, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(6.dp))
                Text("v1.5", color = MUTED, fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBtn(if (muted) "🔇" else "🔊") {
                    sound.muted = !sound.muted
                    muted = sound.muted
                    prefs.edit().putBoolean("survivor-mute", sound.muted).apply()
                }
                if (g != null && g.state == "play") {
                    Spacer(Modifier.width(6.dp))
                    IconBtn("II") { g.state = "paused"; g.moving = false }
                }
            }
        }

        // HUD
        if (g != null) {
            HudBar(g, tick)
            BarView(
                fraction = (g.xp.toFloat() / g.xpNext).coerceIn(0f, 1f),
                height = 5.dp,
                fill = XPC
            )
            BarView(
                fraction = (g.player.hp / g.player.maxhp).coerceIn(0f, 1f),
                height = 9.dp,
                fill = HP
            )
        } else {
            Spacer(Modifier.height(2.dp))
        }

        // Scene
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.78f)
                .clip(RoundedCornerShape(14.dp))
                .background(WORLD_BG)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(game) {
                        var baseX = 0f
                        var baseY = 0f
                        detectDragGestures(
                            onDragStart = { off ->
                                baseX = off.x; baseY = off.y
                                game?.let { it.moving = false; it.moveX = 0f; it.moveY = 0f }
                            },
                            onDragEnd = { game?.let { it.moving = false; it.moveX = 0f; it.moveY = 0f } },
                            onDragCancel = { game?.let { it.moving = false; it.moveX = 0f; it.moveY = 0f } }
                        ) { change, _ ->
                            val gm = game ?: return@detectDragGestures
                            if (gm.state != "play") return@detectDragGestures
                            // 상대 조이스틱: 처음 누른 지점 기준으로 방향 결정 (어디서 끌든 끄는 방향으로 이동)
                            val dx = change.position.x - baseX
                            val dy = change.position.y - baseY
                            val d = hypot(dx, dy)
                            if (d > 12f) {
                                gm.moveX = dx; gm.moveY = dy; gm.moving = true
                            } else {
                                gm.moving = false
                            }
                        }
                    }
            ) {
                if (canvasW != size.width || canvasH != size.height) {
                    canvasW = size.width
                    canvasH = size.height
                }
                game?.let { renderGame(it, tick) }
            }

            // Active skill button (정화 폭발) — only during play
            if (g != null && g.state == "play") {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    SkillButton(g, tick) { g.useSkill(); tick = System.nanoTime() }
                }
            }

            // Overlay (start / pause / upgrade / over)
            if (g != null && g.state != "play") {
                OverlayView(g) { tick = System.nanoTime() }
            }

        }

        Text(
            "드래그 이동 · 자동 공격 · 레벨업 3택 · 관통/폭발 · 필살기 · 랜덤 이벤트",
            color = MUTED, fontSize = 10.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun IconBtn(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.height(38.dp).width(if (label.length > 2) 50.dp else 38.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        shape = RoundedCornerShape(9.dp),
        colors = ButtonDefaults.buttonColors(containerColor = SURFACE, contentColor = TEXT)
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

// tap handler without the ripple/interaction-source boilerplate
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }

@Composable
private fun SkillButton(g: Game, @Suppress("UNUSED_PARAMETER") tick: Long, onClick: () -> Unit) {
    val ready = g.skillCd <= 0f
    val frac = (g.skillCd / SKILL_CD).coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .size(58.dp)
            .clip(RoundedCornerShape(29.dp))
            .background(if (ready) Color(0xCC163A2E) else Color(0xAA10141F))
            .clickableNoRipple { if (ready) onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f; val cy = size.height / 2f
            val rr = size.minDimension / 2f - 4f
            // ring base
            drawCircle(LINE, radius = rr, center = Offset(cx, cy), style = Stroke(width = 4f))
            if (ready) {
                drawCircle(ACCENT, radius = rr, center = Offset(cx, cy), style = Stroke(width = 4f))
                // burst glyph (primitive star)
                for (k in 0 until 8) {
                    val a = k * (PI.toFloat() / 4f)
                    drawLine(ACCENT, Offset(cx, cy), Offset(cx + cos(a) * rr * 0.6f, cy + sin(a) * rr * 0.6f), strokeWidth = 3f)
                }
                drawCircle(Color.White, radius = rr * 0.18f, center = Offset(cx, cy))
            } else {
                // cooldown sweep (remaining shown as filled arc)
                drawArc(
                    color = MUTED.copy(alpha = 0.8f),
                    startAngle = -90f,
                    sweepAngle = 360f * frac,
                    useCenter = false,
                    topLeft = Offset(cx - rr, cy - rr),
                    size = Size(rr * 2, rr * 2),
                    style = Stroke(width = 4f)
                )
            }
        }
        if (!ready) {
            Text("${g.skillCd.roundToInt()}", color = TEXT, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun HudBar(g: Game, @Suppress("UNUSED_PARAMETER") tick: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(SURFACE)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        HudItem("Lv ${g.level}", "레벨")
        HudItem(fmtTime(g.gameT), "생존")
        HudItem("${g.kills}", "처치")
        HudItem("${g.gold}", "골드")
        HudItem(fmtTime(g.best.toFloat()), "최고")
    }
}

@Composable
private fun HudItem(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = TEXT, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = MUTED, fontSize = 9.sp)
    }
}

@Composable
private fun BarView(fraction: Float, height: androidx.compose.ui.unit.Dp, fill: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .background(LINE)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .background(fill)
        )
    }
}

@Composable
private fun OverlayView(g: Game, onAction: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xDB080B16)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            when (g.state) {
                "ready" -> {
                    Text("서바이벌 헌터", color = ACCENT, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    // START button stays at the TOP of the ready screen
                    GoButton("게임 시작") {
                        g.reset(); g.state = "play"; onAction()
                    }
                    Text("끝없이 몰려오는 적을 막아내는 액션 서바이벌", color = MUTED, fontSize = 12.sp, textAlign = TextAlign.Center)
                    Text("최고 기록  ${fmtTime(g.best.toFloat())}", color = XPC, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text("보유 골드  ${g.bankGold}", color = COL_GEM, fontSize = 13.sp, fontWeight = FontWeight.Bold)

                    // ----- 헌터 선택 -----
                    Text("헌터 선택", color = TEXT, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        for (h in HUNTERS) {
                            HunterCard(h, g.hunterId == h.id) { g.selectHunter(h.id); onAction() }
                        }
                    }

                    // ----- 상점 (메타 영구 강화) -----
                    Text("상점", color = TEXT, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        for (item in SHOP_ITEMS) {
                            ShopCard(g, item) { if (g.buyShop(item)) onAction() }
                        }
                    }

                    Spacer(Modifier.height(2.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SURFACE)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HowTo("화면을 드래그", "헌터가 그 방향으로 이동합니다")
                        HowTo("무기는 자동", "화살·부메랑·체인라이트닝·화염장판")
                        HowTo("경험치 수집", "젬을 모아 레벨업, 3개 강화 중 선택")
                        HowTo("무기 진화", "관통·보호막 최대 시 강력하게 진화")
                        HowTo("아이템", "하트 회복 · 자석 흡수 · 폭탄 전체타격")
                        HowTo("필살기", "우하단 버튼 정화 폭발 (20초 쿨다운)")
                        HowTo("랜덤 이벤트", "엘리트 · 보물상자 · 골드러시 · 무리습격")
                        HowTo("보스 패턴", "돌진 보스 · 소환 보스 (붉은 링 주의)")
                        HowTo("영구 성장", "골드는 게임오버 시 적립, 상점에서 사용")
                    }
                }
                "paused" -> {
                    Text("일시정지", color = TEXT, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                    Text("계속하려면 버튼을 누르세요.", color = MUTED, fontSize = 12.5.sp, textAlign = TextAlign.Center)
                    StatRow(g)
                    GoButton("계속") { g.state = "play"; onAction() }
                }
                "upgrade" -> {
                    Text("레벨 ${g.level}!", color = ACCENT, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Text("강화 하나를 골라 더 강해지세요.", color = MUTED, fontSize = 12.5.sp, textAlign = TextAlign.Center)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (u in g.upChoices) {
                            UpgradeCard(u) { g.chooseUpgrade(u); onAction() }
                        }
                    }
                }
                "over" -> {
                    Text("게임 오버", color = HP, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    val record = g.gameT.toInt() >= g.best && g.best > 0
                    if (record) Text("신기록 달성!", color = XPC, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    StatRow(g)
                    Text("최고 기록  ${fmtTime(g.best.toFloat())}", color = MUTED, fontSize = 12.sp)
                    Text("골드 +${g.gold}  →  보유 ${g.bankGold}", color = COL_GEM, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    GoButton("다시하기") { g.reset(); g.state = "play"; onAction() }
                    GoButtonAlt("상점으로") { g.state = "ready"; onAction() }
                }
            }
        }
    }
}

@Composable
private fun HowTo(title: String, desc: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(ACCENT))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, color = TEXT, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Text(desc, color = MUTED, fontSize = 10.5.sp)
        }
    }
}

@Composable
private fun StatRow(g: Game) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(SURFACE)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        HudItem(fmtTime(g.gameT), "생존")
        HudItem("Lv ${g.level}", "레벨")
        HudItem("${g.kills}", "처치")
        HudItem("${g.gold}", "골드")
    }
}

@Composable
private fun GoButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ACCENT, contentColor = Color(0xFF05121B)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 30.dp, vertical = 12.dp)
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun GoButtonAlt(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(containerColor = SURFACE, contentColor = TEXT),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 10.dp)
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun HunterCard(h: Hunter, selected: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) Color(0xFF1C3A2E) else SURFACE,
            contentColor = TEXT
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(BG),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(34.dp)) { drawHunterPortrait(h.id) }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h.name, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = if (selected) ACCENT else TEXT)
                    if (selected) {
                        Spacer(Modifier.width(8.dp))
                        Text("선택됨", fontSize = 11.sp, color = ACCENT, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(h.desc, fontSize = 11.sp, color = MUTED)
            }
        }
    }
}

@Composable
private fun ShopCard(g: Game, item: ShopItem, onClick: () -> Unit) {
    val lv = g.shopLv(item.key)
    val maxed = lv >= item.maxLv
    val cost = item.price(lv)
    val afford = !maxed && g.bankGold >= cost
    Button(
        onClick = onClick,
        enabled = afford,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = SURFACE,
            contentColor = TEXT,
            disabledContainerColor = Color(0xFF12182C),
            disabledContentColor = MUTED
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.name, fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, color = if (afford) TEXT else MUTED)
                Spacer(Modifier.height(2.dp))
                Text("${item.desc}  ·  Lv ${lv}/${item.maxLv}", fontSize = 10.5.sp, color = MUTED)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (maxed) "MAX" else "${cost}G",
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (maxed) ACCENT else if (afford) COL_GEM else MUTED
            )
        }
    }
}

@Composable
private fun UpgradeCard(u: Upgrade, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = SURFACE, contentColor = TEXT),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(BG),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawUpgradeIcon(u.icon) }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(u.t, fontSize = 14.5.sp, fontWeight = FontWeight.ExtraBold, color = TEXT)
                Spacer(Modifier.height(2.dp))
                Text(u.d, fontSize = 11.5.sp, color = MUTED)
            }
        }
    }
}

// ============================ Render ============================

private fun DrawScope.renderGame(g: Game, @Suppress("UNUSED_PARAMETER") tick: Long) {
    val vw = g.vw; val vh = g.vh

    var sx = 0f; var sy = 0f
    if (g.shake > 0f) {
        sx = (Random.nextFloat() - 0.5f) * g.shake
        sy = (Random.nextFloat() - 0.5f) * g.shake
    }
    val theme = THEMES[g.stage.coerceIn(0, THEMES.size - 1)]
    translate(-g.camX + sx, -g.camY + sy) {
        drawRect(theme.bg, topLeft = Offset(g.camX - 20f, g.camY - 20f), size = Size(vw + 40f, vh + 40f))
        // grid
        val gstep = vw * 0.14f
        val gridCol = theme.grid
        val x0 = (Math.floor((g.camX / gstep).toDouble()) * gstep).toFloat()
        val y0 = (Math.floor((g.camY / gstep).toDouble()) * gstep).toFloat()
        var x = x0
        while (x < g.camX + vw) {
            drawLine(gridCol, Offset(x, g.camY), Offset(x, g.camY + vh), 1f)
            x += gstep
        }
        var y = y0
        while (y < g.camY + vh) {
            drawLine(gridCol, Offset(g.camX, y), Offset(g.camX + vw, y), 1f)
            y += gstep
        }
        // world border
        drawRect(theme.border, topLeft = Offset(0f, 0f), size = Size(g.ww, g.wh), style = Stroke(width = 4f))

        // shockwave rings (under entities)
        for (rg in g.rings) {
            val t = 1f - (rg.life / rg.maxLife)
            val a = (rg.life / rg.maxLife).coerceIn(0f, 1f)
            drawCircle(rg.col.copy(alpha = a * 0.7f), radius = rg.maxR * t, center = Offset(rg.x, rg.y), style = Stroke(width = 3f + 4f * (1f - t)))
        }

        // splash explosions (expanding bright disc + ring)
        for (ex in g.explos) {
            val t = 1f - (ex.life / ex.maxLife)
            val a = (ex.life / ex.maxLife).coerceIn(0f, 1f)
            val rad = ex.maxR * (0.3f + 0.7f * t)
            drawCircle(Color(0xFFFFB04A).copy(alpha = a * 0.35f), radius = rad, center = Offset(ex.x, ex.y))
            drawCircle(Color(0xFFFF7A1F).copy(alpha = a * 0.8f), radius = rad, center = Offset(ex.x, ex.y), style = Stroke(width = 3f + 3f * (1f - t)))
            drawCircle(Color.White.copy(alpha = a * 0.5f), radius = rad * 0.4f, center = Offset(ex.x, ex.y))
        }
        // fire zones (under entities)
        for (z in g.zones) {
            val a = (z.life / z.maxLife).coerceIn(0f, 1f)
            drawCircle(Color(0xFFFF7A1F).copy(alpha = 0.16f * a), radius = z.r, center = Offset(z.x, z.y))
            drawCircle(Color(0xFFFFB04A).copy(alpha = 0.5f * a), radius = z.r, center = Offset(z.x, z.y), style = Stroke(width = 3f))
            // flickering inner flames
            for (k in 0 until 5) {
                val fa = z.phase + k * 1.25f
                val fr = z.r * (0.4f + 0.4f * ((sin(fa) + 1f) / 2f))
                val fx = z.x + cos(fa * 1.3f) * z.r * 0.4f
                val fy = z.y + sin(fa * 1.1f) * z.r * 0.4f
                drawCircle(Color(0xFFFFC24A).copy(alpha = 0.35f * a), radius = fr * 0.3f, center = Offset(fx, fy))
            }
        }
        // treasure chests
        for (c in g.chests) drawChest(c)

        // gems (sparkle + streaming tail)
        for (gm in g.gems) {
            val tw = 0.7f + 0.3f * sin(gm.spark)
            if (gm.streaming) {
                val dx = g.player.x - gm.x; val dy = g.player.y - gm.y
                val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
                drawLine(COL_GEM.copy(alpha = 0.4f), Offset(gm.x, gm.y), Offset(gm.x - dx / d * gm.r * 3f, gm.y - dy / d * gm.r * 3f), strokeWidth = gm.r)
            }
            drawCircle(COL_GEM.copy(alpha = 0.3f * tw), radius = gm.r * 2.1f, center = Offset(gm.x, gm.y))
            drawCircle(COL_GEM, radius = gm.r, center = Offset(gm.x, gm.y))
            drawCircle(Color.White.copy(alpha = tw), radius = gm.r * 0.4f, center = Offset(gm.x - gm.r * 0.25f, gm.y - gm.r * 0.25f))
        }
        // pickups
        for (p in g.pickups) drawPickup(p, g.gameT)
        // enemies (hp bar + sprite)
        for (e in g.enemies) {
            drawEnemy(e)
            if (e.boss != 0 || e.hp < e.max) {
                val barW = e.r * 2f
                drawRect(Color(0xCC000000), topLeft = Offset(e.x - e.r, e.y - e.r - 8f), size = Size(barW, 4f))
                val frac = (e.hp / e.max).coerceIn(0f, 1f)
                val hpCol = if (e.boss != 0) lerpCol(HP, COL_GEM, frac) else Color(0xFF39D98A)
                drawRect(hpCol, topLeft = Offset(e.x - e.r, e.y - e.r - 8f), size = Size(barW * frac, 4f))
            }
        }
        // shots (glowing arrow + motion trail)
        for (s in g.shots) {
            val glow = if (s.crit) COL_GEM else Color(0xFFBFE9FF)
            drawLine(glow.copy(alpha = 0.4f), Offset(s.px, s.py), Offset(s.x, s.y), strokeWidth = s.r * (if (s.crit) 2.4f else 1.6f))
            drawCircle(glow.copy(alpha = 0.3f), radius = s.r * (if (s.crit) 2.6f else 1.9f), center = Offset(s.x, s.y))
            drawCircle(glow, radius = s.r * (if (s.crit) 1.4f else 1f), center = Offset(s.x, s.y))
            drawCircle(Color.White, radius = s.r * 0.5f, center = Offset(s.x, s.y))
        }
        // boomerangs (spinning X blade)
        for (b in g.booms) {
            drawCircle(Color(0xFFBFE9FF).copy(alpha = 0.25f), radius = b.r * 1.8f, center = Offset(b.x, b.y))
            val s1 = Offset(b.x + cos(b.spin) * b.r, b.y + sin(b.spin) * b.r)
            val s2 = Offset(b.x - cos(b.spin) * b.r, b.y - sin(b.spin) * b.r)
            val s3 = Offset(b.x + cos(b.spin + 1.57f) * b.r, b.y + sin(b.spin + 1.57f) * b.r)
            val s4 = Offset(b.x - cos(b.spin + 1.57f) * b.r, b.y - sin(b.spin + 1.57f) * b.r)
            drawLine(Color(0xFFE0F4FF), s1, s2, strokeWidth = b.r * 0.5f)
            drawLine(Color(0xFFE0F4FF), s3, s4, strokeWidth = b.r * 0.5f)
            drawCircle(Color.White, radius = b.r * 0.35f, center = Offset(b.x, b.y))
        }
        // chain lightning bolts (jagged poly-line)
        for (bolt in g.bolts) {
            val a = (bolt.life / bolt.maxLife).coerceIn(0f, 1f)
            val pts = bolt.pts
            var k = 0
            while (k < pts.size - 1) {
                val p0 = pts[k]; val p1 = pts[k + 1]
                drawLine(ACCENT2.copy(alpha = 0.4f * a), p0, p1, strokeWidth = 6f)
                drawLine(Color(0xFFDDEBFF).copy(alpha = a), p0, p1, strokeWidth = 2.4f)
                k++
            }
            for (p in pts) drawCircle(Color.White.copy(alpha = a), radius = 3f, center = p)
        }
        // particles
        for (p in g.parts) {
            val a = (p.life / p.maxLife).coerceIn(0f, 1f)
            val sz = p.sz * (0.4f + 0.6f * a)
            drawCircle(p.col.copy(alpha = a), radius = sz, center = Offset(p.x, p.y))
        }
        // damage numbers
        for (dn in g.dmgs) {
            val a = max(0f, dn.life * 1.4f).coerceAtMost(1f)
            val col = if (dn.crit) Color(0xFFFFE45A) else if (dn.big) HP else Color.White
            drawDmgNum(dn, col.copy(alpha = a))
        }
        // player
        drawPlayer(g.player, g.gameT)

        // orbiting blade orbs (around player)
        if (g.player.orbs > 0) {
            val p = g.player
            val orbDist = p.r * 2.6f
            val orbR = p.r * 0.5f
            for (k in 0 until p.orbs) {
                val a = p.orbAng + k * (2f * PI.toFloat() / p.orbs)
                val ox = p.x + cos(a) * orbDist
                val oy = p.y + sin(a) * orbDist
                drawCircle(ACCENT2.copy(alpha = 0.3f), radius = orbR * 1.8f, center = Offset(ox, oy))
                drawCircle(Color(0xFFBFE9FF), radius = orbR, center = Offset(ox, oy))
                drawCircle(Color.White, radius = orbR * 0.45f, center = Offset(ox - orbR * 0.2f, oy - orbR * 0.2f))
            }
        }
    }

    // low-hp vignette
    val hpr = g.player.hp / g.player.maxhp
    if (hpr < 0.3f) {
        val a = (0.3f - hpr) / 0.3f * 0.5f * (0.7f + 0.3f * sin(g.gameT * 8f))
        drawRect(Color(1f, 0f, 0.16f, a.coerceIn(0f, 0.6f)), topLeft = Offset(0f, 0f), size = Size(vw, vh))
    }
    // damage red edge pulse
    if (g.player.hurt > 0f) {
        val a = (g.player.hurt * 0.5f).coerceIn(0f, 0.5f)
        val band = vw * 0.12f
        drawRect(Color(1f, 0.1f, 0.2f, a), topLeft = Offset(0f, 0f), size = Size(vw, band))
        drawRect(Color(1f, 0.1f, 0.2f, a), topLeft = Offset(0f, vh - band), size = Size(vw, band))
        drawRect(Color(1f, 0.1f, 0.2f, a), topLeft = Offset(0f, 0f), size = Size(band, vh))
        drawRect(Color(1f, 0.1f, 0.2f, a), topLeft = Offset(vw - band, 0f), size = Size(band, vh))
    }
    // level-up freeze flash
    if (g.freeze > 0f) {
        drawRect(Color.White.copy(alpha = (g.freeze * 0.35f).coerceIn(0f, 0.4f)), topLeft = Offset(0f, 0f), size = Size(vw, vh))
    }
    if (g.flash > 0f) {
        drawRect(Color(1f, 0.84f, 0.47f, (g.flash * 0.4f).coerceIn(0f, 0.5f)), topLeft = Offset(0f, 0f), size = Size(vw, vh))
    }

    // minimap
    val mw = vw * 0.2f
    val mh = mw * (g.wh / g.ww)
    val mx = vw - mw - 10f
    val my = 10f
    drawRect(Color(0xCC080B16), topLeft = Offset(mx, my), size = Size(mw, mh))
    drawRect(LINE, topLeft = Offset(mx, my), size = Size(mw, mh), style = Stroke(width = 1f))
    for (e in g.enemies) {
        val col = if (e.boss != 0) COL_GEM else COL_SLIME
        val ssz = if (e.boss != 0) 3f else 2f
        drawRect(col, topLeft = Offset(mx + e.x / g.ww * mw - ssz / 2, my + e.y / g.wh * mh - ssz / 2), size = Size(ssz, ssz))
    }
    for (c in g.chests) {
        drawRect(COL_GEM, topLeft = Offset(mx + c.x / g.ww * mw - 1.5f, my + c.y / g.wh * mh - 1.5f), size = Size(3f, 3f))
    }
    drawRect(ACCENT, topLeft = Offset(mx + g.player.x / g.ww * mw - 1.5f, my + g.player.y / g.wh * mh - 1.5f), size = Size(3f, 3f))

    // banner
    if (g.bannerT > 0f) {
        val a = min(1f, g.bannerT)
        drawBanner(g.banner, vw / 2f, vh * 0.2f, COL_GEM.copy(alpha = a))
    }
}

// ---- text drawing helpers using native canvas ----
private fun DrawScope.drawDmgNum(dn: DmgNum, col: Color) {
    val size = (if (dn.big) 20f else if (dn.crit) 16f else 13f)
    val txt = dn.v.toString() + (if (dn.crit) "!" else "")
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint().apply {
            color = col.toArgb()
            textSize = size
            isFakeBoldText = true
            textAlign = android.graphics.Paint.Align.CENTER
            isAntiAlias = true
        }
        canvas.nativeCanvas.drawText(txt, dn.x, dn.y, paint)
    }
}

private fun DrawScope.drawBanner(text: String, cx: Float, cy: Float, col: Color) {
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint().apply {
            color = col.toArgb()
            textSize = 26f
            isFakeBoldText = true
            textAlign = android.graphics.Paint.Align.CENTER
            isAntiAlias = true
        }
        canvas.nativeCanvas.drawText(text, cx, cy, paint)
    }
}

private fun DrawScope.drawPlayer(p: Player, gameT: Float) {
    val x = p.x; val r = p.r
    val bob = sin(p.step) * r * 0.12f
    val cy = p.y + bob
    // soft shadow
    drawOval(Color(0x55000000), topLeft = Offset(x - r * 0.9f, cy + r * 0.7f), size = Size(r * 1.8f, r * 0.5f))
    // soft glow
    drawCircle(ACCENT.copy(alpha = 0.18f + 0.06f * sin(gameT * 3f)), radius = r * 1.7f, center = Offset(x, cy))
    // invulnerability blink
    val blink = if (p.invuln > 0f) (sin(gameT * 40f) > 0f) else false
    if (!blink) {
        drawCircle(Color(0xFF23B783), radius = r, center = Offset(x, cy))
        drawCircle(Color(0xFF7CFFD0), radius = r * 0.62f, center = Offset(x, cy))
        drawCircle(Color(0xFF0A3D2C), radius = r, center = Offset(x, cy), style = Stroke(width = 2f))
        // eyes toward face
        val fx = cos(p.face) * r * 0.32f
        val fy = sin(p.face) * r * 0.32f
        drawCircle(Color(0xFF08291D), radius = r * 0.12f, center = Offset(x + fx - r * 0.18f, cy + fy - r * 0.1f))
        drawCircle(Color(0xFF08291D), radius = r * 0.12f, center = Offset(x + fx + r * 0.18f, cy + fy - r * 0.1f))
    }
    // bow arc — arcs more when firing
    val draw = p.fireFlash
    val bx = x + cos(p.face) * r * (1.05f + draw * 0.15f)
    val by = cy + sin(p.face) * r * (1.05f + draw * 0.15f)
    val arcR = r * (0.6f + draw * 0.25f)
    val startDeg = Math.toDegrees((p.face - 1.1f).toDouble()).toFloat()
    drawArc(
        color = Color.White.copy(alpha = 0.85f),
        startAngle = startDeg,
        sweepAngle = Math.toDegrees(2.2).toFloat(),
        useCenter = false,
        topLeft = Offset(bx - arcR, by - arcR),
        size = Size(arcR * 2, arcR * 2),
        style = Stroke(width = 2.4f)
    )
    // bowstring snapping back when firing
    if (draw > 0.05f) {
        val pull = draw * arcR * 0.8f
        val nx = cos(p.face); val ny = sin(p.face)
        val a1 = p.face - 1.1f; val a2 = p.face + 1.1f
        val t1 = Offset(bx + cos(a1) * arcR, by + sin(a1) * arcR)
        val t2 = Offset(bx + cos(a2) * arcR, by + sin(a2) * arcR)
        val mid = Offset(bx - nx * pull, by - ny * pull)
        drawLine(Color(0xCCFFFFFF), t1, mid, strokeWidth = 1.6f)
        drawLine(Color(0xCCFFFFFF), t2, mid, strokeWidth = 1.6f)
    }
}

private fun DrawScope.drawEnemy(e: Enemy) {
    val x = e.x; val y = e.y
    // pop-in arrival scale
    val scale = 1f + e.arriveT * 0.6f
    val r = e.r * scale
    val baseCol = enemyColor(e)
    // hit-flash blends toward white
    val col = if (e.flash > 0f) lerpCol(baseCol, Color.White, (e.flash * 4f).coerceIn(0f, 0.85f)) else baseCol

    // soft shadow under all
    drawOval(Color(0x44000000), topLeft = Offset(x - r * 0.85f, y + r * 0.6f), size = Size(r * 1.7f, r * 0.45f))

    if (e.kind == "runner") {
        // bat: body + flapping wings
        val w = sin(e.wob) * r * 0.5f
        val wing1 = Path().apply {
            moveTo(x, y); lineTo(x - r * 1.3f, y - w - r * 0.3f); lineTo(x - r * 0.5f, y); close()
        }
        val wing2 = Path().apply {
            moveTo(x, y); lineTo(x + r * 1.3f, y - w - r * 0.3f); lineTo(x + r * 0.5f, y); close()
        }
        drawPath(wing1, col)
        drawPath(wing2, col)
        drawCircle(col, radius = r * 0.7f, center = Offset(x, y))
        drawCircle(Color.White, radius = r * 0.16f, center = Offset(x - r * 0.25f, y - r * 0.1f))
        drawCircle(Color.White, radius = r * 0.16f, center = Offset(x + r * 0.25f, y - r * 0.1f))
        return
    }

    // elite pulsing glow + crown
    if (e.elite) {
        val gl = 0.5f + 0.5f * sin(e.wob * 1.3f)
        drawCircle(COL_GEM.copy(alpha = 0.3f + 0.25f * gl), radius = r * (1.6f + 0.3f * gl), center = Offset(x, y))
    }

    // leader glow + telegraph
    if (e.boss != 0) {
        val tg = (sin(e.telegraph * 3.2f) * 0.5f + 0.5f)
        drawCircle(baseCol.copy(alpha = 0.25f + 0.2f * tg), radius = r * (1.5f + 0.25f * tg), center = Offset(x, y))
        if (tg > 0.8f) {
            // wind-up telegraph ring
            drawCircle(Color.White.copy(alpha = (tg - 0.8f) * 4f * 0.6f), radius = r * 1.7f, center = Offset(x, y), style = Stroke(width = 3f))
        }
        // dash charge telegraph (bright red expanding ring while winding up)
        if (e.windup > 0f) {
            val w = 1f - e.windup / 0.7f
            drawCircle(Color(0xFFFF3A4A).copy(alpha = 0.8f), radius = r * (1.2f + w * 1.4f), center = Offset(x, y), style = Stroke(width = 4f))
        }
        // motion streak while dashing
        if (e.dashT > 0f) {
            drawLine(Color.White.copy(alpha = 0.6f), Offset(x - e.dashX * r * 2.2f, y - e.dashY * r * 2.2f), Offset(x, y), strokeWidth = r * 0.5f)
        }
    }

    // slime / tank / boss: squashed ellipse blob + eyes
    val sq = 1f + sin(e.wob) * 0.08f
    val rx = r
    val ry = r * sq
    drawOval(col, topLeft = Offset(x - rx, y - ry), size = Size(rx * 2, ry * 2))
    // glossy highlight
    drawOval(Color.White.copy(alpha = 0.25f), topLeft = Offset(x - rx * 0.55f, y - ry * 0.75f), size = Size(rx * 0.7f, ry * 0.5f))

    if (e.kind == "tank") {
        // armored plates
        drawArc(Color(0x55FFFFFF), 200f, 140f, false, topLeft = Offset(x - rx, y - ry), size = Size(rx * 2, ry * 2), style = Stroke(width = r * 0.18f))
        drawLine(Color(0x66000000), Offset(x - rx, y), Offset(x + rx, y), strokeWidth = r * 0.12f)
    }

    if (e.boss != 0 || e.elite) {
        drawOval(Color.White, topLeft = Offset(x - rx, y - ry), size = Size(rx * 2, ry * 2), style = Stroke(width = if (e.elite) 1.8f else 2.4f))
        // crown spikes
        val crownCol = Color(0xFFFFF5CC)
        for (k in 0 until 3) {
            val a = (-Math.PI / 2 + (k - 1) * 0.5).toFloat()
            val sp = Path().apply {
                moveTo(x + cos(a) * r, y + sin(a) * r)
                lineTo(x + cos(a) * r * 1.4f, y + sin(a) * r * 1.4f)
                lineTo(x + cos(a + 0.18f) * r, y + sin(a + 0.18f) * r)
                close()
            }
            drawPath(sp, crownCol)
        }
    }
    // eyes
    drawCircle(Color.White, radius = r * 0.2f, center = Offset(x - r * 0.3f, y - r * 0.12f))
    drawCircle(Color.White, radius = r * 0.2f, center = Offset(x + r * 0.3f, y - r * 0.12f))
    drawCircle(Color(0xFF222222), radius = r * 0.1f, center = Offset(x - r * 0.3f, y - r * 0.1f))
    drawCircle(Color(0xFF222222), radius = r * 0.1f, center = Offset(x + r * 0.3f, y - r * 0.1f))
}

private fun DrawScope.drawPickup(p: Pickup, gameT: Float) {
    val r = p.r
    val pulse = 1f + sin(gameT * 6f) * 0.12f
    // glow ring so pickups stand out
    val glowCol = when (p.kind) {
        "heart" -> Color(0xFFFF5A8A)
        "magnet" -> ACCENT2
        else -> COL_GEM
    }
    drawCircle(glowCol.copy(alpha = 0.22f), radius = r * 2.2f * pulse, center = Offset(p.x, p.y))
    translate(p.x, p.y) {
        when (p.kind) {
            "heart" -> {
                val rr = r * pulse
                val path = Path().apply {
                    moveTo(0f, rr * 0.7f)
                    cubicTo(-rr * 1.4f, -rr * 0.5f, -rr * 0.4f, -rr * 1.1f, 0f, -rr * 0.3f)
                    cubicTo(rr * 0.4f, -rr * 1.1f, rr * 1.4f, -rr * 0.5f, 0f, rr * 0.7f)
                    close()
                }
                drawPath(path, Color(0xFFFF5A8A))
            }
            "magnet" -> {
                val rr = r * pulse
                drawArc(
                    color = ACCENT2, startAngle = 180f, sweepAngle = 180f, useCenter = false,
                    topLeft = Offset(-rr * 0.7f, -rr * 0.7f), size = Size(rr * 1.4f, rr * 1.4f),
                    style = Stroke(width = rr * 0.6f)
                )
                drawLine(COL_SLIME, Offset(-rr * 0.7f, 0f), Offset(-rr * 0.7f, rr * 0.6f), strokeWidth = rr * 0.6f)
                drawLine(COL_SLIME, Offset(rr * 0.7f, 0f), Offset(rr * 0.7f, rr * 0.6f), strokeWidth = rr * 0.6f)
            }
            else -> { // bomb
                val rr = r * pulse
                drawCircle(Color(0xFF333333), radius = rr * 0.8f, center = Offset(0f, rr * 0.2f))
                drawCircle(Color(0x55FFFFFF), radius = rr * 0.25f, center = Offset(-rr * 0.25f, rr * 0.0f))
                drawLine(COL_GEM, Offset(0f, -rr * 0.6f), Offset(rr * 0.5f, -rr), strokeWidth = rr * 0.25f)
            }
        }
    }
}

private fun DrawScope.drawChest(c: Chest) {
    val r = c.r
    val bob = sin(c.bob) * r * 0.12f
    val cy = c.y + bob
    // glow
    drawCircle(COL_GEM.copy(alpha = 0.28f + 0.12f * sin(c.bob * 1.5f)), radius = r * 2.2f, center = Offset(c.x, cy))
    // shadow
    drawOval(Color(0x55000000), topLeft = Offset(c.x - r, cy + r * 0.8f), size = Size(r * 2f, r * 0.45f))
    // body
    drawRect(Color(0xFF8A5A2B), topLeft = Offset(c.x - r, cy - r * 0.2f), size = Size(r * 2f, r * 1.1f))
    // lid
    drawArc(Color(0xFFB07434), 180f, 180f, true, topLeft = Offset(c.x - r, cy - r * 0.9f), size = Size(r * 2f, r * 1.4f))
    // gold bands
    drawRect(COL_GEM, topLeft = Offset(c.x - r, cy - r * 0.05f), size = Size(r * 2f, r * 0.18f))
    drawRect(COL_GEM, topLeft = Offset(c.x - r * 0.18f, cy - r * 0.2f), size = Size(r * 0.36f, r * 0.9f))
    // lock
    drawCircle(COL_GEM, radius = r * 0.18f, center = Offset(c.x, cy + r * 0.25f))
}

// ---- hunter portraits (drawn primitives) for the character select cards ----
private fun DrawScope.drawHunterPortrait(id: Int) {
    val w = size.width
    val cx = w / 2f; val cy = size.height / 2f
    val u = w * 0.5f
    when (id) {
        1 -> { // 광전사 — red, axe, fierce
            drawCircle(Color(0xFFFF5A6E).copy(alpha = 0.25f), radius = u * 1.1f, center = Offset(cx, cy))
            drawCircle(Color(0xFFD84050), radius = u * 0.8f, center = Offset(cx, cy))
            drawCircle(Color(0xFFFFB0B8), radius = u * 0.5f, center = Offset(cx, cy))
            // angry eyes
            drawLine(Color(0xFF3A1015), Offset(cx - u * 0.45f, cy - u * 0.1f), Offset(cx - u * 0.1f, cy - u * 0.25f), strokeWidth = w * 0.06f)
            drawLine(Color(0xFF3A1015), Offset(cx + u * 0.45f, cy - u * 0.1f), Offset(cx + u * 0.1f, cy - u * 0.25f), strokeWidth = w * 0.06f)
            // axe blade
            drawArc(Color(0xFFE0E6FF), 300f, 140f, true, topLeft = Offset(cx + u * 0.5f, cy - u), size = Size(u * 0.9f, u * 0.9f))
        }
        2 -> { // 마법사 — purple, hat, staff
            drawCircle(Color(0xFFA86BFF).copy(alpha = 0.25f), radius = u * 1.1f, center = Offset(cx, cy))
            drawCircle(Color(0xFF8E54E0), radius = u * 0.78f, center = Offset(cx, cy + u * 0.15f))
            drawCircle(Color(0xFFDCC6FF), radius = u * 0.45f, center = Offset(cx, cy + u * 0.2f))
            // pointed hat
            val hat = Path().apply {
                moveTo(cx - u * 0.7f, cy - u * 0.1f)
                lineTo(cx, cy - u * 1.1f)
                lineTo(cx + u * 0.7f, cy - u * 0.1f)
                close()
            }
            drawPath(hat, Color(0xFF5B2FA0))
            drawCircle(COL_GEM, radius = u * 0.14f, center = Offset(cx, cy - u * 0.9f))
            // eyes
            drawCircle(Color(0xFF2A1540), radius = u * 0.1f, center = Offset(cx - u * 0.2f, cy + u * 0.15f))
            drawCircle(Color(0xFF2A1540), radius = u * 0.1f, center = Offset(cx + u * 0.2f, cy + u * 0.15f))
        }
        else -> { // 궁수 — green, bow
            drawCircle(ACCENT.copy(alpha = 0.25f), radius = u * 1.1f, center = Offset(cx, cy))
            drawCircle(Color(0xFF23B783), radius = u * 0.8f, center = Offset(cx, cy))
            drawCircle(Color(0xFF7CFFD0), radius = u * 0.5f, center = Offset(cx, cy))
            // eyes
            drawCircle(Color(0xFF08291D), radius = u * 0.11f, center = Offset(cx - u * 0.22f, cy - u * 0.05f))
            drawCircle(Color(0xFF08291D), radius = u * 0.11f, center = Offset(cx + u * 0.22f, cy - u * 0.05f))
            // bow arc
            drawArc(Color.White, -60f, 120f, false, topLeft = Offset(cx + u * 0.3f, cy - u), size = Size(u * 1.1f, u * 2f), style = Stroke(width = w * 0.05f))
        }
    }
}

// ---- upgrade icon drawn primitives (used in the choice cards) ----
private fun DrawScope.drawUpgradeIcon(icon: String) {
    val w = size.width
    val cx = w / 2f; val cy = size.height / 2f
    val u = w * 0.5f
    when (icon) {
        "rate" -> { // lightning bolt
            val p = Path().apply {
                moveTo(cx + u * 0.2f, cy - u); lineTo(cx - u * 0.4f, cy + u * 0.1f)
                lineTo(cx + u * 0.05f, cy + u * 0.1f); lineTo(cx - u * 0.2f, cy + u)
                lineTo(cx + u * 0.5f, cy - u * 0.2f); lineTo(cx, cy - u * 0.2f); close()
            }
            drawPath(p, COL_GEM)
        }
        "proj" -> { // three arrows
            for (k in -1..1) {
                val ox = cx + k * u * 0.5f
                drawLine(ACCENT2, Offset(ox, cy + u), Offset(ox, cy - u), strokeWidth = w * 0.07f)
                drawLine(ACCENT2, Offset(ox, cy - u), Offset(ox - u * 0.2f, cy - u * 0.5f), strokeWidth = w * 0.07f)
                drawLine(ACCENT2, Offset(ox, cy - u), Offset(ox + u * 0.2f, cy - u * 0.5f), strokeWidth = w * 0.07f)
            }
        }
        "dmg" -> { // sword
            drawLine(Color(0xFFE0E6FF), Offset(cx - u * 0.6f, cy + u * 0.6f), Offset(cx + u * 0.6f, cy - u * 0.6f), strokeWidth = w * 0.12f)
            drawLine(COL_GEM, Offset(cx - u * 0.7f, cy + u * 0.3f), Offset(cx - u * 0.3f, cy + u * 0.7f), strokeWidth = w * 0.1f)
        }
        "spd" -> { // boot / motion lines
            drawCircle(ACCENT, radius = u * 0.4f, center = Offset(cx + u * 0.3f, cy))
            drawLine(ACCENT, Offset(cx - u * 0.8f, cy - u * 0.4f), Offset(cx - u * 0.1f, cy - u * 0.4f), strokeWidth = w * 0.06f)
            drawLine(ACCENT, Offset(cx - u * 0.8f, cy), Offset(cx - u * 0.2f, cy), strokeWidth = w * 0.06f)
            drawLine(ACCENT, Offset(cx - u * 0.8f, cy + u * 0.4f), Offset(cx - u * 0.1f, cy + u * 0.4f), strokeWidth = w * 0.06f)
        }
        "hp" -> { // heart
            val rr = u * 0.9f
            translate(cx, cy) {
                val p = Path().apply {
                    moveTo(0f, rr * 0.7f)
                    cubicTo(-rr * 1.4f, -rr * 0.5f, -rr * 0.4f, -rr * 1.1f, 0f, -rr * 0.3f)
                    cubicTo(rr * 0.4f, -rr * 1.1f, rr * 1.4f, -rr * 0.5f, 0f, rr * 0.7f)
                    close()
                }
                drawPath(p, HP)
            }
        }
        "range" -> { // target rings
            drawCircle(ACCENT2, radius = u, center = Offset(cx, cy), style = Stroke(width = w * 0.06f))
            drawCircle(ACCENT2, radius = u * 0.5f, center = Offset(cx, cy), style = Stroke(width = w * 0.06f))
            drawCircle(HP, radius = u * 0.15f, center = Offset(cx, cy))
        }
        "crit" -> { // starburst
            for (k in 0 until 8) {
                val a = k * (PI.toFloat() / 4f)
                drawLine(COL_GEM, Offset(cx, cy), Offset(cx + cos(a) * u, cy + sin(a) * u), strokeWidth = w * 0.05f)
            }
            drawCircle(Color.White, radius = u * 0.25f, center = Offset(cx, cy))
        }
        "mag" -> { // magnet
            drawArc(ACCENT2, 180f, 180f, false, topLeft = Offset(cx - u * 0.7f, cy - u * 0.7f), size = Size(u * 1.4f, u * 1.4f), style = Stroke(width = u * 0.5f))
            drawLine(HP, Offset(cx - u * 0.7f, cy), Offset(cx - u * 0.7f, cy + u * 0.6f), strokeWidth = u * 0.5f)
            drawLine(HP, Offset(cx + u * 0.7f, cy), Offset(cx + u * 0.7f, cy + u * 0.6f), strokeWidth = u * 0.5f)
        }
        "pierce" -> { // arrow piercing through dots
            drawLine(Color(0xFFBFE9FF), Offset(cx - u, cy), Offset(cx + u, cy), strokeWidth = w * 0.09f)
            drawLine(Color(0xFFBFE9FF), Offset(cx + u, cy), Offset(cx + u * 0.5f, cy - u * 0.4f), strokeWidth = w * 0.09f)
            drawLine(Color(0xFFBFE9FF), Offset(cx + u, cy), Offset(cx + u * 0.5f, cy + u * 0.4f), strokeWidth = w * 0.09f)
            drawCircle(COL_SLIME, radius = u * 0.22f, center = Offset(cx - u * 0.4f, cy))
            drawCircle(COL_SLIME, radius = u * 0.22f, center = Offset(cx + u * 0.2f, cy))
        }
        "splash" -> { // explosion burst
            for (k in 0 until 8) {
                val a = k * (PI.toFloat() / 4f)
                drawLine(Color(0xFFFF7A1F), Offset(cx, cy), Offset(cx + cos(a) * u, cy + sin(a) * u), strokeWidth = w * 0.07f)
            }
            drawCircle(COL_GEM, radius = u * 0.45f, center = Offset(cx, cy))
            drawCircle(Color.White, radius = u * 0.2f, center = Offset(cx, cy))
        }
        "splashR" -> { // explosion with radius rings
            drawCircle(Color(0xFFFF7A1F), radius = u, center = Offset(cx, cy), style = Stroke(width = w * 0.06f))
            drawCircle(COL_GEM, radius = u * 0.5f, center = Offset(cx, cy))
            drawCircle(Color.White, radius = u * 0.2f, center = Offset(cx, cy))
        }
        "critmul" -> { // big star
            val p = Path()
            for (k in 0 until 10) {
                val rr = if (k % 2 == 0) u else u * 0.45f
                val a = -PI.toFloat() / 2f + k * (PI.toFloat() / 5f)
                val px = cx + cos(a) * rr; val py = cy + sin(a) * rr
                if (k == 0) p.moveTo(px, py) else p.lineTo(px, py)
            }
            p.close()
            drawPath(p, COL_GEM)
        }
        "lifesteal" -> { // heart with plus
            val rr = u * 0.85f
            translate(cx, cy) {
                val p = Path().apply {
                    moveTo(0f, rr * 0.7f)
                    cubicTo(-rr * 1.4f, -rr * 0.5f, -rr * 0.4f, -rr * 1.1f, 0f, -rr * 0.3f)
                    cubicTo(rr * 0.4f, -rr * 1.1f, rr * 1.4f, -rr * 0.5f, 0f, rr * 0.7f)
                    close()
                }
                drawPath(p, HP)
            }
            drawLine(Color.White, Offset(cx, cy - u * 0.3f), Offset(cx, cy + u * 0.1f), strokeWidth = w * 0.08f)
            drawLine(Color.White, Offset(cx - u * 0.2f, cy - u * 0.1f), Offset(cx + u * 0.2f, cy - u * 0.1f), strokeWidth = w * 0.08f)
        }
        "orb" -> { // orbiting blades around center
            drawCircle(ACCENT, radius = u * 0.35f, center = Offset(cx, cy))
            drawCircle(ACCENT2, radius = u * 0.7f, center = Offset(cx, cy), style = Stroke(width = w * 0.04f))
            for (k in 0 until 3) {
                val a = k * (2f * PI.toFloat() / 3f)
                drawCircle(Color(0xFFBFE9FF), radius = u * 0.22f, center = Offset(cx + cos(a) * u * 0.7f, cy + sin(a) * u * 0.7f))
            }
        }
        "boom" -> { // boomerang — V/bent blade
            drawLine(Color(0xFFE0F4FF), Offset(cx - u * 0.8f, cy - u * 0.6f), Offset(cx, cy + u * 0.4f), strokeWidth = w * 0.11f)
            drawLine(Color(0xFFE0F4FF), Offset(cx, cy + u * 0.4f), Offset(cx + u * 0.8f, cy - u * 0.6f), strokeWidth = w * 0.11f)
            drawCircle(Color.White, radius = u * 0.18f, center = Offset(cx, cy + u * 0.4f))
        }
        "chain" -> { // lightning zigzag
            val p = Path().apply {
                moveTo(cx - u * 0.7f, cy - u)
                lineTo(cx, cy - u * 0.2f)
                lineTo(cx - u * 0.3f, cy + u * 0.1f)
                lineTo(cx + u * 0.7f, cy + u)
            }
            drawPath(p, ACCENT2, style = Stroke(width = w * 0.1f))
        }
        "zone" -> { // fire flames
            for (k in -1..1) {
                val fx = cx + k * u * 0.5f
                val p = Path().apply {
                    moveTo(fx, cy + u * 0.8f)
                    cubicTo(fx - u * 0.4f, cy, fx + u * 0.3f, cy - u * 0.3f, fx, cy - u * 0.9f)
                    cubicTo(fx + u * 0.4f, cy - u * 0.2f, fx + u * 0.2f, cy + u * 0.3f, fx, cy + u * 0.8f)
                    close()
                }
                drawPath(p, if (k == 0) COL_GEM else Color(0xFFFF7A1F))
            }
        }
        else -> { // regen — plus / cross
            drawLine(ACCENT, Offset(cx, cy - u), Offset(cx, cy + u), strokeWidth = w * 0.14f)
            drawLine(ACCENT, Offset(cx - u, cy), Offset(cx + u, cy), strokeWidth = w * 0.14f)
        }
    }
}
