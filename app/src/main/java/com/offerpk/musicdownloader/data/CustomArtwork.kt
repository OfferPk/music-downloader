package com.offerpk.musicdownloader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Custom cover artwork (v2.63).
 *
 * A custom cover is an app-private, square JPEG copy in
 * `files/custom_artwork/`. It never replaces or edits the audio
 * file or the downloaded original thumbnail: removing it simply
 * clears the database pointer (and deletes only that managed
 * copy), so every surface falls back to the original artwork.
 * Category membership and queues are untouched.
 */
object CustomArtwork {
    enum class Owner(val prefix: String) {
        SONG("song"),
        PLAYLIST("playlist"),
    }

    const val DIRECTORY_NAME = "custom_artwork"
    const val MAX_INPUT_BYTES = 20L * 1024L * 1024L
    const val MAX_OUTPUT_BYTES = 2L * 1024L * 1024L
    const val MAX_DIMENSION = 16_000
    const val MAX_PIXELS = 50_000_000L
    const val MIN_DIMENSION = 16
    const val OUTPUT_SIZE = 1024

    data class CropRect(val left: Int, val top: Int, val size: Int)

    /** Custom first, original second; a missing custom file falls back. */
    fun select(
        customPath: String?,
        originalPath: String?,
        exists: (String) -> Boolean = { true },
    ): String? {
        val custom = customPath?.trim()?.takeIf { it.isNotEmpty() }
        if (custom != null && exists(custom)) return custom
        return originalPath?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Playlist cover: one custom image, else the member collage. */
    fun selectPlaylist(
        customPath: String?,
        memberPaths: List<String>,
        exists: (String) -> Boolean = { true },
    ): List<String> {
        val custom = customPath?.trim()?.takeIf { it.isNotEmpty() }
        if (custom != null && exists(custom)) return listOf(custom)
        return memberPaths.map { it.trim() }.filter { it.isNotEmpty() }
            .distinct().take(4)
    }

    /** Center square, exactly what the preview shows (Crop). */
    fun centerSquare(width: Int, height: Int): CropRect? {
        if (width <= 0 || height <= 0) return null
        val size = minOf(width, height)
        return CropRect((width - size) / 2, (height - size) / 2, size)
    }

    fun isAcceptableImage(
        mimeType: String?,
        sizeBytes: Long?,
        width: Int,
        height: Int,
    ): Boolean {
        if (mimeType != null && !mimeType.startsWith("image/")) return false
        if (mimeType == "image/svg+xml") return false
        if (sizeBytes != null && (sizeBytes <= 0L || sizeBytes > MAX_INPUT_BYTES)) {
            return false
        }
        if (width < MIN_DIMENSION || height < MIN_DIMENSION) return false
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) return false
        return width.toLong() * height.toLong() <= MAX_PIXELS
    }

    /**
     * Stable Coil cache key. A replaced cover gets a new unique
     * file name, and mtime/size are part of the key too, so a
     * stale bitmap can never be served for a new cover.
     */
    fun cacheKey(path: String, lastModifiedMs: Long, sizeBytes: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return "custom-artwork:$digest:$lastModifiedMs:$sizeBytes"
    }

    fun fileName(owner: Owner, ownerId: Long, stampMs: Long, nonce: String): String {
        val safeNonce = nonce.lowercase().filter { it.isLetterOrDigit() }
            .take(16).ifBlank { "cover" }
        return "${owner.prefix}-${ownerId.coerceAtLeast(0L)}-" +
            "${stampMs.coerceAtLeast(0L)}-$safeNonce.jpg"
    }

    private val FILE_NAME = Regex(
        "^(song|playlist)-[0-9]+-[0-9]+-[a-z0-9]{1,16}\\.jpg$",
    )

    fun isManagedFileName(name: String, owner: Owner? = null): Boolean {
        if (!FILE_NAME.matches(name)) return false
        return owner == null || name.startsWith("${owner.prefix}-")
    }

    /**
     * Backup metadata is a bare managed file name only — never a
     * path and never image bytes. Anything else is dropped.
     */
    fun sanitizedBackupFileName(name: String?, owner: Owner): String? {
        val clean = name?.trim().orEmpty()
        if (clean.contains('/') || clean.contains('\\')) return null
        return clean.takeIf { isManagedFileName(it, owner) }
    }

    fun backupFileName(path: String?, owner: Owner): String? =
        sanitizedBackupFileName(path?.let { File(it).name }, owner)

    /**
     * Only a managed JPEG directly inside a `custom_artwork`
     * folder may ever be deleted by artwork code. Audio files,
     * original thumbnails and user images cannot match.
     */
    fun isManagedPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val file = File(path)
        return file.parentFile?.name == DIRECTORY_NAME &&
            isManagedFileName(file.name)
    }

    fun deleteManaged(path: String?): Boolean {
        if (!isManagedPath(path)) return false
        val file = File(path!!)
        if (!file.isFile) return false
        // Re-check the canonical parent right before deleting.
        val parent = runCatching { file.canonicalFile.parentFile }.getOrNull()
            ?: return false
        if (parent.name != DIRECTORY_NAME) return false
        return file.delete()
    }
}

/** Effective song artwork with on-disk fallback. */
fun Song.effectiveArtworkPath(): String? = CustomArtwork.select(
    customArtworkPath,
    thumbnailPath,
) { File(it).isFile }

/**
 * Imports a picked image as a bounded square JPEG copy.
 * The source image and the song's audio/original thumbnail are
 * only read, never modified.
 */
object CustomArtworkStore {

    fun directory(context: Context): File =
        File(context.filesDir, CustomArtwork.DIRECTORY_NAME)

    suspend fun importImage(
        context: Context,
        uri: Uri,
        owner: CustomArtwork.Owner,
        ownerId: Long,
    ): String? = withContext(Dispatchers.IO) {
        runCatching { importImageBlocking(context, uri, owner, ownerId) }
            .getOrNull()
    }

    private fun importImageBlocking(
        context: Context,
        uri: Uri,
        owner: CustomArtwork.Owner,
        ownerId: Long,
    ): String? {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)
        val declaredSize = querySize(context, uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        if (!CustomArtwork.isAcceptableImage(
                mimeType, declaredSize, bounds.outWidth, bounds.outHeight,
            )
        ) {
            return null
        }

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        var current = decoded
        try {
            current = applyOrientation(current, orientation)
            val crop = CustomArtwork.centerSquare(current.width, current.height)
                ?: return null
            val square = Bitmap.createBitmap(
                current, crop.left, crop.top, crop.size, crop.size,
            )
            if (square !== current) {
                current.recycle()
                current = square
            }
            val target = minOf(CustomArtwork.OUTPUT_SIZE, current.width)
            val scaled = if (current.width == target) {
                current
            } else {
                Bitmap.createScaledBitmap(current, target, target, true).also {
                    if (it !== current) current.recycle()
                    current = it
                }
            }
            // Flatten transparency onto white for JPEG.
            val flattened = Bitmap.createBitmap(
                scaled.width, scaled.height, Bitmap.Config.ARGB_8888,
            )
            Canvas(flattened).apply {
                drawColor(Color.WHITE)
                drawBitmap(scaled, 0f, 0f, null)
            }
            if (flattened !== scaled) {
                scaled.recycle()
                current = flattened
            }
            return writeJpeg(context, current, owner, ownerId)
        } finally {
            if (!current.isRecycled) current.recycle()
        }
    }

    private fun querySize(context: Context, uri: Uri): Long? =
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.SIZE), null, null, null,
            )?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                    cursor.getLong(index)
                } else {
                    null
                }
            }
        }.getOrNull()

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        var w = width
        var h = height
        while (maxOf(w, h) > CustomArtwork.OUTPUT_SIZE * 2 && sample < 64) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true,
        )
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun writeJpeg(
        context: Context,
        bitmap: Bitmap,
        owner: CustomArtwork.Owner,
        ownerId: Long,
    ): String? {
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val nonce = System.nanoTime().toString(36)
        val name = CustomArtwork.fileName(
            owner, ownerId, System.currentTimeMillis(), nonce,
        )
        val target = File(dir, name)
        val temp = File(dir, ".$name.tmp")
        try {
            for (quality in listOf(88, 75, 60, 45)) {
                FileOutputStream(temp).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                        return null
                    }
                    out.flush()
                }
                if (temp.length() in 1..CustomArtwork.MAX_OUTPUT_BYTES) break
            }
            if (temp.length() !in 1..CustomArtwork.MAX_OUTPUT_BYTES) return null
            if (!temp.renameTo(target)) return null
            return target.absolutePath
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * Copy a same-phone managed cover found by backup metadata to
     * a fresh unique file for this owner. Image bytes never travel
     * inside the backup JSON itself.
     */
    suspend fun copyManagedForBackup(
        artworkDir: File?,
        backupFileName: String?,
        owner: CustomArtwork.Owner,
        ownerId: Long,
    ): String? = withContext(Dispatchers.IO) {
        val dir = artworkDir ?: return@withContext null
        val clean = CustomArtwork.sanitizedBackupFileName(backupFileName, owner)
            ?: return@withContext null
        val source = File(dir, clean)
        if (!source.isFile || source.length() !in 1..CustomArtwork.MAX_OUTPUT_BYTES) {
            return@withContext null
        }
        if (!dir.isDirectory && !dir.mkdirs()) return@withContext null
        val name = CustomArtwork.fileName(
            owner, ownerId, System.currentTimeMillis(),
            System.nanoTime().toString(36),
        )
        val target = File(dir, name)
        val temp = File(dir, ".$name.tmp")
        try {
            source.inputStream().use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            }
            if (temp.length() != source.length() || !temp.renameTo(target)) {
                null
            } else {
                target.absolutePath
            }
        } catch (_: Exception) {
            null
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
