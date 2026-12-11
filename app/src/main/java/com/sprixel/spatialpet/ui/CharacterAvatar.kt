package com.sprixel.spatialpet.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import java.io.IOException

@Composable
internal fun CharacterAvatar(
    iconPath: String,
    index: Int,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val assets = LocalContext.current.assets
    val painter = remember(assets, iconPath) {
        try {
            if (iconPath.isBlank()) {
                null
            } else {
                assets.open(iconPath).use { BitmapFactory.decodeStream(it) }
                    ?.let { BitmapPainter(it.asImageBitmap()) }
            }
        } catch (_: IOException) {
            null
        }
    }

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier.fillMaxSize().clip(CircleShape)
                .background(PicoTheme.colorScheme.fillSecondary),
        ) {
            if (painter != null) {
                Icon(
                    painter = painter,
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Box(
            modifier = Modifier.align(Alignment.BottomEnd)
                .size((size / 2).coerceIn(15.dp, 20.dp))
                .clip(CircleShape)
                .background(PicoTheme.colorScheme.fillTertiary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = index.toString(),
                style = PicoTheme.typography.labelMedium,
                fontSize = 10.sp,
                lineHeight = 11.sp,
                color = PicoTheme.colorScheme.labelPrimary,
                maxLines = 1,
            )
        }
    }
}
