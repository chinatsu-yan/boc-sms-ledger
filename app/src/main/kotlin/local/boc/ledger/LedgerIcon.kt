package local.boc.ledger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

class LedgerIcon(context: Context, private val kind: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val homePath = Path().apply {
        moveTo(3f, 10f)
        lineTo(12f, 3f)
        lineTo(21f, 10f)
        lineTo(21f, 21f)
        lineTo(15f, 21f)
        lineTo(15f, 14f)
        lineTo(9f, 14f)
        lineTo(9f, 21f)
        lineTo(3f, 21f)
        close()
    }

    var active = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom) / 24f
        canvas.save()
        canvas.translate((width - 24 * scale) / 2, (height - 24 * scale) / 2)
        canvas.scale(scale, scale)
        paint.color = if (active) ACTIVE_COLOR else INACTIVE_COLOR
        when (kind) {
            0 -> canvas.drawPath(homePath, paint)
            1 -> for (y in LIST_ROWS) {
                canvas.drawLine(8f, y, 21f, y, paint)
                canvas.drawCircle(3f, y, 0.6f, paint)
            }
            2 -> {
                canvas.drawRoundRect(2f, 4f, 22f, 20f, 3f, 3f, paint)
                canvas.drawLine(2f, 9f, 22f, 9f, paint)
                canvas.drawLine(6f, 15f, 10f, 15f, paint)
            }
            4 -> {
                canvas.drawRect(3f, 12f, 7f, 21f, paint)
                canvas.drawRect(10f, 4f, 14f, 21f, paint)
                canvas.drawRect(17f, 8f, 21f, 21f, paint)
            }
            5 -> {
                canvas.drawRoundRect(4f, 7f, 16f, 21f, 3f, 3f, paint)
                canvas.drawArc(13f, 8f, 22f, 15f, -90f, 180f, false, paint)
                canvas.drawLine(7f, 2f, 7f, 4f, paint)
                canvas.drawLine(12f, 2f, 12f, 4f, paint)
            }
            6 -> {
                canvas.drawRoundRect(4f, 7f, 20f, 21f, 2f, 2f, paint)
                canvas.drawArc(8f, 2f, 16f, 12f, 180f, 180f, false, paint)
            }
            7 -> {
                canvas.drawRoundRect(5f, 3f, 19f, 18f, 3f, 3f, paint)
                canvas.drawLine(5f, 10f, 19f, 10f, paint)
                canvas.drawLine(7f, 21f, 9f, 18f, paint)
                canvas.drawLine(17f, 21f, 15f, 18f, paint)
            }
            8 -> {
                canvas.drawLine(3f, 11f, 12f, 3f, paint)
                canvas.drawLine(12f, 3f, 21f, 11f, paint)
                canvas.drawRect(5f, 11f, 19f, 21f, paint)
            }
            9 -> {
                canvas.drawArc(4f, 4f, 20f, 20f, 10f, 290f, false, paint)
                canvas.drawLine(16f, 3f, 16f, 8f, paint)
                canvas.drawLine(16f, 8f, 21f, 8f, paint)
            }
            10 -> {
                canvas.drawLine(12f, 3f, 21f, 12f, paint)
                canvas.drawLine(21f, 12f, 12f, 21f, paint)
                canvas.drawLine(12f, 21f, 3f, 12f, paint)
                canvas.drawLine(3f, 12f, 12f, 3f, paint)
            }
            else -> {
                canvas.drawCircle(12f, 12f, 7f, paint)
                canvas.drawCircle(12f, 12f, 3f, paint)
                for (i in 0..7) {
                    canvas.save()
                    canvas.rotate(i * 45f, 12f, 12f)
                    canvas.drawLine(12f, 2f, 12f, 5f, paint)
                    canvas.restore()
                }
            }
        }
        canvas.restore()
    }

    private companion object {
        val ACTIVE_COLOR = Color.rgb(53, 103, 109)
        val INACTIVE_COLOR = Color.rgb(137, 148, 151)
        val LIST_ROWS = floatArrayOf(6f, 12f, 18f)
    }
}
