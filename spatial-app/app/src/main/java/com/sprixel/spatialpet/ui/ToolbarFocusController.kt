package com.sprixel.spatialpet.ui

import androidx.annotation.StringRes
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates focus-driven visibility for the floating SpatialUI toolbar:
 * - Default hidden on cold start
 * - Shown immediately while the pet or toolbar is hovered, grabbed, settings are open, or loading fails
 * - Temporarily shown on interaction or container focus return, then auto-hidden after [hideDelayMs]
 */
internal class ToolbarFocusController(
    private val scope: CoroutineScope,
    private val hideDelayMs: Long = DEFAULT_HIDE_DELAY_MS,
) {
    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private var petHovered: Boolean = false
    private val hoveredToolbarRegions = mutableSetOf<String>()
    private var grabActive: Boolean = false
    private var settingsOpen: Boolean = false
    private var loadFailed: Boolean = false
    private var graceVisible: Boolean = false
    private var lastContainerFocused: Boolean? = null
    private var hideJob: Job? = null

    private val toolbarHovered: Boolean
        get() = hoveredToolbarRegions.isNotEmpty()

    private fun hasActiveHold(): Boolean =
        loadFailed || petHovered || toolbarHovered || grabActive || settingsOpen

    fun onPetHoverChanged(hovered: Boolean) {
        if (petHovered == hovered) return
        petHovered = hovered
        if (!hovered && !hasActiveHold()) {
            scheduleGraceHide()
        } else {
            recompute()
        }
    }

    fun onToolbarRegionHoverChanged(
        region: String,
        hovered: Boolean,
    ) {
        val changed =
            if (hovered) {
                hoveredToolbarRegions.add(region)
            } else {
                hoveredToolbarRegions.remove(region)
            }
        if (!changed) return
        if (!hovered && !hasActiveHold()) {
            scheduleGraceHide()
        } else {
            recompute()
        }
    }

    fun clearToolbarHover() {
        if (hoveredToolbarRegions.isEmpty()) return
        hoveredToolbarRegions.clear()
        recompute()
    }

    fun onGrabActiveChanged(active: Boolean) {
        if (grabActive == active) return
        grabActive = active
        if (!active && !hasActiveHold()) {
            scheduleGraceHide()
        } else {
            recompute()
        }
    }

    fun onInteraction() {
        graceVisible = true
        recompute()
        if (!hasActiveHold()) {
            scheduleGraceHide()
        }
    }

    fun onSettingsOpenChanged(open: Boolean) {
        if (settingsOpen == open) return
        settingsOpen = open
        if (!open && !hasActiveHold()) {
            scheduleGraceHide()
        } else {
            recompute()
        }
    }

    fun onLoadFailedChanged(failed: Boolean) {
        if (loadFailed == failed) return
        loadFailed = failed
        if (!failed && !hasActiveHold()) {
            cancelHideTimer()
            graceVisible = false
        }
        recompute()
    }

    fun onContainerFocusChanged(focused: Boolean) {
        val previous = lastContainerFocused
        lastContainerFocused = focused
        if (previous == null) {
            // Keep default hidden on initial startup focus emission.
            return
        }
        if (!previous && focused) {
            onInteraction()
        } else if (previous && !focused) {
            if (!hasActiveHold()) {
                cancelHideTimer()
                graceVisible = false
            }
            recompute()
        }
    }

    fun dispose() {
        cancelHideTimer()
    }

    private fun scheduleGraceHide() {
        graceVisible = true
        recompute()
        cancelHideTimer()
        if (!scope.isActive) return
        hideJob =
            scope.launch {
                delay(hideDelayMs)
                graceVisible = false
                recompute()
            }
    }

    private fun cancelHideTimer() {
        hideJob?.cancel()
        hideJob = null
    }

    private fun recompute() {
        val active = hasActiveHold()
        if (active) {
            cancelHideTimer()
        }
        _isVisible.value = active || graceVisible
    }

    companion object {
        const val DEFAULT_HIDE_DELAY_MS: Long = 2_500L
    }
}

/**
 * Passively observes spatial/mouse hover enter, move, exit, and press events on [PointerEventPass.Initial]
 * without consuming pointer changes so downstream tap/drag recognizers remain unaffected.
 */
internal fun Modifier.observePointerHover(
    key: Any = Unit,
    onHoverChanged: (Boolean) -> Unit,
    onPress: (() -> Unit)? = null,
): Modifier =
    pointerInput(key) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                when (event.type) {
                    PointerEventType.Enter -> onHoverChanged(true)
                    PointerEventType.Move -> {
                        if (event.changes.none { it.pressed }) {
                            onHoverChanged(true)
                        }
                    }
                    PointerEventType.Exit -> onHoverChanged(false)
                    PointerEventType.Press -> onPress?.invoke()
                    else -> Unit
                }
            }
        }
    }

@StringRes
internal fun petStateLabelRes(state: PetState): Int =
    when (state) {
        PetState.IDLE -> R.string.pet_state_idle
        PetState.THINKING -> R.string.pet_state_thinking
        PetState.WORKING -> R.string.pet_state_working
        PetState.WAITING -> R.string.pet_state_waiting
        PetState.DONE -> R.string.pet_state_done
        PetState.ERROR -> R.string.pet_state_error
        PetState.HELD -> R.string.pet_state_held
        PetState.HAPPY -> R.string.pet_state_happy
        PetState.SLEEPY -> R.string.pet_state_sleepy
    }
