package com.pocketquad.studio.video

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView

/**
 * Wraps a TextureView + Surface for hardware MediaCodec H.264 playback,
 * applying aspect-preserving Matrix scaling so 9:16 portrait and 16:9 landscape never crop.
 */
class H264SurfaceView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    var onSurfaceReady: ((Surface?) -> Unit)? = null

    private var surface: Surface? = null
    private var videoWidth = 16
    private var videoHeight = 9

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun updateVideoDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (videoWidth == width && videoHeight == height) return
        videoWidth = width
        videoHeight = height
        applyAspectMatrix()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyAspectMatrix()
    }

    private fun applyAspectMatrix() {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 1f || vh <= 1f || videoWidth <= 0 || videoHeight <= 0) return

        val viewAspect = vw / vh
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()

        var sx = 1f
        var sy = 1f
        if (viewAspect > videoAspect) {
            sx = videoAspect / viewAspect
        } else {
            sy = viewAspect / videoAspect
        }

        val m = Matrix()
        m.setScale(sx, sy, vw / 2f, vh / 2f)
        setTransform(m)
    }

    fun currentSurface(): Surface? = surface

    fun captureThumbnailBitmap(w: Int = 144, h: Int = 84): android.graphics.Bitmap? {
        return try {
            if (!isAvailable) return null
            getBitmap(w, h)
        } catch (_: Throwable) {
            null
        }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        surface?.release()
        val s = Surface(st)
        surface = s
        applyAspectMatrix()
        onSurfaceReady?.invoke(s)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        applyAspectMatrix()
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        onSurfaceReady?.invoke(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
