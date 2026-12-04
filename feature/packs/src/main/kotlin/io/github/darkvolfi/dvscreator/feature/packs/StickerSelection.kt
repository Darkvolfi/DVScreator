package io.github.darkvolfi.dvscreator.feature.packs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.darkvolfi.dvscreator.core.whatsapp.PackManifest
import io.github.darkvolfi.dvscreator.core.whatsapp.WhatsAppLimits

/** Seçim modunda altta duran çubuk: sayı, tümünü seç ve seçilenlerle yapılacak işler. */
@Composable
internal fun SelectionBar(
    count: Int,
    onAll: () -> Unit,
    onClose: () -> Unit,
    onWhatsApp: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier.fillMaxWidth(), tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.selection_count, count), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onAll) { Text(stringResource(R.string.selection_all)) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(enabled = count > 0, onClick = onDelete) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.sticker_delete),
                        tint = if (count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(enabled = count > 0, onClick = onMove) { Text(stringResource(R.string.selection_move)) }
                Spacer(Modifier.width(8.dp))
                Button(enabled = count > 0, onClick = onWhatsApp) { Text(stringResource(R.string.selection_add_whatsapp)) }
            }
        }
    }
}

/**
 * Hedef paket seçimi: seçilen stickerlar oraya kopyalanır ya da taşınır.
 * Yeterli yeri olmayan paket seçilemez (WhatsApp paket başına en fazla 30 sticker alıyor).
 */
@Composable
internal fun TransferDialog(
    targets: List<PackManifest>,
    count: Int,
    onDismiss: () -> Unit,
    onTransfer: (packId: String, move: Boolean) -> Unit,
) {
    var chosen by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.transfer_title)) },
        text = {
            if (targets.isEmpty()) {
                Text(stringResource(R.string.transfer_none))
            } else {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    for (p in targets) {
                        val fits = p.stickers.size + count <= WhatsAppLimits.PACK_MAX_STICKERS
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = fits) { chosen = p.identifier },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = chosen == p.identifier, enabled = fits, onClick = { chosen = p.identifier })
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    if (fits) stringResource(R.string.packs_count, p.stickers.size, WhatsAppLimits.PACK_MAX_STICKERS) else stringResource(R.string.transfer_full),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = chosen != null, onClick = { chosen?.let { onTransfer(it, false) } }) { Text(stringResource(R.string.transfer_copy)) }
                Spacer(Modifier.width(8.dp))
                Button(enabled = chosen != null, onClick = { chosen?.let { onTransfer(it, true) } }) { Text(stringResource(R.string.selection_move)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** WhatsApp ve WhatsApp Business ikisi de kuruluysa hangisine ekleneceği. */
@Composable
internal fun WhatsAppChoiceDialog(whatsApps: List<String>, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (pkg in whatsApps) {
                    Button(modifier = Modifier.fillMaxWidth(), onClick = { onChoose(pkg) }) {
                        Text(stringResource(if (pkg == WhatsAppLimits.WHATSAPP_BUSINESS_PACKAGE) R.string.pack_add_business else R.string.pack_add_whatsapp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
