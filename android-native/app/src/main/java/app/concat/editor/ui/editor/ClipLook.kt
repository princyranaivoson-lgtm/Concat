// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.annotation.StringRes
import app.concat.editor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.api.Clip
import app.concat.editor.concat
import app.concat.editor.engine.MotionPreviewPose
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.theme.Spacing
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.withFrameNanos

/*
 * The clip's look beyond its placement: crop, mask and animation. Each is a
 * field of `updateClip`'s patch (`crop`, `masks`, `motion`). Crop and mask
 * controls commit as they change; the animation picker keeps its selection
 * local and commits only when its confirmation check is pressed. JSON `null`
 * takes a crop or the animation off.
 */

/** A row of chips that scrolls sideways when it is wider than the panel. */
@Composable
private fun <T> Chips(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        for (option in options) ChoiceChip(label(option), option == selected, onClick = { onSelect(option) })
    }
}

private fun JSONObject?.number(name: String, default: Double): Double =
    this?.optDouble(name, default)?.takeIf { !it.isNaN() } ?: default

/**
 * How much is cut off each side, as fractions of the picture. Each side
 * stops short of meeting its opposite, so something is always left.
 */
@Composable
fun CropPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val crop = clip.crop
    var left by remember(clip.id) { mutableFloatStateOf(crop.number("left", 0.0).toFloat()) }
    var top by remember(clip.id) { mutableFloatStateOf(crop.number("top", 0.0).toFloat()) }
    var right by remember(clip.id) { mutableFloatStateOf(crop.number("right", 0.0).toFloat()) }
    var bottom by remember(clip.id) { mutableFloatStateOf(crop.number("bottom", 0.0).toFloat()) }
    fun send() {
        val none = left <= 0f && top <= 0f && right <= 0f && bottom <= 0f
        onApply(
            JSONObject().put(
                "crop",
                if (none) JSONObject.NULL
                else JSONObject().put("left", left.toDouble()).put("top", top.toDouble())
                    .put("right", right.toDouble()).put("bottom", bottom.toDouble()),
            ),
        )
    }
    fun percent(value: Float) = "${(value * 100).toInt()}%"
    // Each side may take what its opposite leaves, less a tenth of the picture.
    fun room(opposite: Float) = 0f..(0.9f - opposite).coerceAtLeast(0f)
    ToolPanel(
        stringResource(R.string.clipInspector_crop),
        onClose = onClose,
        onConfirm = onClose,
        actions = {
            ChoiceChip(stringResource(R.string.phoneCommon_reset), false, onClick = {
                left = 0f; top = 0f; right = 0f; bottom = 0f
                send()
            })
        },
    ) {
        ValueSlider(stringResource(R.string.common_left), left, room(right), ::percent, onChange = { left = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_right), right, room(left), ::percent, onChange = { right = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_top), top, room(bottom), ::percent, onChange = { top = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_bottom), bottom, room(top), ::percent, onChange = { bottom = it }, onDone = ::send)
    }
}

/** The shapes a mask is drawn from, by the document's names; null is no mask. */
private val MASK_SHAPES = listOf(null, "linear", "mirror", "circle", "rectangle", "heart", "star")

@Composable
private fun shapeLabel(shape: String?): String = when (shape) {
    null -> stringResource(R.string.phoneCommon_none)
    "linear" -> stringResource(R.string.mediaPane_shapeLine)
    "mirror" -> stringResource(R.string.phoneClipLook_band)
    "rectangle" -> stringResource(R.string.phoneClipLook_box)
    "circle" -> stringResource(R.string.mask_circle)
    "heart" -> stringResource(R.string.mask_heart)
    "star" -> stringResource(R.string.mask_star)
    else -> shape.replaceFirstChar { it.uppercase() }
}

/**
 * One mask: a shape, how soft its edge is, and whether it
 * keeps the inside or the outside. A clip that already has several keeps
 * the rest; this edits the top one. Its place and size are kept as they
 * were, so a mask moved elsewhere (on the desktop) stays where it is.
 */
@Composable
fun MaskPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val first = clip.masks.firstOrNull()
    var shape by remember(clip.id) { mutableStateOf(first?.optJSONObject("source")?.optString("shape")?.ifEmpty { null }) }
    var feather by remember(clip.id) { mutableFloatStateOf(first.number("feather", 0.0).toFloat()) }
    var invert by remember(clip.id) { mutableStateOf(first?.optBoolean("invert") ?: false) }
    fun send() {
        val rest = clip.masks.drop(1)
        val masks = org.json.JSONArray()
        val chosen = shape
        if (chosen != null) {
            // A new shape is a new mask (its own size); the same shape keeps its numbers.
            val sameShape = first?.optJSONObject("source")?.optString("shape") == chosen
            val mask = if (first != null && sameShape) JSONObject(first.toString())
            else JSONObject().apply { first?.optString("id")?.takeIf { it.isNotEmpty() }?.let { put("id", it) } }
                .put("source", JSONObject().put("kind", "shape").put("shape", chosen))
            mask.put("feather", feather.toDouble()).put("invert", invert)
            masks.put(mask)
        }
        rest.forEach { masks.put(it) }
        onApply(JSONObject().put("masks", masks))
    }
    ToolPanel(stringResource(R.string.mask_title), onClose = onClose, onConfirm = onClose) {
        Chips(MASK_SHAPES, shape, { shapeLabel(it) }) {
            shape = it
            send()
        }
        if (shape != null) {
            ValueSlider(stringResource(R.string.clipInspector_feather), feather, 0f..1f, { "${(it * 100).toInt()}%" }, onChange = { feather = it }, onDone = ::send)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                ChoiceChip(stringResource(R.string.phoneClipLook_keepInside), !invert, onClick = { invert = false; send() })
                ChoiceChip(stringResource(R.string.phoneClipLook_keepOutside), invert, onClick = { invert = true; send() })
            }
        }
    }
}

/** Which of a clip's three motions the Animation panel is showing. */
private enum class Phase(val field: String, @StringRes val title: Int) {
    Enter("in", R.string.motion_in),
    Exit("out", R.string.motion_out),
    Loop("loop", R.string.motion_loop),
}

private val ENTRANCES = listOf("fade", "slide-left", "slide-right", "slide-up", "slide-down", "zoom-in", "zoom-out", "pop", "drop", "rise", "spin", "flip", "swing", "squash")
private val LOOPS = listOf("pulse", "heartbeat", "float", "wiggle", "sway", "jitter", "spin", "flicker", "breathe")

@Composable
private fun moveLabel(kind: String?): String = when (kind) {
    null -> stringResource(R.string.phoneCommon_none)
    "fade" -> stringResource(R.string.motion_fade)
    "slide-left" -> stringResource(R.string.phoneClipLook_slideLeft)
    "slide-right" -> stringResource(R.string.phoneClipLook_slideRight)
    "slide-up" -> stringResource(R.string.phoneClipLook_slideUp)
    "slide-down" -> stringResource(R.string.phoneClipLook_slideDown)
    "zoom-in" -> stringResource(R.string.phoneClipLook_zoomIn)
    "zoom-out" -> stringResource(R.string.phoneClipLook_zoomOut)
    "pop" -> stringResource(R.string.motion_pop)
    "drop" -> stringResource(R.string.motion_drop)
    "rise" -> stringResource(R.string.motion_rise)
    "spin" -> stringResource(R.string.motion_spin)
    "flip" -> stringResource(R.string.motion_flip)
    "swing" -> stringResource(R.string.motion_swing)
    "squash" -> stringResource(R.string.motion_squash)
    "pulse" -> stringResource(R.string.motion_pulse)
    "heartbeat" -> stringResource(R.string.motion_heartbeat)
    "float" -> stringResource(R.string.motion_float)
    "wiggle" -> stringResource(R.string.motion_wiggle)
    "sway" -> stringResource(R.string.motion_sway)
    "jitter" -> stringResource(R.string.motion_jitter)
    "flicker" -> stringResource(R.string.motion_flicker)
    "breathe" -> stringResource(R.string.motion_breathe)
    else -> kind.replace('-', ' ').replaceFirstChar { it.uppercase() }
}

/**
 * How the clip comes on, goes off, and moves all along (`motion`): a move
 * by name for each, and how long it takes. All three empty takes the
 * animation off.
 */
@Composable
fun AnimationPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var phase by remember(clip.id) { mutableStateOf(Phase.Enter) }
    // Per phase: the move's name (null for none) and its seconds.
    val motion = clip.motion
    val kinds = remember(clip.id) {
        Phase.entries.associateWith { motion?.optJSONObject(it.field)?.optString("kind")?.ifEmpty { null } }.toMutableMap()
    }
    val seconds = remember(clip.id) {
        Phase.entries.associateWith { (motion?.optJSONObject(it.field)).number("seconds", if (it == Phase.Loop) 1.0 else 0.5).toFloat() }.toMutableMap()
    }
    var shown by remember(clip.id) { mutableStateOf(kinds[Phase.Enter]) }
    var length by remember(clip.id) { mutableFloatStateOf(seconds.getValue(Phase.Enter)) }
    var pose by remember(clip.id) { mutableStateOf(MotionPreviewPose(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 1.0)) }
    var previewError by remember(clip.id) { mutableStateOf<String?>(null) }
    fun send() {
        kinds[phase] = shown
        seconds[phase] = length
        val out = JSONObject()
        for (each in Phase.entries) {
            val kind = kinds[each] ?: continue
            val move = JSONObject().put("kind", kind).put("seconds", seconds.getValue(each).toDouble())
            if (each == Phase.Loop) move.put("amount", motion?.optJSONObject("loop").number("amount", 1.0))
            out.put(each.field, move)
        }
        onApply(JSONObject().put("motion", if (out.length() == 0) JSONObject.NULL else out))
    }
    // An entrance and an exit share the clip; each may take up to half of it.
    val most = if (phase == Phase.Loop) 4f else (clip.duration / 2).coerceIn(0.1, 3.0).toFloat()
    LaunchedEffect(shown, phase, length) {
        val kind = shown ?: run {
            pose = MotionPreviewPose(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 1.0)
            previewError = null
            return@LaunchedEffect
        }
        var firstFrame: Long? = null
        previewError = null
        try {
            while (true) {
                val now = withFrameNanos { it }
                val start = firstFrame ?: now.also { firstFrame = it }
                val elapsed = ((now - start).coerceAtLeast(0L) / 1_000_000_000.0)
                val duration = length.coerceAtLeast(0.1f).toDouble()
                val lap = elapsed / duration
                val fraction = if (phase == Phase.Loop) lap - kotlin.math.floor(lap) else {
                    val repeat = lap % 2.0
                    if (repeat <= 1.0) repeat else 2.0 - repeat
                }
                val motionPhase = when (phase) {
                    Phase.Enter -> fraction - 1.0
                    Phase.Exit -> fraction
                    Phase.Loop -> fraction
                }
                pose = context.applicationContext.concat.api.motionPose(
                    kind = kind,
                    looping = phase == Phase.Loop,
                    phase = motionPhase,
                    amount = motion?.optJSONObject("loop").number("amount", 1.0),
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            previewError = error.message ?: "Native motion preview unavailable"
        }
    }
    ToolPanel(
        stringResource(R.string.phoneClipLook_animation),
        onClose = onClose,
        onConfirm = { send(); onClose() },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (each in Phase.entries) {
                ChoiceChip(stringResource(each.title) + if (kinds[each] != null) " •" else "", phase == each, onClick = {
                    phase = each
                    shown = kinds[each]
                    length = seconds.getValue(each)
                })
            }
        }
        PanelLabel(stringResource(if (phase == Phase.Loop) R.string.phoneClipLook_allAlong else if (phase == Phase.Enter) R.string.phoneClipLook_comesOn else R.string.phoneClipLook_goesOff))
        Chips(listOf<String?>(null) + if (phase == Phase.Loop) LOOPS else ENTRANCES, shown, { moveLabel(it) }) {
            shown = it
        }
        PanelLabel(stringResource(R.string.common_preview))
        Box(
            Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xff20242c)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.graphicsLayer {
                    translationX = (pose.dx * size.width).toFloat()
                    translationY = (pose.dy * size.height).toFloat()
                    scaleX = (pose.scale * pose.stretchX).toFloat()
                    scaleY = (pose.scale * pose.stretchY).toFloat()
                    rotationZ = pose.rotation.toFloat()
                    alpha = pose.opacity.toFloat().coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin.Center
                }.clip(RoundedCornerShape(10.dp)).background(Color(0xff7656d6)).padding(horizontal = 24.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) { androidx.compose.material3.Text("Concat", color = Color.White, fontSize = 20.sp) }
        }
        previewError?.let { PanelLabel(stringResource(R.string.phoneCatalogue_previewFailed, it)) }
        if (shown != null) {
            ValueSlider(
                stringResource(if (phase == Phase.Loop) R.string.phoneClipLook_oneLap else R.string.motion_length),
                length.coerceAtMost(most),
                0.1f..most,
                { "%.1fs".format(it) },
                onChange = { length = it },
                onDone = {},
            )
        }
    }
}
