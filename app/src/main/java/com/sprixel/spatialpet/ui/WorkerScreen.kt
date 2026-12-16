package com.sprixel.spatialpet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.appString

internal fun workerLabel(connection: RelayConnectionState, state: PetState?): Int =
    when (connection) {
        RelayConnectionState.DISCONNECTED -> R.string.toolbar_conn_offline
        RelayConnectionState.CONNECTING -> R.string.toolbar_conn_connecting
        RelayConnectionState.CONNECTED ->
            state?.takeIf { it in PetState.HARNESS_STATES }?.let(::petStateLabelRes)
                ?: R.string.toolbar_conn_online
    }

/** Leave the model's face visible on unused desks. Never mirror local pet reactions here. */
@Composable
internal fun WorkerScreen(tool: String, connection: RelayConnectionState, state: PetState?) {
    if (tool.isBlank()) return
    val colors = PicoTheme.colorScheme
    val accent = when (state.takeIf { connection == RelayConnectionState.CONNECTED }) {
        PetState.WAITING -> colors.alert
        PetState.ERROR -> colors.error
        PetState.DONE -> colors.passable
        PetState.THINKING, PetState.WORKING -> colors.interaction
        else -> colors.labelPrimaryLight.copy(alpha = 0.65f)
    }
    Column(
        // Match the opaque ink material in office.py so the original face never bleeds through.
        modifier = Modifier.fillMaxSize().background(Color(0xFF183944), RoundedCornerShape(14.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        HarnessLogo(tool, 38.dp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(13.dp).background(accent, CircleShape))
            Text(
                text = appString(workerLabel(connection, state)),
                style = PicoTheme.typography.titleSmall.copy(fontSize = 26.sp, lineHeight = 34.sp),
                color = colors.labelPrimaryLight,
                maxLines = 1,
            )
        }
    }
}
