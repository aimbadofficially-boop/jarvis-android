package com.jarvis.assistant

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File

/** Looks through photos with a numbered contact sheet, and shows PDF pages to the AI. */
object PhotoTools {
    private const val TILE = 256
    private const val COLS = 3

    fun recent(ctx: Context, offset: Int, count: Int): List<Uri> {
        val list = ArrayList<Uri>()
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        ctx.contentResolver.query(
            base, arrayOf(MediaStore.Images.Media._ID), null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { c ->
            if (c.moveToPosition(offset)) {
                do {
                    list.add(ContentUris.withAppendedId(base, c.getLong(0)))
                } while (list.size < count && c.moveToNext())
            }
        }
        return list
    }

    private fun tile(ctx: Context, uri: Uri): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var s = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (s * 2) >= TILE) s *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = s }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (e: Exception) {
        null
    }

    /** A numbered grid of the given photos as a base64 JPEG. */
    fun sheet(ctx: Context, uris: List<Uri>): String {
        val rows = (uris.size + COLS - 1) / COLS
        val sheet = Bitmap.createBitmap(COLS * TILE, rows * TILE, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.BLACK)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 44f; isFakeBoldText = true }
        val back = Paint().apply { color = 0xCC000000.toInt() }
        uris.forEachIndexed { idx, uri ->
            val x = (idx % COLS) * TILE
            val y = (idx / COLS) * TILE
            tile(ctx, uri)?.let { b ->
                val side = minOf(b.width, b.height)
                val src = Rect((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
                c.drawBitmap(b, src, Rect(x, y, x + TILE, y + TILE), null)
            }
            c.drawRect(x.toFloat(), y.toFloat(), x + 64f, y + 60f, back)
            c.drawText("${idx + 1}", x + 8f, y + 46f, label)
        }
        return ImageUtil.toBase64(sheet)
    }

    /** Renders one page of a PDF. Returns the image and the page count, or null if it can't be opened. */
    fun pdfPage(file: File, page: Int): Pair<String, Int>? = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                val idx = (page - 1).coerceIn(0, r.pageCount - 1)
                r.openPage(idx).use { p ->
                    val w = 1000
                    val h = (w.toFloat() * p.height / p.width).toInt()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    Pair(ImageUtil.toBase64(bmp), r.pageCount)
                }
            }
        }
    } catch (e: Exception) {
        null
    }
}
