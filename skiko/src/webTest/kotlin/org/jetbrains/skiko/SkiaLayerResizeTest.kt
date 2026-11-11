package org.jetbrains.skiko

import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skiko.tests.runTest
import org.w3c.dom.HTMLCanvasElement
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class SkiaLayerResizeTest {

    @Test
    fun resizeInsideAFrameDrawsThatFrameAtTheNewSize() = runTest {
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        canvas.width = 8
        canvas.height = 8
        val paint = Paint().apply { color = Color.GREEN }
        val renderedSizes = mutableListOf<Pair<Int, Int>>()
        val layer = SkiaLayer()
        layer.renderDelegate = SkikoRenderDelegate { skiaCanvas, width, height, _ ->
            renderedSizes += width to height
            // What a UI framework does when the window's resize reaches it while it renders.
            if (renderedSizes.size == 1) {
                canvas.width = 16
                canvas.height = 16
                layer.attachTo(canvas)
            }
            skiaCanvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
        }
        layer.attachTo(canvas)

        val topRight = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<Int> { continuation ->
                layer.needRender()
                window.requestAnimationFrame { continuation.resume(pixelOf(canvas, 15, 0)) }
            }
        } ?: fail("No frame drawn")

        // The top right corner is only drawn by a surface of the new size.
        assertEquals(Color.GREEN, topRight)
        assertEquals(listOf(8 to 8, 16 to 16), renderedSizes)
    }

    private companion object {
        /** Under the test runner's own 2 second limit, so a missing frame fails by name. */
        const val TIMEOUT_MS = 500L
    }
}
