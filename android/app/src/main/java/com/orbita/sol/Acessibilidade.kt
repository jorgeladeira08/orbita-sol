package com.orbita.sol

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Mãos da Sol: depois que você autoriza por voz ("pode mandar"), ela toca em "Enviar" no Outlook ou no WhatsApp.
 * Segurança: só age quando foi ARMADA por um pedido seu, só no app esperado, uma única vez e por no máximo 25 segundos.
 * Fora disso, não toca em nada (só observa as telas desses apps, e nada é guardado).
 */
class Acessibilidade : AccessibilityService() {

    companion object {
        @Volatile private var instancia: Acessibilidade? = null
        @Volatile private var alvo: String? = null // pacote do app em que ela deve tocar em Enviar
        @Volatile private var validoAte = 0L
        @Volatile private var trava: CountDownLatch? = null
        @Volatile private var enviou = false
        @Volatile private var nomePara: String? = null      // Outlook: nome a digitar no "Para" quando não temos o endereço
        @Volatile private var fase = 0                       // 0 = nada, 1 = digitou o nome, 2 = destinatário escolhido
        @Volatile private var digitouEm = 0L
        @Volatile var ultimoDestinatario: String? = null; private set
        @Volatile var ultimasOpcoes: List<String> = emptyList(); private set

        fun ativa(c: Context): Boolean {
            val nome = ComponentName(c, Acessibilidade::class.java).flattenToString()
            val lista = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return lista.split(':').any { it.equals(nome, true) } && Prefs.envioAutomatico(c)
        }

        /** Arma um único toque em "Enviar" no app [pacote]. Chamar ANTES de abrir a tela de envio. */
        fun armar(c: Context, pacote: String, destinatario: String? = null): Boolean {
            if (!ativa(c)) return false
            alvo = pacote; validoAte = System.currentTimeMillis() + 30_000; enviou = false
            nomePara = destinatario?.takeIf { it.isNotBlank() }; fase = if (nomePara == null) 2 else 0; digitouEm = 0
            ultimoDestinatario = null; ultimasOpcoes = emptyList()
            trava = CountDownLatch(1)
            return true
        }

        /** Espera o toque (até [seg] segundos). Devolve true se enviou. Sempre desarma no fim. */
        fun esperar(seg: Long = 15): Boolean {
            val t = trava ?: return false
            runCatching { t.await(seg, TimeUnit.SECONDS) }
            val ok = enviou
            desarmar()
            return ok
        }

        fun desarmar() { alvo = null; validoAte = 0; nomePara = null; trava?.countDown(); trava = null }
    }

    override fun onServiceConnected() { instancia = this }
    override fun onDestroy() { instancia = null; desarmar(); super.onDestroy() }
    override fun onInterrupt() {}

    private val BOTAO = Regex("^(enviar|send|enviar mensagem|send message|enviar e-mail|enviar email)$", RegexOption.IGNORE_CASE)
    private val IDS = listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send", "com.microsoft.office.outlook:id/action_send", "com.microsoft.office.outlook:id/send")

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pacote = alvo ?: return
        if (System.currentTimeMillis() > validoAte) { desarmar(); return }
        if (e.packageName?.toString() != pacote) return
        val raiz = rootInActiveWindow ?: return
        if (raiz.packageName?.toString() != pacote) return
        if (pacote.contains("outlook") && fase < 2 && !preencherPara(raiz)) return
        val botao = achar(raiz) ?: return
        // No Outlook, só envia se já houver destinatário (senão o e-mail não sai e ela avisaria errado)
        if (pacote.contains("outlook") && nomePara == null && !temDestinatario(raiz)) return
        if (clicar(botao)) {
            enviou = true
            alvo = null
            trava?.countDown()
        }
    }

    private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9@. ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun todos(raiz: AccessibilityNodeInfo, max: Int = 900): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(); val fila = ArrayDeque<AccessibilityNodeInfo>().apply { add(raiz) }
        while (fila.isNotEmpty() && out.size < max) { val x = fila.removeFirst(); out += x; for (i in 0 until x.childCount) x.getChild(i)?.let { fila.addLast(it) } }
        return out
    }

    /**
     * Outlook sem endereço: digita o nome no campo "Para" e escolhe a sugestão do catálogo da empresa.
     * Só escolhe sozinha se houver UMA sugestão que bata com o nome; se houver várias, devolve as opções para você decidir.
     */
    private fun preencherPara(raiz: AccessibilityNodeInfo): Boolean {
        val nome = nomePara ?: return true
        val nos = todos(raiz)
        if (fase == 0) {
            val campo = nos.firstOrNull { it.isEditable && it.isVisibleToUser &&
                (Regex("(?i):id/(to|to_field|to_recipients?|recipients?_to|recipient_field)$").containsMatchIn(it.viewIdResourceName ?: "") || (it.hintText ?: it.contentDescription ?: "").toString().matches(Regex("(?i).*\\b(para|to)\\b.*"))) }
                ?: nos.firstOrNull { it.isEditable && it.isVisibleToUser } ?: return false
            campo.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val ok = campo.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nome) })
            if (ok) { fase = 1; digitouEm = System.currentTimeMillis() }
            return false
        }
        if (fase == 1) {
            if (System.currentTimeMillis() - digitouEm < 1200) return false // espera o Outlook buscar no catálogo
            val chaves = norm(nome).split(" ").filter { it.length >= 2 }
            val sugestoes = nos.filter { n ->
                val t = norm(((n.text ?: "").toString() + " " + (n.contentDescription ?: "")))
                !n.isEditable && t.contains("@") && chaves.isNotEmpty() && chaves.all { k -> t.split(" ", ".", "@").any { it.startsWith(k) } }
            }.distinctBy { norm((it.text ?: it.contentDescription ?: "").toString()) }
            if (sugestoes.size == 1) {
                if (clicar(sugestoes[0])) { ultimoDestinatario = (sugestoes[0].text ?: sugestoes[0].contentDescription)?.toString(); fase = 2; digitouEm = System.currentTimeMillis() }
                return false
            }
            if (sugestoes.size > 1) {
                ultimasOpcoes = sugestoes.take(5).map { (it.text ?: it.contentDescription).toString().replace("\n", " ") }
                desarmar(); return false // várias pessoas: não envia, a Sol pergunta qual
            }
            if (System.currentTimeMillis() - digitouEm > 9000) { desarmar(); return false } // nada sugerido
            return false
        }
        return System.currentTimeMillis() - digitouEm > 700 // destinatário escolhido: deixa a tela assentar antes de enviar
    }

    private fun achar(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (id in IDS) n.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser && it.isEnabled }?.let { return it }
        val fila = ArrayDeque<AccessibilityNodeInfo>().apply { add(n) }
        var vistos = 0
        while (fila.isNotEmpty() && vistos < 600) {
            val x = fila.removeFirst(); vistos++
            val rotulo = (x.contentDescription ?: x.text)?.toString()?.trim().orEmpty()
            if (rotulo.isNotEmpty() && BOTAO.matches(rotulo) && x.isVisibleToUser && x.isEnabled) return x
            for (i in 0 until x.childCount) x.getChild(i)?.let { fila.addLast(it) }
        }
        return null
    }

    private fun temDestinatario(raiz: AccessibilityNodeInfo): Boolean {
        val fila = ArrayDeque<AccessibilityNodeInfo>().apply { add(raiz) }
        var vistos = 0
        while (fila.isNotEmpty() && vistos < 800) {
            val x = fila.removeFirst(); vistos++
            val t = (x.text ?: x.contentDescription)?.toString().orEmpty()
            if (t.contains("@") || Regex("^(para|to):?\\s*\\S", RegexOption.IGNORE_CASE).containsMatchIn(t)) return true
            for (i in 0 until x.childCount) x.getChild(i)?.let { fila.addLast(it) }
        }
        return false
    }

    private fun clicar(n: AccessibilityNodeInfo?): Boolean {
        var x = n
        while (x != null) {
            if (x.isClickable && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            x = x.parent
        }
        return false
    }
}
