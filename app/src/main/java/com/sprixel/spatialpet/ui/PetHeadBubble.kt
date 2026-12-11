package com.sprixel.spatialpet.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.pet.state.PetVisualStatus
import com.sprixel.spatialpet.settings.appString
import kotlin.math.roundToInt

enum class PetBubbleAccent {
    NEUTRAL,
    INTERACTION,
    ALERT,
    PASSABLE,
    ERROR,
}

enum class PetBubbleMotion {
    NONE,
    THINKING_DOTS,
    WORKING_SPINNER,
    WAITING_PULSE,
    DONE_POP,
    ERROR_SHAKE,
    HAPPY_BOUNCE,
    SLEEPY_DRIFT,
}

data class PetBubbleUiState(
    val visible: Boolean = false,
    val state: PetState = PetState.IDLE,
    val emoji: String = "",
    val title: String = "",
    val detail: String = "",
    val accent: PetBubbleAccent = PetBubbleAccent.NEUTRAL,
    val motion: PetBubbleMotion = PetBubbleMotion.NONE,
)

private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

internal fun normalizeBubbleDetail(rawDetail: String): String =
    rawDetail.replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()

/**
 * Maps the current [PetVisualStatus] into an overhead chat-bubble presentation model.
 *
 * [PetState.IDLE] and [PetState.HELD] stay hidden so the pet remains uncluttered when resting
 * or being dragged. All other states show an expressive emoji, concise title, and optional
 * single-line [detail] truncated with ellipsis in the UI.
 */
fun resolvePetBubbleUiState(status: PetVisualStatus): PetBubbleUiState {
    val detail = normalizeBubbleDetail(status.detail)
    return when (status.state) {
        PetState.IDLE,
        PetState.HELD,
        -> PetBubbleUiState(visible = false, state = status.state)

        PetState.THINKING ->
            PetBubbleUiState(
                visible = true,
                state = PetState.THINKING,
                emoji = "💭",
                title = "思考中",
                detail = detail,
                accent = PetBubbleAccent.INTERACTION,
                motion = PetBubbleMotion.THINKING_DOTS,
            )

        PetState.WORKING ->
            PetBubbleUiState(
                visible = true,
                state = PetState.WORKING,
                emoji = "⚡",
                title = "执行中",
                detail = detail,
                accent = PetBubbleAccent.INTERACTION,
                motion = PetBubbleMotion.WORKING_SPINNER,
            )

        PetState.WAITING ->
            PetBubbleUiState(
                visible = true,
                state = PetState.WAITING,
                emoji = "✋",
                title = "等你确认",
                detail = detail,
                accent = PetBubbleAccent.ALERT,
                motion = PetBubbleMotion.WAITING_PULSE,
            )

        PetState.DONE ->
            PetBubbleUiState(
                visible = true,
                state = PetState.DONE,
                emoji = "✨",
                title = "完成了",
                detail = detail,
                accent = PetBubbleAccent.PASSABLE,
                motion = PetBubbleMotion.DONE_POP,
            )

        PetState.ERROR ->
            PetBubbleUiState(
                visible = true,
                state = PetState.ERROR,
                emoji = "😵",
                title = "出错了",
                detail = detail,
                accent = PetBubbleAccent.ERROR,
                motion = PetBubbleMotion.ERROR_SHAKE,
            )

        PetState.HAPPY ->
            PetBubbleUiState(
                visible = true,
                state = PetState.HAPPY,
                emoji = "💖",
                title = "好开心",
                detail = detail,
                accent = PetBubbleAccent.PASSABLE,
                motion = PetBubbleMotion.HAPPY_BOUNCE,
            )

        PetState.SLEEPY ->
            PetBubbleUiState(
                visible = true,
                state = PetState.SLEEPY,
                emoji = "💤",
                title = "打盹中",
                detail = detail,
                accent = PetBubbleAccent.NEUTRAL,
                motion = PetBubbleMotion.SLEEPY_DRIFT,
            )
    }
}

@StringRes
private fun PetState.bubbleTitleResOrNull(): Int? =
    when (this) {
        PetState.THINKING -> R.string.pet_bubble_thinking
        PetState.WORKING -> R.string.pet_bubble_working
        PetState.WAITING -> R.string.pet_bubble_waiting
        PetState.DONE -> R.string.pet_bubble_done
        PetState.ERROR -> R.string.pet_bubble_error
        PetState.HAPPY -> R.string.pet_bubble_happy
        PetState.SLEEPY -> R.string.pet_bubble_sleepy
        PetState.IDLE,
        PetState.HELD,
        -> null
    }

/**
 * Pure-display overhead status bubble rendered inside a fixed-bounds
 * [com.pico.spatial.core.ecs.AttachmentPanelComponent] anchored with `BOTTOM_CENTER` above the
 * pet's head. Fixed outer bounds keep the native `ViewLink` surface stable across 1-line/2-line
 * transitions and spring bounce offsets so multi-line content is never clipped. Built strictly on
 * PICO SpatialUI ([PicoTheme] and [Text], zero Material).
 */
internal const val HEAD_BUBBLE_PANEL_WIDTH_DP = 200f
internal const val HEAD_BUBBLE_PANEL_HEIGHT_DP = 88f

@Composable
fun PetHeadBubble(uiState: PetBubbleUiState, index: Int) {
    // Fill the fixed AttachmentPanelComponent surface and reserve top/side headroom for bounce/shake.
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 8.dp, end = 8.dp, top = 10.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = uiState.visible,
            enter =
                fadeIn(animationSpec = tween(durationMillis = 180)) +
                    scaleIn(
                        initialScale = 0.78f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec =
                            spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                    ),
            exit =
                fadeOut(animationSpec = tween(durationMillis = 150)) +
                    scaleOut(
                        targetScale = 0.82f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = tween(durationMillis = 150),
                    ),
        ) {
            PetHeadBubbleCard(uiState = uiState, index = index)
        }
        if (!uiState.visible && index > 0) {
            PetBubbleIndexBadge(index)
        }
    }
}

@Composable
private fun PetHeadBubbleCard(uiState: PetBubbleUiState, index: Int) {
    val accentColor = resolveAccentColor(uiState.accent)
    val surfaceColor = PicoTheme.colorScheme.fillPrimary.copy(alpha = 0.92f)
    val borderColor =
        when (uiState.accent) {
            PetBubbleAccent.ALERT,
            PetBubbleAccent.ERROR,
            -> accentColor.copy(alpha = 0.65f)
            else -> PicoTheme.colorScheme.labelPrimaryLight.copy(alpha = 0.16f)
        }
    val shakeOffsetX = remember { Animatable(0f) }
    val popOffsetY = remember { Animatable(0f) }

    LaunchedEffect(uiState.state) {
        shakeOffsetX.snapTo(0f)
        popOffsetY.snapTo(0f)
        when (uiState.motion) {
            PetBubbleMotion.ERROR_SHAKE -> {
                val offsets = listOf(-6f, 6f, -4f, 4f, -2f, 0f)
                for (target in offsets) {
                    shakeOffsetX.animateTo(target, tween(durationMillis = 45))
                }
            }
            PetBubbleMotion.DONE_POP,
            PetBubbleMotion.HAPPY_BOUNCE,
            -> {
                popOffsetY.animateTo(-5f, tween(durationMillis = 110, easing = FastOutSlowInEasing))
                popOffsetY.animateTo(
                    0f,
                    spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
            }
            else -> Unit
        }
    }

    val bubbleShape = RoundedCornerShape(14.dp)
    val localizedTitle =
        uiState.state.bubbleTitleResOrNull()?.let { appString(it) } ?: uiState.title

    Column(
        modifier =
            Modifier.offset {
                IntOffset(
                    x = shakeOffsetX.value.roundToInt(),
                    y = popOffsetY.value.roundToInt(),
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(min = 60.dp, max = 168.dp)
                    .clip(bubbleShape)
                    .background(surfaceColor)
                    .border(width = 1.dp, color = borderColor, shape = bubbleShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AnimatedContent(
                targetState = Triple(uiState.state, uiState.emoji, localizedTitle),
                transitionSpec = {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                },
                label = "PetBubbleHeader",
            ) { (state, emoji, title) ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (index > 0) PetBubbleIndexBadge(index)
                    PetBubbleStateBadge(
                        emoji = emoji,
                        motion = uiState.motion,
                        accentColor = accentColor,
                        key = state,
                    )
                    Text(
                        text = title,
                        style = PicoTheme.typography.labelMedium,
                        color = PicoTheme.colorScheme.labelPrimaryLight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (uiState.motion == PetBubbleMotion.THINKING_DOTS) {
                        ThinkingDotsIndicator(color = accentColor)
                    }
                }
            }

            if (uiState.detail.isNotEmpty()) {
                Text(
                    text = uiState.detail,
                    style = PicoTheme.typography.bodySmall,
                    color = PicoTheme.colorScheme.labelPrimaryLight.copy(alpha = 0.80f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        PetBubbleTail(
            fillColor = surfaceColor,
            borderColor = borderColor,
        )
    }
}

@Composable
private fun PetBubbleIndexBadge(index: Int) {
    Text(
        text = "#$index",
        modifier = Modifier
            .clip(CircleShape)
            .background(PicoTheme.colorScheme.fillPrimary.copy(alpha = 0.92f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        style = PicoTheme.typography.labelMedium,
        color = PicoTheme.colorScheme.labelPrimaryLight,
        maxLines = 1,
    )
}

@Composable
private fun PetBubbleStateBadge(
    emoji: String,
    motion: PetBubbleMotion,
    accentColor: Color,
    key: PetState,
) {
    val transition = rememberInfiniteTransition(label = "PetBubbleBadge_$key")
    when (motion) {
        PetBubbleMotion.WORKING_SPINNER -> {
            val angle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 900, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                label = "WorkingArc",
            )
            Canvas(modifier = Modifier.size(12.dp)) {
                drawArc(
                    color = accentColor.copy(alpha = 0.25f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = accentColor,
                    startAngle = angle,
                    sweepAngle = 110f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        PetBubbleMotion.WAITING_PULSE -> {
            val pulse by transition.animateFloat(
                initialValue = 0.85f,
                targetValue = 1.2f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "WaitingPulse",
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .graphicsLayer {
                                scaleX = pulse
                                scaleY = pulse
                            }
                            .clip(CircleShape)
                            .background(accentColor),
                )
                Text(
                    text = emoji,
                    style = PicoTheme.typography.labelMedium,
                )
            }
        }

        PetBubbleMotion.SLEEPY_DRIFT -> {
            val driftAlpha by transition.animateFloat(
                initialValue = 0.45f,
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "SleepyAlpha",
            )
            val driftOffset by transition.animateFloat(
                initialValue = 1f,
                targetValue = -2f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "SleepyOffset",
            )
            Text(
                text = emoji,
                style = PicoTheme.typography.labelMedium,
                modifier =
                    Modifier
                        .alpha(driftAlpha)
                        .offset { IntOffset(0, driftOffset.roundToInt()) },
            )
        }

        else -> {
            Text(
                text = emoji,
                style = PicoTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ThinkingDotsIndicator(color: Color) {
    val transition = rememberInfiniteTransition(label = "ThinkingDots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
        label = "ThinkingPhase",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0 until 3) {
            val distance = kotlin.math.abs(phase - index)
            val active = (1f - distance.coerceAtMost(1f))
            Box(
                modifier =
                    Modifier
                        .size(3.dp)
                        .alpha(0.35f + 0.65f * active)
                        .clip(CircleShape)
                        .background(color),
            )
        }
    }
}

@Composable
private fun PetBubbleTail(
    fillColor: Color,
    borderColor: Color,
) {
    Canvas(modifier = Modifier.size(width = 10.dp, height = 5.dp)) {
        val w = size.width
        val h = size.height
        val fillPath =
            Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.5f, h)
                lineTo(w, 0f)
                close()
            }
        drawPath(path = fillPath, color = fillColor)
        drawLine(
            color = borderColor,
            start = Offset(0f, 0f),
            end = Offset(w * 0.5f, h),
            strokeWidth = 1.dp.toPx(),
        )
        drawLine(
            color = borderColor,
            start = Offset(w * 0.5f, h),
            end = Offset(w, 0f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

@Composable
private fun resolveAccentColor(accent: PetBubbleAccent): Color =
    when (accent) {
        PetBubbleAccent.NEUTRAL -> PicoTheme.colorScheme.labelPrimaryLight.copy(alpha = 0.72f)
        PetBubbleAccent.INTERACTION -> PicoTheme.colorScheme.interaction
        PetBubbleAccent.ALERT -> PicoTheme.colorScheme.alert
        PetBubbleAccent.PASSABLE -> PicoTheme.colorScheme.passable
        PetBubbleAccent.ERROR -> PicoTheme.colorScheme.error
    }
