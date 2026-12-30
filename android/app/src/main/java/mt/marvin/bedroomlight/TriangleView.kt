package mt.marvin.bedroomlight

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View

/** The draggable triangle: off at the top, warm bottom-left, white bottom-right. The dot snaps to [Light.stops]. */
class TriangleView(c: Context, private val onPick: (LightState, Boolean) -> Unit) : View(c) {

    var bc = floatArrayOf(1f, 0f, 0f)
        set(v) { field = v; invalidate() }
    var lit = false
        set(v) { field = v; invalidate() }

    private var last: LightState? = null
    private var bg: Bitmap? = null
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * 0.82f).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        val bw = (w / 2).coerceAtLeast(1)
        val bh = (h / 2).coerceAtLeast(1)
        val px = IntArray(bw * bh)
        for (y in 0 until bh) for (x in 0 until bw) {
            val b = Light.bary(x / bw.toFloat(), y / bh.toFloat())
            px[y * bw + x] = if (b[0] < -0.004f || b[1] < -0.004f || b[2] < -0.004f) 0
            else Light.color(floatArrayOf(b[0].coerceAtLeast(0f), b[1].coerceAtLeast(0f), b[2].coerceAtLeast(0f)))
        }
        bg = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888)
    }

    override fun onDraw(cv: Canvas) {
        bg?.let { cv.drawBitmap(it, null, Rect(0, 0, width, height), bmpPaint) }
        for (s in Light.stops) {
            val q = Light.pos(Light.fromLight(s))
            p.color = 0x99000000.toInt(); cv.drawCircle(q[0] * width, q[1] * height, 3.5f * dp, p)
            p.color = 0xFFFFFFFF.toInt(); cv.drawCircle(q[0] * width, q[1] * height, 2.2f * dp, p)
        }
        val pt = Light.pos(bc)
        val x = pt[0] * width
        val y = pt[1] * height
        val r = 15 * dp
        p.color = 0xFF000000.toInt(); cv.drawCircle(x, y, r + 3 * dp, p)
        p.color = 0xFFFFFFFF.toInt(); cv.drawCircle(x, y, r, p)
        p.color = if (lit) Light.color(bc) else 0xFF222222.toInt(); cv.drawCircle(x, y, r * 0.45f, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val s = Light.snap(e.x / width, e.y / height, width, height)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (e.actionMasked == MotionEvent.ACTION_DOWN) last = null
                if (s != last || up) {
                    last = s
                    bc = Light.fromLight(s)
                    lit = s.on
                    onPick(s, up)
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}
