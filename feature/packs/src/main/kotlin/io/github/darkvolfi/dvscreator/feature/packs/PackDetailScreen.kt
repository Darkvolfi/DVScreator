package io.github.darkvolfi.dvscreator.feature.packs

import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Checkbox
import android.app.Activity
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.darkvolfi.dvscreator.core.imaging.CreatedSticker
import io.github.darkvolfi.dvscreator.core.imaging.StickerFactory
import io.github.darkvolfi.dvscreator.core.whatsapp.PackManifest
import io.github.darkvolfi.dvscreator.core.whatsapp.StickerEntry
import io.github.darkvolfi.dvscreator.core.whatsapp.StickerShare
import io.github.darkvolfi.dvscreator.core.whatsapp.WhatsAppIntents
import io.github.darkvolfi.dvscreator.core.whatsapp.WhatsAppLimits
import io.github.darkvolfi.dvscreator.feature.editor.StickerEditor

private const val TAG = "WSC_PACKS"

/** WhatsApp ekleme sonucu (kullanıcıya gösterilecek). */
private sealed interface AddToWhatsAppResult {
    data object Added : AddToWhatsAppResult
    data object Updated : AddToWhatsAppResult
    data object AlreadyAdded : AddToWhatsAppResult
    data object Cancelled : AddToWhatsAppResult
    data class Rejected(val reason: String) : AddToWhatsAppResult
    data class Invalid(val problems: List<String>) : AddToWhatsAppResult
}

@Composable
internal fun PackDetailScreen(pack: PackManifest, vm: PacksViewModel, onBack: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val addStates by vm.addState.collectAsState()
    val addState = addStates[pack.identifier] ?: AddState.Idle
    val pendingEdits by vm.pendingEdits.collectAsState()
    val queue = pendingEdits[pack.identifier].orEmpty()
    val nextSource = queue.firstOrNull()
    var editing by remember { mutableStateOf<StickerEntry?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    val importResults by vm.importResult.collectAsState()
    val importResult = importResults[pack.identifier]
    var waResult by remember { mutableStateOf<AddToWhatsAppResult?>(null) }
    var pendingPackage by remember { mutableStateOf<String?>(null) }
    var pendingWasAdded by remember { mutableStateOf(false) }
    val whatsApps = remember { WhatsAppIntents.installedWhatsApps(context) }
    // Paketteki bir stickerı tek başına (hızlı sticker olarak) WhatsApp'a ekleme
    val addAlone = rememberQuickAdder(vm)
    val quickName = stringResource(R.string.quick_pack_name)
    val inFlight by vm.inFlight.collectAsState()
    // Düzenleme sırasında bekleyenler ve işlenmekte olanlar da yer tutar
    val room = (WhatsAppLimits.PACK_MAX_STICKERS - pack.stickers.size - queue.size - (inFlight[pack.identifier] ?: 0)).coerceAtLeast(0)

    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(maxItems = WhatsAppLimits.PACK_MAX_STICKERS)) { uris ->
        val sources = uris.take(room).map { StickerSource(it, context.contentResolver.getType(it) ?: "image/*") }
        vm.onPicked(pack.identifier, sources)
    }
    val waLauncher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val error = WhatsAppIntents.validationError(result.data)
        Log.i(TAG, "${pack.identifier} → resultCode=${result.resultCode} validation_error=$error")
        waResult = when {
            result.resultCode == Activity.RESULT_OK -> if (pendingWasAdded) AddToWhatsAppResult.Updated else AddToWhatsAppResult.Added
            error != null -> AddToWhatsAppResult.Rejected(error)
            // WhatsApp zaten ekli pakette de RESULT_CANCELED döndürüyor (M2 fizibilite)
            pendingPackage?.let { WhatsAppIntents.isPackAdded(context, pack.identifier, it) } == true -> AddToWhatsAppResult.AlreadyAdded
            else -> AddToWhatsAppResult.Cancelled
        }
        pendingPackage = null
    }

    fun addToWhatsApp(pkg: String) {
        val problems = vm.repository.validate(pack.identifier)
        if (problems.isNotEmpty()) {
            waResult = AddToWhatsAppResult.Invalid(problems)
            return
        }
        // Paket zaten ekli olsa da WhatsApp'a gönderilir: WhatsApp paketi yeniden okuyup yeni
        // image_data_version'ı görsün (değişiklikleri kendiliğinden hemen almıyor — 2026-10-10)
        pendingWasAdded = WhatsAppIntents.isPackAdded(context, pack.identifier, pkg) == true
        pendingPackage = pkg
        waLauncher.launch(WhatsAppIntents.addPack(context, pack.identifier, pack.name, pkg))
    }

    if (importing) {
        BackHandler { importing = false }
        ImportScreen(
            room = room,
            onImport = { vm.importReceived(pack.identifier, it); importing = false },
            onImportAsNewPack = { name, list -> vm.importAsNewPacks(pack.identifier, name, list); importing = false },
            onClose = { importing = false },
            modifier = modifier,
        )
        return
    }

    // Seçilen kaynaklar sırayla düzenleme ekranından geçer (kare kırpma, videoda süre)
    if (nextSource != null) {
        BackHandler { vm.onEditSkipped(pack.identifier) }
        key(nextSource.uri) {
            StickerEditor(
                uri = nextSource.uri,
                mimeType = nextSource.mimeType,
                remaining = queue.size,
                onConfirm = { vm.onEdited(pack.identifier, nextSource, it) },
                onSkip = { vm.onEditSkipped(pack.identifier) },
                onAddRestAsIs = { vm.onAddRestAsIs(pack.identifier) },
                modifier = modifier,
                initial = nextSource.recipe.takeIf { nextSource.replacing != null },
            )
        }
        return
    }

    // Basılı tutup sürükleyerek sıralama: sürüklerken yerel sıra, bırakınca kaydedilir
    val gridState = rememberLazyGridState()
    val soundPlayer = rememberStickerSoundPlayer()
    fun soundFileOf(s: StickerEntry) = s.soundFile?.let { vm.repository.store().assetFile(pack.identifier, it) }
    // Durum nesnesi hep aynı kalmalı: sürükleme işleyicisi ilk çizimdeki nesneyi tutuyor
    var order by remember { mutableStateOf(pack.stickers) }
    var dragged by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pack.stickers) { if (dragged == null) order = pack.stickers }
    var dragStart by remember { mutableStateOf(Offset.Zero) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    val edgeScroll = with(LocalDensity.current) { 64.dp.toPx() }

    // Çoklu seçim: dokunmak seçer; seçilenler silinir, taşınır ya da ayrı paket olarak WhatsApp'a eklenir
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var transferring by remember { mutableStateOf<List<String>?>(null) }
    var confirmDeleteMany by remember { mutableStateOf(false) }
    var choosingWa by remember { mutableStateOf(false) }
    /** Yeni paketin adı sorulurken: (WhatsApp paket adı, seçilen dosyalar). */
    var namingFor by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    val packs by vm.packs.collectAsState()
    LaunchedEffect(pack.stickers) { selected = selected.filterTo(mutableSetOf()) { f -> pack.stickers.any { it.imageFile == f } } }
    fun closeSelection() { selecting = false; selected = emptySet() }
    if (selecting) BackHandler { closeSelection() }

    fun addSelectedTo(pkg: String) {
        val files = order.map { it.imageFile }.filter { it in selected }
        closeSelection()
        // Tek stickersa hızlı sticker olarak (hızlı sekmede durur); birden çoksa adı sorulan yeni paket
        if (files.size == 1) vm.quickPackFromSticker(pack.identifier, files.first(), quickName) { addAlone(it, pkg) }
        else namingFor = pkg to files
    }

    fun itemAt(pos: Offset) = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
        info.key is String && order.any { it.imageFile == info.key } &&
            pos.x >= info.offset.x && pos.x < info.offset.x + info.size.width &&
            pos.y >= info.offset.y && pos.y < info.offset.y + info.size.height
    }

    fun moveUnderPointer() {
        val from = order.indexOfFirst { it.imageFile == dragged }
        val to = itemAt(pointer)?.let { t -> order.indexOfFirst { it.imageFile == t.key } } ?: return
        if (from < 0 || from == to) return
        // İlk görünen öğe taşınınca liste ona kaymasın
        gridState.requestScrollToItem(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun endDrag() {
        if (dragged != null && order != pack.stickers) vm.reorder(pack.identifier, order.map { it.imageFile })
        dragged = null
    }

    // Parmak üst ya da alt kenara yakınken liste kendiliğinden kayar
    LaunchedEffect(dragged) {
        while (dragged != null) {
            val height = gridState.layoutInfo.viewportSize.height
            val speed = when {
                pointer.y < edgeScroll -> -(edgeScroll - pointer.y) / 4
                pointer.y > height - edgeScroll -> (pointer.y - (height - edgeScroll)) / 4
                else -> 0f
            }
            if (speed != 0f) { gridState.dispatchRawDelta(speed); moveUnderPointer() }
            withFrameNanos { }
        }
    }

    Box(modifier.readableWidth(960.dp)) {
    LazyVerticalGrid(
        // Sütun sayısı ekrana göre (telefonda 3, tablette daha çok)
        columns = GridCells.Adaptive(100.dp),
        state = gridState,
        contentPadding = PaddingValues(bottom = if (selecting) 120.dp else 0.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).pointerInput(pack.identifier) {
            detectDragGesturesAfterLongPress(
                onDragStart = { pos ->
                    if (!selecting) itemAt(pos)?.let { info ->
                        dragged = info.key as String
                        dragStart = pos - Offset(info.offset.x.toFloat(), info.offset.y.toFloat())
                        pointer = pos
                    }
                },
                onDrag = { change, _ ->
                    if (dragged != null) {
                        change.consume()
                        pointer = change.position
                        moveUnderPointer()
                    }
                },
                onDragEnd = { endDrag() },
                onDragCancel = { endDrag() },
            )
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back))
                    }
                    Row(Modifier.weight(1f).clickable { renaming = true }, verticalAlignment = Alignment.CenterVertically) {
                        Text(pack.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        Icon(painterResource(R.drawable.ic_edit), contentDescription = stringResource(R.string.pack_rename), modifier = Modifier.size(18.dp))
                    }
                    if (pack.stickers.isNotEmpty()) IconButton(onClick = { if (selecting) closeSelection() else selecting = true }) {
                        Icon(painterResource(R.drawable.ic_checklist), contentDescription = stringResource(R.string.select_stickers),
                            tint = if (selecting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Paketi siler (onay sorulur): masum bir yazı gibi durmasın diye kırmızı çöp kutusu
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.pack_delete), tint = MaterialTheme.colorScheme.error)
                    }
                }
                Text(
                    stringResource(R.string.pack_rules, pack.stickers.size, WhatsAppLimits.PACK_MIN_STICKERS, WhatsAppLimits.PACK_MAX_STICKERS),
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = room > 0 && addState !is AddState.Working,
                    onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) },
                ) { Text(stringResource(R.string.pack_add_sticker)) }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = room > 0,
                    onClick = { importing = true },
                ) { Text(stringResource(R.string.pack_import_whatsapp)) }
                AddStatusCard(addState, onDismiss = { vm.dismissAddState(pack.identifier) })
                importResult?.let { status ->
                    val outcome = status.outcome
                    Card(Modifier.fillMaxWidth().clickable(enabled = outcome != null) { vm.dismissImportResult(pack.identifier) }) {
                        val text = buildString {
                            if (status.newPacks.isNotEmpty()) append("→ ").append(status.newPacks.joinToString()).append("\n")
                            if (outcome == null) {
                                append(stringResource(R.string.import_progress, status.done, status.total))
                                if (status.reencoded > 0) append("\n").append(stringResource(R.string.import_reencoding_note))
                            } else {
                                append(stringResource(R.string.import_result, outcome.added))
                                if (outcome.reencoded > 0) append("\n").append(stringResource(R.string.import_reencoded, outcome.reencoded))
                                if (outcome.rejected.isNotEmpty()) append("\n").append(stringResource(R.string.import_rejected)).append("\n• ").append(outcome.rejected.joinToString("\n• "))
                            }
                        }
                        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        items(order, key = { it.imageFile }) { sticker ->
            val bytes = remember(sticker.imageFile) { vm.repository.stickerBytes(pack.identifier, sticker.imageFile) }
            val isDragged = sticker.imageFile == dragged
            val isSelected = sticker.imageFile in selected
            Box(
                Modifier
                    .then(
                        if (isDragged) Modifier.zIndex(1f).graphicsLayer {
                            // Parmağın altında dursun: öğenin şu anki yerine göre kaydır
                            val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == sticker.imageFile }
                            val at = info?.offset?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: Offset.Zero
                            val shift = pointer - dragStart - at
                            translationX = shift.x
                            translationY = shift.y
                            scaleX = 1.1f
                            scaleY = 1.1f
                            alpha = 0.9f
                        } else Modifier.animateItem(),
                    )
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .then(if (isSelected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                    .clickable {
                        if (selecting) selected = if (isSelected) selected - sticker.imageFile else selected + sticker.imageFile
                        else editing = sticker
                    },
            ) {
                StickerImage(bytes, Modifier.fillMaxSize().padding(4.dp))
                Text(
                    sticker.emojis.joinToString(""),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
                )
                if (!selecting) SoundBadge(soundFileOf(sticker), soundPlayer, Modifier.align(Alignment.TopEnd))
                if (selecting) Checkbox(
                    checked = isSelected,
                    onCheckedChange = null,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (whatsApps.isEmpty()) {
                    Text(stringResource(R.string.pack_no_whatsapp), color = MaterialTheme.colorScheme.error)
                }
                for (pkg in whatsApps) {
                    // Ekliyse "güncelle": değişiklikleri WhatsApp'a göndermek için aynı istek
                    val added = remember(pkg, pack.imageDataVersion, waResult) { WhatsAppIntents.isPackAdded(context, pack.identifier, pkg) == true }
                    val business = pkg == WhatsAppLimits.WHATSAPP_BUSINESS_PACKAGE
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = addState !is AddState.Working && pendingPackage == null,
                        onClick = { addToWhatsApp(pkg) },
                    ) {
                        Text(
                            stringResource(
                                when {
                                    added && business -> R.string.pack_update_business
                                    added -> R.string.pack_update_whatsapp
                                    business -> R.string.pack_add_business
                                    else -> R.string.pack_add_whatsapp
                                },
                            ),
                        )
                    }
                }
                waResult?.let { WhatsAppResultCard(it) }
            }
        }
    }
    if (selecting) SelectionBar(
        count = selected.size,
        onAll = { selected = if (selected.size == order.size) emptySet() else order.mapTo(mutableSetOf()) { it.imageFile } },
        onClose = { closeSelection() },
        onWhatsApp = { if (whatsApps.size > 1) choosingWa = true else whatsApps.firstOrNull()?.let { addSelectedTo(it) } },
        onMove = { transferring = order.map { it.imageFile }.filter { it in selected } },
        onDelete = { confirmDeleteMany = true },
        modifier = Modifier.align(Alignment.BottomCenter),
    )
    }

    transferring?.let { files ->
        TransferDialog(
            targets = packs.filter { !it.isQuick && it.identifier != pack.identifier },
            count = files.size,
            onDismiss = { transferring = null },
            onTransfer = { target, move ->
                vm.transfer(pack.identifier, files, target, move)
                transferring = null
                closeSelection()
            },
        )
    }
    if (choosingWa) WhatsAppChoiceDialog(whatsApps, onDismiss = { choosingWa = false }) { choosingWa = false; addSelectedTo(it) }
    namingFor?.let { (pkg, files) ->
        NameDialog(stringResource(R.string.selection_pack_name), pack.name, onDismiss = { namingFor = null }) { name ->
            namingFor = null
            vm.packFrom(pack.identifier, files, name) { addAlone(it, pkg) }
        }
    }
    if (confirmDeleteMany) {
        AlertDialog(
            onDismissRequest = { confirmDeleteMany = false },
            title = { Text(stringResource(R.string.selection_delete_title, selected.size)) },
            text = { Text(stringResource(R.string.selection_delete_text)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = { vm.removeStickers(pack.identifier, selected.toList()); confirmDeleteMany = false; closeSelection() },
                ) { Text(stringResource(R.string.sticker_delete)) }
            },
            dismissButton = { OutlinedButton(onClick = { confirmDeleteMany = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    editing?.let { sticker ->
        StickerDialog(
            sticker = sticker,
            bytes = remember(sticker.imageFile) { vm.repository.stickerBytes(pack.identifier, sticker.imageFile) },
            onDismiss = { editing = null },
            onEmojis = { vm.setEmojis(pack.identifier, sticker.imageFile, it); editing = null },
            onDelete = { vm.removeSticker(pack.identifier, sticker.imageFile); editing = null },
            onSave = { vm.repository.stickerBytes(pack.identifier, sticker.imageFile)?.let { saveToGallery(context, it) } },
            whatsApps = whatsApps,
            onMove = { editing = null; transferring = listOf(sticker.imageFile) },
            onRemoveSound = if (sticker.soundFile != null) ({ vm.removeSound(pack.identifier, sticker.imageFile); editing = null }) else null,
            soundFile = soundFileOf(sticker),
            soundPlayer = soundPlayer,
            onEdit = if (vm.repository.sourceOf(sticker) != null) ({ editing = null; vm.reEdit(pack.identifier, sticker) }) else null,
            onAddAlone = { pkg ->
                editing = null
                vm.quickPackFromSticker(pack.identifier, sticker.imageFile, quickName) { addAlone(it, pkg) }
            },
        )
    }
    if (renaming) {
        NameDialog(stringResource(R.string.pack_rename), pack.name, onDismiss = { renaming = false }) {
            vm.rename(pack.identifier, it); renaming = false
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.pack_delete_title)) },
            text = { Text(stringResource(R.string.pack_delete_text)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deletePack(pack.identifier); onBack() }) {
                    Text(stringResource(R.string.pack_delete))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun AddStatusCard(state: AddState, onDismiss: () -> Unit) {
    if (state is AddState.Working) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Column {
                    Text(stringResource(R.string.pack_working, state.pending), style = MaterialTheme.typography.bodyMedium)
                    val step = when (val p = state.progress) {
                        is StickerFactory.Progress.Extracting -> stringResource(R.string.progress_extracting, p.done, p.total)
                        is StickerFactory.Progress.Encoding -> stringResource(R.string.progress_encoding, p.attempt, p.frames)
                        StickerFactory.Progress.Measuring -> stringResource(R.string.progress_measuring)
                        null -> null
                    }
                    step?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
    // Her kaynağın sonucu ayrı kart: hatalar sonraki başarılarla ekrandan silinmez
    for ((i, item) in state.results.withIndex()) {
        val sticker = item.sticker
        val warn = sticker == null || sticker.degraded
        Card(
            Modifier.fillMaxWidth(),
            colors = if (warn) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else CardDefaults.cardColors(),
        ) {
            val text = if (sticker != null) describe(sticker) else stringResource(R.string.pack_add_failed, item.error.orEmpty())
            Text("${i + 1}. $text", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (state is AddState.Finished) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.pack_results_dismiss)) }
    }
}

@Composable
internal fun describe(s: CreatedSticker): String {
    // Sade sonuç; teknik ayrıntılar (kodlama, boyut, SSIM) Ayarlar → Geliştirici → kalite laboratuvarında
    return buildString {
        append(stringResource(R.string.pack_added_simple))
        if (s.fromVideo) {
            if (s.framesReduced) append(' ').append(stringResource(R.string.pack_added_reduced))
            if (s.trimmed) append(' ').append(stringResource(R.string.pack_added_trimmed))
            if (s.degraded) append('\n').append(stringResource(R.string.pack_added_degraded))
        }
    }
}

@Composable
private fun WhatsAppResultCard(result: AddToWhatsAppResult) {
    val (text, isError) = when (result) {
        AddToWhatsAppResult.Added -> stringResource(R.string.wa_added) to false
        AddToWhatsAppResult.Updated -> stringResource(R.string.wa_updated) to false
        AddToWhatsAppResult.AlreadyAdded -> stringResource(R.string.wa_already_added) to false
        AddToWhatsAppResult.Cancelled -> stringResource(R.string.wa_cancelled) to false
        is AddToWhatsAppResult.Rejected -> stringResource(R.string.wa_rejected, result.reason) to true
        is AddToWhatsAppResult.Invalid -> (stringResource(R.string.wa_invalid) + "\n• " + result.problems.joinToString("\n• ")) to true
    }
    Card(
        Modifier.fillMaxWidth(),
        colors = if (isError) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else CardDefaults.cardColors(),
    ) { Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
}

/** Sık kullanılan emojiler — WhatsApp sticker araması için her stickerda 1-3 tane gerekir. */
private val EMOJIS = listOf(
    "😀", "😂", "🤣", "😍", "🥰", "😘", "😎", "🤔", "😴", "😭", "😡", "😱",
    "👍", "👎", "👏", "🙏", "💪", "🎉", "❤️", "💔", "🔥", "✨", "😅", "🙃",
)

@Composable
private fun StickerDialog(
    sticker: StickerEntry,
    /** Büyük önizleme için stickerın kendisi (hareketliyse oynar). */
    bytes: ByteArray?,
    onDismiss: () -> Unit,
    onEmojis: (List<String>) -> Unit,
    onDelete: () -> Unit,
    /** Galeriye kaydet (Samsung Klavye'de özel sticker yapmak için). */
    onSave: () -> Unit,
    /** Kurulu WhatsApp'lar ve stickerı paketin geri kalanı olmadan tek başına ekleme. */
    whatsApps: List<String>,
    onAddAlone: (String) -> Unit,
    /** Başka pakete taşı ya da kopyala. */
    onMove: () -> Unit,
    /** Stickerın sesi varsa kaldırır; sessizse null. */
    onRemoveSound: (() -> Unit)?,
    soundFile: java.io.File?,
    soundPlayer: StickerSoundPlayer,
    /** Kaynağından yeniden düzenle; kaynak saklanmadıysa (ör. WhatsApp'tan alınan) null. */
    onEdit: (() -> Unit)?,
) {
    var selected by remember { mutableStateOf(sticker.emojis) }
    var emojisOpen by remember { mutableStateOf(false) }
    /** Açık onay sorusu: (başlık, düğme, işlem). */
    var confirm by remember { mutableStateOf<Triple<Int, Int, () -> Unit>?>(null) }
    confirm?.let { (title, label, action) -> ConfirmDialog(title, label, onConfirm = { confirm = null; action() }, onDismiss = { confirm = null }) }
    AlertDialog(
        onDismissRequest = onDismiss,

        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Stickerın büyük hâli: küçük karede görünmeyen ayrıntılar (ince parçalar, kenarlar) kontrol edilebilsin
                Box {
                    StickerImage(
                        bytes,
                        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp),
                    )
                    SoundBadge(soundFile, soundPlayer, Modifier.align(Alignment.TopEnd).padding(4.dp), size = 40.dp)
                }
                // İşlemler simgeyle; adları basılı tutunca görünür
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    onEdit?.let { ActionIcon(R.drawable.ic_edit, stringResource(R.string.sticker_edit), it) }
                    for (pkg in whatsApps) {
                        val business = pkg == WhatsAppLimits.WHATSAPP_BUSINESS_PACKAGE
                        ActionIcon(
                            R.drawable.ic_send,
                            stringResource(if (business) R.string.sticker_add_alone_business else R.string.sticker_add_alone),
                            { onAddAlone(pkg) },
                            badge = if (business && whatsApps.size > 1) "B" else null,
                        )
                    }
                    ActionIcon(R.drawable.ic_move, stringResource(R.string.sticker_move), onMove)
                    onRemoveSound?.let { ActionIcon(R.drawable.ic_volume_off, stringResource(R.string.sticker_remove_sound), { confirm = Triple(R.string.sound_remove_title, R.string.sticker_remove_sound, it) }) }
                    if (StickerShare.canSaveToGallery) ActionIcon(R.drawable.ic_download, stringResource(R.string.save_to_gallery), onSave)
                }
                // Emojiler: seçilenler tek satırda, dokununca seçim ızgarası açılır
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { emojisOpen = !emojisOpen }.padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.sticker_emojis_title), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.width(8.dp))
                    Text(selected.joinToString(""), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Icon(painterResource(if (emojisOpen) R.drawable.ic_expand_less else R.drawable.ic_expand_more), contentDescription = null)
                }
                if (emojisOpen) Text(stringResource(R.string.sticker_emojis_hint), style = MaterialTheme.typography.bodySmall)
                if (emojisOpen) for (row in EMOJIS.chunked(6)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (e in row) {
                            val isOn = e in selected
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(if (isOn) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)) else Modifier)
                                    .clickable {
                                        selected = when {
                                            isOn -> selected - e
                                            selected.size < WhatsAppLimits.MAX_EMOJIS_PER_STICKER -> selected + e
                                            else -> selected.drop(1) + e
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) { Text(e, style = MaterialTheme.typography.titleLarge) }
                        }
                    }
                }
            }
        },
        // Sil solda çöp kutusu; İptal ve Tamam sağda belirgin düğmeler
        confirmButton = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { confirm = Triple(R.string.sticker_delete_title, R.string.sticker_delete, onDelete) }) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.sticker_delete), tint = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(enabled = selected.isNotEmpty(), onClick = { onEmojis(selected) }) { Text(stringResource(R.string.ok)) }
            }
        },
    )
}

/** Sticker penceresindeki işlem düğmesi: simge; adı basılı tutunca ipucu olarak görünür (ekran okuyucu da okur). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionIcon(icon: Int, label: String, onClick: () -> Unit, badge: String? = null) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        Box {
            FilledTonalIconButton(onClick = onClick) { Icon(painterResource(icon), contentDescription = label) }
            badge?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomEnd)) }
        }
    }
}
