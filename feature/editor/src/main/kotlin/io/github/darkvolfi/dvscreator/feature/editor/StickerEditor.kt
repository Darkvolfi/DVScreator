package io.github.darkvolfi.dvscreator.feature.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.os.Build
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.darkvolfi.dvscreator.core.imaging.ArgbImage
import io.github.darkvolfi.dvscreator.core.imaging.AnimationLoader
import io.github.darkvolfi.dvscreator.core.imaging.ImageLoader
import io.github.darkvolfi.dvscreator.core.imaging.Matte
import io.github.darkvolfi.dvscreator.core.imaging.StickerPipeline
import io.github.darkvolfi.dvscreator.core.webp.NativeWebp
import io.github.darkvolfi.dvscreator.core.imaging.toBitmap
import io.github.darkvolfi.dvscreator.core.imaging.toArgbImage
import io.github.darkvolfi.dvscreator.core.model.EditRecipe
import io.github.darkvolfi.dvscreator.core.model.MaskStroke
import io.github.darkvolfi.dvscreator.core.model.TextLayer
import io.github.darkvolfi.dvscreator.core.model.SoundRecipe
import io.github.darkvolfi.dvscreator.core.model.TrimRange
import io.github.darkvolfi.dvscreator.core.segmentation.BackgroundRemover
import io.github.darkvolfi.dvscreator.core.segmentation.PhotoBackgroundRemover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Hareketli kaynağın zaman çizelgesi (video ve GIF ortak): süre kırpma arayüzü için. */
private class Timeline(val durationMs: Int, val fps: Double, val thumbnails: List<ImageBitmap>)

/** Düzenleme ekranının ihtiyaç duyduğu kaynak bilgisi. */
private sealed interface SourceMeta {
    /** Kaynağın görünen (döndürülmüş) çözünürlüğü — kırpma bu koordinatlarda. */
    val width: Int
    val height: Int

    /** [timeline]: GIF'lerde süre kırpma için; fotoğrafta null. */
    class Still(override val width: Int, override val height: Int, val preview: ImageBitmap, val previewImage: ArgbImage, val timeline: Timeline? = null) : SourceMeta
    class Video(
        override val width: Int, override val height: Int,
        val durationMs: Int, val fps: Double, val thumbnails: List<ImageBitmap>,
    ) : SourceMeta {
        val timeline = Timeline(durationMs, fps, thumbnails)
    }
}

/**
 * Bir kaynağı sticker yapmadan önceki düzenleme ekranı:
 * - Kare kırpma (sürükle / iki parmakla büyüt / kaydırıcı) ya da "tamamını sığdır"
 * - Videolarda süre aralığı (en fazla 10 sn), seçili aralık döngüde oynar
 *
 * @param remaining sırada bekleyen kaynak sayısı (bu dahil); >1 ise "kalanları olduğu gibi ekle" gösterilir
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerEditor(
    uri: Uri,
    mimeType: String,
    remaining: Int,
    onConfirm: (EditRecipe) -> Unit,
    onSkip: () -> Unit,
    onAddRestAsIs: () -> Unit,
    modifier: Modifier = Modifier,
    /** Yeniden düzenlemede stickerın önceki tarifi: araçlar bu ayarlarla açılır. */
    initial: EditRecipe? = null,
) {
    val context = LocalContext.current
    val isVideo = mimeType.startsWith("video/")
    val meta by produceState<Result<SourceMeta>?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching<SourceMeta> { if (isVideo) readVideoMeta(context, uri) else readStillMeta(context, uri, mimeType) } }
            .onFailure { Log.e("StickerEditor", "kaynak açılamadı", it) }
    }
    val result = meta
    if (result == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val m = result.getOrNull()
    if (m == null) {
        Column(
            modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.editor_open_failed), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = onSkip) { Text(stringResource(if (remaining > 1) R.string.editor_skip else R.string.cancel)) }
        }
        return
    }

    val initCrop = initial?.crop
    var cropMode by remember(uri) {
        mutableStateOf(
            when {
                initial == null -> CropMode.SQUARE
                initCrop == null -> CropMode.FIT
                initCrop.right - initCrop.left == initCrop.bottom - initCrop.top -> CropMode.SQUARE
                else -> CropMode.FREE
            },
        )
    }
    var crop by remember(uri) {
        mutableStateOf(initCrop?.let { CropFrame(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) } ?: CropFrame.largestSquare(m.width, m.height))
    }
    // Kırpmaya elle dokunulmadıysa kesimde çerçeve konunun etrafına oturur (bkz. subjectFrame); yeniden düzenlemede önceki çerçeve korunur
    var cropTouched by remember(uri) { mutableStateOf(initial != null) }
    var range by remember(uri) { mutableStateOf<ClosedFloatingPointRange<Float>?>(initial?.trim?.let { it.startMs.toFloat()..it.endMs.toFloat() }) }
    var player by remember(uri) { mutableStateOf<VideoView?>(null) }
    var media by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    // VideoView.seekTo önceki anahtar kareye atlar (saniyeler önce olabilir); Android 8+ tam ana atla
    fun seekPlayer(ms: Float) {
        val mp = media
        if (mp != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) mp.seekTo(ms.roundToLong(), MediaPlayer.SEEK_CLOSEST)
        else player?.seekTo(ms.roundToInt())
    }
    var removeBackground by remember(uri) { mutableStateOf(initial?.removeBackground ?: false) }
    var tool by remember(uri) { mutableStateOf(EditorTool.CROP) }
    // "Kes" sekmesine dönünce son kullanılan kesme aracı seçili gelir
    var cutTool by remember(uri) { mutableStateOf(EditorTool.LASSO) }
    var strokes by remember(uri) { mutableStateOf(initial?.strokes.orEmpty()) }
    var redo by remember(uri) { mutableStateOf<List<MaskStroke>>(emptyList()) }
    var brush by remember(uri) { mutableStateOf(DEFAULT_BRUSH) }
    // Kement seçimi (kaynağa göre 0..1 çokgen) ve sihirli değnek ayarları
    var selection by remember(uri) { mutableStateOf(initial?.selection) }
    // Kement konuya otursun (yapay zekâ seçimin içinde konuyu bulur); kapalıysa tam çizilen yerden kesilir
    var snapSelection by remember(uri) { mutableStateOf(initial?.let { it.selection == null || it.snapSelection } ?: true) }
    var wandTolerance by remember(uri) { mutableStateOf(DEFAULT_WAND_TOLERANCE) }
    var wandRestore by remember(uri) { mutableStateOf(false) }
    // Kesim var mı: otomatik arka plan ya da kement → önizleme kesilmiş kareyi gösterir
    val cutting = removeBackground || selection != null
    // Model gerekiyor mu (EditRecipe.usesModel ile aynı kural)
    val useModel = removeBackground || (selection != null && snapSelection)
    val base = initial ?: EditRecipe()
    var rotation by remember(uri) { mutableStateOf(base.rotationDegrees) }
    var margin by remember(uri) { mutableStateOf(base.marginPx) }
    var outline by remember(uri) { mutableStateOf(base.outlinePx) }
    var outlineColor by remember(uri) { mutableStateOf(base.outlineArgb) }
    var texts by remember(uri) { mutableStateOf(base.texts) }
    var sound by remember(uri) { mutableStateOf(base.sound) }
    var selectedText by remember(uri) { mutableStateOf<Int?>(null) }
    // Açık yazı penceresi: -1 yeni yazı, ≥0 düzenlenen yazı
    var textDialog by remember(uri) { mutableStateOf<Int?>(null) }
    var emojiDialog by remember(uri) { mutableStateOf(false) }
    val maxMs = AnimationLoader.MAX_DURATION_MS.toFloat()
    val video = m as? SourceMeta.Video
    val timeline = video?.timeline ?: (m as? SourceMeta.Still)?.timeline
    val currentRange = timeline?.let { range ?: (0f..min(it.durationMs.toFloat(), maxMs)) }
    val latestRange by rememberUpdatedState(currentRange)

    // Videoda silgi / arka plan önizlemesi oynayan video üzerinde değil, seçilen aralığın ilk karesinde yapılır;
    // izler sticker üretilirken her kareye uygulanır
    // Kırpmada yakınlaştırma: görünüm = merkez + (içerik - merkez) × ölçek + kayma. Video oynatıcı dönüştürülemediği
    // için yakınlaştırılınca videoda da duran kare gösterilir
    var cropScale by remember(uri) { mutableStateOf(1f) }
    var cropPan by remember(uri) { mutableStateOf(Offset.Zero) }
    var previewPx by remember { mutableStateOf(0f) }
    val needFrame = video != null && (tool != EditorTool.CROP || cutting || cropScale > 1f)
    val frameMs = ((currentRange?.start ?: 0f) / 100f).roundToInt() * 100
    val videoFrame by produceState<StillFrame?>(null, uri, needFrame, frameMs) {
        if (!needFrame) return@produceState
        delay(300)   // aralık sürüklenirken her adımda kare okuma
        value = withContext(Dispatchers.IO) { runCatching { readVideoFrame(context, uri, frameMs) }.getOrNull() } ?: value
    }
    // remember: her çizimde yeni nesne olursa aşağıdaki işler (arka plan kaldırma) durmadan yeniden başlar
    val frame: StillFrame? = remember(m, videoFrame) { (m as? SourceMeta.Still)?.let { StillFrame(it.previewImage, it.preview) } ?: videoFrame }
    // Kesimin (arka plan kaldırma ve/veya kement) sonucu hemen gösterilir (önizleme çözünürlüğünde ~1 sn).
    // Seçim değişirken eski sonuç yenisi hazır olana dek kalır (titremesin)
    val mattedFrame by produceState<StillFrame?>(null, useModel, selection, snapSelection, frame) {
        val f = frame
        if (!cutting || f == null) { value = null; return@produceState }
        value = withContext(Dispatchers.Default) {
            runCatching {
                // Fotoğrafta sticker üretimiyle aynı girdi boyutu (cihaza göre 512 / 1024); hareketli kaynakta 512
                val cut = if (useModel) (if (timeline == null) PhotoBackgroundRemover.open(context) else BackgroundRemover.open(context)).use { cutOf(f.image, it.matte(), selection, snapSelection) }
                else cutOf(f.image, null, selection, snap = false)
                StillFrame(cut, cut.toBitmap().asImageBitmap())
            }.getOrNull()
        }
    }
    val mattedPreview = mattedFrame?.bitmap
    // Konunun kutusu (kaynağa göre 0..1): kesilmiş kareden ve hareketlide önizleme karelerinin birleşiminden
    val stillBounds = remember(mattedFrame) { mattedFrame?.image?.let(::alphaBounds) }
    var animBounds by remember(uri) { mutableStateOf<FloatArray?>(null) }
    val subject = if (cutting) unionBounds(stillBounds, animBounds) else null
    // Kesim varken ve kırpmaya elle dokunulmadıysa çerçeve konunun etrafına oturur: sticker kenardan kesilmez, konu büyük görünür
    LaunchedEffect(cutting, subject?.toList()) {
        if (cropTouched) return@LaunchedEffect
        if (subject != null) {
            cropMode = CropMode.FREE
            crop = subjectFrame(subject, m.width, m.height)
        } else if (!cutting) {
            cropMode = CropMode.SQUARE
            crop = CropFrame.largestSquare(m.width, m.height)
        }
    }
    // Fırça izleri ve sihirli değnek uygulanmış önizleme (sticker üretimiyle aynı kod). Değnek bölge doldurduğu için
    // GPU'da çizilemez; [EditedFrame.strokeCount]'tan sonraki izleri MaskCanvas hesap bitene dek GPU'da çizer
    val editedFrame by produceState<EditedFrame?>(null, frame, mattedFrame, strokes) {
        val f = frame
        // Kesim hesaplanırken kesilmemiş kareyle hesaplama: bir an kesilmemiş görüntü yanıp sönmesin
        if (f == null || strokes.isEmpty() || (cutting && mattedFrame == null)) { value = null; return@produceState }
        val auto = mattedFrame?.image
        val drawn = strokes
        value = withContext(Dispatchers.Default) {
            runCatching {
                val out = Matte.of(auto?.let { a -> Matte { _, _ -> a } }, drawn)!!.apply(f.image, Matte.Region.FULL)
                EditedFrame(out.toBitmap().asImageBitmap(), drawn.size)
            }.getOrNull()
        } ?: value
    }

    // Hareketli önizleme: GIF her zaman, video yalnızca arka plan kaldırılınca (aksi hâlde video oynatıcı oynar).
    // Arka plan kaldırılınca kareler tek tek işlenir; hazır olanlar döngüde oynar.
    val animStart = ((currentRange?.start ?: 0f) / 100f).roundToInt() * 100
    val animEnd = ((currentRange?.endInclusive ?: 0f) / 100f).roundToInt() * 100
    val wantAnim = timeline != null && (video == null || cutting)
    val rawAnim by produceState<List<AnimFrame>?>(null, uri, wantAnim, useModel, animStart, animEnd) {
        if (!wantAnim) { value = null; return@produceState }
        delay(300)   // aralık sürüklenirken her adımda okuma
        val maxFrames = if (useModel) MATTED_PREVIEW_FRAMES else ANIM_PREVIEW_FRAMES
        value = withContext(Dispatchers.IO) {
            runCatching {
                val raw = if (video != null) readVideoPreview(context, uri, animStart, animEnd, maxFrames)
                else AnimationLoader(context).readGifPreview(uri, animStart, animEnd, ANIM_PREVIEW_SIDE, maxFrames)
                raw.map { (bmp, ms) -> bmp.asImageBitmap().let { AnimFrame(it, it, ms) } }
            }.getOrNull()
        }
    }
    var mattedAnim by remember(uri) { mutableStateOf<List<AnimFrame>>(emptyList()) }
    LaunchedEffect(rawAnim, useModel, selection, snapSelection, mattedFrame != null) {
        mattedAnim = emptyList()
        animBounds = null
        val raw = rawAnim
        // İlk kare bitmeden başlama: aynı anda iki model işlemciyi paylaşmasın
        if (!cutting || raw == null || mattedFrame == null) return@LaunchedEffect
        val remover = if (!useModel) null
        else withContext(Dispatchers.Default) { runCatching { BackgroundRemover.open(context) }.getOrNull() } ?: return@LaunchedEffect
        try {
            val auto = remover?.matte()
            for (f in raw) {
                val done = withContext(Dispatchers.Default) {
                    runCatching {
                        val image = f.original.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).toArgbImage()
                        val cut = cutOf(image, auto, selection, snapSelection)
                        animBounds = unionBounds(animBounds, alphaBounds(cut))
                        AnimFrame(cut.toBitmap().asImageBitmap(), f.original, f.durationMs)
                    }.getOrNull()
                } ?: break
                mattedAnim = mattedAnim + done
            }
        } finally {
            remover?.close()
        }
    }
    // Silgi araçlarında görüntü durur (hareketli kareye çizilmez); izler yine her kareye uygulanır
    val playing: List<AnimFrame>? = when {
        tool != EditorTool.CROP -> null
        cutting -> mattedAnim.takeIf { it.size >= 2 }
        else -> rawAnim?.takeIf { it.size >= 2 }
    }
    var animIndex by remember(uri) { mutableStateOf(0) }
    LaunchedEffect(playing) {
        val p = playing ?: return@LaunchedEffect
        while (true) {
            val i = animIndex % p.size
            delay(p[i].durationMs.toLong().coerceAtLeast(20))
            animIndex = (i + 1) % p.size
        }
    }
    val animFrame = playing?.let { it[animIndex % it.size] }
    // Yazı aracındaki "son hâl": sticker üretimiyle aynı kod (kırpma, maske, silgi, kenar boşluğu, döndürme, dış çizgi)
    val previewRecipe = EditRecipe(
        crop = if (cropMode != CropMode.FIT) crop.toCropRect() else null, rotationDegrees = rotation, marginPx = margin,
        strokes = strokes, outlinePx = outline, outlineArgb = outlineColor,
    )
    val finalCanvas by produceState<ImageBitmap?>(null, tool == EditorTool.TEXT, frame, mattedFrame, previewRecipe) {
        val f = frame
        if (tool != EditorTool.TEXT || f == null || (cutting && mattedFrame == null)) return@produceState
        delay(80)   // kaydırıcı sürüklenirken her adımda yeniden çizme
        value = withContext(Dispatchers.Default) { runCatching { renderFinal(f.image, mattedFrame?.image, previewRecipe, m.width) }.getOrNull() }
    }

    // Videoda önizlemeyi seçili aralıkta döngüde tut
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        // Başa atlanınca konum anahtar kare yüzünden başlangıcın biraz öncesine düşebilir: aynı başlangıca tekrar
        // tekrar atlamak videoyu dondurur, o yüzden ancak başlangıç değişince yeniden atlanır
        var seekedStart = -1f
        while (true) {
            delay(40)
            val r = latestRange ?: continue
            val pos = p.currentPosition
            if (pos >= r.endInclusive || (pos < r.start - 250 && r.start != seekedStart) || !p.isPlaying) {
                seekPlayer(r.start)
                seekedStart = r.start
                if (!p.isPlaying) p.start()
            }
        }
    }

    Column(modifier.fillMaxSize()) {
    // Yatayda (tablet, yan çevrilmiş telefon) önizleme solda, araçlar sağda: alt alta dizilince kare önizleme
    // ekrana sığmıyor, araçlara uzun kaydırmayla ulaşılıyordu
    BoxWithConstraints(Modifier.weight(1f)) {
    val wide = maxWidth > maxHeight && maxWidth >= WIDE_MIN_WIDTH
    val preview: @Composable (Modifier) -> Unit = { boxModifier ->
        // Önizleme: kare alan içinde kaynağın en-boy oranında kutu; kırpma çerçevesi aynı kutunun üzerinde
        Box(
            boxModifier.background(Color.Black).clipToBounds()
                .onSizeChanged { previewPx = it.width.toFloat() }
                .then(if (tool != EditorTool.CROP) Modifier else Modifier.pointerInput(Unit) {
                    // Initial: tek parmak çerçeveye kalır, iki parmak ondan önce yakalanır
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val newScale = (cropScale * event.calculateZoom()).coerceIn(1f, MAX_CROP_ZOOM)
                                val c = event.calculateCentroid(useCurrent = true) - Offset(size.width / 2f, size.height / 2f)
                                cropPan = clampPan((cropPan - c) * (newScale / cropScale) + c + event.calculatePan(), newScale, size.width.toFloat())
                                cropScale = newScale
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }),
            contentAlignment = Alignment.Center,
        ) {
            if (tool == EditorTool.TEXT) {
                // Yazı aracı: stickerın son hâli
                val canvas = finalCanvas
                if (canvas != null) {
                    StickerPreview(
                        canvas = canvas, texts = texts, selected = selectedText, onSelect = { selectedText = it },
                        onChange = { i, t -> texts = texts.toMutableList().also { l -> l[i] = t } },
                        modifier = Modifier.fillMaxSize().checkerboard(),
                    )
                } else {
                    CircularProgressIndicator()
                }
            } else {
            val ratio = m.width.toFloat() / m.height
            val viewScale = if (tool == EditorTool.CROP) cropScale else 1f
            val viewPan = if (tool == EditorTool.CROP) cropPan else Offset.Zero
            Box(
                Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f).graphicsLayer {
                    scaleX = viewScale; scaleY = viewScale
                    translationX = viewPan.x; translationY = viewPan.y
                    rotationZ = rotation.toFloat()
                },
            ) {
                when {
                    m is SourceMeta.Still || needFrame -> {
                        // Oynayan karede izler GPU'da çizilir; duran karede izler (değnek dahil) işlenmiş önizlemededir
                        val edited = editedFrame.takeIf { animFrame == null }
                        val shown = animFrame?.bitmap ?: edited?.bitmap ?: if (cutting) mattedPreview else frame?.bitmap
                        val original = animFrame?.original ?: frame?.bitmap
                        if (shown != null && original != null) {
                            val transparent = cutting || strokes.isNotEmpty()
                            MaskCanvas(
                                base = shown, original = original, strokes = strokes, appliedStrokes = edited?.strokeCount ?: 0,
                                selection = selection, tool = tool, brush = brush,
                                onStroke = { strokes = strokes + it; redo = emptyList() },
                                onWand = { x, y ->
                                    strokes = strokes + MaskStroke(wandRestore, 0f, listOf(x, y), wandTolerance = wandTolerance)
                                    redo = emptyList()
                                },
                                onSelection = { selection = it },
                                modifier = Modifier.fillMaxSize().then(if (transparent) Modifier.checkerboard() else Modifier),
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    else -> AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                setVideoURI(uri)
                                setOnPreparedListener { mp ->
                                    mp.setVolume(0f, 0f)   // sticker'da ses yok
                                    start()
                                    media = mp
                                    player = this
                                }
                            }
                        },
                        // Bırakılan oynatıcıya dokunulmasın (serbest bırakılmış MediaPlayer hata verir)
                        onRelease = { player = null; media = null; it.stopPlayback() },
                    )
                }
                if (cropMode != CropMode.FIT && tool == EditorTool.CROP) {
                    CropOverlay(crop, m.width, m.height, square = cropMode == CropMode.SQUARE, viewScale = viewScale, onChange = { crop = it; cropTouched = true }, modifier = Modifier.fillMaxSize())
                }
            }
            }
        }
    }

    val tools: @Composable ColumnScope.() -> Unit = {
        // Araçlar üç sekmede: Kırp (çerçeve, döndür, süre) · Kes (arka plan, kement, değnek, fırça) · Süsle (yazı, kenar, boşluk)
        val group = when (tool) {
            EditorTool.CROP -> ToolGroup.CROP
            EditorTool.TEXT -> ToolGroup.STYLE
            else -> ToolGroup.CUT
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ToolGroup.entries.forEachIndexed { i, g ->
                SegmentedButton(
                    selected = group == g,
                    onClick = { tool = when (g) { ToolGroup.CROP -> EditorTool.CROP; ToolGroup.CUT -> cutTool; ToolGroup.STYLE -> EditorTool.TEXT } },
                    shape = SegmentedButtonDefaults.itemShape(i, ToolGroup.entries.size),
                    label = { Text(stringResource(g.label)) },
                )
            }
        }

        when (group) {
            ToolGroup.CROP -> {
                rawAnim?.let { raw ->
                    if (cutting && mattedAnim.size < raw.size) {
                        Text(
                            stringResource(R.string.editor_anim_preparing, mattedAnim.size, raw.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = cropMode == CropMode.SQUARE,
                            onClick = { cropMode = CropMode.SQUARE; crop = crop.squared(m.width, m.height); cropTouched = true },
                            label = { Text(stringResource(R.string.editor_mode_square)) },
                        )
                        FilterChip(selected = cropMode == CropMode.FREE, onClick = { cropMode = CropMode.FREE; cropTouched = true }, label = { Text(stringResource(R.string.editor_mode_free)) })
                        FilterChip(selected = cropMode == CropMode.FIT, onClick = { cropMode = CropMode.FIT; cropTouched = true }, label = { Text(stringResource(R.string.editor_mode_fit)) })
                    }
                    Spacer(Modifier.width(8.dp))
                    val rotateLabel = stringResource(R.string.editor_rotate)
                    OutlinedIconButton(onClick = { rotation = (rotation + 90) % 360; cropScale = 1f; cropPan = Offset.Zero }, modifier = Modifier.semantics { contentDescription = rotateLabel }) {
                        Text("↻", style = MaterialTheme.typography.titleLarge)
                    }
                }
                if (cropMode == CropMode.FIT) {
                    Text(stringResource(R.string.editor_fit_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.editor_crop_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Seçilen alanı ekrana doldurur (sonuç değişmez); yakınlaştırılmışsa tüm fotoğrafa döner
                    val zoomed = cropScale > 1f
                    val focusScale = frameFocusScale(crop, m.width, m.height, rotation)
                    FilledTonalButton(
                        enabled = zoomed || focusScale > 1.05f,
                        onClick = {
                            if (zoomed) {
                                cropScale = 1f
                                cropPan = Offset.Zero
                            } else {
                                cropScale = focusScale
                                cropPan = clampPan(frameFocusPan(crop, m.width, m.height, rotation, focusScale, previewPx), focusScale, previewPx)
                            }
                        },
                    ) { Text(stringResource(if (zoomed) R.string.editor_crop_show_all else R.string.editor_crop_zoom)) }
                }

                if (timeline != null && currentRange != null) {
                    Text(stringResource(R.string.editor_trim_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    // Küçük resim şeridi: hangi anı seçtiğini görmek için
                    Row(Modifier.fillMaxWidth().height(48.dp).clipToBounds()) {
                        for (thumb in timeline.thumbnails) {
                            Image(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).height(48.dp))
                        }
                    }
                    RangeSlider(
                        value = currentRange,
                        valueRange = 0f..timeline.durationMs.toFloat(),
                        onValueChange = { new ->
                            val next = constrain(currentRange, new, maxMs, MIN_MS.toFloat())
                            range = next
                            // Hangi tutamaç hareket ettiyse o ana atla (bitişte, bitişten hemen önceki an)
                            val seekTo = if (new.start != currentRange.start) next.start else next.endInclusive - 300f
                            seekPlayer(seekTo.coerceAtLeast(next.start))
                        },
                    )
                    val selMs = (currentRange.endInclusive - currentRange.start).roundToInt()
                    Text(
                        stringResource(R.string.trim_selection, sec(currentRange.start), sec(currentRange.endInclusive), sec(selMs.toFloat())),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (selMs > LONG_CLIP_MS) {
                        Text(stringResource(R.string.trim_hint_long), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            ToolGroup.CUT -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.editor_remove_bg), style = MaterialTheme.typography.titleSmall)
                        val hint = if (timeline != null && currentRange != null) {
                            val selMs = (currentRange.endInclusive - currentRange.start).roundToInt()
                            val frames = (selMs * plannedFps(selMs, timeline, video != null, useModel) / 1000).roundToInt()
                            stringResource(R.string.editor_remove_bg_hint_video, (frames * SECONDS_PER_MATTE_FRAME).roundToInt().coerceAtLeast(1))
                        } else stringResource(R.string.editor_remove_bg_hint)
                        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = removeBackground, onCheckedChange = { removeBackground = it })
                }
                // GIF ve videoda kesimler her kareye uygulanır
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((t, label) in CUT_TOOLS) {
                        FilterChip(selected = tool == t, onClick = { tool = t; cutTool = t }, label = { Text(stringResource(label)) })
                    }
                }
                when (tool) {
                    EditorTool.LASSO -> {
                        Text(stringResource(R.string.editor_lasso_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // Araç değil, kementin ayarı: araç çipleriyle karışmasın diye açma-kapama anahtarı
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.editor_lasso_snap), style = MaterialTheme.typography.bodyMedium)
                                Text(stringResource(R.string.editor_lasso_snap_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(checked = snapSelection, onCheckedChange = { snapSelection = it })
                        }
                        if (selection != null) {
                            TextButton(onClick = { selection = null }) { Text(stringResource(R.string.editor_clear_selection)) }
                        }
                    }
                    EditorTool.WAND -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !wandRestore, onClick = { wandRestore = false }, label = { Text(stringResource(R.string.editor_tool_erase)) })
                            FilterChip(selected = wandRestore, onClick = { wandRestore = true }, label = { Text(stringResource(R.string.editor_tool_restore)) })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.editor_wand_tolerance), style = MaterialTheme.typography.bodySmall)
                            Slider(value = wandTolerance, valueRange = MIN_WAND_TOLERANCE..MAX_WAND_TOLERANCE, onValueChange = { wandTolerance = it }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                        }
                        Text(stringResource(R.string.editor_wand_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.editor_brush), style = MaterialTheme.typography.bodySmall)
                            Slider(value = brush, valueRange = MIN_BRUSH..MAX_BRUSH, onValueChange = { brush = it }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                        }
                        Text(stringResource(R.string.editor_erase_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // Hep görünür: yalnızca çizimden sonra çıkınca fark edilmiyordu
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StrokeButton(R.drawable.ic_undo, R.string.editor_undo, strokes.isNotEmpty()) { redo = redo + strokes.last(); strokes = strokes.dropLast(1) }
                    StrokeButton(R.drawable.ic_clear, R.string.editor_clear_strokes, strokes.isNotEmpty()) { redo = emptyList(); strokes = emptyList() }
                    StrokeButton(R.drawable.ic_redo, R.string.editor_redo, redo.isNotEmpty()) { strokes = strokes + redo.last(); redo = redo.dropLast(1) }
                }
            }

            ToolGroup.STYLE -> {
                Text(stringResource(R.string.text_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(modifier = Modifier.weight(1f), onClick = { textDialog = -1 }) { Text(stringResource(R.string.text_add)) }
                    Button(modifier = Modifier.weight(1f), onClick = { emojiDialog = true }) { Text(stringResource(R.string.text_add_emoji)) }
                }
                selectedText?.let { i ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { textDialog = i }) { Text(stringResource(R.string.text_edit)) }
                        TextButton(onClick = { texts = texts.filterIndexed { j, _ -> j != i }; selectedText = null }) { Text(stringResource(R.string.text_delete)) }
                    }
                }
                selectedText?.let { i -> texts.getOrNull(i) }?.let { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.text_angle), style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = t.rotationDegrees, valueRange = -180f..180f,
                            // Düz konuma kolay dönsün
                            onValueChange = { v -> texts = texts.toMutableList().also { l -> l[selectedText!!] = t.copy(rotationDegrees = if (abs(v) < 4f) 0f else v) } },
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.text_size), style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = t.sizeFraction, valueRange = MIN_TEXT_SIZE..MAX_TEXT_SIZE,
                            onValueChange = { v -> texts = texts.toMutableList().also { l -> l[selectedText!!] = t.copy(sizeFraction = v) } },
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                    }
                }
                // Dış çizgi (klasik beyaz sticker kenarı)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.editor_outline), style = MaterialTheme.typography.bodySmall)
                    Slider(value = outline.toFloat(), valueRange = 0f..MAX_OUTLINE.toFloat(), steps = MAX_OUTLINE - 1, onValueChange = { outline = it.roundToInt() }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    for (c in listOf(0xFFFFFFFF.toInt(), 0xFF000000.toInt())) {
                        Box(
                            Modifier.padding(start = 6.dp).size(28.dp).clip(CircleShape).background(Color(c))
                                .border(if (c == outlineColor) 3.dp else 1.dp, if (c == outlineColor) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                                .clickable { outlineColor = c },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.editor_margin), style = MaterialTheme.typography.bodySmall)
                    Slider(value = margin.toFloat(), valueRange = 0f..MAX_MARGIN.toFloat(), steps = MAX_MARGIN / 4 - 1, onValueChange = { margin = it.roundToInt() }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                }
                SoundSection(
                    source = uri,
                    isVideo = isVideo,
                    videoSelectionMs = currentRange?.let { (it.endInclusive - it.start).roundToInt() },
                    sound = sound,
                    onSound = { sound = it },
                    autoVideoSound = initial == null,
                )
            }
        }
        if (emojiDialog) {
            EmojiDialog(
                onPick = { e -> texts = texts + newEmojiLayer(e); selectedText = texts.lastIndex; emojiDialog = false },
                onDismiss = { emojiDialog = false },
            )
        }
        textDialog?.let { index ->
            TextDialog(
                initial = texts.getOrNull(index) ?: newTextLayer(),
                onDone = { t ->
                    if (index >= 0) texts = texts.toMutableList().also { it[index] = t }
                    else { texts = texts + t; selectedText = texts.lastIndex }
                    textDialog = null
                },
                onDismiss = { textDialog = null },
            )
        }
    }

    val title = stringResource(R.string.editor_title)
    if (wide) {
        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                preview(Modifier.weight(1f).aspectRatio(1f, matchHeightConstraintsFirst = true))
            }
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { tools() }
        }
    } else {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            preview(Modifier.fillMaxWidth().aspectRatio(1f))
            tools()
        }
    }
    }

    // Ana işlem her sekmede görünür: kaydırılan alanın dışında, ekranın altında sabit
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (remaining > 1) {
            TextButton(onClick = onAddRestAsIs) { Text(stringResource(R.string.editor_add_rest, remaining)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Sırada başka dosya varsa yalnızca bunu geçer; yoksa düzenlemeden çıkar
            OutlinedButton(onClick = onSkip) { Text(stringResource(if (remaining > 1) R.string.editor_skip else R.string.cancel)) }
            Button(modifier = Modifier.weight(1f), onClick = {
                onConfirm(
                    EditRecipe(
                        crop = if (cropMode != CropMode.FIT) crop.toCropRect() else null,
                        trim = currentRange?.let { TrimRange(it.start.roundToInt(), it.endInclusive.roundToInt()) },
                        removeBackground = removeBackground,
                        selection = selection,
                        snapSelection = snapSelection,
                        strokes = strokes,
                        texts = texts,
                        rotationDegrees = rotation,
                        marginPx = margin,
                        outlinePx = outline,
                        outlineArgb = outlineColor,
                        sound = sound,
                        sharpen = base.sharpen,
                    ),
                )
            }) { Text(stringResource(R.string.editor_confirm)) }
        }
    }
    }
}

/**
 * Seçimi [minMs]..[maxMs] uzunlukta tutar. Seçim çok uzarsa diğer tutamaç sürükleneni takip eder;
 * çok kısalırsa sürüklenen tutamaç en kısa uzunlukta durur.
 */
internal fun constrain(
    old: ClosedFloatingPointRange<Float>,
    new: ClosedFloatingPointRange<Float>,
    maxMs: Float,
    minMs: Float,
): ClosedFloatingPointRange<Float> {
    var start = new.start
    var end = new.endInclusive
    val startMoved = start != old.start
    if (end - start > maxMs) {
        if (startMoved) end = start + maxMs else start = end - maxMs
    }
    if (end - start < minMs) {
        if (startMoved) start = end - minMs else end = start + minMs
    }
    return start..end
}

/** Düzenleyicinin üç sekmesi. */
private enum class ToolGroup(val label: Int) {
    CROP(R.string.editor_tool_crop),
    CUT(R.string.editor_group_cut),
    STYLE(R.string.editor_group_style),
}

/** "Kes" sekmesindeki araçlar ve adları. */
private val CUT_TOOLS = listOf(
    EditorTool.LASSO to R.string.editor_tool_lasso,
    EditorTool.WAND to R.string.editor_tool_wand,
    EditorTool.ERASE to R.string.editor_tool_erase,
    EditorTool.RESTORE to R.string.editor_tool_restore,
)

/** Üç düğme tek satıra sığsın diye simge üstte, yazı altta. */
@Composable
private fun RowScope.StrokeButton(icon: Int, label: Int, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(
        onClick, Modifier.weight(1f).fillMaxHeight(), enabled = enabled,
        shape = MaterialTheme.shapes.medium, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), contentDescription = null)
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}

/** Yakınlaştırılan görüntü önizleme kutusunun dışına boş alan bırakmasın. */
private fun clampPan(pan: Offset, scale: Float, boxPx: Float): Offset {
    val limit = boxPx * (scale - 1f) / 2f
    return Offset(pan.x.coerceIn(-limit, limit), pan.y.coerceIn(-limit, limit))
}

/** Çerçeveyi kutunun %90'ına dolduran ölçek: uzun kenarı kaynağın uzun kenarına oranla. */
private fun frameFocusScale(crop: CropFrame, sourceW: Int, sourceH: Int, rotation: Int): Float {
    val quarter = rotation % 180 != 0
    val shownW = if (quarter) crop.height else crop.width
    val shownH = if (quarter) crop.width else crop.height
    return (0.9f * max(sourceW, sourceH) / max(shownW, shownH)).coerceIn(1f, MAX_CROP_ZOOM)
}

/** Çerçevenin merkezini kutunun ortasına getiren kayma (döndürme hesaba katılır). */
private fun frameFocusPan(crop: CropFrame, sourceW: Int, sourceH: Int, rotation: Int, scale: Float, boxPx: Float): Offset {
    val k = boxPx / max(sourceW, sourceH)
    val x = ((crop.left + crop.right) / 2 - sourceW / 2f) * k
    val y = ((crop.top + crop.bottom) / 2 - sourceH / 2f) * k
    val turned = when (rotation) {
        90 -> Offset(-y, x)
        180 -> Offset(-x, -y)
        270 -> Offset(y, -x)
        else -> Offset(x, y)
    }
    return turned * -scale
}

private const val MAX_CROP_ZOOM = 8f
/** Bundan geniş ve yatay alanda önizleme ile araçlar yan yana. */
private val WIDE_MIN_WIDTH = 560.dp
private const val MIN_MS = 500
/** Bu süreden uzun seçimde "daha az net olabilir" uyarısı (500 KB sınırına sığmak için kalite düşer). */
private const val LONG_CLIP_MS = 6000
private const val THUMBNAILS = 8
private const val PREVIEW_LONG_SIDE = 1080

/** Kenar boşluğu üst sınırı (px, 512 tuvalde) — StickerPipeline.MAX_MARGIN ile aynı. */
private const val MAX_MARGIN = 32
/** Dış çizgi üst sınırı (px, 512 tuvalde); varsayılan kenar boşluğu 16 olduğundan kesilmez. */
private const val MAX_OUTLINE = 14

/** Fırça yarıçapı, kaynak genişliğine oranla. */
private const val DEFAULT_BRUSH = 0.04f
private const val MIN_BRUSH = 0.008f
private const val MAX_BRUSH = 0.15f

/** Sihirli değnek renk toleransı (kanal başına, 0..1). */
private const val DEFAULT_WAND_TOLERANCE = 0.12f
private const val MIN_WAND_TOLERANCE = 0.02f
private const val MAX_WAND_TOLERANCE = 0.4f

/** Telefonda ölçülen: kare başına model ~0.7 sn + ön/son işlem (agents/raporlar). */
private const val SECONDS_PER_MATTE_FRAME = 0.8

/** Hareketli önizleme: uzun kenar (px) ve kare sınırı (bellek); arka plan kaldırılınca her kare ~0.7 sn. */
private const val ANIM_PREVIEW_SIDE = 360
private const val ANIM_PREVIEW_FRAMES = 60
private const val MATTED_PREVIEW_FRAMES = 16

/** Şeffaf alanları göstermek için dama deseni. */
private fun Modifier.checkerboard(): Modifier = drawBehind {
    val cell = 12.dp.toPx()
    val cols = (size.width / cell).toInt() + 1
    val rows = (size.height / cell).toInt() + 1
    drawRect(Color(0xFFFFFFFF))
    // Son satır / sütundaki kareler alanın dışına taşmasın
    clipRect {
        for (y in 0 until rows) for (x in 0 until cols) {
            if ((x + y) % 2 == 0) drawRect(Color(0xFFDDDDDD), Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}

private fun sec(ms: Float) = String.format(Locale.ROOT, "%.1f", ms / 1000f)

/**
 * Fotoğraf / GIF (ilk kare). Kırpma koordinatları ORİJİNAL (EXIF yönü uygulanmış) çözünürlükte —
 * kalite hattı ([io.github.darkvolfi.dvscreator.core.imaging.StickerPipeline]) aynı uzayı bekler.
 */
private fun readStillMeta(context: Context, uri: Uri, mimeType: String): SourceMeta.Still {
    val loaded = ImageLoader(context.contentResolver).load(uri, longSide = PREVIEW_LONG_SIDE)
    val w = (loaded.image.width / loaded.scale).roundToInt()
    val h = (loaded.image.height / loaded.scale).roundToInt()
    val timeline = if (mimeType == "image/gif") {
        runCatching { AnimationLoader(context).readGifInfo(uri) }.getOrNull()
            ?.takeIf { it.durationMs > 0 }
            ?.let { g -> Timeline(g.durationMs, g.fps, g.thumbnails.map { it.asImageBitmap() }) }
    } else null
    return SourceMeta.Still(w, h, loaded.image.toBitmap().asImageBitmap(), loaded.image, timeline)
}

/** Seçilen aralıkta çıkarılacak kare hızı: video planlanan hıza indirilir, GIF kendi kareleriyle kalır (en fazla MAX_FRAMES kare).
 *  Arka plan silinirken en fazla [AnimationLoader.MATTED_MAX_FPS] (AnimationLoader.load ile aynı kural). */
private fun plannedFps(selMs: Int, timeline: Timeline, isVideo: Boolean, removeBackground: Boolean): Double {
    val fps = if (isVideo) AnimationLoader.plannedFps(selMs, timeline.fps)
    else minOf(timeline.fps, AnimationLoader.MAX_FRAMES * 1000.0 / selMs.coerceAtLeast(1))
    return if (removeBackground) minOf(fps, AnimationLoader.MATTED_MAX_FPS) else fps
}

private fun readVideoMeta(context: Context, uri: Uri): SourceMeta.Video {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val info = AnimationLoader.readVideoInfo(retriever)
        val thumbs = (0 until THUMBNAILS).mapNotNull { i ->
            val us = (info.durationMs * (i + 0.5) / THUMBNAILS * 1000).toLong()
            val bmp: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
            } else {
                retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { Bitmap.createScaledBitmap(it, 96, 96 * it.height / it.width, true) }
            }
            bmp?.asImageBitmap()
        }
        return SourceMeta.Video(info.displayWidth, info.displayHeight, info.durationMs, info.fps, thumbs)
    } finally {
        retriever.release()
    }
}

/** Silgi / arka plan önizlemesi için hareketsiz kare: işlenecek pikseller ve gösterilecek bitmap. */
private class StillFrame(val image: ArgbImage, val bitmap: ImageBitmap)

/** Fırça izleri ve değnek uygulanmış önizleme; [strokeCount]: hesaba katılan iz sayısı (sonrakiler GPU'da çizilir). */
private class EditedFrame(val bitmap: ImageBitmap, val strokeCount: Int)

/** Otomatik maske ([auto]) ve/veya kement ([selection]) ile kesilmiş kare; ikisi de yoksa kare olduğu gibi. */
/** Görünür (alfa ≥ [SUBJECT_ALPHA]) piksellerin kutusu, görüntüye göre 0..1 (sol, üst, sağ, alt); hiç yoksa null. */
private fun alphaBounds(image: ArgbImage): FloatArray? {
    var l = image.width; var t = image.height; var r = -1; var b = -1
    for (y in 0 until image.height) for (x in 0 until image.width) {
        if ((image.pixels[y * image.width + x] ushr 24) < SUBJECT_ALPHA) continue
        if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
    }
    if (r < 0) return null
    return floatArrayOf(l.toFloat() / image.width, t.toFloat() / image.height, (r + 1f) / image.width, (b + 1f) / image.height)
}

private fun unionBounds(a: FloatArray?, b: FloatArray?): FloatArray? = when {
    a == null -> b
    b == null -> a
    else -> floatArrayOf(min(a[0], b[0]), min(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
}

/** Konunun kutusu (0..1) → kaynak pikselinde biraz paylı kırpma çerçevesi. */
private fun subjectFrame(bounds: FloatArray, sourceW: Int, sourceH: Int): CropFrame {
    val pad = maxOf((bounds[2] - bounds[0]) * sourceW, (bounds[3] - bounds[1]) * sourceH) * SUBJECT_PAD
    return CropFrame(
        (bounds[0] * sourceW - pad).coerceAtLeast(0f), (bounds[1] * sourceH - pad).coerceAtLeast(0f),
        (bounds[2] * sourceW + pad).coerceAtMost(sourceW.toFloat()), (bounds[3] * sourceH + pad).coerceAtMost(sourceH.toFloat()),
    )
}

/** Konu kutusuna giren en düşük alfa ve çerçevenin konu çevresine bıraktığı pay (büyük kenara oranla). */
private const val SUBJECT_ALPHA = 16
private const val SUBJECT_PAD = 0.03f

private fun cutOf(image: ArgbImage, auto: Matte?, selection: List<Float>?, snap: Boolean): ArgbImage =
    Matte.of(auto, emptyList(), selection, snap)?.apply(image, Matte.Region.FULL) ?: image

/** Hareketli önizleme karesi: gösterilen ([bitmap], arka planı kaldırılmış olabilir), [original] ve süresi. */
private class AnimFrame(val bitmap: ImageBitmap, val original: ImageBitmap, val durationMs: Int)

/** Videonun [startMs]..[endMs] aralığından eşit aralıklı [count] kare (en fazla [ANIM_PREVIEW_SIDE] px) ve süreleri. */
private fun readVideoPreview(context: Context, uri: Uri, startMs: Int, endMs: Int, count: Int): List<Pair<Bitmap, Int>> {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val n = count.coerceAtMost(maxOf(2, (endMs - startMs) / 100))
        val step = (endMs - startMs).toDouble() / n
        return (0 until n).mapNotNull { k ->
            val raw = retriever.getFrameAtTime(((startMs + k * step) * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST) ?: return@mapNotNull null
            val s = minOf(1f, ANIM_PREVIEW_SIDE.toFloat() / maxOf(raw.width, raw.height))
            val scaled = Bitmap.createScaledBitmap(raw, maxOf(1, (raw.width * s).roundToInt()), maxOf(1, (raw.height * s).roundToInt()), true)
            if (scaled !== raw) raw.recycle()
            val argb = if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, false).also { scaled.recycle() }
            argb to step.roundToInt()
        }
    } finally {
        retriever.release()
    }
}

/** Videonun [ms] anındaki karesi (döndürme uygulanmış), en fazla [PREVIEW_LONG_SIDE] px. */
private fun readVideoFrame(context: Context, uri: Uri, ms: Int): StillFrame? {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val raw = retriever.getFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
        val k = minOf(1f, PREVIEW_LONG_SIDE.toFloat() / maxOf(raw.width, raw.height))
        val bmp = if (k < 1f) Bitmap.createScaledBitmap(raw, (raw.width * k).roundToInt(), (raw.height * k).roundToInt(), true).also { raw.recycle() } else raw
        val image = bmp.copy(Bitmap.Config.ARGB_8888, false).toArgbImage()
        return StillFrame(image, image.toBitmap().asImageBitmap())
    } finally {
        retriever.release()
    }
}

/**
 * Önizleme karesinden stickerın son hâli (yazılar hariç — onlar canlı çizilir). [matted]: otomatik arka plan
 * kaldırma sonucu (aynı karenin tamamı için, önbellekten); maske yeniden hesaplanmaz.
 */
private fun renderFinal(frame: ArgbImage, matted: ArgbImage?, recipe: EditRecipe, sourceWidth: Int): ImageBitmap {
    val scale = frame.width.toDouble() / sourceWidth
    // Pipeline maskeyi karenin tamamına, kırpmadan önce uygular: önbellekteki sonuç aynen kullanılır
    val auto = matted?.let { full -> Matte { image, _ -> full.takeIf { it.width == image.width && it.height == image.height } ?: image } }
    return StickerPipeline(NativeWebp).render(frame, recipe, scale, Matte.of(auto, recipe.strokes)).toBitmap().asImageBitmap()
}
