package com.cyber6.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Size
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.InvertedLuminanceSource
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.EnumMap

/**
 * Decodes a QR code from an image chosen by the user.
 *
 * The image is read through the URI grant returned by Android's
 * document picker, so no gallery/storage permission is needed.
 * Large photos are down-sampled before decoding, EXIF orientation
 * is applied, and ZXing is tried with both normal and inverted
 * luminance (some screenshots/photos contain white-on-black codes).
 */
object QrImageDecoder {

    private const val MAX_DIMENSION = 3200
    private const val MAX_IMAGE_BYTES = 32 * 1024 * 1024

    @Throws(IOException::class)
    fun decode(context: Context, uri: Uri): String? {
        // Read the selected image once. Some document providers do
        // not reliably support opening the same URI repeatedly for
        // bounds, bitmap and EXIF passes.
        val bytes = try {
            readImageBytes(context, uri)
        } catch (error: Exception) {
            // Some gallery providers refuse stream/descriptor reads
            // for a picker URI but still serve a large thumbnail.
            if (Build.VERSION.SDK_INT >= 29) {
                val thumbnail = runCatching {
                    context.contentResolver.loadThumbnail(
                        uri, Size(MAX_DIMENSION, MAX_DIMENSION), null
                    )
                }.getOrNull()
                if (thumbnail != null) {
                    try {
                        return decodeSource(BitmapLuminanceSource(thumbnail))
                    } finally {
                        thumbnail.recycle()
                    }
                }
            }
            throw IOException(
                "Could not open image (${uri.scheme}://${uri.authority}, " +
                    "type=${context.contentResolver.getType(uri)}, " +
                    "${error.javaClass.simpleName}: ${error.message})",
                error
            )
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(ByteArrayInputStream(bytes), null, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        var bitmap = BitmapFactory.decodeStream(
            ByteArrayInputStream(bytes), null, options
        ) ?: return null

        try {
            bitmap = applyExifOrientation(bytes, bitmap)
            return decodeSource(BitmapLuminanceSource(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    @Throws(IOException::class)
    private fun readImageBytes(context: Context, uri: Uri): ByteArray {
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { return readLimited(it) }

        // Fallbacks for providers whose openInputStream returns
        // null even though the picker granted read access.
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { return readLimited(it) }
        }
        resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            descriptor.createInputStream().use { return readLimited(it) }
        }
        throw IOException("Could not open image")
    }

    @Throws(IOException::class)
    private fun readLimited(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_IMAGE_BYTES) throw IOException("Image is too large")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    /** Pure luminance-matrix entry point used by the JVM tests. */
    internal fun decodeLuminance(width: Int, height: Int, matrix: ByteArray): String? {
        require(matrix.size >= width * height) { "Luminance matrix is too small" }
        return decodeSource(MatrixLuminanceSource(width, height, matrix))
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= MAX_DIMENSION) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifOrientation(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ByteArrayInputStream(bytes).use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }

        return try {
            val rotated = Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
            )
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun decodeSource(source: LuminanceSource): String? {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
            put(DecodeHintType.TRY_HARDER, true)
            put(DecodeHintType.CHARACTER_SET, "UTF-8")
        }
        val reader = MultiFormatReader().apply { setHints(hints) }
        val candidates = listOf(
            BinaryBitmap(HybridBinarizer(source)),
            BinaryBitmap(GlobalHistogramBinarizer(source)),
            BinaryBitmap(HybridBinarizer(InvertedLuminanceSource(source))),
            BinaryBitmap(GlobalHistogramBinarizer(InvertedLuminanceSource(source)))
        )

        for (candidate in candidates) {
            try {
                val text = reader.decodeWithState(candidate).text
                if (!text.isNullOrBlank()) return text
            } catch (_: Exception) {
                // Try the next binarizer / polarity.
            } finally {
                reader.reset()
            }
        }
        return null
    }

    private class MatrixLuminanceSource(
        width: Int,
        height: Int,
        private val matrix: ByteArray
    ) : LuminanceSource(width, height) {

        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val result = if (row == null || row.size < width) ByteArray(width) else row
            System.arraycopy(matrix, y * width, result, 0, width)
            return result
        }

        override fun getMatrix(): ByteArray = matrix
    }

    private class BitmapLuminanceSource(
        private val bitmap: Bitmap
    ) : LuminanceSource(bitmap.width, bitmap.height) {

        private val pixels = IntArray(width)

        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val result = if (row == null || row.size < width) ByteArray(width) else row
            bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                result[x] = luminance(pixels[x])
            }
            return result
        }

        override fun getMatrix(): ByteArray {
            val result = ByteArray(width * height)
            for (y in 0 until height) {
                bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
                val offset = y * width
                for (x in 0 until width) {
                    result[offset + x] = luminance(pixels[x])
                }
            }
            return result
        }

        private fun luminance(pixel: Int): Byte {
            val alpha = pixel ushr 24
            var red = (pixel shr 16) and 0xFF
            var green = (pixel shr 8) and 0xFF
            var blue = pixel and 0xFF
            if (alpha < 255) {
                // Composite over white so transparent QR backgrounds
                // do not turn black.
                red = (red * alpha + 255 * (255 - alpha)) / 255
                green = (green * alpha + 255 * (255 - alpha)) / 255
                blue = (blue * alpha + 255 * (255 - alpha)) / 255
            }
            return ((red * 299 + green * 587 + blue * 114) / 1000).toByte()
        }
    }
}
