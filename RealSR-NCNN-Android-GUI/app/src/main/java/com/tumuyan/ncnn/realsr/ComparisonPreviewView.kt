package com.tumuyan.ncnn.realsr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlin.math.max

/** Draw the original over the zoomable result using the transform applied in this frame. */
internal class ComparisonPreviewView(context: Context) : SubsamplingScaleImageView(context) {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val origin = PointF()
    private val destination = RectF()
    private var imagePath: String? = null
    private var imageRevision = Long.MIN_VALUE

    var comparisonBitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    var dividerFraction = 0.5f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        setMinimumDpi(40)
        setMinimumScaleType(SCALE_TYPE_CENTER_INSIDE)
    }

    fun setImagePath(
        path: String,
        revision: Long,
        preview: Bitmap?,
        sourceWidth: Int,
        sourceHeight: Int,
    ) {
        // A late comparison bitmap must not restart the URI decoder or reset a user's zoom.
        if (imagePath == path && imageRevision == revision) return
        imagePath = path
        imageRevision = revision
        val source = ImageSource.uri(path)
        if (preview != null) {
            setImage(source.dimensions(sourceWidth, sourceHeight), ImageSource.cachedBitmap(preview))
        } else {
            setImage(source)
        }
    }

    override fun onReady() {
        super.onReady()
        val cropScale = max(width.toFloat() / sWidth, height.toFloat() / sHeight)
        setMaxScale(max(maxScale, cropScale))
        setScaleAndCenter(cropScale, PointF(sWidth / 2f, sHeight / 2f))
    }

    override fun onDraw(canvas: Canvas) {
        // setScaleAndCenter is deferred until the base view draws, including on first open.
        super.onDraw(canvas)
        val input = comparisonBitmap ?: return
        if (!isReady || dividerFraction <= 0f) return
        sourceToViewCoord(0f, 0f, origin) ?: return
        destination.set(origin.x, origin.y, origin.x + sWidth * scale, origin.y + sHeight * scale)
        val saved = canvas.save()
        canvas.clipRect(0f, 0f, width * dividerFraction, height.toFloat())
        canvas.drawBitmap(input, null, destination, bitmapPaint)
        canvas.restoreToCount(saved)
    }
}
