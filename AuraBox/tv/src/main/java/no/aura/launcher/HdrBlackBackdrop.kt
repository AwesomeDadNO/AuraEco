package no.aura.launcher

import android.graphics.Color
import android.graphics.HardwareBufferRenderer
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.util.Log
import android.view.SurfaceControl
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.IntRect

internal fun hdrLetterboxRects(width: Int, height: Int, video: IntRect): List<IntRect> {
    if (width <= 0 || height <= 0) return emptyList()
    val left = video.left.coerceIn(0, width)
    val right = video.right.coerceIn(0, width)
    val top = video.top.coerceIn(0, height)
    val bottom = video.bottom.coerceIn(0, height)
    if (left >= right || top >= bottom) return emptyList()
    return listOf(
        IntRect(0, 0, width, top),
        IntRect(0, bottom, width, height),
        IntRect(0, top, left, bottom),
        IntRect(right, top, width, bottom),
    ).filter { it.width > 0 && it.height > 0 }
}

/** HDR-black compositor layers cropped to the space outside the media SurfaceView. */
@RequiresApi(34)
internal fun createHdrBlackBackdrop(view: View, video: View, dataSpace: Int): AutoCloseable? {
    val parent = view.rootSurfaceControl ?: return null
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) return null

    val buffer = HardwareBuffer.create(
        width, height, HardwareBuffer.RGBA_8888, 1,
        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or
            HardwareBuffer.USAGE_COMPOSER_OVERLAY,
    )
    var renderer: HardwareBufferRenderer? = null
    val surfaces = mutableListOf<SurfaceControl>()
    var closed = false
    var ready = false
    var previousBars = emptyList<IntRect>()
    val videoPosition = IntArray(2)
    val windowPosition = IntArray(2)

    fun updateBars() {
        if (closed || !ready) return
        val bars = if (video.isAttachedToWindow && video.width > 0 && video.height > 0) {
            video.getLocationInWindow(videoPosition)
            view.getLocationInWindow(windowPosition)
            val x = videoPosition[0] - windowPosition[0]
            val y = videoPosition[1] - windowPosition[1]
            hdrLetterboxRects(view.width, view.height, IntRect(x, y, x + video.width, y + video.height))
        } else emptyList()
        if (bars == previousBars) return
        previousBars = bars
        SurfaceControl.Transaction().use { transaction ->
            surfaces.forEachIndexed { index, surface ->
                val bar = bars.getOrNull(index)
                if (bar != null) {
                    transaction.setPosition(surface, bar.left.toFloat(), bar.top.toFloat())
                        .setCrop(surface, android.graphics.Rect(0, 0, bar.width, bar.height))
                }
                transaction.setVisibility(surface, bar != null)
            }
            transaction.apply()
        }
    }

    val observer = view.viewTreeObserver
    val layoutListener = ViewTreeObserver.OnPreDrawListener { updateBars(); true }

    fun releaseSurfaces() {
        SurfaceControl.Transaction().use { transaction ->
            surfaces.forEach { transaction.reparent(it, null) }
            transaction.apply()
        }
        surfaces.forEach { it.release() }
    }

    try {
        repeat(4) {
            val surface = SurfaceControl.Builder().setName("AuraOS HDR black bar").setHidden(true).build()
            surfaces += surface
            val reparent = checkNotNull(parent.buildReparentTransaction(surface))
            reparent.use { it.setLayer(surface, -3).apply() }
        }
        val node = RenderNode("HDR black").apply { setPosition(0, 0, width, height) }
        node.beginRecording().drawColor(Color.BLACK)
        node.endRecording()
        val painter = HardwareBufferRenderer(buffer)
        renderer = painter
        painter.setContentRoot(node)
        painter.obtainRenderRequest().draw(view.context.mainExecutor) { result ->
            try {
                result.fence.use { fence ->
                    if (!closed && result.status == HardwareBufferRenderer.RenderResult.SUCCESS) {
                        SurfaceControl.Transaction().use { transaction ->
                            surfaces.forEach {
                                transaction.setBuffer(it, buffer, fence).setDataSpace(it, dataSpace).setOpaque(it, true)
                            }
                            transaction.apply()
                        }
                        ready = true
                        updateBars()
                    }
                }
            } catch (failure: RuntimeException) {
                Log.w("AuraVideo", "Could not display the HDR bars", failure)
            } finally {
                painter.close()
                buffer.close()
            }
        }
        observer.addOnPreDrawListener(layoutListener)
        return AutoCloseable {
            closed = true
            if (observer.isAlive) observer.removeOnPreDrawListener(layoutListener)
            releaseSurfaces()
        }
    } catch (failure: RuntimeException) {
        renderer?.close()
        buffer.close()
        releaseSurfaces()
        throw failure
    }
}
