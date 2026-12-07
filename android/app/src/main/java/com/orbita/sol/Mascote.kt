package com.orbita.sol

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A mascote da Sol: um solzinho com rosto, raios e o anel da Órbita com um planetinha.
 * Estados: "" (parada: respira e pisca), "ouvindo" (olhos atentos + ondas), "pensando" (raios girando),
 * "falando" (boca mexendo), "feliz" (olhinhos sorrindo).
 */
@Composable
fun SolMascote(estado: String, modifier: Modifier = Modifier, tamanho: Dp = 96.dp) {
    val t = rememberInfiniteTransition(label = "sol")
    val tempo by t.animateFloat(0f, 1000f, infiniteRepeatable(tween(1_000_000, easing = LinearEasing)), label = "tempo")
    val respira by t.animateFloat(0.97f, 1.03f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "respira")
    Canvas(modifier.size(tamanho)) { desenharSol(this, tempo, respira, estado) }
}

private fun desenharSol(d: DrawScope, tempo: Float, respira: Float, estado: String) = with(d) {
    val w = size.minDimension
    val c = Offset(size.width / 2, size.height / 2)
    val r = w * 0.27f * respira
    val giro = tempo * when (estado) { "pensando" -> 140f; "ouvindo" -> 30f; else -> 12f }

    // ondas quando está ouvindo
    if (estado == "ouvindo") for (k in 0..2) {
        val f = ((tempo * 0.9f + k / 3f) % 1f)
        drawCircle(Color(0xFFFFC93A).copy(alpha = (1 - f) * 0.45f), radius = r * (1.25f + f * 0.75f), center = c, style = Stroke(w * 0.018f))
    }
    // brilho
    drawCircle(Brush.radialGradient(listOf(Color(0x66FFB347), Color(0x00FF7A3D)), center = c, radius = w * 0.5f), radius = w * 0.5f, center = c)
    // raios
    rotate(giro, c) {
        for (i in 0 until 12) {
            val a = (i * 30.0 + 15) * PI / 180
            val r1 = r * 1.22f; val r2 = r * (if (i % 2 == 0) 1.55f else 1.42f)
            drawLine(Color(0xFFFFB627), Offset(c.x + r1 * cos(a).toFloat(), c.y + r1 * sin(a).toFloat()),
                Offset(c.x + r2 * cos(a).toFloat(), c.y + r2 * sin(a).toFloat()), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
        }
    }
    // órbita (atrás)
    val orbW = r * 3.3f; val orbH = r * 1.05f
    rotate(-18f, c) {
        drawArc(Color(0x88FFFFFF), 180f, 180f, false, Offset(c.x - orbW / 2, c.y - orbH / 2), Size(orbW, orbH), style = Stroke(w * 0.022f, cap = StrokeCap.Round))
    }
    // corpo
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF6C2), Color(0xFFFFC93A), Color(0xFFFF6A2B)), center = Offset(c.x - r * 0.35f, c.y - r * 0.4f), radius = r * 1.45f), radius = r, center = c)
    // bochechas
    drawCircle(Color(0x55FF5A7A), radius = r * 0.16f, center = Offset(c.x - r * 0.52f, c.y + r * 0.22f))
    drawCircle(Color(0x55FF5A7A), radius = r * 0.16f, center = Offset(c.x + r * 0.52f, c.y + r * 0.22f))
    // olhos (piscam de vez em quando)
    val ciclo = tempo * 0.28f % 1f
    val piscando = ciclo > 0.965f && estado != "ouvindo"
    val olhoY = c.y - r * 0.12f
    for (lado in listOf(-1f, 1f)) {
        val ox = c.x + lado * r * 0.34f
        when {
            estado == "feliz" -> drawArc(Color(0xFF3A2A1A), 200f, 140f, false, Offset(ox - r * 0.15f, olhoY - r * 0.08f), Size(r * 0.3f, r * 0.24f), style = Stroke(w * 0.022f, cap = StrokeCap.Round))
            piscando -> drawLine(Color(0xFF3A2A1A), Offset(ox - r * 0.12f, olhoY), Offset(ox + r * 0.12f, olhoY), strokeWidth = w * 0.022f, cap = StrokeCap.Round)
            else -> {
                val tam = if (estado == "ouvindo") 0.17f else 0.14f
                drawOval(Color.White, Offset(ox - r * tam, olhoY - r * tam * 1.2f), Size(r * tam * 2, r * tam * 2.4f))
                val olhar = if (estado == "pensando") Offset(r * 0.05f, -r * 0.08f) else Offset(0f, r * 0.02f)
                drawCircle(Color(0xFF2B1B10), radius = r * tam * 0.62f, center = Offset(ox, olhoY) + olhar)
                drawCircle(Color.White, radius = r * tam * 0.2f, center = Offset(ox + r * 0.03f, olhoY - r * 0.05f) + olhar)
            }
        }
    }
    // boca
    val by = c.y + r * 0.35f
    if (estado == "falando") {
        val abre = 0.08f + abs(sin(tempo * 18f)) * 0.16f
        drawOval(Color(0xFF7A2A16), Offset(c.x - r * 0.2f, by - r * abre / 2), Size(r * 0.4f, r * abre + r * 0.04f))
    } else {
        val largura = if (estado == "feliz") 0.5f else 0.38f
        drawArc(Color(0xFF7A2A16), 20f, 140f, false, Offset(c.x - r * largura / 2, by - r * 0.2f), Size(r * largura, r * 0.3f), style = Stroke(w * 0.025f, cap = StrokeCap.Round))
    }
    // órbita (frente) + planetinha girando
    rotate(-18f, c) {
        drawArc(Color(0xEEFFFFFF), 0f, 180f, false, Offset(c.x - orbW / 2, c.y - orbH / 2), Size(orbW, orbH), style = Stroke(w * 0.026f, cap = StrokeCap.Round))
        val ang = (tempo * 0.6f % 1f) * 2 * PI
        val px = c.x + orbW / 2 * cos(ang).toFloat(); val py = c.y + orbH / 2 * sin(ang).toFloat()
        if (sin(ang) > 0 || abs(px - c.x) > r) drawCircle(Color(0xFF38C6F4), radius = w * 0.04f, center = Offset(px, py))
    }
}

/** A mesma mascote como View comum (para a bolinha flutuante sobre outros apps). */
class MascoteView(ctx: Context) : View(ctx) {
    var estado = ""
        set(v) { field = v; invalidate() }
    private var tempo = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1000f).apply {
        duration = 1_000_000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { tempo = it.animatedValue as Float; invalidate() }
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(cv: Canvas) {
        val w = minOf(width, height).toFloat(); val cx = width / 2f; val cy = height / 2f
        val r = w * 0.3f * (1f + 0.03f * sin(tempo * 4f))
        if (estado == "ouvindo") for (k in 0..1) {
            val f = ((tempo * 0.9f + k / 2f) % 1f)
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.03f
            p.color = android.graphics.Color.argb(((1 - f) * 120).toInt(), 255, 201, 58)
            cv.drawCircle(cx, cy, r * (1.2f + f * 0.4f), p)
        }
        p.reset(); p.isAntiAlias = true; p.strokeWidth = w * 0.05f; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFFFFB627.toInt()
        val giro = tempo * (if (estado == "pensando") 2.4f else 0.25f)
        for (i in 0 until 10) {
            val a = i * 36 * PI / 180 + giro
            cv.drawLine(cx + r * 1.2f * cos(a).toFloat(), cy + r * 1.2f * sin(a).toFloat(), cx + r * 1.5f * cos(a).toFloat(), cy + r * 1.5f * sin(a).toFloat(), p)
        }
        p.reset(); p.isAntiAlias = true
        p.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.4f, r * 1.45f, intArrayOf(0xFFFFF6C2.toInt(), 0xFFFFC93A.toInt(), 0xFFFF6A2B.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r, p)
        p.reset(); p.isAntiAlias = true; p.color = 0xFF2B1B10.toInt()
        val pisca = (tempo * 0.28f % 1f) > 0.965f
        for (lado in listOf(-1f, 1f)) {
            val ox = cx + lado * r * 0.34f; val oy = cy - r * 0.12f
            if (pisca) { p.strokeWidth = w * 0.03f; cv.drawLine(ox - r * 0.1f, oy, ox + r * 0.1f, oy, p) } else cv.drawCircle(ox, oy, r * 0.1f, p)
        }
        p.reset(); p.isAntiAlias = true; p.color = 0xFF7A2A16.toInt()
        if (estado == "falando") {
            val abre = 0.08f + abs(sin(tempo * 18f)) * 0.16f
            cv.drawOval(RectF(cx - r * 0.2f, cy + r * 0.35f - r * abre / 2, cx + r * 0.2f, cy + r * 0.35f + r * abre / 2 + r * 0.04f), p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.035f; p.strokeCap = Paint.Cap.ROUND
            cv.drawArc(RectF(cx - r * 0.19f, cy + r * 0.15f, cx + r * 0.19f, cy + r * 0.45f), 20f, 140f, false, p)
        }
    }
}
