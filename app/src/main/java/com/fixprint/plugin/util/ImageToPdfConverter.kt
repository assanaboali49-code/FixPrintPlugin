package com.fixprint.plugin.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.ByteArrayOutputStream

object ImageToPdfConverter {

    fun uriToPdfBytes(context: Context, uri: Uri): ByteArray {
        val mime = context.contentResolver.getType(uri) ?: ""
        if (mime.equals("application/pdf", ignoreCase = true) || uri.toString().lowercase().endsWith(".pdf")) {
            return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not read PDF file")
        }

        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        } ?: throw IllegalStateException("Could not decode image")

        return bitmapToA4Pdf(bitmap)
    }

    private fun bitmapToA4Pdf(bitmap: Bitmap): ByteArray {
        // A4 at 72 dpi = 595 x 842 pt
        val landscape = bitmap.width > bitmap.height
        val pageWidth = if (landscape) 842 else 595
        val pageHeight = if (landscape) 595 else 842

        val pdf = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
        val page = pdf.startPage(pageInfo)
        val canvas: Canvas = page.canvas
        canvas.drawColor(Color.WHITE)

        val margin = 16f
        val availW = pageWidth - margin * 2
        val availH = pageHeight - margin * 2
        val scale = minOf(availW / bitmap.width.toFloat(), availH / bitmap.height.toFloat())

        val drawW = bitmap.width * scale
        val drawH = bitmap.height * scale
        val left = (pageWidth - drawW) / 2f
        val top = (pageHeight - drawH) / 2f

        val matrix = Matrix().apply {
            postScale(scale, scale)
            postTranslate(left, top)
        }
        canvas.drawBitmap(bitmap, matrix, null)
        pdf.finishPage(page)

        val out = ByteArrayOutputStream()
        pdf.writeTo(out)
        pdf.close()
        return out.toByteArray()
    }
}
