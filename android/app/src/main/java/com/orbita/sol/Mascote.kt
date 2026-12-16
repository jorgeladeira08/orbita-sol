package com.orbita.sol

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * A Sol: retrato ilustrado de uma mulher ruiva, recortado (sem moldura), em vetor.
 * Estados: "" (respira e pisca), "ouvindo" (brilho pulsando, olhar atento), "pensando" (olha para cima),
 * "falando" (boca acompanha a fala), "feliz" (sorriso e olhos sorrindo).
 * O mesmo desenho serve para o app (Compose) e para a bolha sobre outros apps (View).
 */
@Composable
fun SolMascote(estado: String, modifier: Modifier = Modifier, tamanho: Dp = 96.dp) {
    val t = rememberInfiniteTransition(label = "sol")
    val tempo by t.animateFloat(0f, 1000f, infiniteRepeatable(tween(1_000_000, easing = LinearEasing)), label = "tempo")
    androidx.compose.foundation.Canvas(modifier.width(tamanho).height(tamanho * 1.1f)) {
        drawIntoCanvas { SolDesenho.desenhar(it.nativeCanvas, size.width, size.height, tempo, estado) }
    }
}

object SolDesenho {
    private val cache = HashMap<String, Path>()
    private fun p(d: String) = cache.getOrPut(d) { PathParser.createPathFromPathData(d) }
    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun fill(cv: Canvas, path: Path, cor: Long = 0, shader: Shader? = null, alpha: Int = 255) {
        tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.FILL
        if (shader != null) tinta.shader = shader else tinta.color = cor.toInt()
        tinta.alpha = if (shader != null) alpha else (((cor ushr 24) and 0xFF).toInt() * alpha / 255)
        cv.drawPath(path, tinta)
    }
    private fun stroke(cv: Canvas, path: Path, cor: Long, w: Float, alpha: Float = 1f) {
        tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.STROKE
        tinta.strokeWidth = w; tinta.strokeCap = Paint.Cap.ROUND; tinta.strokeJoin = Paint.Join.ROUND
        tinta.color = cor.toInt(); tinta.alpha = (255 * alpha).toInt()
        cv.drawPath(path, tinta)
    }
    private fun circ(cv: Canvas, x: Float, y: Float, r: Float, cor: Long, alpha: Float = 1f, shader: Shader? = null) {
        tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.FILL
        if (shader != null) tinta.shader = shader else { tinta.color = cor.toInt(); tinta.alpha = (255 * alpha).toInt() }
        cv.drawCircle(x, y, r, tinta)
    }
    private fun ints(vararg c: Long) = IntArray(c.size) { c[it].toInt() }

    // Gradientes fixos (coordenadas do desenho, 200 x 220)
    private val gCabelo = LinearGradient(0f, 14f, 0f, 208f, ints(0xFFD4501F, 0xFFB03815, 0xFF84220D), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    private val gFranja = LinearGradient(54f, 46f, 148f, 170f, ints(0xFFE6602A, 0xFFB3361A), null, Shader.TileMode.CLAMP)
    private val gPele = RadialGradient(94f, 88f, 62f, ints(0xFFFDE4D2, 0xFFF4C4A6, 0xFFE3A283), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)
    private val gRoupa = LinearGradient(0f, 176f, 0f, 220f, ints(0xFF24485E, 0xFF132A3A), null, Shader.TileMode.CLAMP)
    private val gRubor = RadialGradient(0f, 0f, 9f, ints(0x59FF7D7D, 0x00FF7D7D), null, Shader.TileMode.CLAMP)

    private const val CABELO_TRAS = "M100,14 C58,12 30,42 33,86 C34,104 24,116 26,134 C28,146 18,156 20,170 C22,186 34,196 30,208 L170,208 C166,196 178,186 180,170 C182,156 172,146 174,134 C176,116 166,104 167,86 C170,42 142,12 100,14 Z"
    private const val ROUPA = "M18,220 C20,196 46,182 76,176 L124,176 C154,182 180,196 182,220 Z"
    private const val PESCOCO = "M88,132 L87,174 C92,184 108,184 113,174 L112,132 Z"
    private const val DECOTE = "M76,176 C84,196 116,196 124,176 C112,182 88,182 76,176Z"
    private const val SOMBRA_PESCOCO = "M88,144 C94,152 106,152 112,144 L112,136 L88,136Z"
    private const val ROSTO = "M100,50 C125,50 136,70 136,95 C136,121 122,141 100,148 C78,141 64,121 64,95 C64,70 75,50 100,50 Z"
    private const val FRANJA = "M100,46 C74,44 60,62 62,96 C60,118 62,140 54,170 C66,150 70,126 70,104 C70,84 76,68 92,62 C104,58 120,62 130,74 C134,80 136,90 136,100 C136,124 138,146 148,168 C142,140 140,118 140,96 C142,60 126,46 100,46 Z"
    private const val BRILHO_FRANJA = "M98,48 C84,52 74,64 72,84 C78,70 88,62 100,58 Z"
    private val FIOS = listOf("M60,120 C56,140 54,156 46,176", "M142,118 C146,140 150,156 158,176", "M110,50 C124,54 134,66 136,84")
    private val SARDAS = floatArrayOf(88f, 106f, .7f, 91f, 108f, .6f, 85f, 109f, .6f, 93f, 105f, .5f, 112f, 106f, .7f, 109f, 108f, .6f, 115f, 109f, .6f, 107f, 105f, .5f, 97f, 104f, .45f, 103f, 104f, .45f)

    fun desenhar(cv: Canvas, w: Float, h: Float, tempo: Float, estado: String) {
        val esc = min(w / 200f, h / 220f)
        cv.save()
        cv.translate((w - 200f * esc) / 2f, (h - 220f * esc) / 2f)
        cv.scale(esc, esc)

        // brilho atrás quando está ouvindo
        if (estado == "ouvindo") for (k in 0..1) {
            val f = (tempo * 0.8f + k / 2f) % 1f
            tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.STROKE; tinta.strokeWidth = 3f
            tinta.color = 0xFFFF9A4A.toInt(); tinta.alpha = ((1 - f) * 140).toInt()
            cv.drawCircle(100f, 96f, 70f + f * 28f, tinta)
        }
        val respira = sin(tempo * 1.6f) * 0.8f
        cv.translate(0f, respira)
        fill(cv, p(CABELO_TRAS), shader = gCabelo)
        fill(cv, p(ROUPA), shader = gRoupa)
        fill(cv, p(PESCOCO), 0xFFE7AD8D)
        fill(cv, p(DECOTE), 0xFFF2BF9F)
        fill(cv, p(SOMBRA_PESCOCO), 0x8CC98466)

        // cabeça inclina de leve
        cv.save()
        cv.rotate(sin(tempo * 0.7f) * (if (estado == "falando") 2.2f else 1.2f), 100f, 150f)
        fill(cv, p(ROSTO), shader = gPele)
        for (x in floatArrayOf(80f, 120f)) {
            cv.save(); cv.translate(x, 113f); cv.scale(1f, 0.67f)
            circ(cv, 0f, 0f, 9f, 0, shader = gRubor)
            cv.restore()
        }
        for (i in SARDAS.indices step 3) circ(cv, SARDAS[i], SARDAS[i + 1], SARDAS[i + 2], 0xFFB5683F, .35f)

        // sobrancelhas (sobem um pouco quando ouve)
        val sob = if (estado == "ouvindo" || estado == "pensando") -1.4f else 0f
        for (s in intArrayOf(-1, 1)) {
            val o = { x: Float -> if (s < 0) x else 200f - x }
            stroke(cv, Path().apply { moveTo(o(77f), 86.5f + sob); quadTo(o(85f), 80.5f + sob, o(95f), 84f + sob) }, 0xFF8A3418, 2.4f)
        }
        olhos(cv, tempo, estado)

        // nariz
        stroke(cv, Path().apply { moveTo(101.5f, 100f); quadTo(100.5f, 109f, 97.5f, 113f) }, 0xFFD39275, 1.1f)
        stroke(cv, Path().apply { moveTo(96.5f, 114f); quadTo(100f, 116.6f, 103.5f, 114f) }, 0xFFC98166, 1.2f)
        boca(cv, tempo, estado)

        fill(cv, p(FRANJA), shader = gFranja)
        fill(cv, p(BRILHO_FRANJA), 0xFFF07A3D, alpha = 140)
        for (d in FIOS) stroke(cv, p(d), 0xFFF59A5A, 1.3f, .6f)
        cv.restore()

        // "pensando": três pontinhos
        if (estado == "pensando") for (k in 0..2) {
            val a = 0.35f + 0.65f * ((sin(tempo * 6f - k * 0.9f) + 1f) / 2f)
            circ(cv, 150f + k * 9f, 40f - k * 6f, 3f + k, 0xFFFFFFFF, a)
        }
        cv.restore()
    }

    private fun olhos(cv: Canvas, tempo: Float, estado: String) {
        val pisca = estado != "ouvindo" && estado != "feliz" && (tempo * 0.27f) % 1f > 0.965f
        val olhar = when (estado) { "pensando" -> floatArrayOf(1.5f, -1.6f); "ouvindo" -> floatArrayOf(0f, -0.4f); else -> floatArrayOf(sin(tempo * 0.4f) * 0.8f, 0f) }
        for (s in intArrayOf(-1, 1)) {
            val o = { x: Float -> if (s < 0) x else 200f - x }
            when {
                estado == "feliz" -> stroke(cv, Path().apply { moveTo(o(78f), 97.5f); quadTo(o(86f), 90f, o(94f), 97.5f) }, 0xFF3A1D12, 1.8f)
                pisca -> stroke(cv, Path().apply { moveTo(o(78f), 96f); quadTo(o(86f), 99.5f, o(94f), 96f) }, 0xFF3A1D12, 1.6f)
                else -> {
                    val olho = Path().apply { moveTo(o(76.5f), 96.5f); quadTo(o(86f), 84.5f, o(95.5f), 96f); quadTo(o(86f), 104f, o(76.5f), 96.5f); close() }
                    fill(cv, olho, 0xFFFBF6F2)
                    val ix = o(86f) + olhar[0]; val iy = 95.2f + olhar[1]
                    cv.save(); cv.clipPath(olho)
                    circ(cv, ix, iy, 5.2f, 0, shader = RadialGradient(ix - .5f, iy - 1f, 6.2f, ints(0xFF7CC08A, 0xFF2F6E45), null, Shader.TileMode.CLAMP))
                    tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.STROKE; tinta.strokeWidth = .7f; tinta.color = 0xFF1F4A30.toInt()
                    cv.drawCircle(ix, iy, 5.2f, tinta)
                    circ(cv, ix, iy, 2.4f, 0xFF120A06)
                    circ(cv, ix + 1.4f, iy - 1.4f, 1.3f, 0xFFFFFFFF)
                    cv.restore()
                    stroke(cv, Path().apply { moveTo(o(76f), 96.8f); quadTo(o(86f), 84f, o(96f), 95.8f) }, 0xFF2A140C, 1.7f)
                    stroke(cv, Path().apply { moveTo(o(76.4f), 96.4f); lineTo(o(73f), 93.8f) }, 0xFF2A140C, 1.3f)
                    stroke(cv, Path().apply { moveTo(o(78f), 88.4f); quadTo(o(86f), 83f, o(94f), 87.6f) }, 0xFFC98A6E, .8f, .7f)
                }
            }
        }
    }

    private fun boca(cv: Canvas, tempo: Float, estado: String) {
        if (estado == "falando") {
            // abertura irregular, como sílabas
            val abre = 1.5f + abs(sin(tempo * 13f)) * 3.5f + abs(sin(tempo * 7.3f)) * 2f
            fill(cv, Path().apply { moveTo(89f, 124.5f); quadTo(100f, 124f + abre * .4f, 111f, 124.5f); quadTo(100f, 126f + abre * 1.6f, 89f, 124.5f); close() }, 0xFF5A1A1F)
            fill(cv, Path().apply { moveTo(91f, 125f); quadTo(100f, 124.6f + abre * .3f, 109f, 125f); quadTo(100f, 126.2f + abre * .3f, 91f, 125f); close() }, 0xFFF4EEEA)
            fill(cv, Path().apply { moveTo(89f, 124.5f); quadTo(95f, 121.5f, 100f, 123.4f); quadTo(105f, 121.5f, 111f, 124.5f); quadTo(100f, 124.8f + abre * .3f, 89f, 124.5f); close() }, 0xFFB8434F)
            fill(cv, Path().apply { moveTo(89f, 124.5f); quadTo(100f, 126f + abre * 1.6f, 111f, 124.5f); quadTo(100f, 133f + abre, 89f, 124.5f); close() }, 0xFFCC5A64)
        } else if (estado == "feliz") {
            fill(cv, Path().apply { moveTo(87f, 123f); quadTo(100f, 131f, 113f, 123f); quadTo(100f, 128f, 87f, 123f); close() }, 0xFFF4EEEA)
            fill(cv, Path().apply { moveTo(86f, 122.5f); quadTo(93f, 120.5f, 100f, 122f); quadTo(107f, 120.5f, 114f, 122.5f); quadTo(100f, 124.5f, 86f, 122.5f); close() }, 0xFFB8434F)
            fill(cv, Path().apply { moveTo(86f, 122.5f); quadTo(100f, 135f, 114f, 122.5f); quadTo(100f, 129f, 86f, 122.5f); close() }, 0xFFCC5A64)
        } else {
            fill(cv, Path().apply { moveTo(89f, 124.5f); quadTo(95f, 121.5f, 100f, 123.4f); quadTo(105f, 121.5f, 111f, 124.5f); quadTo(100f, 126.2f, 89f, 124.5f); close() }, 0xFFB8434F)
            fill(cv, Path().apply { moveTo(89f, 124.5f); quadTo(100f, 126.2f, 111f, 124.5f); quadTo(100f, 133f, 89f, 124.5f); close() }, 0xFFCC5A64)
            stroke(cv, Path().apply { moveTo(95f, 128.6f); quadTo(100f, 130f, 105f, 128.6f) }, 0xFFF3A1A4, 1f, .7f)
        }
    }
}

/** A mesma Sol como View comum (para a bolha sobre outros apps). Só anima enquanto está na tela. */
class MascoteView(ctx: Context) : View(ctx) {
    var estado = ""
        set(v) { field = v; invalidate() }
    private var tempo = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1000f).apply {
        duration = 1_000_000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { tempo = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(cv: Canvas) = SolDesenho.desenhar(cv, width.toFloat(), height.toFloat(), tempo, estado)
}
