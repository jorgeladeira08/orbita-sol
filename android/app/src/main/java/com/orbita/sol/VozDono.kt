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
import java.text.Normalizer
import java.util.Locale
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
    const val AMOSTRAS = 5
    @Volatile private var modelo: SpeakerModel? = null

    private fun root(c: Context) = File(c.filesDir, "vosk-spk")
    private fun dir(c: Context): File? =
        root(c).listFiles()?.firstOrNull { File(it, "final.ext.raw").exists() || File(it, "mfcc.conf").exists() }
            ?: root(c).takeIf { File(it, "mfcc.conf").exists() }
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
        val d = dir(c) ?: throw IllegalStateException("modelo de voz incompleto")
        SpeakerModel(d.absolutePath).also { modelo = it }
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun vetor(a: JSONArray?): FloatArray? {
        if (a == null || a.length() == 0) return null
        val v = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        val n = sqrt(v.fold(0f) { s, x -> s + x * x })
        return if (n == 0f) null else FloatArray(v.size) { v[it] / n }
    }
    private fun cos(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    /** Grava a impressão da sua voz: você diz a frase de chamada [AMOSTRAS] vezes. */
    suspend fun cadastrar(c: Context, progresso: (String) -> Unit): Boolean {
        val voz = VoskModel.load(c) { progresso(it) } ?: return false
        val spk = carregar(c) { progresso(it) } ?: return false
        val frase = norm(Prefs.wakePhrase(c))
        val amostras = mutableListOf<FloatArray>()
        progresso("Diga \"${Prefs.wakePhrase(c)}\" (1 de $AMOSTRAS)")
        val rec = Recognizer(voz, 16000.0f, "[\"$frase\", \"[unk]\"]").apply { setSpeakerModel(spk) }
        val svc = SpeechService(rec, 16000.0f)
        val ok = withTimeoutOrNull(90_000) {
            suspendCancellableCoroutine { cont ->
                svc.startListening(object : RecognitionListener {
                    override fun onPartialResult(h: String?) {}
                    override fun onFinalResult(h: String?) {}
                    override fun onError(e: Exception?) { if (cont.isActive) cont.resume(false) }
                    override fun onTimeout() {}
                    override fun onResult(h: String?) {
                        val j = runCatching { JSONObject(h ?: "{}") }.getOrNull() ?: return
                        if (!norm(j.optString("text")).contains(frase)) return
                        val v = vetor(j.optJSONArray("spk")) ?: return
                        amostras += v
                        if (amostras.size >= AMOSTRAS) { if (cont.isActive) cont.resume(true) }
                        else progresso("Boa! De novo: \"${Prefs.wakePhrase(c)}\" (${amostras.size + 1} de $AMOSTRAS)")
                    }
                })
                cont.invokeOnCancellation { runCatching { svc.stop() } }
            }
        } ?: false
        runCatching { svc.stop(); svc.shutdown() }
        runCatching { rec.close() }
        if (!ok || amostras.size < AMOSTRAS) return false
        // perfil = média das amostras; limite calibrado pela variação da sua própria voz
        val media = FloatArray(amostras[0].size) { i -> amostras.sumOf { it[i].toDouble() }.toFloat() / amostras.size }
        val n = sqrt(media.fold(0f) { s, x -> s + x * x })
        val perfil = FloatArray(media.size) { media[it] / n }
        val pior = amostras.minOf { cos(it, perfil) }
        sp(c).edit().putString("perfil", perfil.joinToString(",")).putFloat("limite", pior).putBoolean("ativa", true).apply()
        return true
    }

    /** A frase foi dita por você? (sem perfil cadastrado, aceita qualquer voz) */
    fun ehVoce(c: Context, resultado: JSONObject): Boolean {
        if (!ativa(c)) return true
        val perfil = sp(c).getString("perfil", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }?.toFloatArray() ?: return true
        val v = vetor(resultado.optJSONArray("spk")) ?: return false
        if (v.size != perfil.size) return false
        val base = sp(c).getFloat("limite", 0.6f)
        val folga = when (rigor(c)) { 0 -> 0.15f; 2 -> 0.02f; else -> 0.08f }
        return cos(v, perfil) >= (base - folga).coerceIn(0.25f, 0.85f)
    }
}
