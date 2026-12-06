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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(Color.White), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(38.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text("Reprise", fontSize = 38.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text("Connect to your TorrServer to see your library.", color = Color.White.copy(alpha = 0.65f), fontSize = 17.sp)
        Spacer(Modifier.height(32.dp))

        TextField(
            address, { address = it }, Modifier.fillMaxWidth(),
            label = { Text("Server address") },
            placeholder = { Text("192.168.1.10:8090") },
            leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
            singleLine = true, shape = RoundedCornerShape(16.dp),
            isError = message != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (address.isNotEmpty() && !busy) connect(address) }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color(0xFF1C1C1E), unfocusedContainerColor = Color(0xFF1C1C1E), errorContainerColor = Color(0xFF1C1C1E),
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                focusedLabelColor = Color.White.copy(alpha = 0.7f), unfocusedLabelColor = Color.White.copy(alpha = 0.5f),
                focusedLeadingIconColor = Color.White.copy(alpha = 0.6f), unfocusedLeadingIconColor = Color.White.copy(alpha = 0.6f),
                focusedPlaceholderColor = Color.White.copy(alpha = 0.3f), unfocusedPlaceholderColor = Color.White.copy(alpha = 0.3f),
            ),
        )
        message?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 14.sp, modifier = Modifier.padding(start = 16.dp, top = 8.dp)) }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { connect(address) }, enabled = address.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black, disabledContainerColor = Color.White.copy(alpha = 0.18f), disabledContentColor = Color.White.copy(alpha = 0.5f)),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.Black, strokeWidth = 2.dp)
            else Text("Connect", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }

        val found = model.discovered.filter { it.kind == dev.player.tv.data.DiscoveredServer.Kind.TorrServer }
        Spacer(Modifier.height(32.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("On your network", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (model.isScanning) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White.copy(alpha = 0.6f), strokeWidth = 2.dp)
        }
        if (found.isEmpty() && !model.isScanning) {
            Text("Nothing found. Type the address above.", color = Color.White.copy(alpha = 0.4f), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        }
        found.forEach { s ->
            Row(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C1E))
                    .clickable { address = s.address; connect(s.address) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Dns, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
                Text(s.address, fontSize = 17.sp, color = Color.White, modifier = Modifier.padding(start = 14.dp).weight(1f))
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.4f))
            }
        }
    }
}
