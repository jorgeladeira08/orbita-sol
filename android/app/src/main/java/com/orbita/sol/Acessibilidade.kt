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

        fun ativa(c: Context): Boolean {
            val nome = ComponentName(c, Acessibilidade::class.java).flattenToString()
            val lista = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return lista.split(':').any { it.equals(nome, true) } && Prefs.envioAutomatico(c)
        }

        /** Arma um único toque em "Enviar" no app [pacote]. Chamar ANTES de abrir a tela de envio. */
        fun armar(c: Context, pacote: String): Boolean {
            if (!ativa(c)) return false
            alvo = pacote; validoAte = System.currentTimeMillis() + 25_000; enviou = false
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

        fun desarmar() { alvo = null; validoAte = 0; trava?.countDown(); trava = null }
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
        val botao = achar(raiz) ?: return
        // No Outlook, só envia se já houver destinatário (senão o e-mail não sai e ela avisaria errado)
        if (pacote.contains("outlook") && !temDestinatario(raiz)) return
        if (clicar(botao)) {
            enviou = true
            alvo = null
            trava?.countDown()
        }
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
