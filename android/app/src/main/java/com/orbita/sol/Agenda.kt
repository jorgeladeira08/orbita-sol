package com.orbita.sol

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Agenda sem TI: lê os compromissos do calendário do próprio celular
 * (o app Outlook sincroniza a agenda da empresa no aparelho) e manda para a Sol.
 */
object Agenda {
    private const val DIA = 86_400_000L
    private var ultimo = 0L

    fun permitido(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun ler(c: Context): JSONArray {
        val out = JSONArray()
        if (!permitido(c)) return out
        val agora = System.currentTimeMillis()
        val de = agora - DIA; val ate = agora + 8 * DIA
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, de); ContentUris.appendId(it, ate) }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.ORGANIZER,
            CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION, CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS)
        runCatching {
            c.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { cur ->
                while (cur.moveToNext() && out.length() < 300) {
                    if (cur.getInt(4) == 1) continue // dia inteiro
                    if (cur.getInt(8) == CalendarContract.Instances.STATUS_CANCELED) continue
                    if (cur.getInt(9) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val local = (cur.getString(6) ?: "") + " " + (cur.getString(7) ?: "").take(500)
                    out.put(JSONObject().put("id", "${cur.getLong(0)}-${cur.getLong(1)}").put("inicio", cur.getLong(1)).put("fim", cur.getLong(2))
                        .put("titulo", cur.getString(3) ?: "(sem título)").put("organizador", cur.getString(5) ?: "")
                        .put("online", Regex("teams|meet|zoom|webex", RegexOption.IGNORE_CASE).containsMatchIn(local)))
                }
            }
        }
        return out
    }

    /** Envia a agenda para a Sol no máximo a cada 15 minutos. */
    suspend fun enviar(c: Context, forcar: Boolean = false) {
        if (!permitido(c) || !Prefs.configured(c)) return
        val agora = System.currentTimeMillis()
        if (!forcar && agora - ultimo < 15 * 60_000L) return
        ultimo = agora
        runCatching {
            Api(c).post("/api/app/agenda", JSONObject().put("eventos", ler(c)).put("de", agora - DIA).put("ate", agora + 8 * DIA))
        }.onFailure { ultimo = 0L }
    }
}
