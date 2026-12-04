package com.sprixel.spatialpet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.sprixel.spatialpet.R

/**
 * Minimal PICO SpatialUI floating retry capsule attached beneath the Volumetric container
 * via [Augment] when pet model loading fails. Built strictly on [PicoTheme] and PICO SpatialUI
 * components (zero Material).
 */
@Composable
fun PetRetryCapsule(
    onRetryLoad: () -> Unit,
) {
    Augment(
        anchor = NormalizedPoint3D.BottomFront,
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, 16.dp, 0.dp),
        cornerRadius = 28.dp,
        enableMaterialBackground = true,
    ) {
        Row(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PetLoadFailedChip()

            Button(
                onClick = onRetryLoad,
                size = ButtonDefaults.Small,
                modifier =
                    Modifier.semantics {
                        contentDescription = "Retry loading pet model"
                    },
            ) {
                Text(text = stringResource(R.string.pet_action_retry))
            }
        }
    }
}

@Composable
private fun PetLoadFailedChip() {
    Row(
        modifier =
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(PicoTheme.colorScheme.fillTertiary)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(PicoTheme.colorScheme.error),
        )
        Text(
            text = stringResource(R.string.pet_load_failed),
            style = PicoTheme.typography.labelMedium,
            color = PicoTheme.colorScheme.labelPrimary,
        )
    }
}
