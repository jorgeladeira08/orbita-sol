package com.orbita.sol

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Lê as mensagens do WhatsApp que chegam nas notificações do celular e manda para a Sol.
 * Não conecta nenhum aparelho ao WhatsApp, então não há risco de bloqueio do número.
 */
class WhatsAppListener : NotificationListenerService() {
    companion object {
        private val PKGS = mapOf("com.whatsapp" to "whatsapp", "com.whatsapp.w4b" to "whatsapp",
            "com.microsoft.office.outlook" to "outlook", "com.microsoft.teams" to "teams", "com.microsoft.teams2" to "teams")
        private val IGNORAR = Regex("""^(\d+ (novas )?mensage(m|ns)( novas)?( de \d+ conversas)?|\d+ new messages?.*|Verificando novas mensagens|Checking for new messages|Chamada de voz.*|Chamada de vídeo.*|Ligação perdida.*|Missed (voice|video) call.*|Sincronizando.*|Syncing.*|\d+ (novos e-?mails|new emails?).*|Você tem \d+ .*|Teams (está|is) .*|Reunião (iniciada|começou).*)$""", RegexOption.IGNORE_CASE)

        /** Última ação "Responder" de cada conversa (para a Sol responder por voz). */
        private val respostas = java.util.concurrent.ConcurrentHashMap<String, Pair<Notification.Action, Long>>()
        private fun chave(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

        fun responder(c: Context, contato: String, texto: String): Boolean {
            val alvo = chave(contato)
            if (alvo.isEmpty() || texto.isBlank()) return false
            val agora = System.currentTimeMillis()
            val vivos = respostas.filterValues { agora - it.second < 24 * 3600_000L }
            val achou = vivos[alvo] ?: vivos.entries.filter { it.key.contains(alvo) || alvo.contains(it.key) }
                .maxByOrNull { it.value.second }?.value ?: vivos.entries.firstOrNull { e -> alvo.split(" ").all { it.length > 2 && e.key.contains(it) } }?.value
            val acao = achou?.first ?: return false
            return runCatching {
                val intent = android.content.Intent()
                val dados = android.os.Bundle()
                acao.remoteInputs.forEach { dados.putCharSequence(it.resultKey, texto) }
                android.app.RemoteInput.addResultsToIntent(acao.remoteInputs, intent, dados)
                acao.actionIntent.send(c, 0, intent)
                true
            }.getOrDefault(false)
        }

        fun ativo(c: Context): Boolean =
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val origem = PKGS[sbn.packageName] ?: return
        if (!Prefs.configured(this)) return
        if (origem != "whatsapp" && !Prefs.lerMicrosoft(this)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val novas = JSONArray()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val ehGrupo = style?.isGroupConversation == true
        // guarda o "Responder" desta conversa para a Sol poder responder por voz
        n.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }?.let { acao ->
            val nome = (if (ehGrupo) style?.conversationTitle else null)?.toString()
                ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.substringBefore(" (")?.substringBefore(":")
            if (!nome.isNullOrBlank()) respostas[chave(nome)] = acao to System.currentTimeMillis()
        }
        if (style != null && style.messages.isNotEmpty()) {
            val grupo = if (style.isGroupConversation) style.conversationTitle?.toString() else null
            for (m in style.messages) {
                val de = m.person?.name?.toString() ?: continue // sem remetente = mensagem sua
                add(novas, origem, de, m.text?.toString(), m.timestamp, grupo, null)
            }
        } else {
            val ex = n.extras
            val titulo = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
            val curto = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val texto = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: curto)?.toString()
            // Outlook: título = remetente, texto curto = assunto, texto grande = assunto + início do email
            add(novas, origem, titulo, texto, sbn.postTime, null, if (origem == "outlook") curto?.lineSequence()?.firstOrNull() else null)
        }
        if (novas.length() > 0) {
            Fila.add(this, novas); Fila.enviar(this)
            // no fone/carro, a Sol conta na hora as mensagens de conversas individuais
            if (origem != "outlook" && !ehGrupo && Prefs.falarRecados(this) && Prefs.falarWhats(this) && Audio.foneConectado(this)) {
                val app = if (origem == "teams") "Teams" else "WhatsApp"
                val ultima = novas.getJSONObject(novas.length() - 1)
                val de = ultima.optString("de").substringBefore(" (")
                val txt = ultima.optString("texto").take(220)
                val fala = if (novas.length() > 1) "$de mandou ${novas.length()} mensagens no $app. A última: $txt" else "$de no $app: $txt"
                SolService.anunciar(this, fala, "normal")
            }
        }
        // "Silenciar grupos pela Sol": li a mensagem, então tiro a notificação da tela (o grupo fica como silenciado para você)
        if (origem == "whatsapp" && ehGrupo && Prefs.ocultarGrupos(this)) {
            runCatching { cancelNotification(sbn.key) }
            runCatching {
                val restantes = activeNotifications.filter { it.packageName == sbn.packageName }
                if (restantes.isNotEmpty() && restantes.all { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 })
                    restantes.forEach { cancelNotification(it.key) }
            }
        }
    }

    private fun add(out: JSONArray, origem: String, de: String, texto: String?, quando: Long, grupo: String?, assunto: String?) {
        val t = texto?.trim().orEmpty()
        if (t.isEmpty() || IGNORAR.matches(t) || IGNORAR.matches(de)) return
        val id = sha("$origem|$de|$grupo|${if (origem == "outlook") t.take(200) else t}|${if (origem == "outlook") "" else quando}")
        if (!Fila.nova(this, id)) return
        out.put(JSONObject().put("id", id).put("origem", origem).put("de", de).put("texto", t).put("quando", quando).apply {
            if (grupo != null) put("conversa", grupo)
            if (!assunto.isNullOrBlank()) put("assunto", assunto)
        })
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
}

/** Fila local: guarda as mensagens até o servidor confirmar (funciona sem internet). */
object Fila {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private fun sp(c: Context) = c.getSharedPreferences("sol_wa", Context.MODE_PRIVATE)

    @Synchronized fun nova(c: Context, id: String): Boolean {
        val vistos = sp(c).getString("vistos", "")!!.split(',').filter { it.isNotEmpty() }
        if (id in vistos) return false
        sp(c).edit().putString("vistos", (vistos + id).takeLast(400).joinToString(",")).apply()
        return true
    }

    @Synchronized fun add(c: Context, novas: JSONArray) {
        val fila = JSONArray(sp(c).getString("fila", "[]"))
        for (i in 0 until novas.length()) fila.put(novas.get(i))
        val start = maxOf(0, fila.length() - 300)
        val corte = JSONArray(); for (i in start until fila.length()) corte.put(fila.get(i))
        sp(c).edit().putString("fila", corte.toString()).apply()
    }

    @Synchronized private fun tirar(c: Context, n: Int) {
        val fila = JSONArray(sp(c).getString("fila", "[]"))
        val resto = JSONArray(); for (i in n until fila.length()) resto.put(fila.get(i))
        sp(c).edit().putString("fila", resto.toString()).apply()
    }

    fun enviar(c: Context) {
        val ctx = c.applicationContext
        scope.launch {
            if (!lock.tryLock()) return@launch
            try {
                while (true) {
                    val fila = JSONArray(sp(ctx).getString("fila", "[]"))
                    if (fila.length() == 0 || !Prefs.configured(ctx)) break
                    val lote = JSONArray(); for (i in 0 until minOf(50, fila.length())) lote.put(fila.get(i))
                    runCatching { Api(ctx).post("/api/app/whatsapp", JSONObject().put("mensagens", lote)) }.getOrElse { return@launch }
                    tirar(ctx, lote.length())
                }
            } finally { lock.unlock() }
        }
    }

    fun pendentes(c: Context) = JSONArray(sp(c).getString("fila", "[]")).length()
}
