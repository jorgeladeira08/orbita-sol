package com.orbita.sol

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Áudio da conversa, estilo JARVIS:
 * - se houver fone ou som do carro por Bluetooth, ouve e fala por ele;
 * - abaixa ou pausa a música/podcast enquanto a Sol conversa e devolve no fim.
 */
object Audio {
    @Volatile var noFone = false
        private set
    private var foco: AudioFocusRequest? = null

    private fun am(c: Context) = c.getSystemService(AudioManager::class.java)

    /** Há fone (com fio ou Bluetooth) ou som do carro conectado? */
    fun foneConectado(c: Context): Boolean = runCatching {
        val tipos = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */)
        am(c).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in tipos }
    }.getOrDefault(false)

    /** Ela pode falar sozinha agora? Com fone/carro sempre; no alto-falante só se o celular não estiver no silencioso/vibrar e sem ligação em andamento. */
    fun podeFalar(c: Context): Boolean = runCatching {
        val am = am(c)
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return false
        foneConectado(c) || am.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }.getOrDefault(false)

    /** Atributos para a voz da Sol: no Bluetooth vai pelo canal de chamada (fone/carro), senão pelo de assistente. */
    fun atributos(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (noFone) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Começa a conversa: pega o foco de áudio e liga o microfone do fone/carro, se houver. Devolve true se usou Bluetooth. */
    fun iniciar(c: Context): Boolean {
        val am = am(c)
        if (foco == null) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { }
                .build()
            runCatching { am.requestAudioFocus(req) }
            foco = req
        }
        if (!Prefs.usarFone(c) || noFone) return noFone
        noFone = runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val dev = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                dev != null && am.setCommunicationDevice(dev)
            } else {
                @Suppress("DEPRECATION")
                val temBt = am.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                if (temBt) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    @Suppress("DEPRECATION") am.startBluetoothSco()
                    @Suppress("DEPRECATION") run { am.isBluetoothScoOn = true }
                }
                temBt
            }
        }.getOrDefault(false)
        return noFone
    }

    /** Termina a conversa: devolve o áudio para a música e solta o Bluetooth. */
    fun encerrar(c: Context) {
        val am = am(c)
        if (noFone) runCatching {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION") am.stopBluetoothSco()
                @Suppress("DEPRECATION") run { am.isBluetoothScoOn = false }
                am.mode = AudioManager.MODE_NORMAL
            }
        }
        noFone = false
        foco?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        foco = null
    }
}
