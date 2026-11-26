package com.orbita.sol

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Alerta de alta importância em tela cheia (aparece até com o celular bloqueado). */
class AlertActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true); setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        render(intent)
    }

    private fun render(i: Intent) {
        val id = i.getLongExtra("id", 0)
        val titulo = i.getStringExtra("titulo") ?: ""
        val texto = i.getStringExtra("texto") ?: ""
        getSystemService(NotificationManager::class.java).cancel(i.getIntExtra("notif", 0))
        setContent { Tela(titulo, texto, id) }
    }

    private fun adiar(id: Long, para: String) {
        if (id <= 0) { finish(); return }
        lifecycleScope.launch { runCatching { Api(this@AlertActivity).acao(id, "adiar", para) }; finish() }
    }

    private fun openApp() {
        val km = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && km.isKeyguardLocked) km.requestDismissKeyguard(this, null)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    @Composable
    private fun Tela(titulo: String, texto: String, id: Long) {
        Column(
            Modifier.fillMaxSize().background(Color(0xFFC81E14)).padding(28.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("ALTA IMPORTÂNCIA", color = Color(0xFFC81E14), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp,
                modifier = Modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 3.dp))
            Spacer(Modifier.height(14.dp))
            Text(titulo, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, lineHeight = 33.sp)
            Spacer(Modifier.height(10.dp))
            Text(texto, color = Color.White, fontSize = 16.sp)
            Spacer(Modifier.height(28.dp))
            Button(onClick = { openApp() }, modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFFC81E14)),
                shape = RoundedCornerShape(14.dp)) { Text("Fazer agora", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp) }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = { adiar(id, "uma_hora") },
                modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Lembrar em 1 hora", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = { adiar(id, "amanha") },
                modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Deixar para amanhã", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }
    }
}
