package io.github.darkvolfi.dvscreator.feature.editor

import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.darkvolfi.dvscreator.core.imaging.StickerSound
import io.github.darkvolfi.dvscreator.core.model.SoundRecipe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Sticker sesi (WhatsApp'ta dokununca çalar): yok, videonun kendi sesi (seçilen aralık) ya da bir ses dosyasından
 * en fazla 10 saniyelik parça. Opus kodlayıcı olmayan cihazlarda (Android 9 ve öncesi) hiç gösterilmez.
 */
@Composable
internal fun SoundSection(
    source: Uri,
    isVideo: Boolean,
    /** Videonun seçilen aralığının süresi (ms); videoda sesin uzunluğu bu. */
    videoSelectionMs: Int?,
    sound: SoundRecipe?,
    onSound: (SoundRecipe?) -> Unit,
    /** Videoda ses varsa kendiliğinden açılsın mı (yeni stickerda evet; yeniden düzenlemede önceki seçim korunur). */
    autoVideoSound: Boolean = true,
) {
    if (!StickerSound.isSupported) return
    val context = LocalContext.current
    val videoHasAudio by produceState(false, source) {
        value = isVideo && withContext(Dispatchers.IO) { runCatching { StickerSound.hasAudio(context, source) }.getOrDefault(false) }
    }
    // Videoda ses varsa varsayılan olarak eklenir (kullanıcı kapatabilir); yalnızca ilk açılışta
    var defaulted by remember(source) { mutableStateOf(false) }
    LaunchedEffect(videoHasAudio) {
        if (autoVideoSound && videoHasAudio && !defaulted && sound == null) onSound(SoundRecipe())
        if (videoHasAudio) defaulted = true
    }

    var fileDurationMs by remember { mutableStateOf<Long?>(null) }
    val picker = rememberLauncherForActivityResult(GetContent()) { picked ->
        if (picked != null) {
            val ms = runCatching { StickerSound.audioDurationMs(context, picked) }.getOrNull()
            fileDurationMs = ms
            onSound(if (ms == null) null else SoundRecipe(sourceUri = picked.toString(), startMs = 0, durationMs = minOf(ms, MAX_MS).toInt()))
        }
    }

    Text(stringResource(R.string.sound_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    Text(stringResource(R.string.sound_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val fromFile = sound?.sourceUri != null
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = sound == null, onClick = { onSound(null) }, label = { Text(stringResource(R.string.sound_none_option)) })
        if (videoHasAudio) {
            FilterChip(selected = sound != null && !fromFile, onClick = { onSound(SoundRecipe()) }, label = { Text(stringResource(R.string.sound_video)) })
        }
        FilterChip(selected = fromFile, onClick = { picker.launch("audio/*") }, label = { Text(stringResource(R.string.sound_file)) })
    }
    when {
        sound == null -> Unit
        !fromFile -> {
            val ms = minOf(videoSelectionMs ?: MAX_MS.toInt(), MAX_MS.toInt())
            Text(stringResource(R.string.sound_video_hint, sec(ms)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> {
            val uri = Uri.parse(sound.sourceUri)
            val total = remember(uri, fileDurationMs) { fileDurationMs ?: runCatching { StickerSound.audioDurationMs(context, uri) }.getOrNull() }
            if (total != null) FileRange(uri, total, sound, onSound)
            OutlinedButton(onClick = { picker.launch("audio/*") }) { Text(stringResource(R.string.sound_pick_other)) }
        }
    }
}

/** Ses dosyasında başlangıç ve uzunluk seçimi, dinleme düğmesiyle. */
@Composable
private fun FileRange(uri: Uri, totalMs: Long, sound: SoundRecipe, onSound: (SoundRecipe) -> Unit) {
    val context = LocalContext.current
    val maxLen = minOf(totalMs, MAX_MS).toInt().coerceAtLeast(MIN_MS)
    val len = sound.durationMs.coerceIn(MIN_MS.coerceAtMost(maxLen), maxLen)
    val maxStart = (totalMs - len).coerceAtLeast(0).toInt()
    val start = sound.startMs.coerceIn(0, maxStart)

    var playing by remember { mutableStateOf(false) }
    val player = remember(uri) { runCatching { MediaPlayer.create(context, uri) }.getOrNull() }
    DisposableEffect(player) { onDispose { player?.release() } }
    LaunchedEffect(playing, start, len) {
        val p = player ?: return@LaunchedEffect
        if (!playing) { if (p.isPlaying) p.pause(); return@LaunchedEffect }
        p.seekTo(start)
        p.start()
        delay(len.toLong())
        if (p.isPlaying) p.pause()
        playing = false
    }

    if (maxStart > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sound_start), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = start.toFloat(), valueRange = 0f..maxStart.toFloat(),
                onValueChange = { onSound(sound.copy(startMs = it.roundToInt(), durationMs = len)); playing = false },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
        }
    }
    if (maxLen > MIN_MS) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sound_length), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = len.toFloat(), valueRange = MIN_MS.toFloat()..maxLen.toFloat(),
                onValueChange = { onSound(sound.copy(startMs = start, durationMs = it.roundToInt())); playing = false },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sound_range, sec(start), sec(start + len)), style = MaterialTheme.typography.bodyMedium)
        }
        if (player != null) OutlinedButton(onClick = { playing = !playing }) {
            Text(stringResource(if (playing) R.string.sound_stop else R.string.sound_play))
        }
    }
}

private fun sec(ms: Int) = String.format(Locale.getDefault(), "%.1f", ms / 1000f)

private const val MAX_MS = StickerSound.MAX_DURATION_MS
private const val MIN_MS = 500
