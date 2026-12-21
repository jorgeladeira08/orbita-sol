package com.orbita.sol

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.Normalizer
import kotlin.math.abs

/**
 * A bolinha flutuante da Sol: aparece sobre os outros apps enquanto vocês conversam.
 * Além de mostrar o que ela está fazendo, é o que o Android exige para a Sol poder
 * abrir o Waze, o Maps ou outros apps com o celular no suporte, sem você tocar na tela.
 */
object Bolha {
    private var view: MascoteView? = null
    private val main = Handler(Looper.getMainLooper())
    private val esconder = Runnable { remover() }
    private const val LIMITE = 90_000L // trava de segurança: nunca fica na tela mais que isso sem uma nova intervenção

    fun permitida(c: Context) = Settings.canDrawOverlays(c)

    fun mostrar(c: Context, estado: String = "") = main.post {
        main.removeCallbacks(esconder)
        if (!permitida(c)) return@post
        main.postDelayed(esconder, LIMITE)
        view?.let { it.estado = estado; return@post }
        val wm = c.getSystemService(WindowManager::class.java)
        val d = c.resources.displayMetrics.density
        val lp = WindowManager.LayoutParams((84 * d).toInt(), (92 * d).toInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.END; x = (12 * c.resources.displayMetrics.density).toInt(); y = (120 * c.resources.displayMetrics.density).toInt()
        }
        val v = MascoteView(c.applicationContext).apply { this.estado = estado }
        var ix = 0f; var iy = 0f; var lx = 0; var ly = 0; var moveu = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { ix = e.rawX; iy = e.rawY; lx = lp.x; ly = lp.y; moveu = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - ix).toInt(); val dy = (e.rawY - iy).toInt()
                    if (abs(dx) + abs(dy) > 12) moveu = true
                    lp.x = lx - dx; lp.y = ly + dy; runCatching { wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP -> if (!moveu) runCatching {
                    c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("aba", 2))
                }
            }
            true
        }
        runCatching { wm.addView(v, lp); view = v }
    }

    fun estado(e: String) = main.post { view?.estado = e }
    fun esconderJa() = main.post { main.removeCallbacks(esconder); remover() }

    /** Some depois de alguns segundos (dá tempo de abrir outro app com ela visível). */
    fun esconderDepois(ms: Long = 2500) = main.post { main.removeCallbacks(esconder); main.postDelayed(esconder, ms) }

    private fun remover() {
        val v = view ?: return
        runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
        view = null
    }
}

/** Ações no celular pedidas por voz: ligar, navegar, abrir apps, alarme, timer, música, WhatsApp. */
object Celular {
    data class Res(val ok: Boolean, val msg: String = "", val opcoes: List<String> = emptyList())

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    private fun tem(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

    fun executar(c: Context, cmd: JSONObject): Res = runCatching {
        when (cmd.optString("acao")) {
            "ligar" -> ligar(c, cmd.optString("alvo"))
            "navegar" -> navegar(c, cmd.optString("alvo"), cmd.optString("app", "waze"))
            "abrir_app" -> abrirApp(c, cmd.optString("alvo"))
            "alarme" -> alarme(c, cmd.optString("hora"), cmd.optString("alvo"))
            "timer" -> timer(c, cmd.optDouble("minutos", 0.0), cmd.optString("alvo"))
            "musica" -> musica(c, cmd.optString("alvo"))
            "whatsapp_novo" -> whatsNovo(c, cmd.optString("alvo"), cmd.optString("texto"))
            "email" -> email(c, cmd.optString("alvo"), cmd.optString("assunto"), cmd.optString("texto"))
            "evento" -> evento(c, cmd.optString("alvo"), cmd.optString("inicio"), cmd.optInt("duracao_min", 60), cmd.optString("local"))
            else -> Res(false, "não sei fazer isso ainda")
        }
    }.getOrElse { Res(false, it.message ?: "deu erro") }

    /** Abre outra tela/app. Com a bolinha visível o Android permite mesmo com a Sol em segundo plano. */
    private fun abrir(c: Context, i: Intent): Res {
        val bolha = Bolha.permitida(c)
        if (bolha) Bolha.mostrar(c, "falando")
        return try {
            Thread.sleep(if (bolha) 350 else 0)
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (bolha) Bolha.esconderDepois(3000)
            Res(true, "aberto")
        } catch (e: ActivityNotFoundException) { Res(false, "não achei um app para isso no celular") }
        catch (e: Exception) { Res(false, if (bolha) "o Android bloqueou: ${e.message}" else "falta permitir \"Aparecer sobre outros apps\" para a Sol (app › Ajustes)") }
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return d[b.length]
    }
    private fun razao(a: String, b: String) = if (a.isEmpty() || b.isEmpty()) 0.0 else 1.0 - lev(a, b).toDouble() / maxOf(a.length, b.length)

    /** Quanto um nome falado (às vezes mal reconhecido: "Luiz Bier") parece com o nome salvo ("Luiz Bie Enel"). 0..1 */
    fun parecido(falado: String, salvo: String): Double {
        val q = norm(falado).split(" ").filter { it.isNotEmpty() }; val n = norm(salvo).split(" ").filter { it.isNotEmpty() }
        if (q.isEmpty() || n.isEmpty()) return 0.0
        if (q.all { a -> n.any { it.startsWith(a) } }) return 1.0
        val qj = q.joinToString(""); val nj = n.joinToString("")
        var parcial = razao(qj, nj)
        if (nj.length > qj.length) for (i in 0..(nj.length - qj.length)) parcial = maxOf(parcial, razao(qj, nj.substring(i, i + qj.length)) * .93)
        val porPalavra = q.map { a -> n.maxOf { razao(a, it.take(maxOf(a.length, minOf(it.length, a.length + 2)))) } }.average()
        return maxOf(parcial, porPalavra * .95)
    }

    /** Procura o contato pelo nome (aceita apelido e erro de pronúncia) e devolve nome + número, do mais parecido ao menos. */
    private fun contato(c: Context, nome: String): Pair<List<Triple<String, String, Double>>, String?> {
        val digitos = nome.filter { it.isDigit() || it == '+' }
        if (digitos.count { it.isDigit() } >= 8) return listOf(Triple(nome, digitos, 1.0)) to null
        if (!tem(c, Manifest.permission.READ_CONTACTS)) return emptyList<Triple<String, String, Double>>() to "falta permitir os contatos para a Sol (app › Ajustes)"
        val achados = mutableMapOf<String, Triple<String, String, Double>>()
        c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val dn = cur.getString(0) ?: continue; val num = cur.getString(1) ?: continue
                val p = parecido(nome, dn)
                if (p >= .6 && (achados[dn]?.third ?: 0.0) < p) achados[dn] = Triple(dn, num, p)
            }
        }
        return achados.values.sortedByDescending { it.third } to null
    }

    /** Decide: um contato claro, ou opções parecidas para a Sol perguntar "você quer dizer…?". */
    private fun escolher(alvo: String, lista: List<Triple<String, String, Double>>): Pair<Triple<String, String, Double>?, Res?> {
        if (lista.isEmpty()) return null to Res(false, "não achei \"$alvo\" nos contatos")
        val exatos = lista.filter { it.third >= .999 }
        if (exatos.size == 1) return exatos[0] to null
        if (exatos.size > 1) return (exatos.firstOrNull { norm(it.first) == norm(alvo) } ?: return null to Res(false, "achei mais de um contato com esse nome", exatos.take(5).map { it.first })) to null
        val top = lista[0]; val seg = lista.getOrNull(1)?.third ?: 0.0
        if (top.third >= .88 && top.third - seg >= .08) return top to null
        return null to Res(false, "não achei exatamente \"$alvo\"; os contatos mais parecidos são estes, pergunte qual", lista.take(4).map { it.first })
    }

    @SuppressLint("MissingPermission")
    private fun ligar(c: Context, alvo: String): Res {
        val (lista, erro) = contato(c, alvo)
        if (erro != null) return Res(false, erro)
        val (esc, r0) = escolher(alvo, lista); if (esc == null) return r0!!
        val (nome, num) = esc.first to esc.second
        if (!tem(c, Manifest.permission.CALL_PHONE)) return Res(false, "falta permitir ligações para a Sol (app › Ajustes)")
        c.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", num, null), Bundle())
        return Res(true, "ligando para $nome")
    }

    private fun instalado(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun navegar(c: Context, destino: String, app: String): Res {
        if (destino.isBlank()) return Res(false, "faltou o destino")
        val q = Uri.encode(destino)
        val waze = app != "maps" && instalado(c, "com.waze")
        val i = if (waze) Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$q&navigate=yes")).setPackage("com.waze")
        else Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q"))
        val r = abrir(c, i)
        return if (r.ok) Res(true, "${if (waze) "Waze" else "Maps"} navegando para $destino") else r
    }

    private fun abrirApp(c: Context, nome: String): Res {
        val pm = c.packageManager
        val alvo = norm(nome)
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val achado = apps.firstOrNull { norm(it.first) == alvo } ?: apps.firstOrNull { norm(it.first).startsWith(alvo) }
            ?: apps.firstOrNull { norm(it.first).contains(alvo) } ?: return Res(false, "não achei o app \"$nome\"")
        val i = pm.getLaunchIntentForPackage(achado.second) ?: return Res(false, "o app ${achado.first} não abre direto")
        val r = abrir(c, i)
        return if (r.ok) Res(true, "${achado.first} aberto") else r
    }

    private fun alarme(c: Context, hora: String, rotulo: String): Res {
        val m = Regex("(\\d{1,2})[:h]?(\\d{2})?").find(hora) ?: return Res(false, "faltou a hora do alarme")
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, min)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).apply { if (rotulo.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, rotulo) }
        val r = abrir(c, i)
        return if (r.ok) Res(true, "alarme para %02d:%02d".format(h, min)) else r
    }

    private fun timer(c: Context, minutos: Double, rotulo: String): Res {
        if (minutos <= 0) return Res(false, "faltou o tempo do timer")
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, (minutos * 60).toInt())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).apply { if (rotulo.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, rotulo) }
        val r = abrir(c, i)
        return if (r.ok) Res(true, "timer de ${minutos.toInt()} minutos") else r
    }

    private fun musica(c: Context, busca: String): Res {
        val spotify = instalado(c, "com.spotify.music")
        val i = if (spotify && busca.isNotBlank()) Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(busca)}")).setPackage("com.spotify.music")
        else Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(android.app.SearchManager.QUERY, busca).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        val r = abrir(c, i)
        return if (r.ok) Res(true, if (spotify) "Spotify procurando $busca" else "tocando $busca") else r
    }

    /** Cria o compromisso direto na agenda (sem tocar na tela); sem permissão, abre a tela de novo evento preenchida. */
    private fun evento(c: Context, titulo: String, inicio: String, dur: Int, local: String): Res {
        val ini = runCatching { java.time.OffsetDateTime.parse(inicio).toInstant().toEpochMilli() }
            .recoverCatching { java.time.LocalDateTime.parse(inicio).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }
            .getOrNull() ?: return Res(false, "não entendi o horário")
        val fim = ini + dur.coerceIn(5, 24 * 60) * 60_000L
        val t = titulo.ifBlank { "Compromisso" }
        if (tem(c, Manifest.permission.WRITE_CALENDAR)) {
            val cal = c.contentResolver.query(android.provider.CalendarContract.Calendars.CONTENT_URI,
                arrayOf(android.provider.CalendarContract.Calendars._ID, android.provider.CalendarContract.Calendars.IS_PRIMARY),
                "${android.provider.CalendarContract.Calendars.VISIBLE}=1 AND ${android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${android.provider.CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
                null, "${android.provider.CalendarContract.Calendars.IS_PRIMARY} DESC")?.use { if (it.moveToFirst()) it.getLong(0) else null }
            if (cal != null) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.CalendarContract.Events.CALENDAR_ID, cal)
                    put(android.provider.CalendarContract.Events.TITLE, t)
                    put(android.provider.CalendarContract.Events.DTSTART, ini)
                    put(android.provider.CalendarContract.Events.DTEND, fim)
                    put(android.provider.CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
                    if (local.isNotBlank()) put(android.provider.CalendarContract.Events.EVENT_LOCATION, local)
                }
                c.contentResolver.insert(android.provider.CalendarContract.Events.CONTENT_URI, v) ?: return Res(false, "a agenda não aceitou")
                return Res(true, "$t marcado na agenda")
            }
        }
        return abrir(c, Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, ini).putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, fim)
            .putExtra(android.provider.CalendarContract.Events.TITLE, t).putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, local)).let {
            if (it.ok) Res(true, "abri a agenda com o compromisso preenchido; falta tocar em salvar") else it
        }
    }

    /** E-mail novo no Outlook: acha o endereço nos contatos ou, se não tiver, deixa o próprio Outlook completar pelo nome (catálogo da empresa). */
    private fun email(c: Context, alvo: String, assunto: String, texto: String): Res {
        var para = alvo.trim().takeIf { it.contains("@") }
        if (para == null && alvo.isNotBlank() && tem(c, Manifest.permission.READ_CONTACTS)) {
            val achados = linkedMapOf<String, Pair<String, Double>>()
            c.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS), null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val dn = cur.getString(0) ?: continue; val ad = cur.getString(1) ?: continue
                    val p = maxOf(parecido(alvo, dn), parecido(alvo, ad.substringBefore("@").replace('.', ' ')))
                    if (p >= .6) achados[ad.lowercase()] = dn to maxOf(p, achados[ad.lowercase()]?.second ?: 0.0)
                }
            }
            val ord = achados.entries.sortedByDescending { it.value.second + if (it.key.endsWith("@enel.com")) .02 else 0.0 }
            val top = ord.firstOrNull(); val seg = ord.getOrNull(1)?.value?.second ?: 0.0
            if (top != null && top.value.second >= .88 && top.value.second - seg >= .05) para = top.key
            else if (top != null && top.value.second >= .88) return Res(false, "achei mais de um e-mail parecido, pergunte qual", ord.take(5).map { "${it.value.first} <${it.key}>" })
        }
        val outlook = instalado(c, "com.microsoft.office.outlook")
        val uri = Uri.parse("mailto:" + (para?.let { Uri.encode(it, "@.") } ?: "") + "?subject=" + Uri.encode(assunto) + "&body=" + Uri.encode(texto))
        val i = Intent(Intent.ACTION_SENDTO, uri).apply {
            if (para != null) putExtra(Intent.EXTRA_EMAIL, arrayOf(para))
            putExtra(Intent.EXTRA_SUBJECT, assunto); putExtra(Intent.EXTRA_TEXT, texto)
            if (outlook) setPackage("com.microsoft.office.outlook")
        }
        // sem endereço: a Sol digita o nome no "Para" e escolhe a sugestão do Outlook (só se houver uma que bata com o nome)
        val armado = outlook && Acessibilidade.armar(c, "com.microsoft.office.outlook", if (para == null) alvo else null)
        val r = abrir(c, i)
        if (!r.ok) { Acessibilidade.desarmar(); return r }
        val ok = armado && Acessibilidade.esperar(22)
        val escolhido = Acessibilidade.ultimoDestinatario
        val opcoes = Acessibilidade.ultimasOpcoes
        diag(c, "envio_email", "acess=${Acessibilidade.ativa(c)} armado=$armado enviou=$ok para=${para ?: "(nome) $alvo"} escolhido=$escolhido opcoes=${opcoes.size}")
        if (ok) return Res(true, "e-mail enviado para ${para ?: escolhido ?: alvo}")
        if (armado && opcoes.isNotEmpty()) return Res(false, "o Outlook sugeriu mais de uma pessoa para \"$alvo\"; o e-mail ficou aberto; pergunte qual", opcoes)
        if (armado) return Res(false, "abri o e-mail${para?.let { " para $it" } ?: ""} no Outlook, mas não consegui ${if (para == null) "escolher o destinatário e " else ""}enviar; falta ele conferir e tocar em enviar")
        return Res(true, if (para != null) "e-mail para $para pronto no Outlook; falta tocar em enviar (o envio automático está desligado)"
            else "e-mail pronto no Outlook sem destinatário (não achei o endereço de $alvo e o envio automático está desligado)")
    }

    private fun diag(c: Context, evento: String, detalhe: String) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { Api(c).diagnostico(evento, detalhe) } }
    }

    private fun whatsNovo(c: Context, alvo: String, texto: String): Res {
        val (lista, erro) = contato(c, alvo)
        if (erro != null) return Res(false, erro)
        val (esc, r0) = escolher(alvo, lista); if (esc == null) return r0!!
        val (nome, num) = esc.first to esc.second
        var d = num.filter { it.isDigit() }
        if (d.length in 10..11) d = "55$d"
        val pkg = if (instalado(c, "com.whatsapp")) "com.whatsapp" else if (instalado(c, "com.whatsapp.w4b")) "com.whatsapp.w4b" else null
        val armado = pkg != null && texto.isNotBlank() && Acessibilidade.armar(c, pkg)
        val r = abrir(c, Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$d?text=${Uri.encode(texto)}")).apply { if (pkg != null) setPackage(pkg) })
        if (!r.ok) { Acessibilidade.desarmar(); return r }
        val ok = armado && Acessibilidade.esperar(15)
        diag(c, "envio_whatsapp", "acess=${Acessibilidade.ativa(c)} armado=$armado enviou=$ok nome=$nome")
        if (armado) return if (ok) Res(true, "mensagem enviada para $nome no WhatsApp")
            else Res(false, "abri a conversa com $nome com o texto pronto, mas não consegui tocar em enviar; falta ele tocar")
        return Res(true, "conversa com $nome aberta com o texto pronto; falta tocar em enviar (o envio automático está desligado)")
    }
}
