@file:OptIn(ExperimentalMaterial3Api::class)

package com.orbita.sol

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.foundation.clickable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val Indigo = Color(0xFF1F2150)
private val Sun = Color(0xFFFFC42E)
private val Coral = Color(0xFFFF5A36)
private val Ink = Color(0xFF191A33)
private val Mut = Color(0xFF5D5F78)
private val Panel = Color(0xFFF6F4FB)
private val Line = Color(0xFFE6E3EF)
private val Ok = Color(0xFF2F8A5B)

private fun priColor(p: String) = when (p) { "alta" -> Color(0xFFE0412B); "media" -> Color(0xFFC98200); else -> Color(0xFF4F6FA8) }
private fun priName(p: String) = when (p) { "alta" -> "Alta"; "media" -> "Média"; else -> "Baixa" }
private fun srcName(s: String) = when (s) { "outlook" -> "Outlook"; "teams" -> "Teams"; "whatsapp" -> "WhatsApp"; "sol" -> "Sol"; else -> s }
private fun rank(p: String) = when (p) { "alta" -> 0; "media" -> 1; else -> 2 }
private fun agora() = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())

class MainActivity : ComponentActivity(), SolVoice.Listener {

    private lateinit var voice: SolVoice
    private var hoje by mutableStateOf<Hoje?>(null)
    private var erro by mutableStateOf<String?>(null)
    private val chat = mutableStateListOf<Msg>()
    private var vstate by mutableStateOf("")
    private var partial by mutableStateOf("")
    private var tab by mutableIntStateOf(0)
    private var tempo by mutableStateOf<Tempo?>(null)

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    private val scan = registerForActivityResult(ScanContract()) { r -> r.contents?.let { pair(Uri.parse(it)) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        voice = SolVoice(this, lifecycleScope, this)
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.any { !granted(it) }) perms.launch(need.toTypedArray())
        if (!Prefs.configured(this)) tab = 3
        intent?.data?.let { pair(it) }
        if (Prefs.configured(this)) SolService.start(this)
        if (intent?.getIntExtra("aba", -1) == 2) tab = 2
        lifecycleScope.launch { tempo = Clima.buscar(this@MainActivity) }
        setContent {
            MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = Cor.Violeta, secondary = Cor.Laranja, background = Cor.Noite, surface = Cor.Fundo2,
                onSurface = Cor.Texto, onBackground = Cor.Texto)) { Tela() }
        }
    }

    override fun onResume() {
        super.onResume(); refresh(); loadChat()
        // Com o app aberto, o Android permite religar o microfone da frase de chamada
        if (Prefs.configured(this) && hoje?.ativa != false) { SolService.start(this); SolService.send(this, SolService.RECARREGAR) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { pair(it) }
        if (intent.getIntExtra("aba", -1) == 2) { tab = 2; loadChat() }
    }

    /** Pareamento: orbita://parear?s=https://servidor&t=token (QR Code do painel). */
    private fun pair(uri: Uri) {
        if (uri.scheme != "orbita" || uri.host != "parear") { toast("Este QR Code não é do painel da Sol"); return }
        val server = uri.getQueryParameter("s").orEmpty()
        val token = uri.getQueryParameter("t").orEmpty()
        if (!server.startsWith("http") || token.isBlank()) { toast("QR Code incompleto"); return }
        Prefs.save(this, server, token)
        toast("Conectado ao seu servidor!")
        tab = 0
        refresh(); loadChat()
        SolService.stop(this); SolService.start(this)
    }
    override fun onDestroy() { voice.release(); super.onDestroy() }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        if (!Prefs.configured(this)) return
        lifecycleScope.launch {
            try { hoje = Api(this@MainActivity).hoje().also { Prefs.setNome(this@MainActivity, it.nome) }; erro = null } catch (e: Exception) { erro = e.message }
        }
    }

    private fun loadChat() {
        if (!Prefs.configured(this)) return
        lifecycleScope.launch { runCatching { Api(this@MainActivity).conversa() }.onSuccess { chat.clear(); chat.addAll(it) } }
    }

    private fun acao(id: Long, a: String, para: String? = null) = lifecycleScope.launch {
        try { Api(this@MainActivity).acao(id, a, para) } catch (e: Exception) { toast(e.message) }
        refresh()
    }

    private fun setGestao(on: Boolean) = lifecycleScope.launch {
        try { Api(this@MainActivity).gestao(on) } catch (e: Exception) { toast(e.message) }
        if (on) SolService.start(this@MainActivity) else SolService.stop(this@MainActivity)
        refresh()
    }

    private fun temaTarefa(id: Long) = lifecycleScope.launch {
        try { Api(this@MainActivity).temaParaTarefa(id); toast("Virou tarefa") } catch (e: Exception) { toast(e.message) }
        refresh()
    }

    private fun toast(m: String?) = Toast.makeText(this, m ?: "Erro", Toast.LENGTH_SHORT).show()

    /** Botão do microfone: ouve, manda para a Sol e fala a resposta. */
    private fun talk() {
        if (vstate == "ouvindo") { voice.stopListening(); return }
        if (vstate.isNotEmpty()) { voice.stopSpeaking(); vstate = ""; return }
        if (!granted(Manifest.permission.RECORD_AUDIO)) { perms.launch(arrayOf(Manifest.permission.RECORD_AUDIO)); return }
        SolService.send(this, SolService.PAUSAR)
        partial = ""
        lifecycleScope.launch { delay(200); voice.listen() }
    }

    private fun sendText(t: String) {
        if (t.isBlank()) return
        chat.add(Msg("eu", t, agora()))
        voice.ask(t)
    }

    // Respostas da voz
    override fun onState(state: String) { vstate = state }
    override fun onPartial(text: String) { partial = text }
    override fun onHeard(text: String) { partial = ""; chat.add(Msg("eu", text, agora())) }
    override fun onReply(text: String, fontes: List<String>) {
        chat.add(Msg("sol", text + if (fontes.isNotEmpty()) "\n\nFontes: " + fontes.joinToString("  ·  ") else "", agora()))
        refresh()
    }
    override fun onError(msg: String) { chat.add(Msg("sol", msg, agora())) }
    override fun onDone() {
        partial = ""
        if (voice.continuar && Prefs.conversaContinua(this)) { // depois de responder, continua ouvindo (sem tocar de novo)
            vstate = "ouvindo"
            runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 45).startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 90) }
            lifecycleScope.launch { delay(260); voice.listen(continuacao = true) }
            return
        }
        vstate = ""; SolService.send(this, SolService.RETOMAR)
    }

    private fun openUrl(u: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }

    private fun openFullScreenSettings() {
        val i = if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
        else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        runCatching { startActivity(i) }
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
    }

    /* ======================= Telas ======================= */

    @Composable
    private fun Tela() {
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            var n = 0
            while (true) {
                delay(1000); now = System.currentTimeMillis(); n++
                if (n % 60 == 0) refresh()
                if (n % 1200 == 0) tempo = Clima.buscar(this@MainActivity)
            }
        }
        val extremo = hoje?.tarefas?.any { it.extremo } == true
        Box(Modifier.fillMaxSize()) {
            Aurora(alerta = extremo)
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
                when (tab) { 2 -> Conversa(); 3 -> MaterialTheme(colorScheme = lightColorScheme(primary = Indigo, secondary = Coral, background = Color.White, surface = Color.White)) {
                    Box(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 96.dp).clip(RoundedCornerShape(30.dp)).background(Panel)) { Ajustes() } }
                    else -> Dia(now) }
                Navegacao(Modifier.align(Alignment.BottomCenter))
            }
        }
    }

    /** Barra flutuante de vidro, com a Sol (microfone) no meio. */
    @Composable
    private fun Navegacao(modifier: Modifier) {
        val pulso = rememberInfiniteTransition(label = "orb")
        val k by pulso.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "k")
        Row(modifier.padding(bottom = 14.dp).vidro(40.dp).background(Color(0xB30A0F24)).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable fun item(i: Int, t: String) = Text(t, color = if (tab == i) Cor.Texto else Cor.Texto2, fontSize = 13.sp,
                fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (tab == i) Color(0x22FFFFFF) else Color.Transparent)
                    .clickable { tab = i; if (i == 2) loadChat() }.padding(horizontal = 14.dp, vertical = 10.dp))
            item(0, "Hoje")
            val ativo = vstate.isNotEmpty()
            Box(Modifier.size(54.dp).clip(CircleShape)
                .background(Brush.radialGradient(listOf(if (ativo) Cor.Laranja else Cor.Violeta, Cor.Ciano.copy(alpha = .4f + .3f * k))))
                .clickable { talk() }, contentAlignment = Alignment.Center) {
                Text(if (ativo) "■" else "🎙", fontSize = 20.sp, color = Color.White)
            }
            item(2, "Conversa")
            item(3, "Ajustes")
        }
    }

    @Composable
    private fun Header(now: Long) {
        val h = hoje
        val p = if (h?.ativa == false) "folga" else h?.periodo ?: "manha"
        val brush = when (p) {
            "manha" -> Brush.linearGradient(listOf(Color(0xFF3B1E54), Color(0xFFC8462A), Color(0xFFFFA45C)))
            "tarde" -> Brush.linearGradient(listOf(Color(0xFF14284F), Color(0xFF2F68C4), Color(0xFF7DB8F0)))
            "noite" -> Brush.linearGradient(listOf(Color(0xFF080A1E), Color(0xFF221D57), Color(0xFF5A3A8A)))
            else -> Brush.linearGradient(listOf(Color(0xFF2E2F42), Color(0xFF55566E), Color(0xFF8A8BA3)))
        }
        Column(Modifier.fillMaxWidth().background(brush, RoundedCornerShape(bottomStart = 30.dp, bottomEnd = 30.dp)).padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().background(Color(0x26FFFFFF), RoundedCornerShape(50)).padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val left = (((h?.proximaLeitura ?: 0L) - now).coerceAtLeast(0L)) / 1000
                Text(
                    if (h?.ativa != false) "Gestão ativa · próxima leitura em %02d:%02d".format(left / 60, left % 60) else "Modo folga · leitura pausada",
                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                )
                Switch(checked = h?.ativa ?: true, onCheckedChange = { setGestao(it) })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(h?.titulo ?: "Oi! Eu sou a Sol", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Text(h?.texto ?: erro ?: if (Prefs.configured(this@MainActivity)) "Conectando…" else "Vamos configurar? Abra Ajustes.", color = Color.White, fontSize = 15.sp)
                    if (erro != null && h != null) Text("Sem conexão agora: $erro", color = Color.White, fontSize = 12.sp)
                }
                val tudoFeito = h != null && h.tarefas.isNotEmpty() && h.tarefas.none { !it.feita && it.prazoMs in 1 until (now + 86_400_000) }
                SolMascote(if (vstate.isNotEmpty()) vstate else if (tudoFeito) "feliz" else "", Modifier.clickable { tab = 2; talk() }, 122.dp)
            }
            tempo?.let { t ->
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp).background(Color(0x2BFFFFFF), RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t.icone, fontSize = 30.sp)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text("${t.temp}° · ${t.descricao}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        Text("${t.lugar} · máx ${t.max}° mín ${t.min}°${if (t.chuva >= 20) " · chuva ${t.chuva}%" else ""}", color = Color.White, fontSize = 12.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Amanhã ${Clima.icone(t.amanhaCodigo)}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text("${t.amanhaMax}°/${t.amanhaMin}°${if (t.amanhaChuva >= 20) " · ${t.amanhaChuva}%" else ""}", color = Color.White, fontSize = 12.sp)
                    }
                }
            }
            Text(
                if (Prefs.wakeOn(this@MainActivity)) "Diga \"${Prefs.wakePhrase(this@MainActivity)}\" ou toque no microfone" else "Toque no microfone para falar comigo",
                color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp).background(Color(0x33FFFFFF), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }

    @Composable
    private fun Secao(t: String, extra: String = "") {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text(t, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Ink, modifier = Modifier.weight(1f))
            if (extra.isNotEmpty()) Text(extra, fontSize = 12.sp, color = Mut)
        }
    }

    @Composable
    private fun PriTag(p: String) {
        Text(priName(p), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.background(priColor(p), RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 1.dp))
    }

    @Composable
    private fun Vazio() {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(erro ?: "Carregando…", color = Mut)
        }
    }

    @Composable
    private fun Dia(now: Long) {
        val h = hoje ?: run { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(erro ?: if (Prefs.configured(this@MainActivity)) "Conectando…" else "Vamos configurar? Abra Ajustes.", color = Cor.Texto2) }; return }
        DiaTela(h, now, tempo, vstate, AcoesDia(
            concluir = { t -> acao(t.id, "concluir"); toast("Feito! Foi para o histórico.") },
            descartar = { t -> acao(t.id, "descartar"); toast("Tirei da lista. Fica só no histórico.") },
            reabrir = { t -> acao(t.id, "reabrir") },
            adiar = { t, para -> acao(t.id, "adiar", para); toast(if (para == "uma_hora") "Te lembro daqui a 1 hora" else "Adiado para amanhã.") },
            avaliar = { t, util -> avaliar(t, util) },
            falar = { talk() },
            gestao = { on -> setGestao(on) },
        ))
    }

    /** 👍/👎 numa tarefa: a Sol aprende o que é relevante para você. */
    private fun avaliar(t: Tarefa, util: Boolean) = lifecycleScope.launch {
        try {
            val r = org.json.JSONObject(Api(this@MainActivity).acao(t.id, if (util) "relevante" else "irrelevante"))
            val aprendeu = r.optString("aprendeu").takeIf { it.isNotBlank() && it != "null" }
            toast(aprendeu?.let { "Aprendi: $it" } ?: if (util) "Anotado! Vou dar mais atenção a coisas assim." else "Entendi, tirei da lista e vou dar menos atenção a isso.")
        } catch (e: Exception) { toast(e.message) }
        refresh()
    }

    private data class AlertItem(val titulo: String, val origem: String, val de: String, val importancia: String, val motivo: String)

    @Composable
    private fun Alertas() {
        val h = hoje ?: run { Vazio(); return }
        var filtro by remember { mutableStateOf("todas") }
        val all = h.tarefas.filter { !it.feita }.map { AlertItem(it.titulo, it.origem, it.de, it.importancia, "${it.motivo} · ${it.prazo}") } +
            h.avisos.map { AlertItem(it.titulo, it.origem, it.de, it.importancia, it.motivo) }
        val shown = all.filter { filtro == "todas" || it.importancia == filtro }.sortedBy { rank(it.importancia) }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("todas" to "Todas", "alta" to "Alta", "media" to "Média", "baixa" to "Baixa").forEach { (k, n) ->
                        val c = if (k == "todas") all.size else all.count { it.importancia == k }
                        FilterChip(selected = filtro == k, onClick = { filtro = k }, label = { Text("$n $c", fontWeight = FontWeight.Bold) })
                    }
                }
            }
            if (shown.isEmpty()) item { Text("Nada nesta importância. Tudo sob controle!", color = Mut) }
            items(shown) { a ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(Panel, RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp))) {
                    Box(Modifier.width(5.dp).fillMaxHeight().background(priColor(a.importancia)))
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PriTag(a.importancia)
                            Text("  ${srcName(a.origem)}${if (a.de.isNotBlank()) " · " + a.de else ""}", fontSize = 12.sp, color = Mut, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(a.titulo, fontWeight = FontWeight.Bold, color = Ink, modifier = Modifier.padding(top = 3.dp))
                        Text(a.motivo, fontSize = 13.sp, color = Mut)
                    }
                }
            }
        }
    }

    @Composable
    private fun Conversa() {
        var txt by remember { mutableStateOf("") }
        val list = rememberLazyListState()
        LaunchedEffect(chat.size) { if (chat.isNotEmpty()) list.animateScrollToItem(chat.size - 1) }
        Column(Modifier.fillMaxSize()) {
            if (vstate.isNotEmpty() || chat.isEmpty()) Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                SolMascote(vstate, Modifier.clickable { talk() }, 160.dp)
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (chat.isEmpty()) item {
                    Text("Toque no microfone e peça o que quiser: como está meu dia, responde o grupo da base, manda um e-mail para a Marina, marca reunião amanhã às 9.", color = Cor.Texto2)
                }
                items(chat) { m ->
                    val eu = m.quem == "eu"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (eu) Arrangement.End else Arrangement.Start) {
                        Column((if (eu) Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)).background(Brush.linearGradient(listOf(Cor.Violeta, Color(0xFF4B3BD1))))
                                else Modifier.widthIn(max = 300.dp).vidro(22.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(m.texto, color = Cor.Texto, fontSize = 15.sp)
                            Text((if (eu) "Você" else "Sol") + " · " + m.hora, fontSize = 11.sp, color = Cor.Texto2)
                        }
                    }
                }
            }
            if (vstate.isNotEmpty()) {
                Text(
                    when (vstate) { "ouvindo" -> "Tô ouvindo… $partial"; "pensando" -> "Pensando…"; else -> "Falando… (toque no botão para parar)" },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).vidro(50.dp).padding(12.dp), color = Cor.Texto, fontWeight = FontWeight.Bold,
                )
            }
            Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 92.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = txt, onValueChange = { txt = it }, modifier = Modifier.weight(1f),
                    placeholder = { Text("Fale ou digite para a Sol") }, maxLines = 3, shape = RoundedCornerShape(22.dp))
                if (txt.isBlank()) {
                    FloatingActionButton(onClick = { talk() }, containerColor = if (vstate.isNotEmpty()) Coral else Sun, contentColor = Indigo, shape = CircleShape) {
                        Text(if (vstate.isNotEmpty()) "■" else "🎙", fontSize = 20.sp)
                    }
                } else {
                    FloatingActionButton(onClick = { val t = txt.trim(); txt = ""; sendText(t) }, containerColor = Indigo, contentColor = Color.White, shape = CircleShape) {
                        Text("➤", fontSize = 18.sp)
                    }
                }
            }
        }
    }

    @Composable
    private fun Ajustes() {
        val ctx = this@MainActivity
        var server by remember { mutableStateOf(Prefs.server(ctx)) }
        var token by remember { mutableStateOf(Prefs.token(ctx)) }
        var frase by remember { mutableStateOf(Prefs.wakePhrase(ctx)) }
        var wake by remember { mutableStateOf(Prefs.wakeOn(ctx)) }
        var manual by remember { mutableStateOf(false) }
        var msg by remember { mutableStateOf("") }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Secao("Conectar ao seu servidor") }
            item {
                Text(if (Prefs.configured(ctx)) "Conectado a ${Prefs.server(ctx)}" else "Abra o painel no computador › Conexões e escaneie o QR Code.",
                    fontSize = 14.sp, color = if (Prefs.configured(ctx)) Ok else Ink)
            }
            item {
                Button(onClick = {
                    scan.launch(ScanOptions().setPrompt("Aponte para o QR Code do painel").setBeepEnabled(false).setOrientationLocked(false))
                }, colors = ButtonDefaults.buttonColors(containerColor = Indigo)) { Text("Escanear QR do painel") }
            }
            item { TextButton(onClick = { manual = !manual }) { Text(if (manual) "Fechar configuração manual" else "Configurar sem QR Code", color = Indigo) } }
            if (manual) {
                item { OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("Endereço do servidor (https://…)") }, singleLine = true) }
                item {
                    OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("Token do celular") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                item {
                    OutlinedButton(onClick = {
                        Prefs.save(ctx, server, token)
                        msg = "Testando conexão…"
                        lifecycleScope.launch {
                            msg = try { hoje = Api(ctx).hoje(); erro = null; loadChat(); SolService.stop(ctx); SolService.start(ctx); "Conectado ao servidor ✓" }
                            catch (e: Exception) { "Não conectou: ${e.message}" }
                        }
                    }) { Text("Salvar e testar") }
                }
                if (msg.isNotEmpty()) item { Text(msg, fontSize = 14.sp, color = Ink) }
            }

            item { Secao("Chamar a Sol pela voz") }
            item {
                OutlinedTextField(frase, { frase = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Frase de chamada (ex.: Me escuta, Sol)") })
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ficar ouvindo a frase, mesmo com a tela apagada", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = wake, onCheckedChange = {
                        wake = it
                        Prefs.setWakeOn(ctx, it)
                        if (it && !granted(Manifest.permission.RECORD_AUDIO)) perms.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        SolService.send(ctx, SolService.RECARREGAR)
                    })
                }
            }
            item {
                var cont by remember { mutableStateOf(Prefs.conversaContinua(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Conversa contínua: depois de responder, continuo ouvindo (diga \"obrigado\" para encerrar)", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = cont, onCheckedChange = { cont = it; Prefs.setConversaContinua(ctx, it) })
                }
            }
            item {
                var fone by remember { mutableStateOf(Prefs.usarFone(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Usar o fone ou o som do carro (Bluetooth) para ouvir e falar", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = fone, onCheckedChange = { fone = it; Prefs.setUsarFone(ctx, it) })
                }
            }
            item {
                Text("No carro: deixe o celular no suporte com a tela apagada mesmo. Diga \"${Prefs.wakePhrase(ctx)}\", espere o bip e fale. Eu respondo pelo som do carro e baixo a música enquanto falo. Funciona com o celular bloqueado.",
                    fontSize = 13.sp, color = Mut)
            }
            item {
                OutlinedButton(onClick = {
                    Prefs.setPhrase(ctx, frase)
                    SolService.send(ctx, SolService.RECARREGAR)
                    toast("Frase salva: ${Prefs.wakePhrase(ctx)}")
                }) { Text("Salvar frase") }
            }
            item {
                Text(if (VoskModel.ready(ctx)) "A frase é reconhecida dentro do celular; nenhum áudio sai daqui até você chamar."
                    else "Na primeira vez, baixo a voz de chamada (uns 30 MB). Prefira estar no Wi-Fi.",
                    fontSize = 13.sp, color = Mut)
            }

            item { Secao("Só atender a sua voz") }
            item {
                var cad by remember { mutableStateOf(VozDono.cadastrada(ctx)) }
                var ativa by remember { mutableStateOf(VozDono.ativa(ctx)) }
                var rigor by remember { mutableStateOf(VozDono.rigor(ctx)) }
                var prog by remember { mutableStateOf("") }
                var gravando by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (cad) "Sua voz está cadastrada. A Sol só acorda quando é você que diz \"${Prefs.wakePhrase(ctx)}\"."
                        else "Cadastre sua voz para a Sol não acordar com outras pessoas, rádio ou vídeos. É só tocar no botão e ler um texto curto em voz alta (uns 15 segundos).",
                        fontSize = 14.sp, color = if (cad) Ok else Ink)
                    if (gravando) Box(Modifier.fillMaxWidth().background(Color(0xFFFFF4D6), RoundedCornerShape(12.dp)).padding(14.dp)) {
                        Text("“${VozDono.textoParaLer(ctx)}”", fontSize = 18.sp, color = Ink, fontWeight = FontWeight.Medium)
                    }
                    if (prog.isNotEmpty()) Text(prog, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Indigo)
                    Button(enabled = !gravando, onClick = {
                        if (!granted(Manifest.permission.RECORD_AUDIO)) { perms.launch(arrayOf(Manifest.permission.RECORD_AUDIO)); return@Button }
                        gravando = true
                        SolService.stop(ctx) // solta o microfone de vez durante o cadastro
                        lifecycleScope.launch {
                            delay(1200)
                            val ok = runCatching { VozDono.cadastrar(ctx) { m -> runOnUiThread { prog = m } } }.getOrElse { prog = "Não deu: ${it.message}"; false }
                            if (ok) { prog = "Pronto! Agora eu reconheço a sua voz."; cad = true; ativa = true }
                            else if (!prog.startsWith("Não deu")) prog = "Não ouvi o suficiente. Toque de novo e leia o texto inteiro em voz alta, perto do celular."
                            gravando = false
                            SolService.start(ctx)
                        }
                    }, colors = ButtonDefaults.buttonColors(containerColor = Indigo)) { Text(if (gravando) "Ouvindo… leia o texto acima" else if (cad) "Cadastrar de novo" else "Cadastrar minha voz") }
                    if (cad) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Só atender a minha voz", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                            Switch(checked = ativa, onCheckedChange = { ativa = it; VozDono.setAtiva(ctx, it); SolService.send(ctx, SolService.RECARREGAR) })
                        }
                        Text("Rigor (se ela às vezes não te atender, use Flexível; se acordar com outras vozes, use Rígido):", fontSize = 13.sp, color = Mut)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Flexível", "Normal", "Rígido").forEachIndexed { i, n ->
                                FilterChip(selected = rigor == i, onClick = { rigor = i; VozDono.setRigor(ctx, i) }, label = { Text(n) })
                            }
                        }
                    }
                }
            }

            item { Secao("Recados falados e voz da Sol") }
            item {
                var rec by remember { mutableStateOf(Prefs.falarRecados(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Com fone ou no carro, eu te conto os recados falando (e você responde na hora)", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = rec, onCheckedChange = { rec = it; Prefs.setFalarRecados(ctx, it) })
                }
            }
            item {
                var wa by remember { mutableStateOf(Prefs.falarWhats(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ler na hora as mensagens individuais do WhatsApp (grupos não)", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = wa, onCheckedChange = { wa = it; Prefs.setFalarWhats(ctx, it) })
                }
            }
            item {
                Text("Sem fone ou carro, os recados continuam chegando só com o som curto e o alerta na tela. Com fone, alta e média importância são faladas; o tom muda: firme para o urgente, leve para o resto, calmo quando você estiver cansado.",
                    fontSize = 13.sp, color = Mut)
            }
            item {
                var voz by remember { mutableStateOf(Prefs.voz(ctx)) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Voz da Sol (toque para ouvir):", fontWeight = FontWeight.Bold, color = Ink)
                    Prefs.VOZES.chunked(2).forEach { par ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            par.forEach { (nome, jeito) ->
                                FilterChip(selected = voz == nome, onClick = { voz = nome; Prefs.setVoz(ctx, nome); voice.amostra(nome) },
                                    label = { Text("$nome · $jeito", fontSize = 13.sp) })
                            }
                        }
                    }
                }
            }

            item { Secao("Controle do celular pela voz") }
            item {
                var tick by remember { mutableIntStateOf(0) }
                LaunchedEffect(Unit) { while (true) { delay(2000); tick++ } }
                key(tick) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Peça: \"liga para o Alex\", \"me leva pra base no Waze\", \"abre o Teams\", \"alarme às 6\", \"timer de 10 minutos\", \"toca uma música animada\", \"como vai estar o tempo amanhã?\".", fontSize = 13.sp, color = Mut)
                        val ligOk = granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.READ_CONTACTS)
                        OutlinedButton(onClick = { perms.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS)) }) {
                            Text(if (ligOk) "Ligações e contatos ✓" else "Permitir ligações e contatos")
                        }
                        OutlinedButton(onClick = { perms.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)); lifecycleScope.launch { delay(2500); tempo = Clima.buscar(ctx, forcar = true) } }) {
                            Text(if (Clima.permitido(ctx)) "Localização para o clima ✓" else "Permitir localização aproximada (clima)")
                        }
                        OutlinedButton(onClick = {
                            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                        }) { Text(if (Bolha.permitida(ctx)) "Aparecer sobre outros apps ✓" else "Permitir \"Aparecer sobre outros apps\"") }
                        Text("A última permissão faz a Sol aparecer como uma bolinha flutuante enquanto conversa com você, e é o que o Android exige para ela abrir o Waze ou outros apps sem você tocar na tela. Toque na bolinha para abrir a conversa; arraste para mudar de lugar.",
                            fontSize = 13.sp, color = Mut)
                    }
                }
            }

            item { Secao("Outlook, Teams e agenda (sem precisar da TI)") }
            item {
                var ms by remember { mutableStateOf(Prefs.lerMicrosoft(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ler os emails do Outlook e as conversas do Teams pelas notificações", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = ms, onCheckedChange = { ms = it; Prefs.setLerMicrosoft(ctx, it) })
                }
            }
            item {
                var agendaOk by remember { mutableStateOf(Agenda.permitido(ctx)) }
                OutlinedButton(onClick = {
                    if (!granted(Manifest.permission.READ_CALENDAR) || !granted(Manifest.permission.WRITE_CALENDAR)) perms.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    lifecycleScope.launch { delay(1500); agendaOk = Agenda.permitido(ctx); if (agendaOk) { Agenda.enviar(ctx, forcar = true); toast("Agenda enviada para a Sol") } }
                }) { Text(if (agendaOk) "Agenda conectada ✓ (atualizar agora)" else "Permitir ler e marcar na agenda do celular") }
            }
            item {
                var imgOk by remember { mutableStateOf(Imagens.permitidoGaleria(ctx)) }
                var img by remember { mutableStateOf(Prefs.lerImagens(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ler fotos, prints e gráficos do WhatsApp (foco na Base Parelheiros)", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    Switch(checked = img, onCheckedChange = { img = it; Prefs.setLerImagens(ctx, it) })
                }
                if (!imgOk) OutlinedButton(onClick = {
                    perms.launch(arrayOf(if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE))
                    lifecycleScope.launch { delay(1500); imgOk = Imagens.permitidoGaleria(ctx) }
                }) { Text("Permitir ver as fotos (escolha \"Permitir tudo\")") }
            }
            item {
                Text("Como funciona: instale os apps Outlook e Teams no celular com a conta da empresa e deixe as notificações deles ligadas. Eu leio o que aparece nas notificações (remetente, assunto e o começo da mensagem). Para a agenda, no app Outlook vá em Configurações › sua conta › Sincronizar calendários, e permita acima. Se a empresa esconder o conteúdo das notificações, eu só vejo \"Nova mensagem\" e aviso você.",
                    fontSize = 13.sp, color = Mut)
            }

            item { Secao("Ler WhatsApp") }
            item {
                val ativo = WhatsAppListener.ativo(ctx)
                Text(if (ativo) "Ligado: leio as mensagens que chegam nas notificações do WhatsApp." else "Desligado. Toque abaixo e ative \"Sol\" na lista de acesso às notificações.",
                    fontSize = 14.sp, color = if (ativo) Ok else Ink)
            }
            item {
                OutlinedButton(onClick = {
                    runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                }) { Text("Permitir leitura das notificações") }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Silenciar grupos pela Sol: leio as mensagens dos grupos e tiro a notificação da tela", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink)
                    var ocultar by remember { mutableStateOf(Prefs.ocultarGrupos(ctx)) }
                    Switch(checked = ocultar, onCheckedChange = { ocultar = it; Prefs.setOcultarGrupos(ctx, it) })
                }
            }
            item {
                Text("Grupo silenciado no WhatsApp não gera notificação, e aí eu não tenho o que ler. Para eu ler um grupo sem ele te incomodar: 1) no WhatsApp, abra o grupo › Notificações › desative \"Silenciar\" e escolha \"Todas as mensagens\" (não \"Destaques\"); 2) em WhatsApp › Configurações › Notificações › Grupos, coloque Tom = Nenhum e Vibrar = Desativado; 3) ligue a chave acima.",
                    fontSize = 13.sp, color = Mut)
            }
            item {
                Text("Se o Android disser que é uma \"configuração restrita\": abra Configurações › Apps › Sol, toque nos três pontinhos (⋮) › Permitir configurações restritas, e volte aqui. Não conecto aparelho ao WhatsApp, então não há risco de bloqueio. Mensagens que você lê antes da notificação aparecer, ou conversas silenciadas, não chegam até mim.",
                    fontSize = 13.sp, color = Mut)
            }

            item { Secao("Jeito da Sol") }
            item {
                var rapida by remember { mutableStateOf(Prefs.vozRapida(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Resposta rápida", fontWeight = FontWeight.Bold, color = Ink)
                        Text("Fala com a voz do celular, na hora. Desligado: voz natural (Leda), mas demora alguns segundos.", fontSize = 12.sp, color = Mut)
                    }
                    Switch(checked = rapida, onCheckedChange = { rapida = it; Prefs.setVozRapida(ctx, it) })
                }
            }
            item {
                var reun by remember { mutableStateOf(Prefs.avisoReuniao(ctx)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Avisar reunião 10 minutos antes", fontWeight = FontWeight.Bold, color = Ink)
                        Text("Ela fala, mesmo com o celular bloqueado (no silencioso, vira só um aviso). Para pegar as reuniões do Outlook: Outlook › Configurações › sua conta › Sincronizar calendários.", fontSize = 12.sp, color = Mut)
                    }
                    Switch(checked = reun, onCheckedChange = { reun = it; Prefs.setAvisoReuniao(ctx, it) })
                }
            }

            item {
                var ativa by remember { mutableStateOf(Acessibilidade.ativa(ctx)) }
                var auto by remember { mutableStateOf(Prefs.envioAutomatico(ctx)) }
                LaunchedEffect(Unit) { while (true) { delay(2000); ativa = Acessibilidade.ativa(ctx) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Enviar por mim (e-mail e WhatsApp)", fontWeight = FontWeight.Bold, color = Ink)
                        Text(if (ativa) "Ligado ✓ Depois do seu \"pode mandar\", ela toca em Enviar sozinha." else "Falta liberar a acessibilidade da Sol (passo a passo abaixo).", fontSize = 12.sp, color = if (ativa) Ok else Mut)
                    }
                    Switch(checked = auto, onCheckedChange = { auto = it; Prefs.setEnvioAutomatico(ctx, it); ativa = Acessibilidade.ativa(ctx) })
                }
                if (!Acessibilidade.ativa(ctx) && auto) {
                    OutlinedButton(onClick = { runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }) { Text("Abrir Acessibilidade") }
                    Text("1. Toque em Abrir Acessibilidade › Apps instalados › Sol: enviar por você › ligar.\n2. Se aparecer \"configuração restrita\": Configurações › Apps › Sol › ⋮ › Permitir configurações restritas, e repita o passo 1.",
                        fontSize = 12.sp, color = Mut)
                }
            }

            item { Secao("Alertas") }
            item { OutlinedButton(onClick = { openFullScreenSettings() }) { Text("Permitir alerta em tela cheia") } }
            item { OutlinedButton(onClick = { askBattery() }) { Text("Não economizar bateria com a Sol") } }
            item {
                OutlinedButton(onClick = {
                    Notifier.show(ctx, mapOf("nivel" to "extremo", "titulo" to "Teste de alerta vermelho", "texto" to "É assim que a Sol chama sua atenção para um tema extremo."))
                }) { Text("Testar alerta vermelho") }
            }
            item {
                Text("Tela vermelha só para tema extremo (segurança, falta de energia grande, cobrança da diretoria para hoje). Assunto importante ela te fala; o resto fica quieto aqui no app, sem encher de notificação.",
                    fontSize = 13.sp, color = Mut)
            }

            item { Secao("App") }
            item { Text("Versão ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, color = Mut) }
            if (BuildConfig.REPO.isNotBlank()) item {
                OutlinedButton(onClick = { openUrl("https://github.com/${BuildConfig.REPO}/releases/latest/download/Sol.apk") }) { Text("Baixar a versão mais nova") }
            }
        }
    }
}
