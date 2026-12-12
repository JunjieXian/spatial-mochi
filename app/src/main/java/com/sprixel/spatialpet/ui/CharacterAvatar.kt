package com.sprixel.spatialpet.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.PicoTheme
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.network.HarnessToolOption
import java.io.IOException

@Composable
internal fun CharacterAvatar(
    iconPath: String,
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

    Box(modifier = modifier.size(size).clip(CircleShape).background(PicoTheme.colorScheme.fillSecondary)) {
        if (painter != null) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
internal fun HarnessLogo(toolId: String, size: Dp) {
    val tool = HarnessToolOption.fromToolIdOrNull(toolId) ?: return
    val logo = when (tool) {
        HarnessToolOption.CLAUDE_CODE -> R.drawable.harness_claudecode
        HarnessToolOption.CODEX -> R.drawable.harness_codex
        HarnessToolOption.DEEPSEEK_HARNESS -> R.drawable.harness_deepseek
        HarnessToolOption.ANTIGRAVITY -> R.drawable.harness_antigravity
    }
    Icon(
        painter = painterResource(logo),
        contentDescription = tool.displayName,
        tint = Color.Unspecified,
        modifier = Modifier.size(size),
    )
}
