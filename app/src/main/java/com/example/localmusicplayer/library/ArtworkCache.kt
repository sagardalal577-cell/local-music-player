package com.example.localmusicplayer.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.File

object ArtworkCache {
    private const val NOW_PLAYING_MAX_DIMENSION = 720
    private const val MAX_THUMBNAIL_DIMENSION = 600
    private val cache = object : LruCache<String, Bitmap>(cacheSizeKb()) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int =
            (bitmap.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = mutableMapOf<String, kotlinx.coroutines.Deferred<Bitmap?>>()

    fun getCached(
        uri: Uri,
        maxDimension: Int,
        fallbackArtworkUri: Uri? = null,
    ): Bitmap? = cache.get(
        cacheKey(uri, maxDimension.coerceIn(1, NOW_PLAYING_MAX_DIMENSION), fallbackArtworkUri),
    )

    suspend fun load(
        context: Context,
        uri: Uri,
        maxDimension: Int,
        fallbackArtworkUri: Uri? = null,
    ): Bitmap? {
        val targetSize = maxDimension.coerceIn(1, NOW_PLAYING_MAX_DIMENSION)
        val key = cacheKey(uri, targetSize, fallbackArtworkUri)
        cache.get(key)?.let { return it }

        val deferred = synchronized(inFlight) {
            inFlight[key] ?: ioScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    cache.get(key) ?: loadArtwork(
                        context.applicationContext,
                        uri,
                        targetSize,
                        fallbackArtworkUri,
                    )
                        ?.also { cache.put(key, it) }
                } finally {
                    synchronized(inFlight) {
                        inFlight.remove(key)
                    }
                }
            }.also { inFlight[key] = it }
        }
        deferred.start()
        return deferred.await()
    }

    fun preload(
        context: Context,
        uri: Uri,
        maxDimension: Int = NOW_PLAYING_MAX_DIMENSION,
        fallbackArtworkUri: Uri? = null,
    ) {
        ioScope.launch {
            try {
                load(context.applicationContext, uri, maxDimension, fallbackArtworkUri)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                android.util.Log.w(TAG, "Unable to preload artwork for $uri.", exception)
            }
        }
    }

    fun embeddedArtworkData(context: Context, uri: Uri): ByteArray? {
        val source = embeddedPicture(context.applicationContext, uri) ?: return null
        return encodeArtworkData(source)
    }

    fun encodeArtworkData(source: ByteArray): ByteArray? {
        val bitmap = decodeBytes(source, NOW_PLAYING_MAX_DIMENSION) ?: return null
        return try {
            ByteArrayOutputStream().use { output ->
                val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val quality = if (format == Bitmap.CompressFormat.JPEG) 90 else 100
                if (!bitmap.compress(format, quality, output)) return null
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun loadArtwork(
        context: Context,
        uri: Uri,
        maxDimension: Int,
        fallbackArtworkUri: Uri?,
    ): Bitmap? {
        embeddedPicture(context, uri)?.let { bytes ->
            decodeBytes(bytes, maxDimension)?.let { return it }
        }
        thumbnail(context, uri, maxDimension)?.let { return it }
        localFolderArtwork(context, uri, maxDimension)?.let { return it }
        return fallbackArtworkUri?.let { decodeFallbackArtworkUri(context, it, maxDimension) }
    }

    private fun embeddedPicture(context: Context, uri: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.embeddedPicture
        } catch (_: RuntimeException) {
            null
        } finally {
            try {
                retriever.release()
            } catch (exception: RuntimeException) {
                android.util.Log.w(TAG, "Unable to release metadata retriever for $uri.", exception)
            }
        }
    }

    private fun thumbnail(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            context.contentResolver.loadThumbnail(
                uri,
                Size(MAX_THUMBNAIL_DIMENSION, MAX_THUMBNAIL_DIMENSION),
                null,
            ).fitWithin(maxDimension)
        } catch (_: Exception) {
            null
        }
    }

    private fun localFolderArtwork(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        val sourceFile = localFile(context, uri) ?: return null
        val directory = sourceFile.parentFile ?: return null
        return LOCAL_COVER_NAMES
            .asSequence()
            .map { File(directory, it) }
            .filter(File::isFile)
            .mapNotNull { decodeFile(it, maxDimension) }
            .firstOrNull()
    }

    private fun decodeFallbackArtworkUri(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)?.fitWithin(maxDimension)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun localFile(context: Context, uri: Uri): File? {
        if (uri.scheme == "file") return uri.path?.let(::File)
        if (uri.scheme != "content") return null

        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                val pathColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (pathColumn < 0 || !cursor.moveToFirst()) null
                else cursor.getString(pathColumn)?.let(::File)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeBytes(bytes: ByteArray, maxDimension: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?.fitWithin(maxDimension)
        } catch (exception: RuntimeException) {
            android.util.Log.w(TAG, "Ignoring invalid embedded artwork.", exception)
            null
        }
    }

    private fun decodeFile(file: File, maxDimension: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            }
            BitmapFactory.decodeFile(file.path, options)?.fitWithin(maxDimension)
        } catch (exception: RuntimeException) {
            android.util.Log.w(TAG, "Ignoring invalid folder artwork at ${file.path}.", exception)
            null
        }
    }

    private fun sampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var sampleSize = 1
        while (width / sampleSize > maxDimension || height / sampleSize > maxDimension) {
            if (sampleSize > Int.MAX_VALUE / 2) return sampleSize
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun Bitmap.fitWithin(maxDimension: Int): Bitmap {
        val largestSide = maxOf(width, height)
        if (largestSide <= maxDimension) return this
        val scale = maxDimension.toFloat() / largestSide
        val resized = Bitmap.createScaledBitmap(
            this,
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (resized !== this) recycle()
        return resized
    }

    private fun cacheKey(
        uri: Uri,
        maxDimension: Int,
        fallbackArtworkUri: Uri?,
    ): String = "${uri.normalizeScheme()}@$maxDimension|${fallbackArtworkUri?.normalizeScheme()}"

    private fun cacheSizeKb(): Int =
        (Runtime.getRuntime().maxMemory() / 1024L / 8L)
            .coerceIn(1L, Int.MAX_VALUE.toLong())
            .toInt()

    private val LOCAL_COVER_NAMES = listOf("cover.jpg", "folder.jpg", "album.jpg", "front.jpg")
    private const val TAG = "ArtworkCache"
}
