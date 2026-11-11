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

class SkiaLayerContextLossTest {

    @Test
    fun drawsAgainAfterTheContextIsRestored() = runTest {
        val canvas = canvasOf(8, 8)
        val layer = greenLayer(canvas)
        assertEquals(Color.GREEN, pixelAfterRender(layer, canvas, 0, 0))

        awaitEvent(canvas, "webglcontextlost") { loseContext(canvas) }
        awaitEvent(canvas, "webglcontextrestored") { restoreContext(canvas) }

        assertEquals(Color.GREEN, pixelAfterRender(layer, canvas, 0, 0))
    }

    @Test
    fun resizeWhileTheContextIsLostDrawsAtTheNewSizeOnceRestored() = runTest {
        val canvas = canvasOf(8, 8)
        val layer = greenLayer(canvas)
        assertEquals(Color.GREEN, pixelAfterRender(layer, canvas, 7, 0))

        awaitEvent(canvas, "webglcontextlost") { loseContext(canvas) }
        canvas.width = 16
        canvas.height = 16
        layer.attachTo(canvas)
        awaitEvent(canvas, "webglcontextrestored") { restoreContext(canvas) }

        // The top right corner is only drawn by a surface of the new size.
        assertEquals(Color.GREEN, pixelAfterRender(layer, canvas, 15, 0))
    }

    private fun canvasOf(width: Int, height: Int): HTMLCanvasElement {
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        canvas.width = width
        canvas.height = height
        return canvas
    }

    private fun greenLayer(canvas: HTMLCanvasElement): SkiaLayer {
        val paint = Paint().apply { color = Color.GREEN }
        return SkiaLayer().apply {
            renderDelegate = SkikoRenderDelegate { skiaCanvas, width, height, _ ->
                skiaCanvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
            }
            attachTo(canvas)
        }
    }

    /** The colour at ([x], [y]) once the layer drew a frame, read in the same frame, before the browser presents it. */
    private suspend fun pixelAfterRender(layer: SkiaLayer, canvas: HTMLCanvasElement, x: Int, y: Int): Int =
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                layer.needRender()
                window.requestAnimationFrame { continuation.resume(pixelOf(canvas, x, y)) }
            }
        } ?: fail("No frame drawn")

    private suspend fun awaitEvent(canvas: HTMLCanvasElement, type: String, trigger: () -> Unit) {
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { continuation ->
                var fired = false
                canvas.addEventListener(type, {
                    if (!fired) {
                        fired = true
                        continuation.resume(Unit)
                    }
                })
                trigger()
            }
        } ?: fail("No $type event")
    }

    private companion object {
        /** Under the test runner's own 2 second limit, so a missing event fails with its name. */
        const val TIMEOUT_MS = 500L
    }
}

private fun loseContext(canvas: HTMLCanvasElement) {
    js("{ canvas.skikoTestLoseContext = canvas.getContext('webgl2').getExtension('WEBGL_lose_context'); canvas.skikoTestLoseContext.loseContext(); }")
}

/** From a later task: Chrome allows the restore only once the lost event's dispatch has finished. */
private fun restoreContext(canvas: HTMLCanvasElement) {
    js("setTimeout(() => canvas.skikoTestLoseContext.restoreContext(), 0);")
}

/** The ARGB colour of one pixel of [canvas], copied through a 2D canvas so the WebGL state stays as Skia left it. */
internal fun pixelOf(canvas: HTMLCanvasElement, x: Int, y: Int): Int =
    js("(() => { const copy = document.createElement('canvas'); copy.width = canvas.width; copy.height = canvas.height; const g = copy.getContext('2d'); g.drawImage(canvas, 0, 0); const d = g.getImageData(x, y, 1, 1).data; return (d[3] << 24) | (d[0] << 16) | (d[1] << 8) | d[2]; })()")
