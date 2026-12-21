package com.orbita.sol

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Ouve você (reconhecimento de fala do Android), manda para a Sol no servidor
 * e toca a resposta com a voz neural (ou a voz do Android, se não houver).
 */
class SolVoice(private val ctx: Context, private val scope: CoroutineScope, private val listener: Listener) {

    interface Listener {
        fun onState(state: String) {}          // ouvindo, pensando, falando
        fun onPartial(text: String) {}
        fun onHeard(text: String) {}
        fun onReply(text: String, fontes: List<String>) {}
        fun onError(msg: String) {}
        fun onDone() {}                         // terminou o ciclo (com ou sem erro)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    /** Depois de responder, a conversa continua ouvindo (sem precisar chamar de novo)? */
    @Volatile var continuar = false
        private set
    private var seguimento = false
    // Só encerra com despedidas claras. "Ok", "beleza", "sim", "pode" são RESPOSTAS e vão para a Sol.
    private val FIM = Regex("^(obrigad[oa]|muito obrigad[oa]|valeu|só isso|so isso|era só isso|pode parar|tchau|até mais|ate mais|até logo|esquece|deixa pra lá|deixa pra la)( sol)?[.! ]*$", RegexOption.IGNORE_CASE)
    /** A última fala da Sol foi uma pergunta? (aí a resposta curta dele é importante e ela espera mais) */
    @Volatile var perguntou = false
        private set
    private var tentativas = 0

    init {
        tts = TextToSpeech(ctx) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale("pt", "BR")
        }
    }

    fun listen(continuacao: Boolean = false, repetindo: Boolean = false) {
        seguimento = continuacao
        continuar = false
        if (!repetindo) tentativas = 0
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            listener.onError("O reconhecimento de voz não está disponível neste celular"); listener.onDone(); return
        }
        stopSpeaking()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(ctx).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { listener.onState("ouvindo") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listener.onState("pensando") }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(b: Bundle?) {
                    b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { listener.onPartial(it) }
                }
                override fun onResults(b: Bundle?) {
                    val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    val clean = stripWake(text)
                    if (clean.isBlank()) { if (!seguimento) listener.onError("Não entendi. Pode repetir?"); listener.onDone() }
                    else if (seguimento && !perguntou && FIM.matches(clean.trim())) { listener.onHeard(clean); continuar = false; speakLocal(listOf("Às ordens.", "Disponha.", "Tô por aqui.", "Fechado.").random(), "", fim = true) }
                    else { listener.onHeard(clean); ask(clean) }
                }
                override fun onError(error: Int) {
                    // o reconhecedor do Samsung às vezes falha ao reabrir logo em seguida: tenta de novo
                    if (error in setOf(SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, 11 /* SERVER_DISCONNECTED */, 13 /* TOO_MANY_REQUESTS */) && tentativas < 3) {
                        tentativas++; main.postDelayed({ listen(seguimento, repetindo = true) }, 450L * tentativas); return
                    }
                    if (seguimento && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        // se ela fez uma pergunta, dá mais uma chance (o tempo de silêncio do Google é curto)
                        if (perguntou && tentativas < 1) { tentativas++; main.postDelayed({ listen(true, repetindo = true) }, 150); return }
                        continuar = false; listener.onDone(); return // silêncio depois da resposta: encerra sem incomodar
                    }
                    scope.launch { runCatching { Api(ctx).diagnostico("escuta", "erro $error seguimento=$seguimento tentativas=$tentativas") } }
                    listener.onError(
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não ouvi nada. Pode repetir?"
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permita o microfone para a Sol"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Sem internet para entender a voz"
                            else -> "O microfone falhou (código $error)"
                        }
                    )
                    listener.onDone()
                }
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            })
        }
    }

    fun stopListening() { recognizer?.stopListening() }

    /** Manda o texto para a Sol e fala a resposta. */
    fun ask(text: String, speak: Boolean = true) {
        listener.onState("pensando")
        val rapida = Prefs.vozRapida(ctx)
        // se demorar, ela avisa que está fazendo (como uma pessoa faria), em vez de ficar muda
        val aviso = Runnable { if (speak) falarRapido(listOf("Só um instante.", "Já vejo isso.", "Deixa comigo, um segundo.", "Tô vendo aqui.").random()) }
        main.postDelayed(aviso, 5000) // só quando demora de verdade
        scope.launch {
            try {
                val r = try {
                    JSONObject(Api(ctx).post("/api/app/sol", JSONObject().put("texto", text).put("audio", false)))
                } finally { main.removeCallbacks(aviso) }
                val reply = r.optString("texto")
                val fontesArr = r.optJSONArray("fontes")
                val fontes = if (fontesArr == null) emptyList() else (0 until fontesArr.length()).map { fontesArr.getString(it) }
                perguntou = reply.trim().trimEnd('.', ' ').endsWith("?")
                listener.onReply(reply, fontes)
                if (!speak) { listener.onDone(); return@launch }
                continuar = true // depois de falar, fica ouvindo a continuação
                if (rapida || reply.isBlank()) { speakLocal(reply, r.optString("humor")); return@launch }
                // voz Leda: gera o áudio agora (a resposta em texto já chegou, então não há "espera" falso)
                val v = Api(ctx).postRapido("/api/app/falar", JSONObject().put("texto", reply).put("tom", r.optString("humor").ifBlank { "normal" })
                    .put("voz", Prefs.voz(ctx)).put("registrar", false), 18)
                val audio = runCatching { JSONObject(v ?: "{}").optString("audio") }.getOrDefault("")
                if (audio.isNotEmpty() && audio != "null") runCatching { playMp3(Base64.decode(audio, Base64.DEFAULT)) }.onFailure { speakLocal(reply, r.optString("humor")) }
                else speakLocal(reply, r.optString("humor"))
            } catch (e: Exception) {
                continuar = false
                val msg = e.message ?: "Não consegui falar com o servidor"
                listener.onError(msg)
                if (speak) speakLocal("Perdi a conexão com o servidor. Tenta de novo em instantes.", "", fim = true) else listener.onDone()
            }
        }
    }

    private suspend fun playMp3(bytes: ByteArray) {
        val f = File(ctx.cacheDir, "sol_resposta.audio")
        withContext(Dispatchers.IO) { f.writeBytes(bytes) }
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(Audio.atributos())
            setDataSource(f.absolutePath)
            setOnCompletionListener { mp -> main.postDelayed({ listener.onDone() }, folga()); mp.release(); if (player === mp) player = null }
            setOnErrorListener { mp, _, _ -> listener.onDone(); mp.release(); if (player === mp) player = null; true }
            prepare()
            start()
        }
        listener.onState("falando")
    }

    /** Voz do próprio Android: tom e ritmo mais jovens, variando com a hora e o momento. */
    private fun speakLocal(text: String, humor: String, fim: Boolean = false) {
        val t = tts
        if (fim) continuar = false
        if (!ttsReady || t == null) { listener.onDone(); return }
        runCatching { t.setAudioAttributes(Audio.atributos()) }
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        escolherVozFeminina(t)
        val (rate, pitch) = when {
            humor == "urgente" -> 1.15f to 1.08f
            humor == "apoio" -> 0.95f to 1.1f
            humor == "elogio" -> 1.12f to 1.3f
            humor == "leve" -> 1.0f to 1.12f
            h in 5..11 -> 1.1f to 1.25f
            h in 12..17 -> 1.05f to 1.18f
            else -> 0.98f to 1.1f
        }
        t.setSpeechRate(rate); t.setPitch(pitch)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id != "aviso") main.postDelayed({ listener.onDone() }, folga()) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { if (id != "aviso") main.post { listener.onDone() } }
        })
        listener.onState("falando")
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sol")
    }

    /** Bluetooth (carro/fone) ainda está tocando o fim do áudio quando o Android avisa que acabou. */
    private fun folga(): Long = if (Audio.foneConectado(ctx)) 900L else 250L

    /** Frase curta enquanto ela trabalha (não encerra a conversa). */
    private fun falarRapido(texto: String) {
        val t = tts ?: return
        if (!ttsReady) return
        runCatching { t.setAudioAttributes(Audio.atributos()) }
        escolherVozFeminina(t)
        t.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "aviso")
    }

    /** Recado falado: a Sol conta a novidade e depois fica ouvindo a sua resposta. */
    fun falar(texto: String, tom: String) {
        seguimento = false
        continuar = false
        listener.onState("falando")
        if (Prefs.vozRapida(ctx)) { // voz do celular: começa na hora
            continuar = true; perguntou = texto.trim().endsWith("?")
            scope.launch { runCatching { Api(ctx).postRapido("/api/app/falar", JSONObject().put("texto", texto).put("so_registrar", true), 8) } }
            speakLocal(texto, tom); return
        }
        scope.launch {
            val r = Api(ctx).postRapido("/api/app/falar", JSONObject().put("texto", texto).put("tom", tom).put("voz", Prefs.voz(ctx)), 10)
            val audio = runCatching { JSONObject(r ?: "{}").optString("audio") }.getOrDefault("")
            continuar = true
            perguntou = texto.trim().endsWith("?")
            try {
                if (audio.isNotEmpty() && audio != "null") playMp3(Base64.decode(audio, Base64.DEFAULT)) else speakLocal(texto, tom)
            } catch (e: Exception) { speakLocal(texto, tom) }
        }
    }

    /** Ouve uma amostra da voz escolhida. */
    fun amostra(voz: String) {
        scope.launch {
            val r = Api(ctx).postRapido("/api/app/falar", JSONObject().put("texto", "Oi! Eu sou a Sol. Bora organizar seu dia?").put("tom", "normal").put("voz", voz).put("registrar", false), 15)
            val audio = runCatching { JSONObject(r ?: "{}").optString("audio") }.getOrDefault("")
            if (audio.isNotEmpty() && audio != "null") runCatching { playMp3(Base64.decode(audio, Base64.DEFAULT)) }
            else speakLocal("Oi! Eu sou a Sol. A voz neural não respondeu agora, então essa é a voz do Android.", "normal")
        }
    }

    /** Na voz do Android, prefere uma voz feminina em português do Brasil. */
    private var vozEscolhida = false
    private fun escolherVozFeminina(t: TextToSpeech) {
        if (vozEscolhida) return
        vozEscolhida = true
        runCatching {
            val br = t.voices.filter { it.locale.language == "pt" && it.locale.country.equals("BR", true) && !it.features.contains("notInstalled") }
            val fem = br.firstOrNull { v -> v.features.any { it.contains("female", true) } || Regex("afs|-f-|female|feminin", RegexOption.IGNORE_CASE).containsMatchIn(v.name) }
            (fem ?: br.maxByOrNull { it.quality })?.let { t.voice = it }
        }
    }

    fun stopSpeaking() {
        player?.let { runCatching { it.stop() }; it.release() }; player = null
        tts?.stop()
    }

    /** Tira a frase de chamada do começo ("Me escuta, Sol, ..."). */
    private fun stripWake(text: String): String {
        val norm = { s: String -> s.lowercase(Locale("pt", "BR")).replace(Regex("[^\\p{L}\\p{N} ]"), "").trim() }
        val phrase = norm(Prefs.wakePhrase(ctx))
        val words = text.trim().split(Regex("\\s+"))
        val n = phrase.split(" ").filter { it.isNotBlank() }.size
        return if (phrase.isNotBlank() && norm(text).startsWith(phrase))
            words.drop(n).joinToString(" ").trimStart(',', '.', '!', ' ') else text
    }

    fun release() {
        recognizer?.destroy(); recognizer = null
        stopSpeaking()
        tts?.shutdown(); tts = null
    }
}
