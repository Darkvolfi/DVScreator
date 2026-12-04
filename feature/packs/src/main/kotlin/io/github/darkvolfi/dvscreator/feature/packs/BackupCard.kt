package io.github.darkvolfi.dvscreator.feature.packs

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalDate

/** Yedekleme işleminin durumu ([PacksViewModel.backup]). */
sealed interface BackupState {
    data object Idle : BackupState
    data class Working(val restoring: Boolean) : BackupState
    data class Saved(val packs: Int) : BackupState
    data class Restored(val packs: Int) : BackupState
    data object NotABackup : BackupState
    data class Failed(val message: String) : BackupState
}

/** Ayarlar: tüm paketleri tek dosyaya yedekle / yedekten geri yükle. */
@Composable
fun BackupCard(vm: PacksViewModel = viewModel()) {
    val state by vm.backup.collectAsState()
    val busy = state is BackupState.Working
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) vm.exportBackup(uri) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importBackup(uri) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.backup_text), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { save.launch("DVScreator-backup-${LocalDate.now()}.zip") }, enabled = !busy) {
                    Text(stringResource(R.string.backup_save))
                }
                OutlinedButton(onClick = { restore.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, enabled = !busy) {
                    Text(stringResource(R.string.backup_restore))
                }
            }
            val (text, isError) = when (val s = state) {
                BackupState.Idle -> null to false
                is BackupState.Working -> stringResource(if (s.restoring) R.string.backup_restoring else R.string.backup_saving) to false
                is BackupState.Saved -> pluralStringResource(R.plurals.backup_saved, s.packs, s.packs) to false
                is BackupState.Restored -> pluralStringResource(R.plurals.backup_restored, s.packs, s.packs) to false
                BackupState.NotABackup -> stringResource(R.string.backup_not_a_backup) to true
                is BackupState.Failed -> stringResource(R.string.backup_failed, s.message) to true
            }
            if (text != null) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        }
    }
}
