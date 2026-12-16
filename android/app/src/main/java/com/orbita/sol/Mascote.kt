package com.orbita.sol

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Paint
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A Sol: a foto dela recortada (sem fundo nem moldura), viva na tela.
 * Estados: "" (respira e balança de leve), "ouvindo" (ondas de luz atrás dela),
 * "pensando" (o anel da Órbita gira rápido), "falando" (acompanha a fala com o corpo e o brilho),
 * "feliz" (brilhinhos). O mesmo desenho serve para o app (Compose) e para a bolha (View).
 */
@Composable
fun SolMascote(estado: String, modifier: Modifier = Modifier, tamanho: Dp = 96.dp) {
    val ctx = LocalContext.current
    val t = rememberInfiniteTransition(label = "sol")
    val tempo by t.animateFloat(0f, 1000f, infiniteRepeatable(tween(1_000_000, easing = LinearEasing)), label = "tempo")
    androidx.compose.foundation.Canvas(modifier.width(tamanho).height(tamanho * 1.1f)) {
        drawIntoCanvas { SolDesenho.desenhar(ctx, it.nativeCanvas, size.width, size.height, tempo, estado) }
    }
}

object SolDesenho {
    private var foto: Bitmap? = null
    private fun foto(c: Context) = foto ?: BitmapFactory.decodeResource(c.resources, R.drawable.sol_foto).also { foto = it }
    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cores = intArrayOf(0xFFFF8A3D.toInt(), 0xFFFF4FA3.toInt(), 0xFF7B5CFF.toInt(), 0xFF3DB6FF.toInt(), 0xFFFF8A3D.toInt())

    private fun anel(cv: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, de: Float, ate: Float, giro: Float, forca: Float) {
        val oval = RectF(cx - rx, cy - ry, cx + rx, cy + ry)
        tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.STROKE; tinta.strokeCap = Paint.Cap.ROUND
        tinta.shader = SweepGradient(cx, cy, cores, null).also { g -> android.graphics.Matrix().apply { setRotate(giro, cx, cy); g.setLocalMatrix(this) } }
        tinta.strokeWidth = ry * 0.32f; tinta.alpha = (60 * forca).toInt().coerceIn(0, 255); cv.drawArc(oval, de, ate, false, tinta)
        tinta.strokeWidth = ry * 0.09f; tinta.alpha = (235 * forca).toInt().coerceIn(0, 255); cv.drawArc(oval, de, ate, false, tinta)
    }

    fun desenhar(c: Context, cv: Canvas, w: Float, h: Float, tempo: Float, estado: String) {
        val bmp = foto(c)
        val cx = w / 2f
        // anel da Órbita em volta dela (parte de trás)
        val ry = h * 0.075f; val rx = w * 0.49f; val ay = h * 0.80f
        val giro = tempo * when (estado) { "pensando" -> 260f; "falando" -> 90f; "ouvindo" -> 120f; else -> 25f }
        val forca = when (estado) { "" -> 0.55f; "feliz" -> 0.8f; else -> 0.75f + 0.25f * sin(tempo * 6f) }
        cv.save(); cv.rotate(-8f, cx, ay)
        anel(cv, cx, ay, rx, ry, 180f, 180f, giro, forca)
        cv.restore()

        // ondas de luz quando está ouvindo
        if (estado == "ouvindo") for (k in 0..2) {
            val f = (tempo * 0.7f + k / 3f) % 1f
            tinta.reset(); tinta.isAntiAlias = true; tinta.style = Paint.Style.STROKE; tinta.strokeWidth = w * 0.012f
            tinta.color = 0xFFFF9A4A.toInt(); tinta.alpha = ((1 - f) * 150).toInt()
            cv.drawCircle(cx, h * 0.36f, w * (0.30f + f * 0.22f), tinta)
        }
        // brilho suave atrás
        tinta.reset(); tinta.isAntiAlias = true
        tinta.shader = RadialGradient(cx, h * 0.38f, w * 0.48f, intArrayOf(0x55FF9A4A, 0x00FF9A4A), null, Shader.TileMode.CLAMP)
        cv.drawCircle(cx, h * 0.38f, w * 0.48f, tinta)

        // ela: respira, balança e acompanha a fala
        val altura = h * 0.95f; val largura = altura * bmp.width / bmp.height
        val fala = if (estado == "falando") abs(sin(tempo * 9f)) * 0.012f + abs(sin(tempo * 4.3f)) * 0.008f else 0f
        val escala = 1f + sin(tempo * 1.7f) * 0.008f + fala
        val incl = sin(tempo * 0.8f) * (if (estado == "falando") 1.8f else 0.9f) + if (estado == "pensando") 2.5f else 0f
        cv.save()
        cv.rotate(incl, cx, h)
        cv.scale(escala, escala, cx, h)
        cv.translate(0f, -fala * h * 0.6f)
        tinta.reset(); tinta.isAntiAlias = true; tinta.isFilterBitmap = true
        cv.drawBitmap(bmp, null, RectF(cx - largura / 2, h - altura, cx + largura / 2, h), tinta)
        cv.restore()

        // anel (parte da frente) + planetinha correndo nele
        cv.save(); cv.rotate(-8f, cx, ay)
        anel(cv, cx, ay, rx, ry, 0f, 180f, giro, forca)
        val ang = Math.toRadians(((tempo * (if (estado == "pensando") 220f else 60f)) % 360f).toDouble())
        val px = cx + rx * cos(ang).toFloat(); val py = ay + ry * sin(ang).toFloat()
        if (sin(ang) > -0.2) {
            tinta.reset(); tinta.isAntiAlias = true; tinta.color = 0xFFFFF1C7.toInt()
            cv.drawCircle(px, py, w * 0.018f, tinta)
            tinta.color = 0x66FFC06A; cv.drawCircle(px, py, w * 0.04f, tinta)
        }
        cv.restore()

        // brilhinhos quando está feliz / pontinhos quando pensa
        if (estado == "feliz") for (k in 0..4) {
            val f = (tempo * 0.5f + k / 5f) % 1f
            tinta.reset(); tinta.isAntiAlias = true; tinta.color = 0xFFFFE08A.toInt(); tinta.alpha = (sin(f * PI).toFloat() * 255).toInt()
            cv.drawCircle(w * (0.12f + k * 0.19f), h * (0.30f - f * 0.22f + (k % 2) * 0.1f), w * 0.016f, tinta)
        }
        if (estado == "pensando") for (k in 0..2) {
            tinta.reset(); tinta.isAntiAlias = true; tinta.color = 0xFFFFFFFF.toInt()
            tinta.alpha = (90 + 165 * ((sin(tempo * 6f - k * 0.9f) + 1f) / 2f)).toInt()
            cv.drawCircle(w * (0.80f + k * 0.06f), h * (0.16f - k * 0.04f), w * (0.016f + k * 0.006f), tinta)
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
    override fun onDraw(cv: Canvas) = SolDesenho.desenhar(context, cv, width.toFloat(), height.toFloat(), tempo, estado)
}
