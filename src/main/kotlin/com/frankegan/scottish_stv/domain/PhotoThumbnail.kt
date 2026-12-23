package com.frankegan.scottish_stv.domain

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream

/** The largest upload accepted, in bytes. The web app shrinks photos well below this first. */
internal const val MAX_PHOTO_BYTES = 512 * 1024

/** The largest width or height accepted. Checked before decoding, so a tiny file can't unpack into a huge image. */
private const val MAX_PHOTO_SIDE = 1024

/** The width and height photos are stored at: sharp at the 80 px or less they're shown at. */
internal const val THUMBNAIL_SIDE = 256

private const val JPEG_QUALITY = 0.85f

/**
 * Turns an uploaded JPEG or PNG into a small square JPEG, cropped to the middle. Drawing the pixels
 * again means the result is always a real image, with nothing hidden in it and no location or other
 * metadata. Fails with [InvalidPhoto] for anything else.
 */
internal fun toThumbnail(upload: ByteArray): ByteArray {
    if (upload.size > MAX_PHOTO_BYTES) throw InvalidPhoto("That photo is too large.")
    val source = try {
        decode(upload)
    } catch (e: InvalidPhoto) {
        throw e
    } catch (e: Exception) {
        // Damaged files make the decoders throw all sorts of exceptions.
        throw InvalidPhoto(NOT_A_PHOTO)
    }

    val side = minOf(source.width, source.height)
    var image = source.getSubimage((source.width - side) / 2, (source.height - side) / 2, side, side)
    // Halving in steps keeps detail that one big reduction would skip over.
    while (image.width >= THUMBNAIL_SIDE * 2) image = image.scaledTo(image.width / 2)
    return encode(image.scaledTo(minOf(image.width, THUMBNAIL_SIDE)))
}

private const val NOT_A_PHOTO = "That file isn't a photo we can read. Use a JPEG or PNG."

private fun decode(upload: ByteArray): BufferedImage {
    MemoryCacheImageInputStream(ByteArrayInputStream(upload)).use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: throw InvalidPhoto(NOT_A_PHOTO)
        try {
            if (reader.formatName.lowercase() !in setOf("jpeg", "png")) throw InvalidPhoto(NOT_A_PHOTO)
            reader.setInput(input, true, true)
            if (reader.getWidth(0) > MAX_PHOTO_SIDE || reader.getHeight(0) > MAX_PHOTO_SIDE) {
                throw InvalidPhoto("Photos can be at most $MAX_PHOTO_SIDE pixels wide and tall.")
            }
            return reader.read(0)
        } finally {
            reader.dispose()
        }
    }
}

/** A copy at [side] by [side], with white behind any transparent parts. */
private fun BufferedImage.scaledTo(side: Int): BufferedImage {
    val scaled = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
    val graphics = scaled.createGraphics()
    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    graphics.drawImage(this, 0, 0, side, side, Color.WHITE, null)
    graphics.dispose()
    return scaled
}

private fun encode(image: BufferedImage): ByteArray {
    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
    val bytes = ByteArrayOutputStream()
    try {
        MemoryCacheImageOutputStream(bytes).use { output ->
            writer.output = output
            val settings = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = JPEG_QUALITY
            }
            writer.write(null, IIOImage(image, null, null), settings)
        }
    } finally {
        writer.dispose()
    }
    return bytes.toByteArray()
}
