package com.orbita.sol

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract

/**
 * "Jorge, em 10 minutos tem a reunião ..." — lido direto da agenda do celular (inclui a do Outlook,
 * quando a sincronização de calendário do Outlook está ligada). Funciona com a tela bloqueada,
 * porque quem fala é o serviço da Sol.
 */
object Reunioes {
    data class Aviso(val chave: String, val frase: String)

    fun proximas(c: Context): List<Aviso> {
        if (!Agenda.permitido(c) || !Prefs.avisoReuniao(c)) return emptyList()
        val agora = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, agora + 8 * 60_000L); ContentUris.appendId(it, agora + 11 * 60_000L)
        }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS)
        val sp = c.getSharedPreferences("sol_reunioes", Context.MODE_PRIVATE)
        val out = mutableListOf<Aviso>()
        runCatching {
            c.contentResolver.query(uri, cols, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val inicio = cur.getLong(1)
                    if (cur.getInt(3) == 1) continue // dia inteiro
                    if (inicio < agora + 8 * 60_000L || inicio > agora + 11 * 60_000L) continue
                    if (cur.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    if (cur.getInt(7) == CalendarContract.Events.STATUS_CANCELED) continue
                    val chave = "${cur.getLong(0)}@$inicio"
                    if (sp.contains(chave)) continue
                    val titulo = (cur.getString(2) ?: "").replace(Regex("^(Canceled|Cancelado):?\\s*", RegexOption.IGNORE_CASE), "").trim().ifBlank { "sem título" }
                    val local = cur.getString(4).orEmpty(); val desc = cur.getString(5).orEmpty()
                    val online = Regex("teams\\.microsoft|Microsoft Teams|meet\\.google|zoom\\.us", RegexOption.IGNORE_CASE).containsMatchIn(local + " " + desc)
                    val min = ((inicio - agora + 30_000) / 60_000).toInt()
                    val nome = Prefs.nome(c)
                    val onde = when {
                        online -> ", no Teams"
                        local.isNotBlank() && local.length < 60 -> ", em $local"
                        else -> ""
                    }
                    out += Aviso(chave, "${if (nome.isNotBlank()) "$nome, e" else "E"}m $min minutos tem a reunião $titulo$onde.")
                }
            }
        }
        // limpa marcas antigas
        if (sp.all.size > 200) sp.edit().clear().apply()
        return out
    }

    fun marcar(c: Context, chave: String) = c.getSharedPreferences("sol_reunioes", Context.MODE_PRIVATE).edit().putLong(chave, System.currentTimeMillis()).apply()
}
