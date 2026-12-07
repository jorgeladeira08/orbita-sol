package com.orbita.sol

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.math.sqrt

/**
 * "Só atendo você": impressão de voz feita no próprio celular (modelo de locutor do Vosk, offline).
 * No cadastro, você diz a frase de chamada algumas vezes; depois, a Sol só acorda quando a voz bate com a sua.
 * Nenhum áudio sai do celular para isso.
 */
object VozDono {
    private const val URL = "https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip"
    @Volatile private var modelo: SpeakerModel? = null

    private fun root(c: Context) = File(c.filesDir, "vosk-spk")
    private fun dir(c: Context): File? =
        root(c).listFiles()?.firstOrNull { File(it, "final.ext.raw").exists() || File(it, "mfcc.conf").exists() }
            ?: root(c).takeIf { File(it, "mfcc.conf").exists() || File(it, "final.ext.raw").exists() }
    private fun sp(c: Context) = c.getSharedPreferences("sol_voz", Context.MODE_PRIVATE)

    fun cadastrada(c: Context) = sp(c).getString("perfil", null) != null
    fun ativa(c: Context) = cadastrada(c) && sp(c).getBoolean("ativa", true)
    fun setAtiva(c: Context, on: Boolean) = sp(c).edit().putBoolean("ativa", on).apply()
    fun rigor(c: Context) = sp(c).getInt("rigor", 1) // 0 = flexível, 1 = normal, 2 = rígido
    fun setRigor(c: Context, r: Int) = sp(c).edit().putInt("rigor", r.coerceIn(0, 2)).apply()
    fun apagar(c: Context) = sp(c).edit().remove("perfil").remove("limite").apply()

    suspend fun carregar(c: Context, status: (String) -> Unit = {}): SpeakerModel? = withContext(Dispatchers.IO) {
        modelo?.let { return@withContext it }
        if (dir(c) == null) {
            status("Baixando o reconhecedor da sua voz (uns 13 MB, só desta vez)…")
            val tmp = File(c.cacheDir, "spk.zip")
            OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(URL).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("download falhou (${r.code})")
                    tmp.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
                }
            if (tmp.length() < 1_000_000) throw IllegalStateException("download veio incompleto")
            val dest = root(c).apply { deleteRecursively(); mkdirs() }
            ZipInputStream(tmp.inputStream()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    val f = File(dest, e.name)
                    if (!f.canonicalPath.startsWith(dest.canonicalPath)) throw SecurityException("zip inválido")
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                    e = zip.nextEntry
                }
            }
            tmp.delete()
        }
        val d = dir(c) ?: run { root(c).deleteRecursively(); throw IllegalStateException("arquivo do reconhecedor veio incompleto") }
        SpeakerModel(d.absolutePath).also { modelo = it }
    }

    private fun vetor(a: JSONArray?): FloatArray? {
        if (a == null || a.length() == 0) return null
        val v = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        val n = sqrt(v.fold(0f) { s, x -> s + x * x })
        return if (n == 0f) null else FloatArray(v.size) { v[it] / n }
    }
    private fun cos(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    /** Texto que você lê em voz alta no cadastro (qualquer fala serve; o texto só ajuda a falar naturalmente). */
    fun textoParaLer(c: Context) = "${Prefs.wakePhrase(c)}. Hoje eu quero organizar o meu dia. " +
        "Lê os meus emails, me lembra das reuniões e responde as mensagens importantes. " +
        "${Prefs.wakePhrase(c)}, como está o trânsito para casa?"

    /**
     * Cadastro simples: você lê o texto da tela em voz alta, uma vez (uns 15 segundos).
     * Cada trecho falado vira uma amostra da sua voz; com 3 ou mais, o perfil fica pronto.
     */
    suspend fun cadastrar(c: Context, progresso: (String) -> Unit): Boolean {
        val api = Api(c)
        val log = StringBuilder()
        fun nota(m: String) { log.append(m).append(" | ") }
        val voz = runCatching { VoskModel.load(c) { progresso(it) } }.getOrElse {
            api.diagnostico("cadastro_voz", "falha modelo pt: ${it.message}")
            throw IllegalStateException("não consegui baixar o reconhecimento de voz (${it.message}). Confira a internet e tente de novo.")
        } ?: return false
        val spk = runCatching { carregar(c) { progresso(it) } }.getOrElse {
            root(c).deleteRecursively()
            api.diagnostico("cadastro_voz", "falha modelo locutor: ${it.message}")
            throw IllegalStateException("não consegui baixar o reconhecedor de voz (${it.message}). Confira a internet e tente de novo.")
        } ?: return false
        nota("modelos ok")
        val amostras = mutableListOf<FloatArray>()
        var trechos = 0
        progresso("Pode ler em voz alta, no seu jeito normal")
        val rec = Recognizer(voz, 16000.0f, spk)
        val svc = runCatching { SpeechService(rec, 16000.0f) }.getOrElse {
            api.diagnostico("cadastro_voz", "microfone indisponível: ${it.message}")
            runCatching { rec.close() }
            throw IllegalStateException("o microfone está ocupado por outro app. Feche chamadas/gravações e tente de novo.")
        }
        fun pegar(h: String?, tipo: String) {
            val j = runCatching { JSONObject(h ?: "{}") }.getOrNull() ?: return
            val texto = j.optString("text")
            val frames = j.optInt("spk_frames", 0)
            val v = vetor(j.optJSONArray("spk"))
            if (texto.isNotBlank() || v != null) { trechos++; nota("$tipo:'${texto.take(30)}' frames=$frames spk=${v != null}") }
            if (v == null || frames < 30) {
                if (texto.isNotBlank()) progresso("Ouvi \"${texto.take(40)}\"… continue lendo")
                return
            }
            amostras += v
            progresso(if (amostras.size < 3) "Ótimo, continue lendo… (${amostras.size} de 3)" else "Perfeito! Pode parar. Salvando…")
        }
        var erro: String? = null
        withTimeoutOrNull(45_000) {
            suspendCancellableCoroutine<Unit> { cont ->
                val ok = svc.startListening(object : RecognitionListener {
                    override fun onPartialResult(h: String?) {}
                    override fun onResult(h: String?) { pegar(h, "r"); if (amostras.size >= 3 && cont.isActive) cont.resume(Unit) }
                    override fun onFinalResult(h: String?) { pegar(h, "f"); if (cont.isActive) cont.resume(Unit) }
                    override fun onError(e: Exception?) { erro = e?.message; if (cont.isActive) cont.resume(Unit) }
                    override fun onTimeout() { if (cont.isActive) cont.resume(Unit) }
                })
                if (!ok) { erro = "startListening recusou"; if (cont.isActive) cont.resume(Unit) }
                cont.invokeOnCancellation { runCatching { svc.stop() } }
            }
        }
        runCatching { svc.stop(); svc.shutdown() }
        runCatching { rec.close() }
        nota("amostras=${amostras.size} trechos=$trechos erro=$erro")
        api.diagnostico("cadastro_voz", log.toString())
        if (erro != null && amostras.isEmpty()) throw IllegalStateException("o microfone falhou ($erro)")
        if (amostras.isEmpty()) return false
        val media = FloatArray(amostras[0].size) { i -> amostras.sumOf { it[i].toDouble() }.toFloat() / amostras.size }
        val n = sqrt(media.fold(0f) { s, x -> s + x * x })
        val perfil = FloatArray(media.size) { media[it] / n }
        sp(c).edit().putString("perfil", perfil.joinToString(",")).putBoolean("ativa", true).apply()
        return true
    }

    /** A frase foi dita por você? (sem perfil cadastrado, aceita qualquer voz) */
    fun ehVoce(c: Context, resultado: JSONObject): Boolean {
        if (!ativa(c)) return true
        val perfil = sp(c).getString("perfil", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }?.toFloatArray() ?: return true
        val v = vetor(resultado.optJSONArray("spk")) ?: return false
        if (v.size != perfil.size) return false
        val sim = cos(v, perfil)
        val limite = when (rigor(c)) { 0 -> 0.28f; 2 -> 0.50f; else -> 0.38f }
        if (sim < limite) return false
        // aprende aos poucos com o seu jeito de chamar no dia a dia (carro, fone, cansado…)
        val novo = FloatArray(perfil.size) { perfil[it] * 0.9f + v[it] * 0.1f }
        val n = sqrt(novo.fold(0f) { s, x -> s + x * x })
        sp(c).edit().putString("perfil", FloatArray(novo.size) { novo[it] / n }.joinToString(",")).apply()
        return true
    }
}
