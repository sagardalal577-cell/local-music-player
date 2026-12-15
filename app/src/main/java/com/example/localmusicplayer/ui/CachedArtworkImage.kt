package com.example.localmusicplayer.ui

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.example.localmusicplayer.library.ArtworkCache

@Composable
fun CachedArtworkImage(
    uri: Uri?,
    maxDimension: Int,
    fallbackArtworkUri: Uri? = null,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    fallback: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    var bitmap by remember(uri, maxDimension, fallbackArtworkUri) {
        mutableStateOf(uri?.let {
            ArtworkCache.getCached(it, maxDimension, fallbackArtworkUri)
        })
    }

    LaunchedEffect(uri, maxDimension, fallbackArtworkUri) {
        bitmap = uri?.let {
            ArtworkCache.load(context, it, maxDimension, fallbackArtworkUri)
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    if (imageBitmap == null) {
        Box(modifier, contentAlignment = Alignment.Center, content = fallback)
    } else {
        Image(
            bitmap = imageBitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}
