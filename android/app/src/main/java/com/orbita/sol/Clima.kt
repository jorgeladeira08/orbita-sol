package com.orbita.sol

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Previsão do tempo grátis (Open-Meteo, sem chave), pela localização aproximada do celular. */
data class Tempo(
    val lugar: String, val temp: Int, val sensacao: Int, val codigo: Int, val dia: Boolean,
    val max: Int, val min: Int, val chuva: Int, val amanhaMax: Int, val amanhaMin: Int, val amanhaChuva: Int, val amanhaCodigo: Int,
) {
    val icone get() = Clima.icone(codigo, dia)
    val descricao get() = Clima.descricao(codigo)
}

object Clima {
    private const val PARELHEIROS_LAT = -23.8303
    private const val PARELHEIROS_LON = -46.7275
    private var cache: Pair<Long, Tempo>? = null
    private val http by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build() }

    fun icone(c: Int, dia: Boolean = true) = when (c) {
        0 -> if (dia) "☀️" else "🌙"; 1 -> if (dia) "🌤️" else "🌙"; 2 -> "⛅"; 3 -> "☁️"; 45, 48 -> "🌫️"
        51, 53, 55, 56, 57 -> "🌦️"; 61, 63, 66, 80, 81 -> "🌧️"; 65, 67, 82 -> "⛈️"; 95, 96, 99 -> "⛈️"; 71, 73, 75, 77, 85, 86 -> "❄️"; else -> "🌡️"
    }
    fun descricao(c: Int) = when (c) {
        0 -> "Céu limpo"; 1 -> "Quase limpo"; 2 -> "Parcialmente nublado"; 3 -> "Nublado"; 45, 48 -> "Neblina"
        51, 53, 55 -> "Garoa"; 61 -> "Chuva fraca"; 63 -> "Chuva"; 65 -> "Chuva forte"; 80, 81 -> "Pancadas de chuva"; 82 -> "Pancadas fortes"
        95, 96, 99 -> "Trovoadas"; else -> "—"
    }

    fun permitido(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun local(c: Context): Triple<Double, Double, String?> {
        if (!permitido(c)) return Triple(PARELHEIROS_LAT, PARELHEIROS_LON, "Parelheiros")
        val lm = c.getSystemService(LocationManager::class.java)
        val l = runCatching {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
                .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time }
        }.getOrNull() ?: return Triple(PARELHEIROS_LAT, PARELHEIROS_LON, "Parelheiros")
        @Suppress("DEPRECATION")
        val nome = runCatching { Geocoder(c, Locale("pt", "BR")).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull()?.let { it.subLocality ?: it.locality } }.getOrNull()
        return Triple(l.latitude, l.longitude, nome)
    }

    /** Busca a previsão (guarda por 20 minutos) e avisa o servidor da sua região, para a Sol responder sobre o tempo. */
    suspend fun buscar(c: Context, forcar: Boolean = false): Tempo? = withContext(Dispatchers.IO) {
        cache?.let { (t, v) -> if (!forcar && System.currentTimeMillis() - t < 20 * 60_000) return@withContext v }
        runCatching {
            val (lat, lon, nome) = local(c)
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,weather_code,is_day" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&timezone=America%2FSao_Paulo&forecast_days=2"
            val j = http.newCall(Request.Builder().url(url).build()).execute().use { JSONObject(it.body!!.string()) }
            val cur = j.getJSONObject("current"); val d = j.getJSONObject("daily")
            val t = Tempo(
                lugar = nome ?: "Sua região", temp = cur.getDouble("temperature_2m").toInt(), sensacao = cur.getDouble("apparent_temperature").toInt(),
                codigo = cur.getInt("weather_code"), dia = cur.optInt("is_day", 1) == 1,
                max = d.getJSONArray("temperature_2m_max").getDouble(0).toInt(), min = d.getJSONArray("temperature_2m_min").getDouble(0).toInt(),
                chuva = d.getJSONArray("precipitation_probability_max").optInt(0, 0),
                amanhaMax = d.getJSONArray("temperature_2m_max").getDouble(1).toInt(), amanhaMin = d.getJSONArray("temperature_2m_min").getDouble(1).toInt(),
                amanhaChuva = d.getJSONArray("precipitation_probability_max").optInt(1, 0), amanhaCodigo = d.getJSONArray("weather_code").getInt(1),
            )
            cache = System.currentTimeMillis() to t
            if (permitido(c)) runCatching { Api(c).postRapido("/api/app/local", JSONObject().put("lat", lat).put("lon", lon).put("nome", nome ?: ""), 8) }
            t
        }.getOrNull()
    }
}
