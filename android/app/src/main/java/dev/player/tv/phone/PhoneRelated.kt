package dev.player.tv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.player.tv.AppModel
import dev.player.tv.CatalogMatch
import dev.player.tv.data.CatalogOption
import dev.player.tv.data.TmdbTitle
import dev.player.tv.ui.RemoteImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * A title that isn't in the library, as a sheet from the bottom: what it is, and a way to get it.
 * Watch Online asks the catalog for it and lists its voices; choosing one adds it to the library and opens its page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneRelatedSheet(model: AppModel, item: TmdbTitle, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var match by remember { mutableStateOf<CatalogMatch?>(null) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun ask() {
        if (busy) return
        busy = true; problem = null
        scope.launch {
            try {
                val m = model.catalogVoices(item)
                match = m
                if (m.voices.isEmpty()) problem = m.message ?: "The catalog doesn't have this one."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.message ?: "Couldn't reach the catalog."
            } finally { busy = false }
        }
    }
    fun add(voice: CatalogOption, isSeries: Boolean) {
        if (busy) return
        busy = true; adding = true; problem = null
        scope.launch {
            try { onAdded(model.addToLibrary(item, voice, isSeries)) }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.message ?: "Couldn't add it to the library."
            } finally { busy = false; adding = false }
        }
    }
    val voices = match?.voices.orEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF232326), contentColor = Color.White,
    ) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().aspectRatio(16f / 7f).clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C1E))) {
                RemoteImage(item.backdropUrl ?: item.posterUrl, Modifier.fillMaxSize())
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(listOfNotNull(if (item.isSeries) "TV Show" else "Movie", item.year?.toString()).joinToString(" · "), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.7f))
                if (voices.isEmpty()) item.overview?.let {
                    Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Color.White.copy(alpha = 0.9f), maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                }
                Text(
                    when {
                        problem != null -> problem!!
                        adding -> "Adding to your library…"
                        busy -> "Looking in the catalog…"
                        voices.isNotEmpty() -> "Choose a voice to add it to your library."
                        else -> "Not in your library."
                    },
                    fontSize = 14.sp, color = if (problem != null) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (voices.isNotEmpty()) {
                val isSeries = match?.isSeries ?: item.isSeries
                voices.forEach { v ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !busy) { add(v, isSeries) }.padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(v.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Icon(Icons.Rounded.Add, contentDescription = "Add", tint = Color.White.copy(alpha = 0.7f))
                    }
                }
            } else {
                Button(
                    onClick = ::ask, enabled = !busy,
                    modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black, disabledContainerColor = Color.White.copy(alpha = 0.18f)),
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.Black, strokeWidth = 2.dp)
                    else Text("Watch Online", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
