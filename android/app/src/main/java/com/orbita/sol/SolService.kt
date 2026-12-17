package com.orbita.sol

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Modelo de voz em português (Vosk), baixado uma única vez para reconhecer a frase de chamada no celular. */
object VoskModel {
    private const val URL = "https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip"
    @Volatile private var model: Model? = null

    private fun root(c: Context) = File(c.filesDir, "vosk-pt")
    private fun modelDir(c: Context): File? = Baixar.acharPasta(root(c)) { d ->
        File(d, "conf").isDirectory || File(d, "am").isDirectory || File(d, "final.mdl").exists()
    }

    fun ready(c: Context) = modelDir(c) != null

    suspend fun load(c: Context, onStatus: (String) -> Unit): Model? = withContext(Dispatchers.IO) {
        model?.let { return@withContext it }
        Baixar.zip(c, URL, root(c), 20_000_000L, "Baixando o reconhecimento de voz (uns 30 MB, só desta vez)…", onStatus) { modelDir(c) != null }
        val dir = modelDir(c) ?: throw IllegalStateException("modelo incompleto")
        Model(dir.absolutePath).also { model = it }
    }
}

/**
 * Serviço que mantém a Sol por perto enquanto a gestão está ativa:
 * 1) fica conectado ao seu servidor e mostra os avisos na hora (alta = tela cheia com som);
 * 2) escuta a frase de chamada (ex.: "Me escuta, Sol") no próprio celular e abre a conversa por voz.
 */
class SolService : Service(), SolVoice.Listener {

    companion object {
        @Volatile var running = false
        const val PAUSAR = "pausar"
        const val RETOMAR = "retomar"
        const val RECARREGAR = "recarregar"
        const val ANUNCIAR = "anunciar"
        /** Fala um recado pelo fone/carro (se estiver conectado e a opção ligada). */
        fun anunciar(c: Context, texto: String, tom: String = "normal") {
            if (running) runCatching { c.startService(Intent(c, SolService::class.java).setAction(ANUNCIAR).putExtra("texto", texto).putExtra("tom", tom)) }
        }
        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, SolService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, SolService::class.java)) }
        fun send(c: Context, action: String) { if (running) runCatching { c.startService(Intent(c, SolService::class.java).setAction(action)) } }
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var voice: SolVoice
    private var poll: Job? = null
    private var relogio: Job? = null

    /** A cada 30 s olha a agenda: reunião em 10 minutos é falada na hora, mesmo com a tela bloqueada. */
    private suspend fun vigiarAgenda() {
        while (scope.isActive) {
            if (!paused) {
                val avisos = withContext(Dispatchers.IO) { Reunioes.proximas(this@SolService) }
                for (a in avisos) {
                    Reunioes.marcar(this, a.chave)
                    fila.addFirst(Recado(a.frase, "normal", true))
                }
                if (avisos.isNotEmpty()) proximoRecado()
            }
            delay(30_000)
        }
    }
    private var speech: SpeechService? = null
    private var recognizer: Recognizer? = null
    private var micAllowed = false
    private var busy = false
    private var paused = false
    private var status = "Conectada ao seu servidor"
    private data class Recado(val texto: String, val tom: String, val prioridade: Boolean)
    private val fila = ArrayDeque<Recado>() // recados esperando para serem falados
    private var verificar = false
    @Volatile private var silencioAte = 0L // depois que ela fala, não aceita chamado por alguns segundos

    /** Fala o próximo recado da fila, se a Sol estiver livre e o fone/carro conectado. */
    private val faladosRecentes = LinkedHashMap<String, Long>()
    private var ultimaFala = 0L
    private fun proximoRecado() {
        if (busy || paused || fila.isEmpty()) return
        if (!Prefs.falarRecados(this) || !Audio.podeFalar(this)) { // silencioso, em ligação ou fala desligada: vira aviso discreto
            fila.forEach { Notifier.show(this, mapOf("nivel" to "media", "titulo" to "Sol", "texto" to it.texto)) }
            fila.clear(); return
        }
        val agora = System.currentTimeMillis()
        val prox = fila.first()
        if (!prox.prioridade && agora - ultimaFala < 45_000) { main.postDelayed({ proximoRecado() }, 45_000 - (agora - ultimaFala)); return } // respiro entre falas
        val (texto, tom) = fila.removeFirst().let { it.texto to it.tom }
        val chave = texto.lowercase().take(80)
        faladosRecentes.entries.removeAll { agora - it.value > 20 * 60_000 }
        if (faladosRecentes.containsKey(chave)) { proximoRecado(); return } // não repete a mesma coisa
        faladosRecentes[chave] = agora; ultimaFala = agora
        busy = true
        stopWake()
        val bt = Audio.iniciar(this)
        Bolha.mostrar(this, "falando")
        update("Sol: $texto")
        main.postDelayed({ voice.falar(texto, tom) }, if (bt) 700L else 150L)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        voice = SolVoice(this, scope, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSAR -> { paused = true; stopWake(); Bolha.esconderJa(); return START_STICKY }
            RETOMAR -> { paused = false; startWake(); return START_STICKY }
            RECARREGAR -> { stopWake(); if (!micAllowed) goForeground(); startWake(); return START_STICKY }
            ANUNCIAR -> { intent.getStringExtra("texto")?.let { fila.addLast(Recado(it, intent.getStringExtra("tom") ?: "normal", false)) }; proximoRecado(); return START_STICKY }
        }
        if (!goForeground()) { stopSelf(); return START_NOT_STICKY }
        running = true
        if (poll?.isActive != true) poll = scope.launch { pollNotices() }
        if (relogio?.isActive != true) relogio = scope.launch { vigiarAgenda() }
        startWake()
        return START_STICKY
    }

    /* ---------- notificação fixa ---------- */
    private var fixo = ""
    private fun notification() = NotificationCompat.Builder(this, SolApp.CH_ESCUTA)
        .setSmallIcon(R.drawable.ic_sol)
        .setContentTitle("Sol")
        .setContentText(fixo.ifBlank { "Pronta. Diga \"${Prefs.wakePhrase(this)}\"." })
        .setOngoing(true)
        .setSilent(true).setOnlyAlertOnce(true).setLocalOnly(true).setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_MIN).setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    /** Guarda o estado (aparece no app). A notificação fixa só muda em pausas/erros, para o carro não ficar anunciando. */
    private fun update(text: String) {
        status = text
        val novo = when {
            paused -> "Modo folga: não estou ouvindo."
            text.startsWith("Baixando") || text.startsWith("Não ") || text.contains("permit", true) -> text
            else -> ""
        }
        if (novo != fixo) { fixo = novo; runCatching { getSystemService(NotificationManager::class.java).notify(1, notification()) } }
    }

    /** Liga o serviço em primeiro plano; com o microfone se permitido (o Android só deixa com o app aberto). */
    private fun goForeground(): Boolean {
        val wantMic = Prefs.wakeOn(this) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        status = if (wantMic) "Diga \"${Prefs.wakePhrase(this)}\" para me chamar" else "Conectada ao seu servidor"
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) {
            if (wantMic && runCatching {
                    startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }.isSuccess) { micAllowed = true; return true }
            micAllowed = false
            if (wantMic) status = "Abra o app uma vez para eu voltar a ouvir a frase de chamada"
            return runCatching { startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }.isSuccess
        }
        if (Build.VERSION.SDK_INT >= 29 && wantMic && runCatching {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            }.isSuccess) { micAllowed = true; return true }
        micAllowed = Build.VERSION.SDK_INT < 29 && wantMic
        return runCatching { startForeground(1, n) }.isSuccess
    }

    /* ---------- avisos do servidor (conexão longa, sem Firebase) ---------- */
    private suspend fun pollNotices() {
        var falhas = 0
        while (scope.isActive) {
            if (!Prefs.configured(this)) { delay(30_000); continue }
            try {
                val last = Prefs.lastAviso(this)
                Fila.enviar(this)
                Imagens.varrerGaleria(this); Imagens.enviar(this)
                Agenda.enviar(this)
                val r = JSONObject(Api(this).get("/api/app/avisos?desde=$last&esperar=25"))
                val avisos = r.optJSONArray("avisos")
                if (avisos != null) for (i in 0 until avisos.length()) {
                    val a = avisos.getJSONObject(i)
                    // Secretária, não sirene: fala o que importa; tela vermelha só para o extremo; o resto fica quieto no app.
                    val nivel = a.optString("nivel"); val tipo = a.optString("tipo")
                    val fala = a.optString("fala").ifBlank { "${a.optString("titulo")}. ${a.optString("texto")}" }
                    if (nivel == "extremo") {
                        Notifier.show(this, mapOf("notif" to (1000 + a.optLong("id") % 100000).toString(), "id" to a.optLong("tarefa").toString(),
                            "nivel" to "extremo", "titulo" to a.optString("titulo"), "texto" to a.optString("texto")))
                        fila.addFirst(Recado(fala, "urgente", true)); main.post { proximoRecado() }
                        continue
                    }
                    if (nivel == "alta" && tipo in setOf("alerta", "aviso")) {
                        fila.addLast(Recado(fala, "urgente", true)); main.post { proximoRecado() }
                        continue
                    }
                    if (tipo in setOf("sugestao", "bomdia")) {
                        if (Audio.foneConectado(this)) { fila.addLast(Recado(fala, "normal", false)); main.post { proximoRecado() } }
                        continue
                    }
                    if (a.optString("tipo") == "comando") { // pedido de voz: ligar, Waze, abrir app, alarme…
                        val cmd = runCatching { JSONObject(a.optString("texto")) }.getOrDefault(JSONObject())
                        val r = withContext(Dispatchers.IO) { Celular.executar(this@SolService, cmd) }
                        runCatching {
                            Api(this).postRapido("/api/app/resposta", JSONObject().put("id", a.optLong("id")).put("ok", r.ok).put("motivo", r.msg)
                                .put("para", r.msg).put("conversas", org.json.JSONArray(r.opcoes)), 8)
                        }
                        continue
                    }
                    if (a.optString("tipo") == "responder") { // pedido de voz: responder no WhatsApp/Teams
                        val r = WhatsAppListener.responder(this, a.optString("titulo"), a.optString("texto"))
                        runCatching {
                            Api(this).postRapido("/api/app/resposta", JSONObject().put("id", a.optLong("id")).put("ok", r.ok).put("motivo", r.motivo)
                                .put("para", r.para).put("conversas", org.json.JSONArray(r.conversas.take(15))), 8)
                        }
                        if (!r.ok) Notifier.show(this, mapOf("nivel" to "media", "titulo" to "Não mandei para ${a.optString("titulo")}", "texto" to r.motivo))
                        continue
                    }
                    // média/baixa: sem notificação (já recebe muitas de outros apps); aparece na tela da Sol
                }
                Prefs.setLastAviso(this, r.optLong("ultimo", last))
                if (falhas > 0 && !busy) update(if (micAllowed && Prefs.wakeOn(this)) "Diga \"${Prefs.wakePhrase(this)}\" para me chamar" else "Conectada ao seu servidor")
                falhas = 0
            } catch (e: Exception) {
                falhas++
                if (falhas == 3) update("Sem conexão com o servidor. Tentando de novo…")
                delay(minOf(60_000L, 5_000L * falhas))
            }
        }
    }

    /* ---------- frase de chamada ---------- */
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun startWake() {
        if (!micAllowed || !Prefs.wakeOn(this) || paused || busy || speech != null) return
        val phrase = Prefs.wakePhrase(this)
        val words = norm(phrase)
        scope.launch {
            try {
                val model = VoskModel.load(this@SolService) { update(it) } ?: return@launch
                if (paused || busy || speech != null) return@launch
                val grammar = "[\"$words\", \"[unk]\"]"
                val rec = Recognizer(model, 16000.0f, grammar)
                rec.setWords(true) // traz a confiança de cada palavra
                verificar = false
                if (VozDono.ativa(this@SolService)) { // só acorda com a sua voz
                    val spk = runCatching { VozDono.carregar(this@SolService) { update(it) } }.getOrNull()
                    if (spk != null) { rec.setSpeakerModel(spk); verificar = true }
                }
                val svc = SpeechService(rec, 16000.0f)
                recognizer = rec; speech = svc
                svc.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) { check(hypothesis, "partial") }
                    override fun onResult(hypothesis: String?) { check(hypothesis, "text") }
                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) { update("Erro no microfone: ${exception?.message}") }
                    override fun onTimeout() {}
                    private fun check(h: String?, key: String) {
                        if (key != "text") return // só o resultado final da frase (parcial acordava à toa)
                        if (System.currentTimeMillis() < silencioAte) return // logo depois de ela falar, ignora (não se ouve)
                        val j = runCatching { JSONObject(h ?: "{}") }.getOrNull() ?: return
                        val heard = norm(j.optString(key))
                        if (heard != words) return // a frase inteira, sem sobras
                        // confiança de cada palavra (o modelo de voz dá de 0 a 1)
                        val palavras = j.optJSONArray("result")
                        val minimo = when (VozDono.rigor(this@SolService)) { 0 -> 0.80; 2 -> 0.95; else -> 0.90 }
                        if (palavras != null && palavras.length() > 0) {
                            val pior = (0 until palavras.length()).minOf { palavras.getJSONObject(it).optDouble("conf", 1.0) }
                            if (pior < minimo) return
                        }
                        if (verificar && !VozDono.ehVoce(this@SolService, j)) { main.post { update("Ouvi \"$phrase\", mas não era a sua voz.") }; return }
                        main.post { onWake() }
                    }
                })
                update("Diga \"$phrase\" para me chamar")
            } catch (e: Exception) {
                update("Frase de chamada indisponível agora (${e.message}). Use o microfone do app.")
            }
        }
    }

    private fun stopWake() {
        runCatching { speech?.stop(); speech?.shutdown() }
        speech = null
        runCatching { recognizer?.close() }
        recognizer = null
    }

    private fun onWake() {
        if (busy) return
        busy = true
        stopWake()
        val bt = Audio.iniciar(this)
        Bolha.mostrar(this, "ouvindo")
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_ACK, 150) }
        update(if (bt) "Tô ouvindo pelo fone…" else "Tô ouvindo…")
        main.postDelayed({ voice.listen() }, if (bt) 900L else 300L) // o Bluetooth leva um instante para abrir o microfone
    }

    override fun onState(state: String) { Bolha.estado(state) }
    override fun onHeard(text: String) = update("Você: $text")
    override fun onReply(text: String, fontes: List<String>) = update("Sol: $text")
    override fun onError(msg: String) = update(msg)
    override fun onDone() {
        if (voice.continuar && Prefs.conversaContinua(this) && !paused) {
            update(if (voice.perguntou) "Te ouvindo para a resposta…" else "Pode continuar, tô ouvindo…")
            Bolha.estado("ouvindo")
            // bipe curtinho: avisa que o microfone abriu para a sua resposta
            main.postDelayed({
                runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 45).startTone(ToneGenerator.TONE_PROP_BEEP, 90) }
                main.postDelayed({ voice.listen(continuacao = true) }, 180)
            }, 200)
            return
        }
        Audio.encerrar(this)
        Bolha.esconderDepois()
        silencioAte = System.currentTimeMillis() + 3000
        busy = false
        if (fila.isNotEmpty()) { main.postDelayed({ proximoRecado(); if (!busy) startWake() }, 400); return }
        main.postDelayed({ startWake() }, 500)
    }

    override fun onDestroy() {
        running = false
        Bolha.esconderJa()
        poll?.cancel(); relogio?.cancel()
        stopWake()
        Audio.encerrar(this)
        voice.release()
        scope.cancel()
        super.onDestroy()
    }
}

/** Liga a Sol de novo depois que o celular reinicia ou o app é atualizado. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.configured(context)) SolService.start(context)
    }
}
