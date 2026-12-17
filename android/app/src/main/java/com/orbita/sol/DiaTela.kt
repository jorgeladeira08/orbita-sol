package com.orbita.sol

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/* ======================= Visual "Órbita": escuro, fluido, com luz ======================= */
object Cor {
    val Noite = Color(0xFF070B1A)
    val Fundo2 = Color(0xFF0D1533)
    val Violeta = Color(0xFF7B5CFF)
    val Ciano = Color(0xFF36D6FF)
    val Laranja = Color(0xFFFF8A3D)
    val Vermelho = Color(0xFFFF3B4E)
    val Verde = Color(0xFF33E1A1)
    val Ambar = Color(0xFFFFC447)
    val Texto = Color(0xFFEEF1FF)
    val Texto2 = Color(0xFF9AA3C7)
    val Vidro = Color(0x14FFFFFF)
}

fun corPri(p: String) = when (p) { "alta" -> Cor.Vermelho; "media" -> Cor.Ambar; else -> Cor.Ciano }
private fun nomeFonte(s: String) = when (s) { "outlook" -> "Outlook"; "teams" -> "Teams"; "whatsapp" -> "WhatsApp"; "sol" -> "Você"; else -> s }

/** Vidro: translúcido, borda de luz, cantos bem arredondados (nada de caixas quadradas). */
fun Modifier.vidro(raio: Dp = 26.dp, brilho: Color = Color.White): Modifier {
    val s: Shape = RoundedCornerShape(raio)
    return this.clip(s).background(Brush.linearGradient(listOf(Color(0x1AFFFFFF), Color(0x08FFFFFF))))
        .border(1.dp, Brush.linearGradient(listOf(brilho.copy(alpha = .35f), brilho.copy(alpha = .05f))), s)
}

/** Fundo vivo: manchas de luz que se movem devagar (aurora). */
@Composable
fun Aurora(modifier: Modifier = Modifier, alerta: Boolean = false) {
    val t = rememberInfiniteTransition(label = "aurora")
    val f by t.animateFloat(0f, 1f, infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Reverse), label = "f")
    Canvas(modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(listOf(Cor.Noite, Cor.Fundo2, Cor.Noite)))
        fun mancha(c: Color, x: Float, y: Float, r: Float) =
            drawCircle(Brush.radialGradient(listOf(c.copy(alpha = .38f), Color.Transparent), Offset(x, y), r), r, Offset(x, y))
        val w = size.width; val h = size.height
        mancha(Cor.Violeta, w * (.15f + .25f * f), h * .12f, w * .8f)
        mancha(Cor.Laranja, w * (.95f - .2f * f), h * (.05f + .08f * f), w * .55f)
        mancha(Cor.Ciano, w * (.8f - .3f * f), h * (.62f + .1f * f), w * .7f)
        if (alerta) mancha(Cor.Vermelho, w * .5f, h * (.25f + .05f * f), w * .7f)
    }
}

/** Ações da tela "Hoje" (implementadas na MainActivity). */
class AcoesDia(
    val concluir: (Tarefa) -> Unit, val descartar: (Tarefa) -> Unit, val reabrir: (Tarefa) -> Unit,
    val adiar: (Tarefa, String) -> Unit, val avaliar: (Tarefa, Boolean) -> Unit,
    val falar: () -> Unit, val gestao: (Boolean) -> Unit,
)

@Composable
fun DiaTela(h: Hoje, now: Long, tempo: Tempo?, vstate: String, a: AcoesDia) {
    val extremos = h.tarefas.filter { it.extremo }
    val outras = h.tarefas.filter { !it.extremo }
    var verHist by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Topo(h, now, tempo, vstate, a) }
        if (extremos.isNotEmpty()) items(extremos, key = { "x" + it.id }) { AlertaVermelho(it, a) }
        item { Rotulo("Agenda", if (h.agenda.isEmpty()) "" else "${h.agenda.count { it.ms >= now - 30 * 60_000 }} hoje") }
        item { Agenda(h.agenda, now) }
        item { Rotulo("Atividades", if (outras.isEmpty()) "" else "${outras.size} abertas · deslize → feito  ← não fazer") }
        if (outras.isEmpty()) item {
            Text("Nada pendente por aqui. Respira, eu fico de olho.", color = Cor.Texto2, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
        }
        items(outras, key = { it.id }) { Atividade(it, now, a) }
        if (h.historico.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).clickable { verHist = !verHist }.padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Histórico", color = Cor.Texto2, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text("${h.historico.size} nos últimos 7 dias  ${if (verHist) "▴" else "▾"}", color = Cor.Texto2, fontSize = 12.sp)
                }
            }
            if (verHist) items(h.historico, key = { "h" + it.id }) { Historico(it, a) }
        }
    }
}

@Composable
private fun Rotulo(t: String, extra: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(t.uppercase(), color = Cor.Texto, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
        if (extra.isNotEmpty()) Text(extra, color = Cor.Texto2, fontSize = 11.sp)
    }
}

@Composable
private fun Topo(h: Hoje, now: Long, tempo: Tempo?, vstate: String, a: AcoesDia) {
    val hora = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val saud = when (hora) { in 5..11 -> "Bom dia"; in 12..17 -> "Boa tarde"; else -> "Boa noite" }
    val data = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date(now)).replaceFirstChar { it.uppercase() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(data, color = Cor.Texto2, fontSize = 13.sp)
            Text(if (h.nome.isNotBlank()) "$saud,\n${h.nome}" else saud, color = Cor.Texto, fontSize = 32.sp, fontWeight = FontWeight.Light, lineHeight = 36.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tempo?.let { t -> Pilula("${t.icone} ${t.temp}°  ${t.descricao}") }
                Pilula(if (h.ativa) "● Ativa" else "◌ Folga", if (h.ativa) Cor.Verde else Cor.Texto2) { a.gestao(!h.ativa) }
            }
        }
        val feliz = h.tarefas.isEmpty() && h.historico.any { it.status == "feita" }
        SolMascote(vstate.ifEmpty { if (feliz) "feliz" else "" }, Modifier.clickable { a.falar() }, 132.dp)
    }
    if (h.texto.isNotBlank()) Text(h.texto, color = Cor.Texto2, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp, start = 2.dp))
}

@Composable
private fun Pilula(t: String, cor: Color = Cor.Texto, onClick: (() -> Unit)? = null) {
    Text(t, color = cor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.vidro(50.dp).let { if (onClick != null) it.clickable { onClick() } else it }.padding(horizontal = 12.dp, vertical = 6.dp))
}

/** Tema extremo: cartão vermelho pulsando, com as ações à mão. */
@Composable
private fun AlertaVermelho(t: Tarefa, a: AcoesDia) {
    val p = rememberInfiniteTransition(label = "pulso")
    val k by p.animateFloat(.35f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "k")
    val s = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth().clip(s)
            .background(Brush.linearGradient(listOf(Cor.Vermelho.copy(alpha = .35f), Color(0x33FF8A3D))))
            .border(2.dp, Cor.Vermelho.copy(alpha = k), s).padding(16.dp),
    ) {
        Text("⚠ URGENTE AGORA", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
        Text(t.titulo, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
        Text(listOf(nomeFonte(t.origem), t.de, t.prazo).filter { it.isNotBlank() }.joinToString(" · "), color = Color(0xFFFFD6DA), fontSize = 12.sp)
        if (t.motivo.isNotBlank()) Text(t.motivo, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Botao("Resolvido", Color.White, Cor.Vermelho) { a.concluir(t) }
            Botao("Falar com a Sol", Color(0x33FFFFFF), Color.White) { a.falar() }
            Botao("Não fazer", Color(0x22FFFFFF), Color.White) { a.descartar(t) }
        }
    }
}

@Composable
private fun Botao(t: String, fundo: Color, cor: Color, onClick: () -> Unit) {
    Text(t, color = cor, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(fundo).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 8.dp))
}

/** Linha do tempo do dia, com o "agora" marcado. */
@Composable
private fun Agenda(evs: List<Evento>, now: Long) {
    val vis = evs.filter { it.ms >= now - 30 * 60_000 }
    Column(Modifier.fillMaxWidth().vidro().padding(horizontal = 16.dp, vertical = 12.dp)) {
        if (vis.isEmpty()) {
            Text("Agenda livre pelo resto do dia.", color = Cor.Texto2, fontSize = 14.sp)
            return@Column
        }
        vis.take(8).forEachIndexed { i, e ->
            val emCurso = e.ms <= now
            val proxima = !emCurso && (i == 0 || vis[i - 1].ms <= now)
            val cor = when (e.tipo) { "prazo" -> Cor.Laranja; "foco" -> Cor.Verde; else -> Cor.Ciano }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).alpha(if (emCurso) .55f else 1f), verticalAlignment = Alignment.CenterVertically) {
                Text(e.inicio, color = if (proxima) Cor.Texto else Cor.Texto2, fontSize = 14.sp, fontWeight = if (proxima) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.width(52.dp))
                Box(Modifier.size(if (proxima) 12.dp else 8.dp).background(cor, CircleShape))
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(e.titulo, color = Cor.Texto, fontSize = 15.sp, fontWeight = if (proxima) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val falta = ((e.ms - now) / 60_000).toInt()
                    Text(when {
                        emCurso -> "agora · ${e.detalhe}"
                        proxima && falta < 90 -> "em $falta min · ${e.detalhe}"
                        else -> e.detalhe
                    }, color = if (proxima && falta < 15) Cor.Laranja else Cor.Texto2, fontSize = 12.sp)
                }
            }
        }
        if (vis.size > 8) Text("+${vis.size - 8} mais tarde", color = Cor.Texto2, fontSize = 12.sp, modifier = Modifier.padding(start = 52.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Atividade(t: Tarefa, now: Long, a: AcoesDia) {
    var aberto by remember { mutableStateOf(false) }
    val estado = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> { a.concluir(t); true }
            SwipeToDismissBoxValue.EndToStart -> { a.descartar(t); true }
            else -> false
        }
    })
    SwipeToDismissBox(estado, backgroundContent = {
        val dir = estado.dismissDirection
        val cor by animateColorAsState(when (dir) { SwipeToDismissBoxValue.StartToEnd -> Cor.Verde; SwipeToDismissBoxValue.EndToStart -> Cor.Texto2; else -> Color.Transparent }, label = "c")
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)).background(cor.copy(alpha = .35f)).padding(horizontal = 22.dp),
            contentAlignment = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd) {
            Text(if (dir == SwipeToDismissBoxValue.StartToEnd) "✓ Feito" else "Não fazer ✕", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }) {
        val atrasada = t.prazoMs in 1 until now
        Column(Modifier.fillMaxWidth().vidro(24.dp, corPri(t.importancia)).clickable { aberto = !aberto }.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(Brush.radialGradient(listOf(corPri(t.importancia), corPri(t.importancia).copy(alpha = .2f))), CircleShape))
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(t.titulo, color = Cor.Texto, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = if (aberto) 4 else 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(nomeFonte(t.origem), t.de.takeIf { it != "Você" } ?: "", t.prazo).filter { it.isNotBlank() }.joinToString(" · "),
                        color = if (atrasada) Cor.Vermelho else Cor.Texto2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            AnimatedVisibility(aberto, enter = expandVertically(), exit = shrinkVertically()) {
                Column(Modifier.padding(top = 8.dp, start = 22.dp)) {
                    if (t.motivo.isNotBlank()) Text(t.motivo, color = Cor.Texto2, fontSize = 13.sp)
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Botao("Feito", Cor.Verde.copy(alpha = .25f), Cor.Verde) { a.concluir(t) }
                        Botao("Não fazer", Color(0x1FFFFFFF), Cor.Texto) { a.descartar(t) }
                        Botao("Amanhã", Color(0x1FFFFFFF), Cor.Texto) { a.adiar(t, "amanha") }
                    }
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Botao("1 hora", Color(0x14FFFFFF), Cor.Texto2) { a.adiar(t, "uma_hora") }
                        Botao("👍 Relevante", Color(0x14FFFFFF), Cor.Texto2) { a.avaliar(t, true) }
                        Botao("👎 Irrelevante", Color(0x14FFFFFF), Cor.Texto2) { a.avaliar(t, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Historico(t: Tarefa, a: AcoesDia) {
    val feita = t.status == "feita"
    val hora = if (t.quandoMs > 0) SimpleDateFormat("dd/MM HH:mm", Locale("pt", "BR")).format(Date(t.quandoMs)) else ""
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).alpha(.8f), verticalAlignment = Alignment.CenterVertically) {
        Text(if (feita) "✓" else "✕", color = if (feita) Cor.Verde else Cor.Texto2, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
        Column(Modifier.weight(1f)) {
            Text(t.titulo, color = Cor.Texto2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${if (feita) "Feita" else "Não fazer"} · $hora", color = Cor.Texto2.copy(alpha = .7f), fontSize = 11.sp)
        }
        Text("Desfazer", color = Cor.Ciano, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { a.reabrir(t) }.padding(8.dp))
    }
}
