package com.orbita.sol

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Fotos, prints e gráficos que chegam no WhatsApp: a Sol "olha" a imagem (IA com visão, no servidor)
 * e transforma em texto, com atenção especial ao que for da Base Parelheiros.
 * Duas fontes:
 *  1) a imagem que vem dentro da notificação (sabe quem mandou e em qual grupo);
 *  2) a pasta "WhatsApp Images" do celular (pega também grupos silenciados, que não notificam).
 * As imagens esperam numa fila local até o servidor confirmar.
 */
object Imagens {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private const val LIMITE_DIA = 60 // protege a cota gratuita da IA
    private fun sp(c: Context) = c.getSharedPreferences("sol_img", Context.MODE_PRIVATE)
    private fun pasta(c: Context) = File(c.filesDir, "fila_img").apply { mkdirs() }

    fun permitidoGaleria(c: Context) = ContextCompat.checkSelfPermission(c,
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Reduz para no máximo 1024 px e JPEG leve; ignora figurinhas e imagens minúsculas. */
    private fun preparar(bmp: Bitmap?): ByteArray? {
        if (bmp == null || minOf(bmp.width, bmp.height) < 220) return null
        val esc = minOf(1f, 1024f / maxOf(bmp.width, bmp.height))
        val b = if (esc < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * esc).toInt(), (bmp.height * esc).toInt(), true) else bmp
        return ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 78, it); it.toByteArray() }
    }

    private fun ler(c: Context, uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val m = maxOf(info.size.width, info.size.height); if (m > 2048) d.setTargetSampleSize(m / 1024)
        } else c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    private fun hoje() = java.time.LocalDate.now().toString()
    @Synchronized private fun cota(c: Context): Boolean {
        val p = sp(c); val dia = hoje()
        val n = if (p.getString("dia", "") == dia) p.getInt("n", 0) else 0
        if (n >= LIMITE_DIA) return false
        p.edit().putString("dia", dia).putInt("n", n + 1).apply(); return true
    }

    private fun guardar(c: Context, jpg: ByteArray, meta: JSONObject) {
        val id = MessageDigest.getInstance("SHA-256").digest(jpg).joinToString("") { "%02x".format(it) }.take(32)
        if (File(pasta(c), "$id.jpg").exists() || !Fila.nova(c, "img:$id") || !cota(c)) return
        File(pasta(c), "$id.json").writeText(meta.put("id", "img:$id").toString())
        File(pasta(c), "$id.jpg").writeBytes(jpg)
        enviar(c)
    }

    /** Imagem que veio numa notificação (com remetente e grupo). */
    fun daNotificacao(c: Context, bmp: Bitmap?, uri: Uri?, de: String, grupo: String?, legenda: String?, quando: Long) {
        val ctx = c.applicationContext
        scope.launch {
            val img = bmp ?: uri?.let { ler(ctx, it) }
            if (img == null) diag(ctx, "imagem_sem_arquivo", "de=$de grupo=$grupo uri=${uri != null} galeria=${permitidoGaleria(ctx)}")
            val jpg = preparar(img) ?: return@launch
            sp(ctx).edit().putLong("ultimaNotif", System.currentTimeMillis()).apply()
            guardar(ctx, jpg, JSONObject().put("origem", "whatsapp").put("de", de).put("quando", quando)
                .apply { if (grupo != null) put("conversa", grupo); if (!legenda.isNullOrBlank()) put("legenda", legenda) })
        }
    }

    /** Novas fotos na pasta do WhatsApp (inclusive de grupos silenciados). */
    fun varrerGaleria(c: Context) {
        if (!permitidoGaleria(c) || !Prefs.lerImagens(c)) return
        val ctx = c.applicationContext
        scope.launch {
            val p = sp(ctx)
            val desde = p.getLong("galeria", 0L).takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000 - 600).also { p.edit().putLong("galeria", it).apply() }
            val col = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val campos = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.RELATIVE_PATH)
            var maior = desde
            runCatching {
                ctx.contentResolver.query(col, campos, "${MediaStore.Images.Media.DATE_ADDED} > ? AND ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf(desde.toString(), "%WhatsApp%Images%"), "${MediaStore.Images.Media.DATE_ADDED} ASC")?.use { cur ->
                    var n = 0
                    while (cur.moveToNext() && n < 12) {
                        val add = cur.getLong(1); maior = maxOf(maior, add)
                        val caminho = cur.getString(2) ?: ""
                        if (caminho.contains("Sent", true) || caminho.contains("Enviad", true)) continue // fotos que você mandou
                        // já veio pela notificação há instantes? então não manda de novo
                        if (kotlin.math.abs(add * 1000 - p.getLong("ultimaNotif", 0L)) < 90_000) continue
                        val jpg = preparar(ler(ctx, ContentUris.withAppendedId(col, cur.getLong(0)))) ?: continue
                        guardar(ctx, jpg, JSONObject().put("origem", "whatsapp").put("de", "Imagem no WhatsApp").put("quando", add * 1000))
                        n++
                    }
                }
            }
            p.edit().putLong("galeria", maior).apply()
        }
    }

    private var ultimoDiag = 0L
    private fun diag(c: Context, ev: String, det: String) {
        if (System.currentTimeMillis() - ultimoDiag < 10 * 60_000) return
        ultimoDiag = System.currentTimeMillis()
        scope.launch { runCatching { Api(c).diagnostico(ev, det) } }
    }

    fun enviar(c: Context) {
        val ctx = c.applicationContext
        scope.launch {
            if (!lock.tryLock()) return@launch
            try {
                for (j in pasta(ctx).listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.lastModified() }) {
                    val img = File(j.path.removeSuffix(".json") + ".jpg")
                    if (!img.exists()) { j.delete(); continue }
                    if (System.currentTimeMillis() - j.lastModified() > 3 * 86_400_000L) { j.delete(); img.delete(); continue }
                    val meta = JSONObject(j.readText()).put("imagem", Base64.encodeToString(img.readBytes(), Base64.NO_WRAP))
                    runCatching { Api(ctx).post("/api/app/imagem", meta) }.getOrElse { diag(ctx, "imagem_falha", it.message ?: "erro"); return@launch } // tenta depois
                    j.delete(); img.delete()
                }
            } finally { lock.unlock() }
        }
    }
}
