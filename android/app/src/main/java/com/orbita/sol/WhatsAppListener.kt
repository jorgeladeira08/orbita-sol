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
        private val IGNORAR = Regex("""^(\d+ (novas )?mensage(m|ns)( novas)?( de \d+ conversas)?|\d+ new messages?.*|Verificando novas mensagens|Checking for new messages|Chamada de voz.*|Chamada de vídeo.*|Ligação perdida.*|Missed (voice|video) call.*|Sincronizando.*|Syncing.*|Procurando novas mensagens.*|Buscando novas mensagens.*|Conectando.*|Fazendo backup.*|Backup.*|Reconectando.*|Chamada em andamento.*|Reunião em andamento.*|Ongoing call.*|Connecting.*|\d+ (novos e-?mails|new emails?).*|Você tem \d+ .*|Teams (está|is) .*|Reunião (iniciada|começou).*)$""", RegexOption.IGNORE_CASE)

        private val FOTO = Regex("""^\s*(📷|🖼️?)\s*(Foto|Imagem|Photo|Image)?\s*$""", RegexOption.IGNORE_CASE)
        private val FOTO_TEM = Regex("""(📷|🖼️?)\s*(Foto|Imagem|Photo|Image)?""", RegexOption.IGNORE_CASE)

        /** Última ação "Responder" de cada conversa (nome visível -> ação, quando). */
        private val respostas = java.util.concurrent.ConcurrentHashMap<String, Triple<String, Notification.Action, Long>>()
        @Volatile private var inst: WhatsAppListener? = null
        private fun chave(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        private fun raiz(w: String) = w.removeSuffix("es").removeSuffix("s").take(5)

        /** Guarda o botão "Responder" de uma notificação (WhatsApp e Teams). */
        fun registrar(sbn: StatusBarNotification) {
            if (sbn.packageName !in PKGS) return // WhatsApp, Teams e Outlook (quando o Outlook oferece "Responder" na notificação)
            val n = sbn.notification
            val acao = n.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true } ?: return
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
            val nome = (if (style?.isGroupConversation == true) style.conversationTitle?.toString() else null)
                ?: n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
                ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.substringBefore(" (")?.substringBefore(": ")
            if (!nome.isNullOrBlank()) respostas[chave(nome)] = Triple(nome, acao, sbn.postTime)
        }

        data class Resultado(val ok: Boolean, val motivo: String = "", val para: String = "", val conversas: List<String> = emptyList())

        /** Responde uma conversa pelo botão "Responder" da notificação. */
        fun responder(c: Context, contato: String, texto: String): Resultado {
            runCatching { inst?.activeNotifications?.forEach { registrar(it) } } // atualiza com o que está na tela agora
            val agora = System.currentTimeMillis()
            val vivos = respostas.filterValues { agora - it.third < 24 * 3600_000L }
            val nomes = vivos.values.sortedByDescending { it.third }.map { it.first }
            if (inst == null && vivos.isEmpty()) return Resultado(false, "a leitura de notificações está desligada ou o celular reiniciou; abra o app Sol")
            val alvo = chave(contato).split(" ").filter { it.length >= 3 }.map { raiz(it) }
            if (alvo.isEmpty() || texto.isBlank()) return Resultado(false, "faltou o nome da conversa", conversas = nomes)
            // pontua cada conversa pelas palavras que batem (aceita plural/singular e acentos diferentes)
            val melhor = vivos.entries.map { e ->
                val ws = e.key.split(" ").filter { it.length >= 3 }.map { raiz(it) }
                e to alvo.count { a -> ws.any { it.startsWith(a.take(4)) || a.startsWith(it.take(4)) } }.toFloat() / alvo.size
            }.filter { it.second >= 0.6f }.maxWithOrNull(compareBy({ it.second }, { it.first.value.third }))?.first
                ?: return Resultado(false, "não encontrei uma conversa recente chamada \"$contato\"", conversas = nomes)
            val (nome, acao, _) = melhor.value
            return runCatching {
                val intent = android.content.Intent()
                val dados = android.os.Bundle()
                acao.remoteInputs.forEach { dados.putCharSequence(it.resultKey, texto) }
                android.app.RemoteInput.addResultsToIntent(acao.remoteInputs, intent, dados)
                acao.actionIntent.send(c, 0, intent)
                Resultado(true, para = nome)
            }.getOrElse { Resultado(false, "o aplicativo não aceitou a resposta (${it.message}); a notificação pode ter sido fechada", conversas = nomes) }
        }

        fun ativo(c: Context): Boolean =
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true
    }

    override fun onListenerConnected() {
        inst = this
        runCatching { activeNotifications?.forEach { registrar(it) } }
    }
    override fun onListenerDisconnected() { if (inst === this) inst = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val origem = PKGS[sbn.packageName] ?: return
        if (!Prefs.configured(this)) return
        if (origem != "whatsapp" && !Prefs.lerMicrosoft(this)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        // notificações técnicas (chamada em andamento, "procurando novas mensagens", backup, reunião conectando…) não são recados
        if (sbn.isOngoing || n.flags and (Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_ONGOING_EVENT) != 0) return
        if (n.category in setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE,
                Notification.CATEGORY_STATUS, Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_MISSED_CALL)) return
        val novas = JSONArray()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val ehGrupo = style?.isGroupConversation == true
        registrar(sbn) // guarda o "Responder" desta conversa para a Sol poder responder por voz
        if (style != null && style.messages.isNotEmpty()) {
            val grupo = if (style.isGroupConversation) style.conversationTitle?.toString() else null
            for (m in style.messages) {
                val de = m.person?.name?.toString() ?: continue // sem remetente = mensagem sua
                // foto, print ou gráfico: a Sol interpreta a imagem
                if (origem == "whatsapp" && m.dataMimeType?.startsWith("image/") == true && m.dataUri != null)
                    Imagens.daNotificacao(this, null, m.dataUri, de, grupo, m.text?.toString()?.takeUnless { FOTO.matches(it.trim()) }, m.timestamp)
                else if (origem == "whatsapp" && FOTO_TEM.containsMatchIn(m.text?.toString().orEmpty()) && m === style.messages.last())
                    imagemDaNotificacao(n)?.let { Imagens.daNotificacao(this, it, null, de, grupo, m.text?.toString()?.replace(FOTO_TEM, "")?.trim(), m.timestamp) }
                add(novas, origem, de, m.text?.toString()?.takeUnless { FOTO.matches(it.trim()) }, m.timestamp, grupo, null)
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
            val deApp = Regex("^(whatsapp|whatsapp business|teams|microsoft teams|outlook)$", RegexOption.IGNORE_CASE)
            val ultimaDe = novas.getJSONObject(novas.length() - 1).optString("de")
            if (style != null && !deApp.matches(ultimaDe.trim()) &&
                origem != "outlook" && !ehGrupo && Prefs.falarRecados(this) && Prefs.falarWhats(this) && Audio.foneConectado(this)) {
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

    private fun imagemDaNotificacao(n: Notification): android.graphics.Bitmap? = runCatching {
        val ex = n.extras
        @Suppress("DEPRECATION")
        (ex.getParcelable(Notification.EXTRA_PICTURE) as? android.graphics.Bitmap)
            ?: (ex.getParcelable<android.graphics.drawable.Icon>(Notification.EXTRA_PICTURE_ICON))?.loadDrawable(this)
                ?.let { d -> (d as? android.graphics.drawable.BitmapDrawable)?.bitmap }
    }.getOrNull()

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
