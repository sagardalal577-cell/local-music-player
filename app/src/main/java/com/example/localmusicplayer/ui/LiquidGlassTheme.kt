package com.example.localmusicplayer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

data class LiquidGlassPalette(
    val accent: Color,
    val secondary: Color,
    val glow: Color,
)

private data class ArtworkThemeState(
    val bitmap: Bitmap?,
    val palette: LiquidGlassPalette,
)

private val DefaultGlassPalette = LiquidGlassPalette(
    accent = Color(0xFF9BCBFF),
    secondary = Color(0xFFB7A1FF),
    glow = Color(0xFF5279B8),
)

private val LocalArtworkTheme = staticCompositionLocalOf {
    ArtworkThemeState(bitmap = null, palette = DefaultGlassPalette)
}

@Composable
fun LiquidGlassTheme(
    amoledBlackEnabled: Boolean,
    artworkUri: Uri? = null,
    artworkData: ByteArray? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val artwork by produceState(
        initialValue = ArtworkThemeState(bitmap = null, palette = DefaultGlassPalette),
        key1 = artworkUri,
        key2 = artworkData,
    ) {
        value = withContext(Dispatchers.IO) {
            val bitmap = decodeArtwork(context, artworkUri, artworkData)
            ArtworkThemeState(bitmap, bitmap?.let(::extractPalette) ?: DefaultGlassPalette)
        }
    }

    val background = if (amoledBlackEnabled) Color.Black else Color(0xFF111219)
    val scheme = darkColorScheme(
        primary = artwork.palette.accent,
        secondary = artwork.palette.secondary,
        tertiary = artwork.palette.glow,
        background = background,
        surface = if (amoledBlackEnabled) Color.Black else Color(0xFF191A23),
        onPrimary = Color(0xFF07111D),
        onSecondary = Color(0xFF120B20),
        onBackground = Color(0xFFF4F4F8),
        onSurface = Color(0xFFF4F4F8),
    )

    CompositionLocalProvider(LocalArtworkTheme provides artwork) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Typography(),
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
                    bitmap = bitmap.asImageBitmap(),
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
            bitmap = bitmap.asImageBitmap(),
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
    val palette = LocalArtworkTheme.current.palette
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.13f),
                        palette.glow.copy(alpha = 0.09f),
                        Color.White.copy(alpha = 0.045f),
                    ),
                ),
                shape,
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.48f),
                        palette.accent.copy(alpha = 0.20f),
                        Color.White.copy(alpha = 0.055f),
                    ),
                ),
                shape = shape,
            ),
        content = content,
    )
}

private fun decodeArtwork(
    context: Context,
    artworkUri: Uri?,
    artworkData: ByteArray?,
): Bitmap? {
    val options = BitmapFactory.Options().apply { inSampleSize = 4 }
    return try {
        when {
            artworkData != null -> BitmapFactory.decodeByteArray(
                artworkData,
                0,
                artworkData.size,
                options,
            )
            artworkUri != null -> context.contentResolver.openInputStream(artworkUri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            else -> null
        }
    } catch (exception: IOException) {
        Log.w(TAG, "Unable to load artwork for the Liquid Glass palette.", exception)
        null
    } catch (exception: SecurityException) {
        Log.w(TAG, "Artwork access was denied.", exception)
        null
    }
}

private fun extractPalette(bitmap: Bitmap): LiquidGlassPalette {
    val xStep = (bitmap.width / 32).coerceAtLeast(1)
    val yStep = (bitmap.height / 32).coerceAtLeast(1)
    val hsv = FloatArray(3)
    var bestColor = AndroidColor.rgb(110, 150, 220)
    var bestScore = -1f
    var secondColor = bestColor
    var secondScore = -1f

    for (y in 0 until bitmap.height step yStep) {
        for (x in 0 until bitmap.width step xStep) {
            val pixel = bitmap.getPixel(x, y)
            if (AndroidColor.alpha(pixel) < 128) continue
            AndroidColor.colorToHSV(pixel, hsv)
            val score = hsv[1] * (1f - abs(hsv[2] - 0.62f))
            if (hsv[1] < 0.18f || hsv[2] < 0.12f || hsv[2] > 0.96f) continue
            if (score > bestScore) {
                secondColor = bestColor
                secondScore = bestScore
                bestColor = pixel
                bestScore = score
            } else if (score > secondScore && pixel != bestColor) {
                secondColor = pixel
                secondScore = score
            }
        }
    }

    return LiquidGlassPalette(
        accent = composeColor(bestColor),
        secondary = composeColor(secondColor),
        glow = composeColor(bestColor).copy(alpha = 0.72f),
    )
}

private fun composeColor(color: Int): Color = Color(
    red = AndroidColor.red(color) / 255f,
    green = AndroidColor.green(color) / 255f,
    blue = AndroidColor.blue(color) / 255f,
)

private const val TAG = "LiquidGlassTheme"
