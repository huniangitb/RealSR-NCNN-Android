package com.tumuyan.ncnn.realsr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView

/** Keeps the before image in the same Android view traversal as the zoomable after image. */
internal class ComparisonPreviewContainer(context: Context) : FrameLayout(context) {
    private val cornerRadius = 24f * context.resources.displayMetrics.density
    private val outputView = SubsamplingScaleImageView(context).apply {
        setMinimumDpi(40)
    }
    private val inputOverlay = ComparisonBitmapOverlay(context)

    var imagePath: String? = null
        private set
    private var imageRevision: Long = Long.MIN_VALUE
    private var imagePreview: Bitmap? = null

    var onImageReady: (() -> Unit)? = null
        set(value) {
            field = value
            if (imageReady) value?.invoke()
        }

    private var imageReady = false

    var comparisonBitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            inputOverlay.bitmap = value
        }

    var comparisonRatio: Float
        get() = inputOverlay.bitmapRatio
        set(value) {
            inputOverlay.bitmapRatio = value
        }

    var dividerX: Float
        get() = inputOverlay.dividerX
        set(value) {
            inputOverlay.dividerX = value
        }

    init {
        background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
            }
        }
        addView(outputView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inputOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        outputView.setOnImageEventListener(object : SubsamplingScaleImageView.OnImageEventListener {
            override fun onReady() {
                markImageReady()
                syncTransform()
            }
            override fun onImageLoaded() {
                markImageReady()
                syncTransform()
            }
            override fun onPreviewLoadError(e: Exception?) {}
            override fun onImageLoadError(e: Exception?) = markImageReady()
            override fun onTileLoadError(e: Exception?) {}
            override fun onPreviewReleased() {}
        })
        outputView.setOnStateChangedListener(object : SubsamplingScaleImageView.OnStateChangedListener {
            override fun onScaleChanged(newScale: Float, origin: Int) = syncTransform()
            override fun onCenterChanged(newCenter: PointF, origin: Int) = syncTransform()
        })
    }

    fun setImagePath(
        path: String,
        revision: Long,
        preview: Bitmap?,
        sourceWidth: Int,
        sourceHeight: Int,
    ) {
        if (imagePath == path && imageRevision == revision && imagePreview === preview) return
        imageReady = false
        imagePath = path
        imageRevision = revision
        imagePreview = preview
        val imageSource = if (sourceWidth > 0 && sourceHeight > 0) {
            ImageSource.uri(path).dimensions(sourceWidth, sourceHeight)
        } else {
            ImageSource.uri(path)
        }
        val previewSource = preview?.let {
            ImageSource.cachedBitmap(it).tilingDisabled()
        }
        // Known bounds let the view become interactive as soon as its cached preview is drawn,
        // while the URI source initializes full-resolution tiles in the background.
        outputView.setImage(imageSource, previewSource)
    }

    fun release() {
        comparisonBitmap = null
        imagePreview = null
        outputView.recycle()
    }

    private fun syncTransform() {
        val center = outputView.getCenter() ?: return
        inputOverlay.setTransform(outputView.getScale(), center.x, center.y)
    }

    private fun markImageReady() {
        if (imageReady) return
        imageReady = true
        onImageReady?.invoke()
    }
}

private class ComparisonBitmapOverlay(context: Context) : View(context) {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    var bitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    var bitmapRatio: Float = 1f
        set(value) {
            val safeValue = value.takeIf { it > 0f } ?: 1f
            if (field == safeValue) return
            field = safeValue
            invalidate()
        }

    var dividerX: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var imageScale: Float = 0f
    private var imageCenterX: Float = 0f
    private var imageCenterY: Float = 0f

    init {
        isClickable = false
        isFocusable = false
    }

    fun setTransform(scale: Float, centerX: Float, centerY: Float) {
        if (imageScale == scale && imageCenterX == centerX && imageCenterY == centerY) return
        imageScale = scale
        imageCenterX = centerX
        imageCenterY = centerY
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = bitmap ?: return
        val scale = imageScale
        val ratio = bitmapRatio
        if (scale <= 0f || ratio <= 0f || width == 0 || height == 0) return

        val saveCount = canvas.save()
        canvas.clipRect(0f, 0f, dividerX.coerceIn(0f, width.toFloat()), height.toFloat())
        val left = width / 2f - imageCenterX * scale
        val top = height / 2f - imageCenterY * scale
        val bitmapScale = scale / ratio
        destination.set(
            left,
            top,
            left + image.width * bitmapScale,
            top + image.height * bitmapScale,
        )
        canvas.drawBitmap(image, null, destination, bitmapPaint)
        canvas.restoreToCount(saveCount)
    }
}
