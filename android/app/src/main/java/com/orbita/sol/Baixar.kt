package com.orbita.sol

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Baixa e descompacta os modelos de voz com segurança:
 * um download por vez (o cadastro e a escuta não brigam pelo mesmo arquivo),
 * arquivo temporário numa pasta que o app sempre recria, e nova tentativa se a internet cair.
 */
object Baixar {
    private val trava = Mutex()

    /** Acha a pasta do modelo em qualquer nível (o zip pode vir com uma ou mais pastas por fora). */
    fun acharPasta(raiz: File, marca: (File) -> Boolean): File? =
        raiz.takeIf { it.isDirectory }?.walkTopDown()?.maxDepth(4)?.filter { it.isDirectory }?.firstOrNull(marca)
    private val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build() }

    /** Garante que [destino] tem o conteúdo do zip; [pronto] diz se já está completo. */
    suspend fun zip(c: Context, url: String, destino: File, minimo: Long, aviso: String, status: (String) -> Unit, pronto: () -> Boolean) =
        trava.withLock {
            if (pronto()) return@withLock
            withContext(Dispatchers.IO) {
                var ultimoErro: Exception? = null
                for (tentativa in 1..3) {
                    val pasta = File(c.filesDir, "downloads").apply { mkdirs() }
                    val tmp = File(pasta, "${destino.name}-${System.currentTimeMillis()}.zip")
                    try {
                        status(if (tentativa == 1) aviso else "$aviso (tentativa $tentativa)")
                        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                            if (!r.isSuccessful) throw IllegalStateException("o servidor respondeu ${r.code}")
                            tmp.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
                        }
                        if (tmp.length() < minimo) throw IllegalStateException("o download veio incompleto (${tmp.length() / 1024} KB)")
                        destino.deleteRecursively(); destino.mkdirs()
                        ZipInputStream(tmp.inputStream()).use { zip ->
                            var e = zip.nextEntry
                            while (e != null) {
                                val f = File(destino, e.name.replace('\\', '/')) // zips feitos no Windows usam "\\"
                                if (!f.canonicalPath.startsWith(destino.canonicalPath)) throw SecurityException("zip inválido")
                                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                                e = zip.nextEntry
                            }
                        }
                        if (!pronto()) {
                            val lista = destino.walkTopDown().maxDepth(3).filter { it != destino }.take(25)
                                .joinToString(", ") { it.relativeTo(destino).path + if (it.isDirectory) "/" else "" }
                            throw IllegalStateException("os arquivos do modelo vieram incompletos [${tmp.length() / 1024} KB; conteúdo: $lista]")
                        }
                        return@withContext
                    } catch (e: Exception) {
                        ultimoErro = e
                        destino.deleteRecursively()
                        delay(2000L * tentativa)
                    } finally {
                        tmp.delete()
                    }
                }
                throw ultimoErro ?: IllegalStateException("falha no download")
            }
        }
}
