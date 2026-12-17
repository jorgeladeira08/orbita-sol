package com.orbita.sol

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Configurações guardadas no celular. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("sol", Context.MODE_PRIVATE)
    fun server(c: Context) = sp(c).getString("server", "")!!.trim().trimEnd('/')
    fun token(c: Context) = sp(c).getString("token", "")!!.trim()
    fun wakePhrase(c: Context) = sp(c).getString("frase", "Me escuta, Sol")!!
    fun wakeOn(c: Context) = sp(c).getBoolean("wakeOn", true)
    fun lastAviso(c: Context) = sp(c).getLong("ultimoAviso", -1L)
    fun save(c: Context, server: String, token: String) =
        sp(c).edit().putString("server", server.trim().trimEnd('/')).putString("token", token.trim()).putLong("ultimoAviso", -1L).apply()
    fun setPhrase(c: Context, frase: String) = sp(c).edit().putString("frase", frase.trim().ifBlank { "Me escuta, Sol" }).apply()
    fun setWakeOn(c: Context, on: Boolean) = sp(c).edit().putBoolean("wakeOn", on).apply()
    fun setLastAviso(c: Context, id: Long) = sp(c).edit().putLong("ultimoAviso", id).apply()
    fun ocultarGrupos(c: Context) = sp(c).getBoolean("ocultarGrupos", false)
    fun setOcultarGrupos(c: Context, on: Boolean) = sp(c).edit().putBoolean("ocultarGrupos", on).apply()
    fun usarFone(c: Context) = sp(c).getBoolean("usarFone", true)
    fun setUsarFone(c: Context, on: Boolean) = sp(c).edit().putBoolean("usarFone", on).apply()
    fun conversaContinua(c: Context) = sp(c).getBoolean("continua", true)
    fun setConversaContinua(c: Context, on: Boolean) = sp(c).edit().putBoolean("continua", on).apply()
    fun falarRecados(c: Context) = sp(c).getBoolean("falarRecados", true)
    fun setFalarRecados(c: Context, on: Boolean) = sp(c).edit().putBoolean("falarRecados", on).apply()
    fun falarWhats(c: Context) = sp(c).getBoolean("falarWhats", false)
    fun setFalarWhats(c: Context, on: Boolean) = sp(c).edit().putBoolean("falarWhats", on).apply()
    fun voz(c: Context) = sp(c).getString("voz", "Leda")!!
    fun setVoz(c: Context, v: String) = sp(c).edit().putString("voz", v).apply()
    val VOZES = listOf("Leda" to "Jovem e leve", "Aoede" to "Descontraída", "Zephyr" to "Brilhante", "Laomedeia" to "Animada",
        "Despina" to "Suave", "Kore" to "Firme", "Achernar" to "Doce", "Sulafat" to "Calorosa")
    /** Voz rápida = voz do próprio celular (responde na hora). Desligada = voz natural do Gemini (mais bonita, demora alguns segundos). */
    fun envioAutomatico(c: Context) = sp(c).getBoolean("envioAuto", true)
    fun setEnvioAutomatico(c: Context, on: Boolean) = sp(c).edit().putBoolean("envioAuto", on).apply()
    fun nome(c: Context) = sp(c).getString("nome", "") ?: ""
    fun setNome(c: Context, n: String) { if (n.isNotBlank()) sp(c).edit().putString("nome", n).apply() }
    fun avisoReuniao(c: Context) = sp(c).getBoolean("avisoReuniao", true)
    fun setAvisoReuniao(c: Context, on: Boolean) = sp(c).edit().putBoolean("avisoReuniao", on).apply()
    fun vozRapida(c: Context) = sp(c).getBoolean("vozRapida", true)
    fun setVozRapida(c: Context, on: Boolean) = sp(c).edit().putBoolean("vozRapida", on).apply()
    fun lerImagens(c: Context) = sp(c).getBoolean("lerImagens", true)
    fun setLerImagens(c: Context, on: Boolean) = sp(c).edit().putBoolean("lerImagens", on).apply()
    fun lerMicrosoft(c: Context) = sp(c).getBoolean("lerMicrosoft", true)
    fun setLerMicrosoft(c: Context, on: Boolean) = sp(c).edit().putBoolean("lerMicrosoft", on).apply()
    fun configured(c: Context) = server(c).startsWith("http") && token(c).isNotEmpty()
}

/** Conversa com o servidor da Sol. */
class Api(private val ctx: Context) {
    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private fun call(path: String, body: JSONObject?): String {
        if (!Prefs.configured(ctx)) throw IOException("Configure o servidor e o token em Ajustes")
        val b = Request.Builder()
            .url(Prefs.server(ctx) + path)
            .header("Authorization", "Bearer " + Prefs.token(ctx))
        if (body != null) b.post(body.toString().toRequestBody(JSON_TYPE))
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string() ?: ""
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("erro") }.getOrNull()
                throw IOException(if (msg.isNullOrBlank()) "Erro ${r.code} no servidor" else msg)
            }
            return text
        }
    }

    suspend fun get(path: String): String = withContext(Dispatchers.IO) { call(path, null) }
    suspend fun post(path: String, body: JSONObject = JSONObject()): String = withContext(Dispatchers.IO) { call(path, body) }

    /** Chamada com tempo máximo (para a voz não deixar a Sol muda esperando). */
    suspend fun postRapido(path: String, body: JSONObject, segundos: Long): String? = withContext(Dispatchers.IO) {
        if (!Prefs.configured(ctx)) return@withContext null
        runCatching {
            val req = Request.Builder().url(Prefs.server(ctx) + path).header("Authorization", "Bearer " + Prefs.token(ctx))
                .post(body.toString().toRequestBody(JSON_TYPE)).build()
            http.newBuilder().callTimeout(segundos, TimeUnit.SECONDS).build().newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()
    }

    /** Manda um diagnóstico para o servidor (ajuda a entender falhas sem ver a tela). */
    suspend fun diagnostico(evento: String, detalhe: String) {
        postRapido("/api/app/diagnostico", JSONObject().put("evento", evento).put("detalhe", detalhe)
            .put("versao", "${BuildConfig.VERSION_NAME} Android ${android.os.Build.VERSION.RELEASE} ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"), 8)
    }

    suspend fun hoje(): Hoje = Hoje.parse(JSONObject(get("/api/app/hoje")))
    suspend fun conversa(): List<Msg> {
        val a = JSONArray(get("/api/app/conversa"))
        return (0 until a.length()).map { val o = a.getJSONObject(it); Msg(o.optString("quem"), o.optString("texto"), o.optString("hora")) }
    }
    suspend fun acao(id: Long, acao: String, para: String? = null) =
        post("/api/app/tarefas/$id/acao", JSONObject().put("acao", acao).apply { if (para != null) put("para", para) })
    suspend fun gestao(ativa: Boolean) = post("/api/app/gestao", JSONObject().put("ativa", ativa))
    suspend fun temaParaTarefa(id: Long) = post("/api/app/temas/$id/tarefa")
}

data class Msg(val quem: String, val texto: String, val hora: String)
data class Evento(val inicio: String, val titulo: String, val tipo: String, val detalhe: String, val ms: Long)
data class Tarefa(val id: Long, val titulo: String, val origem: String, val de: String, val prazo: String, val prazoMs: Long,
                  val importancia: String, val motivo: String, val feita: Boolean, val adiada: Boolean, val avaliacao: Int = 0,
                  val status: String = "aberta", val extremo: Boolean = false, val quandoMs: Long = 0)
data class Tema(val id: Long, val tema: String, val fontes: String, val status: String, val podeCriar: Boolean)
data class Aviso(val titulo: String, val origem: String, val de: String, val importancia: String, val motivo: String)

data class Hoje(
    val periodo: String, val titulo: String, val texto: String,
    val ativa: Boolean, val proximaLeitura: Long,
    val contagem: Map<String, Int>, val agenda: List<Evento>, val tarefas: List<Tarefa>,
    val temas: List<Tema>, val avisos: List<Aviso>,
    val aprendizado: List<String> = emptyList(), val rotina: String = "",
    val historico: List<Tarefa> = emptyList(), val nome: String = "",
) {
    companion object {
        private fun <T> arr(o: JSONObject, k: String, f: (JSONObject) -> T): List<T> {
            val a = o.optJSONArray(k) ?: return emptyList()
            return (0 until a.length()).map { f(a.getJSONObject(it)) }
        }
        private fun tarefa(it: JSONObject) = Tarefa(it.optLong("id"), it.optString("titulo"), it.optString("origem"), it.optString("de"), it.optString("prazo"),
            it.optLong("prazoMs"), it.optString("importancia"), it.optString("motivo"), it.optBoolean("feita"), it.optBoolean("adiada"), it.optInt("avaliacao"),
            it.optString("status", "aberta"), it.optBoolean("extremo"), it.optLong("quandoMs"))
        fun parse(o: JSONObject): Hoje {
            val s = o.getJSONObject("saudacao"); val g = o.getJSONObject("gestao")
            val c = o.optJSONObject("contagem") ?: JSONObject()
            return Hoje(
                periodo = o.optString("periodo", "manha"), titulo = s.optString("titulo"), texto = s.optString("texto"),
                ativa = g.optBoolean("ativa", true), proximaLeitura = g.optLong("proximaLeitura", 0),
                contagem = c.keys().asSequence().associateWith { c.optInt(it) },
                agenda = arr(o, "agenda") { Evento(it.optString("inicio"), it.optString("titulo"), it.optString("tipo"), it.optString("detalhe"), it.optLong("inicioMs")) },
                tarefas = arr(o, "tarefas", ::tarefa),
                historico = arr(o, "historico", ::tarefa), nome = o.optString("nome"),
                temas = arr(o, "temas") { Tema(it.optLong("id"), it.optString("tema"), it.optString("fontes"), it.optString("status"), it.optBoolean("podeCriar")) },
                avisos = arr(o, "avisos") { Aviso(it.optString("titulo"), it.optString("origem"), it.optString("de"), it.optString("importancia"), it.optString("motivo")) },
                aprendizado = o.optJSONArray("aprendizado")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                rotina = o.optString("rotina"),
            )
        }
    }
}
