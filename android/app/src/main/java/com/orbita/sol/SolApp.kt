package com.orbita.sol

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Inicia o app: cria os canais de notificação. */
class SolApp : Application() {
    companion object {
        const val CH_ALTA = "sol_alta_v1"
        const val CH_GERAL = "sol_geral"
        const val CH_ESCUTA = "sol_servico_v2"
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val sound = Uri.parse("android.resource://$packageName/${R.raw.sol_alerta}")
        nm.createNotificationChannel(NotificationChannel(CH_ALTA, "Alertas de alta importância", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Tela cheia com som curto da Sol"
            setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 120, 250)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_GERAL, "Avisos e resumos", NotificationManager.IMPORTANCE_DEFAULT))
        nm.deleteNotificationChannel("sol_escuta") // canal antigo (podia ser anunciado pelo carro)
        nm.createNotificationChannel(NotificationChannel(CH_ESCUTA, "Sol em segundo plano (silenciosa)", NotificationManager.IMPORTANCE_MIN).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
    }
}

/** Monta as notificações a partir do que o servidor manda. */
object Notifier {
    fun show(ctx: Context, d: Map<String, String>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val titulo = d["titulo"] ?: "Sol"
        val texto = d["texto"] ?: ""
        val id = d["notif"]?.toIntOrNull() ?: d["id"]?.toIntOrNull() ?: (System.currentTimeMillis() % 100000).toInt()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val n = if (d["nivel"] == "extremo") {
            val alert = Intent(ctx, AlertActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("id", d["id"]?.toLongOrNull() ?: 0L)
                putExtra("titulo", titulo); putExtra("texto", texto); putExtra("notif", id)
            }
            val pi = PendingIntent.getActivity(ctx, id, alert, flags)
            NotificationCompat.Builder(ctx, SolApp.CH_ALTA)
                .setSmallIcon(R.drawable.ic_sol)
                .setColor(0xFFC81E14.toInt())
                .setContentTitle(titulo).setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
        } else {
            val open = PendingIntent.getActivity(ctx, id, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
            NotificationCompat.Builder(ctx, SolApp.CH_GERAL)
                .setSmallIcon(R.drawable.ic_sol)
                .setColor(0xFFFF9A4D.toInt())
                .setContentTitle(titulo).setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        }
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) { }
    }
}

