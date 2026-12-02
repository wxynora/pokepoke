package app.pokepoke.ui.touch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.collect
import app.pokepoke.core.SelfTouch
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.pokepoke.ChatController
import app.pokepoke.R
import androidx.compose.ui.platform.LocalDensity
import app.pokepoke.connect.BridgeState
import app.pokepoke.core.Box as CoreBox
import app.pokepoke.core.HeatMark
import app.pokepoke.core.KISS_LIGHT_WINDOW_MS
import app.pokepoke.core.KissGesture
import app.pokepoke.core.KissResult
import app.pokepoke.core.Names
import app.pokepoke.core.Point
import app.pokepoke.core.TouchAction
import app.pokepoke.core.TouchGesture
import app.pokepoke.core.TouchRegion
import app.pokepoke.core.TouchShape
import app.pokepoke.core.TouchStroke
import app.pokepoke.core.TouchTool
import app.pokepoke.core.classifyTouch
import app.pokepoke.core.heatGrid
import app.pokepoke.core.regionNameAt
import app.pokepoke.core.regionRanking
import app.pokepoke.data.TouchStore
import app.pokepoke.ui.GlassPill
import app.pokepoke.ui.GlassTextButton
import app.pokepoke.ui.IconAction
import app.pokepoke.ui.Ink
import app.pokepoke.ui.LineIcon
import app.pokepoke.ui.Pink
import app.pokepoke.ui.Rose
import app.pokepoke.ui.glassFrame
import app.pokepoke.ui.drawSpark
import app.pokepoke.ui.leaning
import app.pokepoke.ui.display
import app.pokepoke.ui.ProvideGlassBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PanelMode { TOUCH, EDIT }

private const val HEAT_COLUMNS = 72

/**
 * The touch page: the chosen image fills the screen. Touch it with one of four tools (or kiss it); each contact
 * becomes a queued action that is sent to the character together. A pencil opens the editor, where the player adds
 * images, paints and names parts, and looks at the heat map. The chat icon shows this session's exchanges.
 */
@Composable
fun TouchPage(
    store: TouchStore,
    names: Names,
    chat: ChatController,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sensors = remember(context) { context.getSystemService(SensorManager::class.java) }
    val lightSensor = remember(sensors) { sensors?.getDefaultSensor(Sensor.TYPE_LIGHT) }
    val composeView = LocalView.current
    val haptics = remember(context) { TouchHaptics(context.applicationContext) }
    val sounds = remember(context) { TouchSounds(context.applicationContext) }
    DisposableEffect(sounds) { onDispose { sounds.release() } }

    var images by remember { mutableStateOf(store.images) }
    var imageId by remember { mutableStateOf(store.currentId) }
    val currentImage = images.firstOrNull { it.id == imageId }
    val bitmap by produceState<Bitmap?>(null, currentImage?.path) {
        value = currentImage?.path?.let { path -> withContext(Dispatchers.IO) { decodeSampled(path, 1600) } }
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    var regions by remember(imageId) { mutableStateOf(store.loadRegions(imageId)) }

    var mode by remember { mutableStateOf(PanelMode.TOUCH) }
    var selectedTool by remember { mutableStateOf(TouchTool.HAND) }
    var pending by remember { mutableStateOf(listOf<TouchAction>()) }
    var talking by remember { mutableStateOf(false) }
    // The bottom panel can shrink to a slim bar so the lower part of the image stays reachable.
    var editCollapsed by remember { mutableStateOf(false) }
    var pendingCollapsed by remember { mutableStateOf(false) }
    val panelCollapsed = if (mode == PanelMode.EDIT) editCollapsed else pendingCollapsed
    // Window-space bounds of controls drawn over the image (header, tool rail, bottom panel). The raw touch surface
    // underneath ignores any gesture that starts on one of them, so tapping a control never also touches or paints.
    val overlays = remember { mutableStateMapOf<String, Rect>() }
    val ignoringGesture = remember { booleanArrayOf(false) }
    val reading = talking && mode == PanelMode.TOUCH

    // Editing state
    var showHeat by remember { mutableStateOf(false) }
    var heatVersion by remember { mutableIntStateOf(0) }
    val heatMarks = remember(imageId, showHeat, heatVersion) { if (showHeat && imageId != null) store.loadHeat(imageId!!) else emptyList() }
    val heatRows = bitmap?.let { (HEAT_COLUMNS * it.height / it.width.coerceAtLeast(1)).coerceAtLeast(8) } ?: 60
    val heatGrid = remember(heatMarks, heatRows) { heatMarks.heatGrid(HEAT_COLUMNS, heatRows) }
    var highlightRegion by remember { mutableStateOf<Int?>(null) }
    var deleteRegionTarget by remember { mutableStateOf<Int?>(null) }
    var deleteImageTarget by remember { mutableStateOf<String?>(null) }
    var paintedStrokes by remember { mutableStateOf(emptyList<TouchStroke>()) }
    val brushPoints = remember { mutableStateListOf<Point>() }
    var brushRadius by remember { mutableStateOf<Point?>(null) }
    var brushPointer by remember { mutableIntStateOf(-1) }
    var editedIndex by remember { mutableStateOf<Int?>(null) }
    var regionName by remember { mutableStateOf("") }
    val editingRegion = editedIndex != null || paintedStrokes.isNotEmpty()
    var cropDraft by remember { mutableStateOf<Bitmap?>(null) }
    var importing by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }

    // Touch state
    var fingers by remember(mode) { mutableStateOf(emptyList<Offset>()) }
    var lastRelease by remember(mode) { mutableStateOf<Offset?>(null) }
    var releaseTick by remember { mutableIntStateOf(0) }
    val releaseGlow = remember { Animatable(1f) }
    LaunchedEffect(releaseTick) {
        if (releaseTick > 0) {
            releaseGlow.snapTo(0f)
            releaseGlow.animateTo(1f, tween(320))
        }
    }
    val contacts = remember(mode) { mutableMapOf<Int, FingerContact>() }
    var contactTool by remember(mode) { mutableStateOf(TouchTool.HAND) }
    val contactActions = remember { mutableListOf<TouchAction>() }
    val contactMarks = remember { mutableListOf<HeatMark>() }
    val contactPaths = remember { mutableListOf<List<Offset>>() }
    val deformation = remember { TouchDeformation() }
    val selfDeformation = remember(imageId) { TouchDeformation() }
    var selfRegion by remember(imageId) { mutableStateOf<TouchRegion?>(null) }
    var surfaceSize by remember { mutableStateOf(IntSize.Zero) }
    val wet = remember(imageId, surfaceSize) { TouchWetTrail() }
    val wetMaterial = remember(context.resources) { BitmapFactory.decodeResource(context.resources, R.drawable.touch_wet_material) }
    var wetPointer by remember { mutableIntStateOf(-1) }
    LaunchedEffect(wet, wet.visible) {
        while (wet.visible) {
            delay(wet.frameDelayMillis())
            wet.tick(SystemClock.elapsedRealtime())
        }
    }
    LaunchedEffect(bitmap, regions) {
        val current = bitmap ?: return@LaunchedEffect
        withContext(Dispatchers.Default) { deformation.prepareMask(regions, current.width.toFloat(), current.height.toFloat()) }
    }
    // Red marks left by the whip and pinch: they bloom in, linger, then fade (only inside painted regions).
    val skinMarks = remember(imageId) { mutableStateListOf<SkinMark>() }
    var skinMarkNow by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    fun pushSkinMark(mark: SkinMark?) {
        if (mark == null) return
        skinMarkNow = mark.bornAtMillis
        skinMarks.add(mark)
        while (skinMarks.size > SKIN_MARK_MAX) skinMarks.removeAt(0)
    }
    LaunchedEffect(skinMarks.size) {
        while (skinMarks.isNotEmpty()) {
            val blooming = skinMarks.any { skinMarkNow - it.bornAtMillis < SKIN_MARK_BLOOM_MS + 60L }
            val now = if (blooming) withFrameMillis { SystemClock.elapsedRealtime() } else {
                delay(120L)
                SystemClock.elapsedRealtime()
            }
            skinMarkNow = now
            skinMarks.removeAll { now - it.bornAtMillis >= SKIN_MARK_LIFE_MS }
        }
    }
    val pinchPair = remember { PinchPair() }
    val meshPaint = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG) }
    var featherLast by remember { mutableStateOf<Offset?>(null) }
    var featherTravelMm by remember { mutableFloatStateOf(0f) }
    val kiss = remember { KissGesture() }
    val kissPair = remember { KissPointerPair() }
    var proximityNear by remember { mutableStateOf(false) }
    var unclassifiedActions by remember { mutableStateOf(listOf<TouchAction>()) }
    var pendingLight by remember { mutableStateOf<Job?>(null) }
    var lightAvailable by remember { mutableStateOf(false) }
    val sendBurst = remember { StarBurst() }
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
            setShadowLayer(6f, 0f, 1f, android.graphics.Color.argb(170, 0, 0, 0))
        }
    }

    // A new reply opens the conversation; the unread dot shows when it arrives while touching.
    val latestReplyId = chat.entries.lastOrNull { it.kind == app.pokepoke.core.ChatEntry.Kind.CHARACTER }?.id
    // A reply restored from saved history doesn't open the conversation by itself, and isn't "unread".
    val restoredReplyId = remember { latestReplyId }
    LaunchedEffect(latestReplyId) {
        if (latestReplyId != null && latestReplyId != restoredReplyId && selfRegion == null &&
            !chat.isSelfTouchReply(latestReplyId)
        ) talking = true
    }
    var seenReplyId by remember { mutableStateOf(restoredReplyId) }
    if (reading && latestReplyId != seenReplyId) seenReplyId = latestReplyId
    val unreadReply = latestReplyId != null && latestReplyId != seenReplyId
    val backgroundBlur by animateDpAsState(if (reading && selfRegion == null) 14.dp else 0.dp, tween(if (selfRegion == null) 260 else 80), label = "touch-blur")

    fun clearBrush() {
        brushPointer = -1
        brushRadius = null
        brushPoints.clear()
    }

    fun resetRegionDraft() {
        clearBrush()
        paintedStrokes = emptyList()
        editedIndex = null
        regionName = ""
    }

    fun updateRegions(updated: List<TouchRegion>) {
        val id = imageId ?: return
        regions = updated
        store.saveRegions(id, updated)
    }

    val goBack: () -> Unit = {
        when {
            cropDraft != null -> if (!importing) { cropDraft = null; imageError = null }
            editingRegion || brushPointer != -1 -> resetRegionDraft()
            reading -> talking = false
            mode == PanelMode.EDIT -> mode = PanelMode.TOUCH
            else -> Unit
        }
    }
    BackHandler(enabled = cropDraft != null || editingRegion || reading || mode == PanelMode.EDIT, onBack = goBack)

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            imageError = null
            try {
                cropDraft = withContext(Dispatchers.IO) { decodePickedImage(context, uri) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                imageError = "这张图片打不开"
            } finally {
                importing = false
            }
        }
    }

    fun sendPending() {
        if (selfRegion != null) return
        if (pending.isEmpty()) return
        chat.sendTouch(pending)
        pending = emptyList()
        fingers = emptyList()
        talking = true
    }

    fun accept(actions: List<TouchAction>) {
        if (actions.isEmpty()) return
        when (chat.attemptTouchRequest(actions)) {
            // Answered: sent right away; open the conversation for the reply.
            ChatController.RequestAttempt.ANSWERED -> { fingers = emptyList(); talking = true }
            // Wrong place or way: the retry window shows; nothing is queued.
            ChatController.RequestAttempt.MISSED -> Unit
            ChatController.RequestAttempt.NONE -> pending = pending + actions
        }
    }

    val latestAccept by rememberUpdatedState(::accept)

    fun finishOrdinary() {
        pendingLight?.cancel()
        pendingLight = null
        kiss.endPending()
        latestAccept(unclassifiedActions)
        unclassifiedActions = emptyList()
    }

    fun queueKiss(touched: List<TouchAction>) {
        pendingLight?.cancel()
        pendingLight = null
        unclassifiedActions = emptyList()
        haptics.gesture(TouchTool.HAND, TouchGesture.KISS)
        sounds.play(TouchSounds.Effect.KISS)
        accept(listOf(TouchAction(TouchGesture.KISS, from = touched.firstNotNullOfOrNull { it.from })))
    }

    val onLux by rememberUpdatedState<(Float) -> Unit> { lux ->
        if (kiss.observeLight(lux, SystemClock.elapsedRealtime())) queueKiss(unclassifiedActions)
    }
    val onPause by rememberUpdatedState {
        finishOrdinary()
        kiss.reset()
        contacts.clear()
        contactActions.clear()
        fingers = emptyList()
    }
    if (mode == PanelMode.TOUCH) {
        LifecycleResumeEffect(sensors, lightSensor) {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
                        proximityNear = event.values[0] >= 0 && event.values[0] < event.sensor.maximumRange
                        kiss.observeProximity(proximityNear)
                    } else if (event.sensor.type == Sensor.TYPE_LIGHT) onLux(event.values[0])
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
            lightAvailable = lightSensor != null && sensors?.registerListener(listener, lightSensor, SensorManager.SENSOR_DELAY_GAME) == true
            onPauseOrDispose {
                sensors?.unregisterListener(listener)
                proximityNear = false
                lightAvailable = false
                onPause()
            }
        }
    }

    val crop = cropDraft
    if (crop != null) {
        ImageCrop(crop, importing, imageError, goBack) { source ->
            importing = true
            imageError = null
            scope.launch {
                try {
                    val entry = withContext(Dispatchers.IO) { store.addImageCrop(crop, source.left, source.top, source.width, source.height) }
                    images = store.images
                    resetRegionDraft()
                    imageId = entry.id
                    cropDraft = null
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    imageError = "这张图片没有保存成功"
                } finally {
                    importing = false
                }
            }
        }
        return
    }

    deleteImageTarget?.let { target ->
        ConfirmDialog("删掉这张图？", "这张图涂好的位置和热力图记录会一起删掉。", onDismiss = { deleteImageTarget = null }) {
            store.deleteImage(target)
            images = store.images
            if (imageId == target) {
                resetRegionDraft()
                imageId = store.currentId
            }
            deleteImageTarget = null
        }
    }
    deleteRegionTarget?.let { index ->
        val name = regions.getOrNull(index)?.name
        if (name == null) deleteRegionTarget = null else {
            ConfirmDialog("删除「$name」？", "图上涂好的这块位置会一起删掉。", onDismiss = { deleteRegionTarget = null }) {
                updateRegions(regions.filterIndexed { position, _ -> position != index })
                highlightRegion = null
                deleteRegionTarget = null
            }
        }
    }

    // The character can ask to be kissed / touched only on regions painted on this photo.
    val regionNames = remember(regions) { regions.map { it.name }.distinct() }
    LaunchedEffect(regionNames) { chat.regions = regionNames }

    val selfReady by rememberUpdatedState(mode == PanelMode.TOUCH && cropDraft == null && fingers.isEmpty() &&
        deformation.anchor == null && !(chat.touchRequest?.let {
            it.region in regionNames && (!chat.touchRequestSeen || chat.touchRequestMissed)
        } ?: false))
    val density = LocalDensity.current.density
    LaunchedEffect(imageId, regions, bitmap, surfaceSize, density) {
        val portrait = bitmap ?: return@LaunchedEffect
        if (surfaceSize == IntSize.Zero) return@LaunchedEffect
        val bounds = imageBounds(surfaceSize.width.toFloat(), surfaceSize.height.toFloat(), portrait)
        val viewport = Rect(Offset.Zero, Size(surfaceSize.width.toFloat(), surfaceSize.height.toFloat()))
        snapshotFlow { chat.selfTouches.firstOrNull().takeIf { selfReady } }.filterNotNull().collect { action ->
            val region = regions.lastOrNull { it.name == action.region }
            fun visiblePoint(point: Point): Offset? = bounds.denormalize(point.toOffset()).takeIf {
                region?.shape?.contains(point) == true && viewport.contains(it)
            }
            val hit = when (val shape = region?.shape) {
                is TouchShape.Rectangle -> {
                    val visible = Rect(bounds.denormalize(Offset(shape.bounds.left, shape.bounds.top)),
                        bounds.denormalize(Offset(shape.bounds.right, shape.bounds.bottom))).intersect(viewport)
                    visible.takeUnless { it.isEmpty }?.center
                }
                is TouchShape.Paint -> visiblePoint(shape.labelPoint()) ?:
                    shape.strokes.firstNotNullOfOrNull { stroke -> stroke.points.firstNotNullOfOrNull(::visiblePoint) }
                null -> null
            }
            if (region == null || hit == null) {
                chat.selfTouches.remove(action)
                return@collect
            }
            selfRegion = region
            talking = false
            try {
                val pinch = action.action == SelfTouch.Action.PINCH
                val target = listOf(region)
                withContext(Dispatchers.Default) { selfDeformation.prepareMask(target, bounds.width, bounds.height) }
                delay(240L)
                selfDeformation.playSelfTouch(hit, (if (pinch) 88f else 84f) * density, action) {
                    composeView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (pinch) {
                        pushSkinMark(pinchBlushMark(
                            hit, bounds, target, .95f * action.intensity.pressure, SystemClock.elapsedRealtime(), selfPinch = true,
                        ))
                    }
                }
                chat.selfTouches.remove(action)
            } finally {
                selfRegion = null
            }
        }
    }
    val stageBackdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize().background(Color(0xFF19121D))) {
        ProvideGlassBackdrop(stageBackdrop) {
        Box(
            Modifier.fillMaxSize().onSizeChanged { surfaceSize = it }.layerBackdrop(stageBackdrop)
                .background(Brush.radialGradient(listOf(Color(0xFF502D48), Color(0xFF19121D)))),
            contentAlignment = Alignment.Center,
        ) {
            val shownBitmap = bitmap
            if (image == null || shownBitmap == null) {
                EmptyStage(names.character, onAdd = { mode = PanelMode.EDIT; pickImage.launch("image/*") })
            } else if ((deformation.anchor != null || selfDeformation.anchor != null) && mode == PanelMode.TOUCH) {
                // Pinch & soft whip: drawn as a mesh so painted regions squeeze or wobble like jelly.
                Canvas(Modifier.fillMaxSize().blur(backgroundBlur).semantics { contentDescription = names.character }) {
                    val bounds = imageBounds(size.width, size.height, shownBitmap)
                    if (deformation.anchor != null) {
                        with(deformation) { drawDeformed(shownBitmap, bounds, regions, meshPaint) }
                    } else {
                        with(selfDeformation) { drawDeformed(shownBitmap, bounds, listOfNotNull(selfRegion), meshPaint) }
                    }
                }
            } else {
                Image(image, names.character, Modifier.fillMaxSize().blur(backgroundBlur), contentScale = ContentScale.Crop)
            }
            if (mode == PanelMode.TOUCH && skinMarks.isNotEmpty() && shownBitmap != null) {
                Canvas(Modifier.fillMaxSize().blur(backgroundBlur)) {
                    drawSkinMarks(skinMarks, imageBounds(size.width, size.height, shownBitmap), skinMarkNow, 1.dp.toPx())
                }
            }
            if (mode == PanelMode.TOUCH && wet.visible && shownBitmap != null) {
                Canvas(Modifier.fillMaxSize().blur(backgroundBlur)) { with(wet) { drawWetTrail(wetMaterial) } }
            }
            Canvas(Modifier.fillMaxSize()) {
                val bounds = imageBounds(size.width, size.height, bitmap)
                if (mode == PanelMode.EDIT && showHeat) {
                    drawHeat(heatGrid, HEAT_COLUMNS, heatRows, bounds)
                } else if (mode == PanelMode.EDIT) {
                    val replacing = paintedStrokes.isNotEmpty() || brushRadius != null
                    regions.forEachIndexed { index, region ->
                        val selected = index == editedIndex
                        if (!selected || !replacing) {
                            val emphasis = if (selected || highlightRegion == index) 1.7f else 1f
                            drawTouchShape(region.shape, bounds, if (selected) EditTint else regionColor(index), emphasis)
                        }
                    }
                    // Name each painted region on the image itself.
                    labelPaint.textSize = 13.sp.toPx()
                    regions.forEachIndexed { index, region ->
                        if (index == editedIndex && replacing) return@forEachIndexed
                        val at = bounds.denormalize(region.shape.labelPoint().toOffset())
                        drawIntoCanvas { it.nativeCanvas.drawText(region.name, at.x, at.y + labelPaint.textSize / 3, labelPaint) }
                    }
                    paintedStrokes.forEach { drawTouchStroke(it, bounds, EditTint) }
                    brushRadius?.let { radius ->
                        if (brushPoints.isNotEmpty()) drawTouchStroke(TouchStroke(brushPoints.toList(), radius), bounds, EditTint)
                    }
                }
                fingers.takeUnless { contactTool == TouchTool.LICK }.orEmpty().forEach { point ->
                    val radius = 39.dp.toPx()
                    drawCircle(Brush.radialGradient(listOf(Pink.copy(alpha = .45f), Color.Transparent), point, radius), radius, point)
                    drawCircle(Pink.copy(alpha = .8f), 13.dp.toPx(), point, style = Stroke(1.dp.toPx()))
                    drawCircle(Color.White, 3.dp.toPx(), point)
                }
                lastRelease?.takeUnless { contactTool == TouchTool.LICK }?.let { point ->
                    val progress = releaseGlow.value
                    if (progress < 1f) {
                        drawCircle(Pink.copy(alpha = (1f - progress) * .75f), (12f + 30f * progress).dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
                    }
                }
            }
            // The raw touch surface covers the whole stage and consumes every event, so it only exists once there is
            // an image to touch or paint on; without one, the empty stage's "添加图片" button must receive taps.
            if (bitmap != null) AndroidView(
                factory = { View(it) },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    view.setOnTouchListener { surface, event ->
                        if (reading || selfRegion != null) return@setOnTouchListener true
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            val origin = IntArray(2).also(surface::getLocationInWindow)
                            val at = Offset(origin[0] + event.x, origin[1] + event.y)
                            ignoringGesture[0] = overlays.values.any { it.contains(at) }
                        }
                        if (ignoringGesture[0]) {
                            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) ignoringGesture[0] = false
                            return@setOnTouchListener true
                        }
                        val action = event.actionMasked
                        val index = event.actionIndex
                        val pressed = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN
                        val lifted = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
                        val cancelled = action == MotionEvent.ACTION_CANCEL
                        val finished = cancelled || action == MotionEvent.ACTION_UP
                        val bounds = imageBounds(surface.width.toFloat(), surface.height.toFloat(), bitmap)
                        if (action == MotionEvent.ACTION_DOWN) surface.parent?.requestDisallowInterceptTouchEvent(true)
                        if (finished) surface.parent?.requestDisallowInterceptTouchEvent(false)
                        when (mode) {
                            PanelMode.TOUCH -> {
                                if (bitmap == null) return@setOnTouchListener true
                                val now = SystemClock.elapsedRealtime()
                                val metrics = surface.resources.displayMetrics
                                if (action == MotionEvent.ACTION_DOWN) {
                                    finishOrdinary()
                                    contactActions.clear()
                                    contactMarks.clear()
                                    contactPaths.clear()
                                    contactTool = selectedTool
                                    pinchPair.reset()
                                    if (contactTool == TouchTool.LICK) {
                                        wetPointer = event.getPointerId(0)
                                        wet.begin(event.point(0))
                                    }
                                    featherLast = event.point(0)
                                    featherTravelMm = 0f
                                    if (contactTool == TouchTool.HAND) {
                                        kissPair.reset()
                                        kiss.beginTouch(now)
                                    }
                                    if (contactTool == TouchTool.PINCH) {
                                        deformation.begin(event.point(0), 72f * metrics.density, .26f)
                                        scope.launch { deformation.press() }
                                    }
                                }
                                if (contactTool == TouchTool.LICK) {
                                    val finger = event.findPointerIndex(wetPointer)
                                    if (cancelled) {
                                        wet.cancel()
                                        wetPointer = -1
                                    } else if (finger >= 0 && (action == MotionEvent.ACTION_MOVE || lifted && index == finger)) {
                                        repeat(event.historySize) { i ->
                                            wet.move(Offset(event.getHistoricalX(finger, i), event.getHistoricalY(finger, i)))
                                        }
                                        wet.move(event.point(finger))
                                        if (lifted) {
                                            wet.end(now)
                                            wetPointer = -1
                                        }
                                    }
                                }
                                if (contactTool == TouchTool.HAND) {
                                    kiss.observeContacts(event.pointerCount)
                                    kissPair.sample(event, metrics.xdpi, metrics.ydpi, kiss, proximityNear)
                                }
                                if (contactTool == TouchTool.PINCH && !cancelled) {
                                    val wasPair = pinchPair.active
                                    pinchPair.sample(event, metrics.xdpi, metrics.ydpi)
                                    val mid = pinchPair.currentMidpoint
                                    if (pinchPair.active && mid != null) {
                                        val reach = maxOf(pinchPair.startSpacingPx * .9f, 72f * metrics.density)
                                        if (!wasPair) deformation.recenter(pinchPair.startMidpoint ?: mid)
                                        deformation.move(mid, .2f + pinchPair.closure * .55f, reach)
                                    } else if (event.pointerCount == 1 && !lifted) {
                                        deformation.move(event.point(0))
                                    }
                                }
                                if (contactTool == TouchTool.FEATHER && !finished) {
                                    val point = event.point(0)
                                    featherLast?.let { last ->
                                        val delta = point - last
                                        featherTravelMm += hypot(delta.x * 25.4f / metrics.xdpi, delta.y * 25.4f / metrics.ydpi)
                                        if (featherTravelMm >= 6f) {
                                            featherTravelMm = 0f
                                            haptics.featherTick()
                                        }
                                    }
                                    featherLast = point
                                }
                                if (pressed) {
                                    contacts[event.getPointerId(index)] = FingerContact(event.point(index), event.eventTime)
                                    haptics.press(contactTool)
                                }
                                if (cancelled) contacts.clear()
                                for (pointer in 0 until event.pointerCount) {
                                    val contact = contacts[event.getPointerId(pointer)] ?: continue
                                    for (history in 0 until event.historySize) {
                                        contact.sample(Offset(event.getHistoricalX(pointer, history), event.getHistoricalY(pointer, history)), metrics.xdpi, metrics.ydpi)
                                    }
                                    contact.sample(event.point(pointer), metrics.xdpi, metrics.ydpi)
                                }
                                if (lifted) contacts.remove(event.getPointerId(index))?.let { contact ->
                                    val endPoint = event.point(index)
                                    contact.sample(endPoint, metrics.xdpi, metrics.ydpi)
                                    lastRelease = endPoint
                                    releaseTick++
                                    val from = bounds.normalize(contact.start).toPoint()
                                    val to = bounds.normalize(endPoint).toPoint()
                                    val gesture = classifyTouch(event.eventTime - contact.startTime, contact.reachMillimeters)
                                    contactActions += TouchAction(gesture, regions.regionNameAt(from), regions.regionNameAt(to), contactTool)
                                    contactPaths += contact.trail.toList()
                                    contactMarks += HeatMark(from, contactTool.name, gesture.name, System.currentTimeMillis())
                                }
                                if (finished) {
                                    if (contactTool == TouchTool.PINCH) {
                                        val squeezeAt = pinchPair.startMidpoint
                                        if (!cancelled && pinchPair.squeezed && squeezeAt != null) {
                                            // Two fingers closing on one spot: one squeeze instead of two separate touches.
                                            val point = bounds.normalize(squeezeAt).toPoint()
                                            contactActions.clear()
                                            contactActions += TouchAction(TouchGesture.SQUEEZE, regions.regionNameAt(point), tool = TouchTool.PINCH)
                                            contactMarks.clear()
                                            contactMarks += HeatMark(point, TouchTool.PINCH.name, TouchGesture.SQUEEZE.name, System.currentTimeMillis())
                                            pushSkinMark(pinchBlushMark(squeezeAt, bounds, regions, 1.15f, now))
                                        } else if (!cancelled) {
                                            val hit = contactPaths.firstOrNull()?.lastOrNull()
                                            if (hit != null) {
                                                val strength = when (contactActions.firstOrNull()?.gesture) {
                                                    TouchGesture.HOLD -> 1.05f
                                                    TouchGesture.STROKE -> .95f
                                                    else -> .82f
                                                }
                                                pushSkinMark(pinchBlushMark(hit, bounds, regions, strength, now))
                                            }
                                        }
                                        scope.launch { deformation.release() }
                                    } else if (contactTool == TouchTool.SOFT_WHIP && !cancelled) {
                                        // A lash: a red welt along the swing and a quick wobble where it lands.
                                        val path = contactPaths.firstOrNull().orEmpty()
                                        val strength = when (contactActions.firstOrNull()?.gesture) {
                                            TouchGesture.HOLD -> 1.25f
                                            TouchGesture.STROKE -> 1.05f
                                            else -> .9f
                                        }
                                        pushSkinMark(whipWeltMark(path, bounds, regions, metrics.density, strength, now))
                                        path.lastOrNull()?.let { hit -> scope.launch { deformation.strike(hit, 64f * metrics.density) } }
                                    }
                                    val markedImage = imageId
                                    if (!cancelled && contactMarks.isNotEmpty() && markedImage != null) {
                                        val marks = contactMarks.toList()
                                        scope.launch(Dispatchers.IO) { store.recordHeat(markedImage, marks) }
                                    }
                                    contactMarks.clear()
                                    val result = when {
                                        contactTool == TouchTool.HAND -> kiss.finishTouch(now, cancelled, lightAvailable)
                                        cancelled -> KissResult.CANCELLED
                                        else -> KissResult.TOUCH
                                    }
                                    if (result == KissResult.TOUCH) {
                                        contactActions.firstOrNull()?.let {
                                            haptics.gesture(contactTool, it.gesture)
                                            sounds.play(contactTool.soundEffect(it.gesture))
                                        }
                                    }
                                    when (result) {
                                        KissResult.TOUCH -> accept(contactActions.toList())
                                        KissResult.KISS -> queueKiss(contactActions.toList())
                                        KissResult.CANCELLED -> Unit
                                        KissResult.PENDING -> {
                                            unclassifiedActions = contactActions.toList()
                                            pendingLight = scope.launch {
                                                delay(KISS_LIGHT_WINDOW_MS)
                                                pendingLight = null
                                                finishOrdinary()
                                            }
                                        }
                                    }
                                    contactActions.clear()
                                }
                                fingers = if (finished) emptyList() else (0 until event.pointerCount).filterNot { lifted && it == index }.map(event::point)
                            }
                            PanelMode.EDIT -> {
                                if (!importing && bitmap != null && action == MotionEvent.ACTION_DOWN && bounds.contains(event.point(0)) && !showHeat) {
                                    clearBrush()
                                    editCollapsed = true   // get the panel out of the way while painting
                                    brushPointer = event.getPointerId(0)
                                    val radiusPx = 18f * surface.resources.displayMetrics.density
                                    brushRadius = Point(radiusPx / bounds.width, radiusPx / bounds.height)
                                }
                                val pointer = event.findPointerIndex(brushPointer)
                                val radius = brushRadius
                                if (cancelled) {
                                    clearBrush()
                                } else if (radius != null && pointer >= 0) {
                                    fun addPoint(point: Offset) {
                                        val normalized = bounds.normalize(point).toPoint().bounded()
                                        if (brushPoints.lastOrNull() != normalized) brushPoints.add(normalized)
                                    }
                                    for (history in 0 until event.historySize) {
                                        addPoint(Offset(event.getHistoricalX(pointer, history), event.getHistoricalY(pointer, history)))
                                    }
                                    addPoint(event.point(pointer))
                                    if (lifted && pointer == index) {
                                        paintedStrokes = paintedStrokes + TouchStroke(brushPoints.toList(), radius)
                                        clearBrush()
                                        editCollapsed = false   // back to the naming step
                                    }
                                }
                            }
                        }
                        true
                    }
                },
            )
        }

        if (reading) {
            TouchConversation(
                entries = chat.entries,
                replying = chat.replying,
                restoredIds = chat.restoredIds,
                bridgeState = chat.bridgeState,
                expiredIds = chat.expiredEntries,
                onResend = chat::resend,
                unansweredText = chat::unansweredText,
                onSendText = { text ->
                    sounds.play(TouchSounds.Effect.SEND)
                    chat.sendText(text)
                },
                onContinueTouch = { talking = false },
                modifier = Modifier.fillMaxSize(),
            )
        }

        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().blocksStage("header", overlays)) {
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .62f), Color.Transparent))))
            Box(Modifier.fillMaxWidth().statusBarsPadding().displayCutoutPadding().padding(horizontal = 6.dp)) {
                TouchHeader(
                    title = if (mode == PanelMode.EDIT) "编辑触碰位置" else names.character,
                    editing = mode == PanelMode.EDIT,
                    reading = reading,
                    unreadReply = unreadReply,
                    onSettings = onOpenSettings,
                    onBack = goBack,
                    onEdit = { if (selfRegion == null) { mode = PanelMode.EDIT; talking = false } },
                    onDone = { resetRegionDraft(); mode = PanelMode.TOUCH },
                    onTalk = { if (selfRegion == null) { talking = true; fingers = emptyList() } },
                    bridgeState = if (mode == PanelMode.EDIT) null else chat.bridgeState,
                )
            }
        }

        if (mode == PanelMode.TOUCH && !reading && bitmap != null) {
            ToolRail(selectedTool, railModifier = Modifier.blocksStage("rail", overlays), onSelect = {
                if (it != selectedTool) {
                    sounds.play(TouchSounds.Effect.SELECT)
                    haptics.press(TouchTool.HAND)
                }
                selectedTool = it
            })
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (mode == PanelMode.EDIT || (!reading && pending.isNotEmpty())) {
                Box(
                    Modifier.fillMaxWidth().navigationBarsPadding().displayCutoutPadding().imePadding()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    AnimatedContent(
                        modifier = Modifier.blocksStage("panel", overlays),
                        targetState = panelCollapsed,
                        transitionSpec = {
                            (slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(220))) togetherWith
                                (slideOutVertically(tween(200)) { it / 3 } + fadeOut(tween(160))) using SizeTransform(clip = false)
                        },
                        contentAlignment = Alignment.BottomCenter,
                        label = "bottom-panel",
                    ) { collapsed ->
                    if (collapsed) {
                        if (mode == PanelMode.TOUCH) {
                            CollapsedPanelBar(
                                title = "${pending.size} 个动作",
                                detail = null,
                                onExpand = { pendingCollapsed = false },
                                sendBurst = sendBurst,
                                onSend = {
                                    sounds.play(TouchSounds.Effect.SEND)
                                    scope.launch { sendBurst.burst() }
                                    sendPending()
                                },
                            )
                        } else {
                            val position = images.indexOfFirst { it.id == imageId }
                            CollapsedPanelBar(
                                title = "编辑面板",
                                detail = when {
                                    editingRegion -> "待命名的位置"
                                    position >= 0 -> "图 ${position + 1} / ${images.size}"
                                    else -> null
                                },
                                onExpand = { editCollapsed = false },
                            )
                        }
                    } else Box(Modifier.widthIn(max = 620.dp).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().glassFrame()
                            .padding(start = 18.dp, end = 18.dp, top = 40.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (mode == PanelMode.TOUCH) {
                            Text("待发送 · ${pending.size} 个动作", style = leaning(12.sp, Ink.copy(alpha = .55f), 1.sp))
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = 168.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                pending.forEach { action ->
                                    PendingActionRow(action.toCharacter(names), action, onRemove = { pending = pending - action })
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                GlassTextButton("清除", { pending = emptyList(); skinMarks.clear(); wet.clear() })
                                Box(contentAlignment = Alignment.Center) {
                                    StarBurstOverlay(sendBurst, Rose)
                                    GlassPill("发送", onClick = {
                                        sounds.play(TouchSounds.Effect.SEND)
                                        scope.launch { sendBurst.burst() }
                                        sendPending()
                                    })
                                }
                            }
                        } else if (editingRegion) {
                            RegionNameField(regionName, onChange = { regionName = it })
                            Text(
                                if (editedIndex != null && paintedStrokes.isEmpty()) "直接在图上涂，可以重画这个位置" else "可以继续涂，完成后保存",
                                style = leaning(12.sp, Ink.copy(alpha = .55f)),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                if (paintedStrokes.isNotEmpty()) GlassTextButton("撤销一笔", { paintedStrokes = paintedStrokes.dropLast(1) })
                                GlassTextButton("取消", ::resetRegionDraft)
                                GlassPill("保存位置", enabled = regionName.isNotBlank(), onClick = save@{
                                    val index = editedIndex
                                    val shape = when {
                                        paintedStrokes.isNotEmpty() -> TouchShape.Paint(paintedStrokes)
                                        index != null -> regions[index].shape
                                        else -> return@save
                                    }
                                    val named = TouchRegion(regionName.trim(), shape)
                                    updateRegions(if (index == null) regions + named else regions.mapIndexed { position, old -> if (position == index) named else old })
                                    resetRegionDraft()
                                })
                            }
                        } else {
                            ImageStrip(
                                images = images,
                                selectedId = imageId,
                                enabled = !importing,
                                onSelect = { picked ->
                                    if (picked.id != imageId) {
                                        resetRegionDraft()
                                        store.select(picked.id)
                                        imageId = picked.id
                                    }
                                },
                                onDelete = { deleteImageTarget = it.id },
                                onAdd = { pickImage.launch("image/*") },
                            )
                            if (bitmap != null) {
                                SegmentTabs(listOf("位置", "热力图"), if (showHeat) 1 else 0) { index ->
                                    if ((index == 1) != showHeat) {
                                        showHeat = index == 1
                                        highlightRegion = null
                                        sounds.play(TouchSounds.Effect.SELECT)
                                        haptics.press(TouchTool.HAND)
                                    }
                                }
                            }
                            Text(
                                when {
                                    importing -> "载入图片…"
                                    bitmap == null -> "先添加一张图"
                                    showHeat -> "越红的地方碰得越多"
                                    regions.isEmpty() -> "在图片上涂出想要的位置，再给它起名"
                                    else -> "点一行看它在哪；在图上继续涂可以加新位置"
                                },
                                Modifier.padding(horizontal = 4.dp),
                                style = leaning(12.sp, Ink.copy(alpha = .55f)),
                            )
                            imageError?.let { Text(it, style = leaning(12.sp, Color(0xFFFFB4AB))) }
                            if (bitmap != null && showHeat) {
                                val ranking = heatMarks.regionRanking(regions)
                                Column(Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())) {
                                    if (heatMarks.isEmpty()) {
                                        Text("这张图还没有被碰过", Modifier.padding(start = 5.dp), color = Ink.copy(alpha = .7f), fontSize = 14.sp)
                                    } else {
                                        Text("一共碰了 ${heatMarks.size} 次", Modifier.padding(start = 5.dp, bottom = 2.dp), color = Ink, fontSize = 14.sp)
                                        ranking.forEachIndexed { rank, (name, count) ->
                                            Text("${rank + 1}. $name  $count 次", Modifier.padding(start = 5.dp), color = Ink.copy(alpha = .7f), fontSize = 14.sp)
                                        }
                                    }
                                }
                                if (heatMarks.isNotEmpty()) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        GlassTextButton("清空记录", { imageId?.let(store::clearHeat); heatVersion++ })
                                    }
                                }
                            } else if (regions.isNotEmpty()) {
                                Column(Modifier.heightIn(max = 168.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    regions.forEachIndexed { index, item ->
                                        RegionRow(
                                            name = item.name,
                                            color = regionColor(index),
                                            highlighted = highlightRegion == index,
                                            enabled = !importing,
                                            onClick = {
                                                highlightRegion = if (highlightRegion == index) null else index
                                                sounds.play(TouchSounds.Effect.SELECT)
                                            },
                                            onEdit = {
                                                resetRegionDraft()
                                                highlightRegion = null
                                                editedIndex = index
                                                regionName = item.name
                                            },
                                            onDelete = { deleteRegionTarget = index },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    IconAction(
                        LineIcon.ChevronDown, "收起面板",
                        { if (mode == PanelMode.TOUCH) pendingCollapsed = true else editCollapsed = true },
                        Modifier.align(Alignment.TopEnd).padding(end = 2.dp),
                        size = 16.dp,
                        color = Ink.copy(alpha = .7f),
                    )
                    }
                    }
                }
            }
        }
        }
        val request = chat.touchRequest
        val showRequest = selfRegion == null && request != null && mode == PanelMode.TOUCH && bitmap != null && request.region in regionNames &&
            (!chat.touchRequestSeen || chat.touchRequestMissed)
        // The request belongs on the touch page: keep the conversation closed while it shows (a reply arriving with
        // the request would otherwise open it again).
        LaunchedEffect(showRequest, talking) { if (showRequest && talking) talking = false }
        if (showRequest && request != null) {
            TouchRequestWindow(
                message = if (chat.touchRequestMissed) request.retryReply else request.message(names),
                button = if (chat.touchRequestMissed) "好嘛" else "知道了",
                onConfirm = {
                    chat.dismissTouchRequest()
                    talking = false
                },
            )
        }
    }
}

/** No image yet: the character's name, a thin star rule, and an invitation to add a picture. */
@Composable
private fun EmptyStage(name: String, onAdd: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(name, style = display(44.sp, Color(0xFFF1BBCF), 6.sp))
        Canvas(Modifier.size(140.dp, 8.dp)) {
            val ink = Rose.copy(alpha = .7f)
            drawLine(Brush.horizontalGradient(listOf(Color.Transparent, ink), 0f, size.width * .42f), Offset(0f, center.y), Offset(size.width * .42f, center.y), .6.dp.toPx())
            drawLine(Brush.horizontalGradient(listOf(ink, Color.Transparent), size.width * .58f, size.width), Offset(size.width * .58f, center.y), Offset(size.width, center.y), .6.dp.toPx())
            drawSpark(center, size.height / 2, ink)
        }
        Text("先放一张 TA 的照片，再来碰碰看", style = leaning(14.sp, Ink.copy(alpha = .75f), 1.sp), textAlign = TextAlign.Center)
        GlassPill("添加图片", onClick = onAdd)
    }
}

@Composable
private fun ConfirmDialog(title: String, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2B2030),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
        title = { Text(title, style = display(18.sp, Ink)) },
        text = { Text(text, color = Ink.copy(alpha = .8f)) },
        confirmButton = { GlassTextButton("删除", onConfirm, color = Pink) },
        dismissButton = { GlassTextButton("取消", onDismiss) },
    )
}

@Composable
private fun TouchHeader(
    title: String,
    editing: Boolean,
    reading: Boolean,
    unreadReply: Boolean,
    onSettings: () -> Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDone: () -> Unit,
    onTalk: () -> Unit,
    bridgeState: BridgeState? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (editing || reading) app.pokepoke.ui.IconAction(LineIcon.ChevronLeft, "返回", onBack)
        else app.pokepoke.ui.IconAction(LineIcon.Gear, "设置", onSettings)
        if (!editing && !reading) Spacer(Modifier.size(48.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.padding(horizontal = 9.dp).semantics { heading() }, style = display(18.sp, Ink, 3.sp), maxLines = 1)
                if (bridgeState != null) BridgeDot(bridgeState, Modifier.padding(end = 4.dp))
            }
        }
        when {
            editing -> GlassTextButton("完成", onDone, color = Pink)
            reading -> Spacer(Modifier.size(48.dp))
            else -> {
                app.pokepoke.ui.IconAction(LineIcon.Palette, "编辑触碰位置", onEdit)
                Box {
                    app.pokepoke.ui.IconAction(LineIcon.Chat, "查看对话", onTalk)
                    if (unreadReply) {
                        Canvas(Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp).size(9.dp)) {
                            drawSpark(center, size.minDimension / 2, Pink)
                        }
                    }
                }
            }
        }
    }
}

private val EditTint = Color(0xFFFFD5AD)

/** Registers this control's window bounds as an area the touch surface must ignore, for as long as it is shown. */
@Composable
private fun Modifier.blocksStage(key: String, overlays: MutableMap<String, Rect>): Modifier {
    DisposableEffect(key) { onDispose { overlays.remove(key) } }
    return onGloballyPositioned { overlays[key] = it.boundsInWindow() }
}

private class FingerContact(val start: Offset, val startTime: Long) {
    var reachMillimeters = 0.0
        private set

    /** Where the finger travelled (surface px, at least 3 px apart): the whip's welt follows it. */
    val trail = mutableListOf(start)

    fun sample(point: Offset, xDpi: Float, yDpi: Float) {
        val delta = point - start
        reachMillimeters = maxOf(reachMillimeters, hypot(delta.x * 25.4 / xDpi, delta.y * 25.4 / yDpi))
        if ((point - trail.last()).getDistanceSquared() >= 9f) trail += point
    }
}

/** Feeds raw contact positions (mm) to the kiss detector, and the first pair's spacing while both stay down. */
private class KissPointerPair {
    private var firstId = -1
    private var secondId = -1
    private var finished = false

    fun reset() {
        firstId = -1
        secondId = -1
        finished = false
    }

    fun sample(event: MotionEvent, xDpi: Float, yDpi: Float, kiss: KissGesture, near: Boolean) {
        val count = event.pointerCount
        val ids = IntArray(count, event::getPointerId)
        val x = DoubleArray(count)
        val y = DoubleArray(count)
        if (count >= 2 && firstId == -1) {
            firstId = ids[0]
            secondId = ids[1]
        }
        val a = ids.indexOf(firstId)
        val b = ids.indexOf(secondId)
        for (h in 0..event.historySize) {
            for (i in ids.indices) {
                x[i] = (if (h == event.historySize) event.getX(i) else event.getHistoricalX(i, h)) * 25.4 / xDpi
                y[i] = (if (h == event.historySize) event.getY(i) else event.getHistoricalY(i, h)) * 25.4 / yDpi
            }
            kiss.shape.frame(ids, x, y, near)
            if (!finished && a >= 0 && b >= 0) kiss.observePairSpacing(hypot(x[a] - x[b], y[a] - y[b]))
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            kiss.shape.lift(ids[event.actionIndex])
            if (event.actionIndex == a || event.actionIndex == b) finished = true
        }
    }
}

private fun MotionEvent.point(index: Int): Offset = Offset(getX(index), getY(index))

fun Offset.toPoint() = Point(x, y)
fun Point.toOffset() = Offset(x, y)

private fun imageBounds(width: Float, height: Float, bitmap: Bitmap?): Rect {
    val box = CoreBox.cover(width, height, bitmap?.width, bitmap?.height)
    return Rect(box.left, box.top, box.right, box.bottom)
}

fun Rect.normalize(point: Offset) = Offset((point.x - left) / width, (point.y - top) / height)
fun Rect.denormalize(point: Offset) = Offset(left + point.x * width, top + point.y * height)

private fun DrawScope.drawTouchShape(shape: TouchShape, bounds: Rect, color: Color, emphasis: Float = 1f) {
    when (shape) {
        is TouchShape.Rectangle -> {
            val start = bounds.denormalize(Offset(shape.bounds.left, shape.bounds.top))
            val end = bounds.denormalize(Offset(shape.bounds.right, shape.bounds.bottom))
            val regionSize = Size(end.x - start.x, end.y - start.y)
            drawRect(color.copy(alpha = (.26f * emphasis).coerceAtMost(.6f)), start, regionSize)
            drawRect(color, start, regionSize, style = Stroke(width = 2.dp.toPx()))
        }
        is TouchShape.Paint -> shape.strokes.forEach { drawTouchStroke(it, bounds, color, emphasis) }
    }
}

private fun DrawScope.drawTouchStroke(stroke: TouchStroke, bounds: Rect, color: Color, emphasis: Float = 1f) {
    if (stroke.points.isEmpty()) return
    val start = bounds.denormalize(stroke.points.first().toOffset())
    val radius = stroke.radius.x * bounds.width
    val tint = color.copy(alpha = (.42f * emphasis).coerceAtMost(.78f))
    if (stroke.points.size == 1) {
        drawCircle(tint, radius, start)
    } else {
        val path = Path().apply {
            moveTo(start.x, start.y)
            for (index in 1 until stroke.points.size) {
                val point = bounds.denormalize(stroke.points[index].toOffset())
                lineTo(point.x, point.y)
            }
        }
        drawPath(path, tint, style = Stroke(width = radius * 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
