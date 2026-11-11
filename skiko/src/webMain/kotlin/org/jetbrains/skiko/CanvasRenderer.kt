package org.jetbrains.skiko

import kotlinx.browser.window
import org.jetbrains.skia.*
import org.jetbrains.skia.impl.NativePointer
import org.jetbrains.skiko.wasm.ContextAttributes
import org.jetbrains.skiko.wasm.createWebGLContext
import org.w3c.dom.HTMLCanvasElement

/**
 * CanvasRenderer takes an [HTMLCanvasElement] instance and initializes
 * skiko's [Canvas] used for drawing (see [initCanvas]).
 *
 * After initialization [needRedraw] can be used to schedule a call to [drawFrame].
 * [drawFrame] has to be implemented to perform the actual drawing on [canvas].
 *
 * A lost WebGL context is restored: frames drawn meanwhile do nothing, and once the browser gives
 * the context back the renderer builds a new [DirectContext] and surface and draws again.
 *
 * A [resize] from inside [drawFrame] keeps the surface that frame draws on: it is rebuilt when the
 * frame returns, and the frame is drawn again on it.
 */
internal abstract class CanvasRenderer(
    private val htmlCanvas: HTMLCanvasElement,
    width: Int,
    height: Int,
) {
    var width: Int = width
        private set
    var height: Int = height
        private set

    private var contextPointer: NativePointer = createWebGLContext(htmlCanvas)
    private var context: DirectContext
    private var contextLost = false
    private var surface: Surface? = null
    private var renderTarget: BackendRenderTarget? = null
    private var drawing = false
    private var resizedWhileDrawing = false

    /**
     * An instance of skiko [Canvas] used for drawing.
     * Created in [initCanvas].
     */
    protected var canvas: Canvas? = null
        private set

    init {
        GL.makeContextCurrent(contextPointer)
        context = DirectContext.makeGL()
        initCanvas()
        htmlCanvas.addEventListener("webglcontextlost", { event ->
            // Without it the browser never restores the context.
            event.preventDefault()
            onContextLost()
        })
        htmlCanvas.addEventListener("webglcontextrestored", { onContextRestored() })
    }

    /**
     * Rebuilds the surface at a new size on the same GL context and [DirectContext], so the
     * textures and caches made on that context stay usable.
     */
    fun resize(width: Int, height: Int) {
        this.width = width
        this.height = height
        // A lost context makes no surface; the restore builds one at this size.
        if (contextLost) return
        // The frame being drawn holds the surface's canvas, and closing the surface would leave it
        // drawing into freed memory.
        if (drawing) {
            resizedWhileDrawing = true
            return
        }
        GL.makeContextCurrent(contextPointer)
        initCanvas()
    }

    private fun onContextLost() {
        contextLost = true
        // Every texture, buffer and program of the context is gone: Skia no longer touches them,
        // and frames drawn until the restore do nothing.
        context.abandon()
    }

    private fun onContextRestored() {
        // A new handle, because Emscripten enables a context's extensions once per handle and a
        // restored context starts without them. A texture made on the old one never draws here.
        contextPointer = createWebGLContext(htmlCanvas)
        GL.makeContextCurrent(contextPointer)
        val abandoned = context
        context = DirectContext.makeGL()
        initCanvas()
        abandoned.close()
        contextLost = false
        needRedraw()
    }

    fun initCanvas() {
        disposeCanvas()

        renderTarget = BackendRenderTarget.makeGL(width, height, 1, 8, 0, 0x8058)
        surface = Surface.makeFromBackendRenderTarget(
            context,
            renderTarget!!,
            SurfaceOrigin.BOTTOM_LEFT,
            SurfaceColorFormat.RGBA_8888,
            ColorSpace.sRGB,
            SurfaceProps()
        ) ?: throw RenderException("Cannot create surface")
        canvas = surface!!.canvas
    }

    private fun disposeCanvas() {
        surface?.close()
        surface = null
        renderTarget?.close()
        renderTarget = null
    }

    /**
     * This function should implement the actual drawing on the canvas.
     *
     * @param currentTimestamp - in milliseconds
     */
    abstract fun drawFrame(currentTimestamp: Double)

    private var redrawScheduled = false

    /**
     * Schedules a call to [drawFrame] to the appropriate moment.
     */
    fun needRedraw() {
        if (redrawScheduled) {
            return
        }
        redrawScheduled = true
        window.requestAnimationFrame { timestamp ->
            redrawScheduled = false
            GL.makeContextCurrent(contextPointer)
            rebuildIfResizedWhileDrawing()
            draw(timestamp)
            // The frame was drawn for the old size: draw it again on a surface of the new one.
            if (rebuildIfResizedWhileDrawing()) draw(timestamp)
            if (resizedWhileDrawing) needRedraw()
            surface?.flushAndSubmit()
            context.flush()
        }
    }

    private fun draw(timestamp: Double) {
        drawing = true
        try {
            // `clear` and `resetMatrix` make canvas not accumulate previous effects
            canvas?.clear(Color.WHITE)
            canvas?.resetMatrix()
            drawFrame(timestamp)
        } finally {
            drawing = false
        }
    }

    private fun rebuildIfResizedWhileDrawing(): Boolean {
        if (!resizedWhileDrawing) return false
        resizedWhileDrawing = false
        initCanvas()
        return true
    }
}

internal external interface GLInterface {
    fun createContext(context: HTMLCanvasElement, contextAttributes: ContextAttributes): NativePointer
    fun makeContextCurrent(contextPointer: NativePointer): Boolean;
}

internal expect val GL: GLInterface