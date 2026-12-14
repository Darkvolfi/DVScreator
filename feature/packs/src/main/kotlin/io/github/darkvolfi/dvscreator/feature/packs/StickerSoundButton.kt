package io.github.darkvolfi.dvscreator.feature.packs

import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File

/** Ekrandaki sticker seslerini çalan tek oynatıcı: yeni ses başlayınca öncekisi durur, aynı sese dokunmak durdurur. */
class StickerSoundPlayer {
    var playing by mutableStateOf<String?>(null)
        private set
    private var player: MediaPlayer? = null

    fun toggle(file: File) {
        val key = file.path
        stop()
        if (playing == key) { playing = null; return }
        player = runCatching {
            MediaPlayer().apply {
                setDataSource(file.path)
                setOnCompletionListener { stop(); playing = null }
                prepare()
                start()
            }
        }.getOrNull()
        playing = if (player != null) key else null
    }

    fun stop() {
        player?.runCatching { stop(); release() }
        player = null
    }

    fun release() { stop(); playing = null }
}

@Composable
fun rememberStickerSoundPlayer(): StickerSoundPlayer {
    val p = remember { StickerSoundPlayer() }
    DisposableEffect(p) { onDispose { p.release() } }
    return p
}

/** Sesli stickerın köşesindeki hoparlör: dokununca sesi çalar (çalarken vurgulu). */
@Composable
fun SoundBadge(file: File?, player: StickerSoundPlayer, modifier: Modifier = Modifier, size: Dp = 28.dp) {
    if (file == null) return
    val on = player.playing == file.path
    Box(
        modifier
            .padding(4.dp)
            .size(size)
            .clip(CircleShape)
            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
            .clickable { player.toggle(file) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_volume_up),
            contentDescription = stringResource(R.string.sticker_play_sound),
            tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(size * 0.65f),
        )
    }
}

/** Geri alınamayan işlem öncesi soru: [title] başlık, onaylanınca [onConfirm]. */
@Composable
internal fun ConfirmDialog(title: Int, confirmLabel: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text(stringResource(title)) },
        text = { androidx.compose.material3.Text(stringResource(R.string.selection_delete_text)) },
        confirmButton = {
            androidx.compose.material3.Button(
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = onConfirm,
            ) { androidx.compose.material3.Text(stringResource(confirmLabel)) }
        },
        dismissButton = { androidx.compose.material3.OutlinedButton(onClick = onDismiss) { androidx.compose.material3.Text(stringResource(R.string.cancel)) } },
    )
}
