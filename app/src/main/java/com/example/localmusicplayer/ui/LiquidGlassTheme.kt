package com.example.localmusicplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

private data class ArtworkThemeState(
    val bitmap: ImageBitmap?,
)

private val LocalArtworkTheme = staticCompositionLocalOf {
    ArtworkThemeState(bitmap = null)
}

@Composable
fun LiquidGlassTheme(
    artworkTrackUri: String? = null,
    artworkBitmap: ImageBitmap? = null,
    content: @Composable () -> Unit,
) {
    val artwork = remember(artworkTrackUri, artworkBitmap) { ArtworkThemeState(artworkBitmap) }

    val scheme = darkColorScheme(
        primary = Color(0xFF38BDF8),
        secondary = Color(0xFF22D3EE),
        tertiary = Color(0xFF22D3EE),
        background = Color(0xFF000000),
        surface = Color(0xFF0B0E14),
        surfaceVariant = Color(0x1AFFFFFF),
        onPrimary = Color(0xFF00131F),
        onSecondary = Color(0xFF00131F),
        onBackground = Color(0xFFFFFFFF),
        onSurface = Color(0xFFF5F8FF),
        onSurfaceVariant = Color(0xFF9AA7B8),
    )

    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
    ) {
        CompositionLocalProvider(
            LocalArtworkTheme provides artwork,
            LocalContentColor provides scheme.onSurface,
            content = content,
        )
    }
}

@Composable
fun LiquidGlassBackdrop(
    amoledBlackEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val artwork = LocalArtworkTheme.current
    Box(modifier.background(if (amoledBlackEnabled) Color.Black else Color(0xFF111219))) {
        if (!amoledBlackEnabled) {
            artwork.bitmap?.let { bitmap ->
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(64.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xCC111219),
                                Color(0xEE111219),
                                Color(0xFF111219),
                            ),
                        ),
                    ),
            )
        }
    }
}

@Composable
fun LiquidGlassArtworkImage(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val bitmap = LocalArtworkTheme.current.bitmap
    if (bitmap == null) {
        Box(
            modifier = modifier.background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.24f),
                        Color(0xFF20222D),
                    ),
                ),
            ),
        )
    } else {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                MaterialTheme.colorScheme.surfaceVariant,
                shape,
            )
            .border(
                width = 1.dp,
                color = Color(0x2EFFFFFF),
                shape = shape,
            ),
        content = content,
    )
}
