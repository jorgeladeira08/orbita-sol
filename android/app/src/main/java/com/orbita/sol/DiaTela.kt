package com.orbita.sol

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar

private val Tinta = Color(0xFF191A33)
private val Cinza = Color(0xFF5D5F78)
private val Anil = Color(0xFF1F2150)
private val Coral2 = Color(0xFFFF5A36)
private val Verde = Color(0xFF2F8A5B)
private val Fundo = Color(0xFFF6F4FB)
private val Linha = Color(0xFFE6E3EF)
private fun corPri(p: String) = when (p) { "alta" -> Color(0xFFE0412B); "media" -> Color(0xFFC98200); else -> Color(0xFF4F6FA8) }
private fun nomePri(p: String) = when (p) { "alta" -> "Alta"; "media" -> "Média"; else -> "Baixa" }
private fun nomeFonte(s: String) = when (s) { "outlook" -> "Outlook"; "teams" -> "Teams"; "whatsapp" -> "WhatsApp"; "sol" -> "Sol"; else -> s }
private fun iconeFonte(s: String) = when (s) { "outlook" -> "✉️"; "teams" -> "💬"; "whatsapp" -> "🟢"; "sol" -> "☀️"; else -> "•" }
private fun ordem(p: String) = when (p) { "alta" -> 0; "media" -> 1; else -> 2 }

/** Ações da tela "Meu dia" (implementadas na MainActivity). */
class AcoesDia(
    val concluir: (Tarefa) -> Unit, val reabrir: (Tarefa) -> Unit, val adiar: (Tarefa, String) -> Unit,
    val avaliar: (Tarefa, Boolean) -> Unit, val temaParaTarefa: (Long) -> Unit, val falar: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaTela(h: Hoje, now: Long, a: AcoesDia) {
    val fimDoDia = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59) }.timeInMillis
    val abertas = h.tarefas.filter { !it.feita }.sortedWith(compareBy({ ordem(it.importancia) }, { if (it.prazoMs > 0) it.prazoMs else Long.MAX_VALUE }))
    val feitas = h.tarefas.filter { it.feita }
    val doDia = feitas.size + abertas.count { it.prazoMs in 1..fimDoDia }
    var verFeitas by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "progresso") { Progresso(feitas.size, doDia, abertas.size) }

        abertas.firstOrNull()?.let { f -> item(key = "foco-${f.id}") { Foco(f, fimDoDia, a) } }

        item(key = "fontes") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("outlook", "teams", "whatsapp").forEach { k ->
                    Column(Modifier.weight(1f).background(Fundo, RoundedCornerShape(14.dp)).padding(10.dp)) {
                        Text("${iconeFonte(k)} ${nomeFonte(k)}", fontSize = 12.sp, color = Cinza, fontWeight = FontWeight.Bold)
                        Text("${h.contagem[k] ?: 0}", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Tinta)
                        Text("lidas hoje", fontSize = 11.sp, color = Cinza)
                    }
                }
            }
        }

        if (h.agenda.isNotEmpty()) {
            item(key = "agenda-t") { Titulo("Agenda de hoje", "${h.agenda.count { it.ms >= now }} pela frente") }
            item(key = "agenda") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(h.agenda) { e -> EventoCard(e, now) }
                }
            }
        }

        if (abertas.size > 1) item(key = "tarefas-t") { Titulo("Próximas", "arraste → feito · ← adiar") }
        items(abertas.drop(1), key = { "t${it.id}" }) { t -> TarefaArrastavel(t, fimDoDia, a) }
        if (abertas.isEmpty()) item(key = "vazio") {
            Column(Modifier.fillMaxWidth().background(Fundo, RoundedCornerShape(18.dp)).padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                SolMascote("feliz", tamanho = 90.dp)
                Text("Nada pendente por agora!", fontWeight = FontWeight.ExtraBold, color = Tinta, fontSize = 17.sp)
                Text("Eu continuo de olho e te aviso quando chegar algo.", color = Cinza, fontSize = 13.sp)
            }
        }

        if (feitas.isNotEmpty()) item(key = "feitas") {
            Column(Modifier.fillMaxWidth().animateContentSize()) {
                Text(if (verFeitas) "▾ Concluídas hoje (${feitas.size})" else "▸ Concluídas hoje (${feitas.size})",
                    Modifier.clickable { verFeitas = !verFeitas }.padding(vertical = 6.dp), color = Verde, fontWeight = FontWeight.ExtraBold)
                if (verFeitas) feitas.forEach { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("✓ ", color = Verde, fontWeight = FontWeight.ExtraBold)
                        Text(t.titulo, Modifier.weight(1f), color = Cinza, textDecoration = TextDecoration.LineThrough, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("desfazer", Modifier.clickable { a.reabrir(t) }.padding(4.dp), color = Anil, fontSize = 12.sp)
                    }
                }
            }
        }

        if (h.temas.isNotEmpty()) {
            item(key = "temas-t") { Titulo("Assuntos de hoje", "toque para virar tarefa") }
            item(key = "temas") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(h.temas) { t ->
                        Column(Modifier.width(210.dp).border(1.dp, Linha, RoundedCornerShape(14.dp))
                            .clickable(enabled = t.podeCriar) { a.temaParaTarefa(t.id) }.padding(12.dp)) {
                            Text(t.tema, fontWeight = FontWeight.Bold, color = Tinta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(t.fontes, fontSize = 11.sp, color = Cinza, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (t.podeCriar) "+ Criar tarefa" else t.status, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold,
                                color = if (t.podeCriar) Coral2 else Verde, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }

        item(key = "aprendizado") { Aprendizado(h, a) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun Titulo(t: String, extra: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(t, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Tinta, modifier = Modifier.weight(1f))
        if (extra.isNotEmpty()) Text(extra, fontSize = 12.sp, color = Cinza)
    }
}

@Composable
private fun Progresso(feitas: Int, total: Int, abertas: Int) {
    val frac = if (total == 0) 0f else feitas.toFloat() / total
    val anim by animateFloatAsState(frac, tween(900), label = "progresso")
    Row(Modifier.fillMaxWidth().background(Fundo, RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { 1f }, modifier = Modifier.size(58.dp), color = Linha, strokeWidth = 7.dp)
            CircularProgressIndicator(progress = { anim }, modifier = Modifier.size(58.dp), color = Verde, strokeWidth = 7.dp)
            Text("${(anim * 100).toInt()}%", fontWeight = FontWeight.ExtraBold, color = Tinta, fontSize = 14.sp)
        }
        Column(Modifier.padding(start = 14.dp)) {
            Text(if (total == 0) "Dia livre de prazos" else "$feitas de $total entregas de hoje", fontWeight = FontWeight.ExtraBold, color = Tinta, fontSize = 16.sp)
            Text(when {
                total == 0 && abertas == 0 -> "Tudo em dia. Aproveita pra respirar."
                frac >= 1f -> "Fechou tudo que vencia hoje. Que dia! 🎉"
                frac >= 0.6f -> "Reta final, falta pouco."
                feitas > 0 -> "Bom ritmo. Uma de cada vez."
                else -> "Bora começar pelo foco aí embaixo."
            }, color = Cinza, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Foco(t: Tarefa, fimDoDia: Long, a: AcoesDia) {
    val cores = when (t.importancia) {
        "alta" -> listOf(Color(0xFFFF5A36), Color(0xFFFF8A3D))
        "media" -> listOf(Color(0xFFE79A1A), Color(0xFFF5C04A))
        else -> listOf(Color(0xFF3F5FA8), Color(0xFF6F8FD6))
    }
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(cores), RoundedCornerShape(20.dp)).padding(16.dp).animateContentSize()) {
        Text("FOCO AGORA", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.alpha(0.9f))
        Text(t.titulo, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 4.dp))
        Text("${iconeFonte(t.origem)} ${nomeFonte(t.origem)}${if (t.de.isNotBlank()) " · ${t.de}" else ""} · ${t.prazo}", color = Color.White, fontSize = 13.sp)
        if (t.motivo.isNotBlank()) Text(t.motivo, color = Color.White, fontSize = 13.sp, modifier = Modifier.alpha(0.9f).padding(top = 4.dp))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Botao("✓ Feito", Color.White, cores[0]) { a.concluir(t) }
            Botao("⏰ 1 hora", Color(0x33FFFFFF), Color.White) { a.adiar(t, "uma_hora") }
            Botao(if (t.prazoMs in 1..fimDoDia) "Amanhã" else "Segunda", Color(0x33FFFFFF), Color.White) { a.adiar(t, if (t.prazoMs in 1..fimDoDia) "amanha" else "segunda") }
        }
        Avaliacao(t, Color.White, a)
    }
}

@Composable
private fun Botao(txt: String, fundo: Color, cor: Color, onClick: () -> Unit) {
    Text(txt, Modifier.background(fundo, RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        color = cor, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
}

/** 👍/👎: ensina a Sol o que é relevante para você. */
@Composable
private fun Avaliacao(t: Tarefa, cor: Color, a: AcoesDia) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Isso é importante pra você?", color = cor, fontSize = 12.sp, modifier = Modifier.alpha(0.8f).weight(1f))
        Text(if (t.avaliacao == 1) "👍 Relevante ✓" else "👍 Relevante", Modifier.clickable { a.avaliar(t, true) }.padding(6.dp), color = cor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text("👎 Não é comigo", Modifier.clickable { a.avaliar(t, false) }.padding(6.dp), color = cor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TarefaArrastavel(t: Tarefa, fimDoDia: Long, a: AcoesDia) {
    val st = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> a.concluir(t)
            SwipeToDismissBoxValue.EndToStart -> a.adiar(t, if (t.prazoMs in 1..fimDoDia) "amanha" else "segunda")
            else -> {}
        }
        false // volta para o lugar; a lista se atualiza sozinha
    })
    SwipeToDismissBox(st, backgroundContent = {
        val dir = st.dismissDirection
        Row(Modifier.fillMaxSize().background(if (dir == SwipeToDismissBoxValue.EndToStart) Color(0xFF4F6FA8) else Verde, RoundedCornerShape(16.dp)).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (dir == SwipeToDismissBoxValue.EndToStart) Arrangement.End else Arrangement.Start) {
            Text(if (dir == SwipeToDismissBoxValue.EndToStart) "⏰ Adiar" else "✓ Feito", color = Color.White, fontWeight = FontWeight.ExtraBold)
        }
    }) {
        Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).border(1.dp, Linha, RoundedCornerShape(16.dp)).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(corPri(t.importancia), CircleShape))
                Text(t.titulo, Modifier.weight(1f).padding(start = 8.dp), fontWeight = FontWeight.Bold, color = Tinta, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(nomePri(t.importancia), color = corPri(t.importancia), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
            }
            Text("${iconeFonte(t.origem)} ${nomeFonte(t.origem)}${if (t.de.isNotBlank()) " · ${t.de}" else ""}", fontSize = 12.sp, color = Cinza,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            Text(t.prazo + if (t.adiada) " · adiada por você" else "", fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = if (t.prazo.startsWith("Atrasada")) corPri("alta") else Tinta, modifier = Modifier.padding(top = 2.dp))
            Avaliacao(t, Cinza, a)
        }
    }
}

@Composable
private fun EventoCard(e: Evento, now: Long) {
    val fim = e.ms + 60 * 60_000L
    val agora = now in e.ms..fim && e.tipo != "prazo"
    val passou = now > fim
    val min = ((e.ms - now) / 60_000).toInt()
    Column(Modifier.width(170.dp).background(if (agora) Anil else if (e.tipo == "prazo") Color(0xFFFFF1EC) else Fundo, RoundedCornerShape(16.dp))
        .padding(12.dp).alpha(if (passou) 0.5f else 1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.inicio, fontWeight = FontWeight.ExtraBold, color = if (agora) Color.White else if (e.tipo == "prazo") Coral2 else Tinta, fontSize = 18.sp)
            Spacer(Modifier.width(6.dp))
            Text(when { agora -> "AGORA"; passou -> ""; min in 0..90 -> "em $min min"; else -> "" }, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
                color = if (agora) Color(0xFFFFC42E) else Coral2)
        }
        Text(e.titulo, fontWeight = FontWeight.Bold, color = if (agora) Color.White else Tinta, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        Text(e.detalhe, fontSize = 11.sp, color = if (agora) Color(0xFFC9CBEE) else Cinza, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Aprendizado(h: Hoje, a: AcoesDia) {
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF1F2150), Color(0xFF3A3577))), RoundedCornerShape(20.dp)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SolMascote("pensando", tamanho = 46.dp)
            Column(Modifier.padding(start = 8.dp)) {
                Text("O que eu aprendi com você", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                Text("cada 👍/👎, tarefa feita ou adiada me ensina", color = Color(0xFFC9CBEE), fontSize = 12.sp)
            }
        }
        if (h.rotina.isNotBlank()) Text(h.rotina, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        h.aprendizado.forEach { Text("• $it", color = Color(0xFFE6E4FF), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (h.rotina.isBlank() && h.aprendizado.isEmpty()) Text("Ainda estou te conhecendo. Toda noite eu reviso o dia e aprendo sua rotina.", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        Text("🎙 Me ensine algo: \"lembra que…\"", Modifier.padding(top = 12.dp).background(Color(0x33FFFFFF), RoundedCornerShape(50)).clickable { a.falar() }
            .padding(horizontal = 12.dp, vertical = 7.dp), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}
