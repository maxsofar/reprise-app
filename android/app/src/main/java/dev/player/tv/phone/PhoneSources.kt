package dev.player.tv.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.player.tv.AppModel
import dev.player.tv.data.Torrent
import dev.player.tv.ui.SourceRow
import dev.player.tv.ui.rememberSourceChoices

/** "Play From": the torrent, or a voice from one of the online catalog's providers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneSourceSheet(model: AppModel, torrent: Torrent, onDismiss: () -> Unit) {
    val choices = rememberSourceChoices(model, torrent, onDismiss)
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF1C1C1E),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Play From", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            Choice(choices.torrent)
            choices.groups.forEach { group ->
                Text(group.name.uppercase(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp))
                group.rows.forEach { Choice(it) }
                if (group.looking) Note("Looking…")
            }
            choices.note?.let { Note(it) }
        }
    }
}

@Composable
private fun Choice(row: SourceRow) {
    Row(Modifier.fillMaxWidth().clickable(onClick = row.choose).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (row.current) "✓" else "", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.width(28.dp))
        Text(row.label, fontSize = 17.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        row.detail?.let { Text(it, fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f)) }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 15.sp, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
}
