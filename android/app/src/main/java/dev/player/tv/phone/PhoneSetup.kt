package dev.player.tv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.ui.AppColors
import kotlinx.coroutines.launch

/** First run on a phone: find TorrServer on the network, or type its address. */
@Composable
fun PhoneSetup(model: AppModel) {
    var address by remember { mutableStateOf(model.serverAddress) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun connect(value: String) {
        busy = true
        message = null
        scope.launch {
            try {
                model.updateServer(value, model.username, model.currentPassword())
                model.refresh()
            } catch (e: Exception) {
                message = e.message ?: "Can't connect"
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (!model.hasScanned) {
            val found = model.scanNetwork().filter { it.kind == dev.player.tv.data.DiscoveredServer.Kind.TorrServer }
            if (address.isEmpty() && found.size == 1) { address = found[0].address; connect(found[0].address) }
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Reprise", fontSize = 34.sp, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text("Connect to your TorrServer to see your library.", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp)
        Spacer(Modifier.height(28.dp))

        BasicTextField(
            value = address,
            onValueChange = { address = it },
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
            cursorBrush = SolidColor(Color.White),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.10f))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    if (address.isEmpty()) Text("192.168.1.10:8090", color = Color.White.copy(alpha = 0.4f), fontSize = 18.sp)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .background(if (address.isEmpty() || busy) AppColors.accent.copy(alpha = 0.4f) else AppColors.accent)
                    .clickable(enabled = address.isNotEmpty() && !busy) { connect(address) }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) { Text(if (busy) "Connecting…" else "Connect", fontSize = 17.sp, color = Color.White) }
            if (model.isScanning) Text("  Looking on your network…", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
        }
        message?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = Color(0xFFFF6B6B), fontSize = 14.sp)
        }
        val found = model.discovered.filter { it.kind == dev.player.tv.data.DiscoveredServer.Kind.TorrServer }
        if (found.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text("On your network", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
            found.forEach { s ->
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.10f))
                        .clickable { address = s.address; connect(s.address) }.padding(16.dp),
                ) { Text(s.address, fontSize = 17.sp, color = Color.White) }
            }
        }
    }
}
