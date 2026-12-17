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

    /** Procura o contato pelo nome (aceita apelido parcial) e devolve nome + número. */
    private fun contato(c: Context, nome: String): Pair<List<Pair<String, String>>, String?> {
        val digitos = nome.filter { it.isDigit() || it == '+' }
        if (digitos.count { it.isDigit() } >= 8) return listOf(nome to digitos) to null
        if (!tem(c, Manifest.permission.READ_CONTACTS)) return emptyList<Pair<String, String>>() to "falta permitir os contatos para a Sol (app › Ajustes)"
        val alvo = norm(nome).split(" ").filter { it.length >= 2 }
        val achados = mutableMapOf<String, String>()
        c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val dn = cur.getString(0) ?: continue; val num = cur.getString(1) ?: continue
                val n = norm(dn).split(" ")
                if (alvo.all { a -> n.any { it.startsWith(a) } }) achados.putIfAbsent(dn, num)
            }
        }
        return achados.toList() to null
    }

    @SuppressLint("MissingPermission")
    private fun ligar(c: Context, alvo: String): Res {
        val (lista, erro) = contato(c, alvo)
        if (erro != null) return Res(false, erro)
        if (lista.isEmpty()) return Res(false, "não achei \"$alvo\" nos contatos")
        if (lista.size > 1 && lista.none { norm(it.first) == norm(alvo) }) return Res(false, "achei mais de um contato", lista.take(5).map { it.first })
        val (nome, num) = lista.firstOrNull { norm(it.first) == norm(alvo) } ?: lista.first()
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

    /** E-mail novo pronto no Outlook (para, assunto e texto preenchidos); falta só ele tocar em enviar. */
    private fun email(c: Context, alvo: String, assunto: String, texto: String): Res {
        var para = alvo.trim().takeIf { it.contains("@") }
        var opcoes = emptyList<String>()
        if (para == null && alvo.isNotBlank() && tem(c, Manifest.permission.READ_CONTACTS)) {
            val chaves = norm(alvo).split(" ").filter { it.length >= 2 }
            val achados = linkedMapOf<String, String>()
            c.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS), null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val dn = cur.getString(0) ?: continue; val ad = cur.getString(1) ?: continue
                    val n = norm(dn).split(" ") + norm(ad.substringBefore("@")).split(" ")
                    if (chaves.all { k -> n.any { it.startsWith(k) } }) achados.putIfAbsent(ad.lowercase(), dn)
                }
            }
            val corp = achados.keys.filter { it.endsWith("@enel.com") }
            when {
                corp.size == 1 -> para = corp.first()
                achados.size == 1 -> para = achados.keys.first()
                achados.size > 1 -> opcoes = achados.map { "${it.value} <${it.key}>" }.take(6)
            }
        }
        if (opcoes.isNotEmpty()) return Res(false, "achei mais de um contato com esse nome", opcoes)
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            if (para != null) putExtra(Intent.EXTRA_EMAIL, arrayOf(para))
            putExtra(Intent.EXTRA_SUBJECT, assunto); putExtra(Intent.EXTRA_TEXT, texto)
            if (instalado(c, "com.microsoft.office.outlook")) setPackage("com.microsoft.office.outlook")
        }
        val outlook = i.`package` == "com.microsoft.office.outlook"
        val armado = para != null && outlook && Acessibilidade.armar(c, "com.microsoft.office.outlook")
        val r = abrir(c, i)
        if (!r.ok) { Acessibilidade.desarmar(); return r }
        if (armado) return if (Acessibilidade.esperar(15)) Res(true, "e-mail enviado para $para")
            else Res(false, "abri o e-mail para $para no Outlook, mas não consegui tocar em enviar; falta ele tocar")
        return Res(true, if (para != null) "e-mail para $para pronto no Outlook; falta tocar em enviar (o envio automático está desligado)"
            else "e-mail pronto no Outlook, mas não achei o endereço de $alvo nos contatos: falta escolher o destinatário e tocar em enviar")
    }

    private fun whatsNovo(c: Context, alvo: String, texto: String): Res {
        val (lista, erro) = contato(c, alvo)
        if (erro != null) return Res(false, erro)
        if (lista.isEmpty()) return Res(false, "não achei \"$alvo\" nos contatos")
        if (lista.size > 1 && lista.none { norm(it.first) == norm(alvo) }) return Res(false, "achei mais de um contato", lista.take(5).map { it.first })
        val (nome, num) = lista.firstOrNull { norm(it.first) == norm(alvo) } ?: lista.first()
        var d = num.filter { it.isDigit() }
        if (d.length in 10..11) d = "55$d"
        val pkg = if (instalado(c, "com.whatsapp")) "com.whatsapp" else if (instalado(c, "com.whatsapp.w4b")) "com.whatsapp.w4b" else null
        val armado = pkg != null && texto.isNotBlank() && Acessibilidade.armar(c, pkg)
        val r = abrir(c, Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$d?text=${Uri.encode(texto)}")).apply { if (pkg != null) setPackage(pkg) })
        if (!r.ok) { Acessibilidade.desarmar(); return r }
        if (armado) return if (Acessibilidade.esperar(15)) Res(true, "mensagem enviada para $nome no WhatsApp")
            else Res(false, "abri a conversa com $nome com o texto pronto, mas não consegui tocar em enviar; falta ele tocar")
        return Res(true, "conversa com $nome aberta com o texto pronto; falta tocar em enviar (o envio automático está desligado)")
    }
}
