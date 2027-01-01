package com.reactivewallpaper.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import android.view.SurfaceHolder

/**
 * Draws the bundled static `assets/demo/preview.png` onto the WallpaperService SurfaceHolder
 * when the WebView renderer encounters a fatal error or render process crash.
 */
class FallbackBitmapRenderer(private val context: Context) {

    companion object {
        private const val TAG = "FallbackBitmapRenderer"
        private const val PREVIEW_ASSET_PATH = "demo/preview.png"
    }

    private var cachedBitmap: Bitmap? = null
    private var cachedPath: String? = null
    private var activePreviewFile: java.io.File? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun setPreviewFile(file: java.io.File?) {
        val nextPath = file?.absolutePath
        if (cachedPath != nextPath) {
            cachedBitmap?.recycle()
            cachedBitmap = null
            cachedPath = nextPath
        }
        activePreviewFile = file
    }

    fun draw(holder: SurfaceHolder, darkMode: Boolean) {
        val surface = holder.surface
        if (surface == null || !surface.isValid) return

        var canvas: Canvas? = null
        try {
            canvas = holder.lockCanvas() ?: return
            canvas.drawColor(if (darkMode) Color.rgb(12, 16, 28) else Color.rgb(242, 245, 250))

            val bitmap = loadPreviewBitmap()
            if (bitmap != null) {
                val dstRect = computeCenterCropRect(
                    srcWidth = bitmap.width,
                    srcHeight = bitmap.height,
                    dstWidth = canvas.width,
                    dstHeight = canvas.height
                )
                canvas.drawBitmap(bitmap, null, dstRect, paint)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to draw fallback preview bitmap", t)
        } finally {
            if (canvas != null) {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to unlockCanvasAndPost", t)
                }
            }
        }
    }

    fun release() {
        cachedBitmap?.recycle()
        cachedBitmap = null
        cachedPath = null
    }

    private fun loadPreviewBitmap(): Bitmap? {
        cachedBitmap?.let { if (!it.isRecycled) return it }

        val packageFile = activePreviewFile
        if (packageFile != null && packageFile.exists() && packageFile.isFile) {
            try {
                BitmapFactory.decodeFile(packageFile.absolutePath)?.let { decoded ->
                    cachedBitmap = decoded
                    cachedPath = packageFile.absolutePath
                    return decoded
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to decode package preview ${packageFile.absolutePath}", t)
            }
        }

        return try {
            context.assets.open(PREVIEW_ASSET_PATH).use { stream ->
                BitmapFactory.decodeStream(stream)?.also {
                    cachedBitmap = it
                    cachedPath = PREVIEW_ASSET_PATH
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to decode $PREVIEW_ASSET_PATH", t)
            null
        }
    }

    private fun computeCenterCropRect(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int
    ): Rect {
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
            return Rect(0, 0, dstWidth, dstHeight)
        }
        val scale = maxOf(dstWidth.toFloat() / srcWidth, dstHeight.toFloat() / srcHeight)
        val scaledW = (srcWidth * scale).toInt()
        val scaledH = (srcHeight * scale).toInt()
        val left = (dstWidth - scaledW) / 2
        val top = (dstHeight - scaledH) / 2
        return Rect(left, top, left + scaledW, top + scaledH)
    }
}
