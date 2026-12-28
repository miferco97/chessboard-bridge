package app.chessboardbridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import app.chessboardbridge.core.DrawnPiece
import app.chessboardbridge.core.EMPTY
import app.chessboardbridge.core.Light
import app.chessboardbridge.core.Phase
import app.chessboardbridge.core.Screen
import app.chessboardbridge.core.Spot
import app.chessboardbridge.core.drawnPieces
import app.chessboardbridge.core.spot
import app.chessboardbridge.core.squareName
import kotlin.math.min

/**
 * The real board seen from above, from the side of the user: squares, side strips, lights and all pieces.
 * A ring around each piece shows its battery.
 */
class BoardView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    /** Called after a touch, when [chosen] has changed. */
    var onChoice: () -> Unit = {}

    private var screen = Screen()
    private var pieces = emptyList<DrawnPiece>()
    private var chosenIndex: Int? = null

    /** The touched piece, where it stands now. */
    val chosen get() = pieces.firstOrNull { it.index != null && it.index == chosenIndex }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val shapes = HashMap<Char, Drawable>()
    private val maple = context.getColor(R.color.maple_square)
    private val walnut = context.getColor(R.color.walnut)
    private val strip = context.getColor(R.color.surface)
    private val good = context.getColor(R.color.good)
    private val busy = context.getColor(R.color.busy)
    private val bad = context.getColor(R.color.bad)
    private val low = context.getColor(R.color.low)

    /** The size of one square. */
    private var unit = 0f
    private var left = 0f

    fun show(next: Screen) {
        val same = next.sight == screen.sight && next.pieces == screen.pieces && next.status.phase == screen.status.phase
        screen = next
        if (same) return
        pieces = drawnPieces(next.sight, next.pieces)
        contentDescription = resources.getString(R.string.drawing, pieces.count { !it.spot.isBeside }, pieces.count { it.spot.isBeside })
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val limit = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) resources.displayMetrics.heightPixels * 3 / 4 else MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(width, min((width / COLUMNS * ROWS).toInt(), limit))
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        unit = min(width / COLUMNS, height / ROWS)
        left = (width - unit * COLUMNS) / 2 + BESIDE * unit
    }

    // The centre of a square or of a place in a strip.
    private fun x(spot: Spot) = left + (seen(spot).column.toFloat() + 0.5f) * unit
    private fun y(spot: Spot) = (seen(spot).row.toFloat() + 0.5f + OVER) * unit
    private fun seen(spot: Spot) = if (screen.sight.fromBlack) spot.rotated() else spot

    override fun onDraw(canvas: Canvas) {
        val sight = screen.sight
        val connected = sight.board != null
        val top = OVER * unit
        fill.color = strip
        for (start in listOf(left - (BESIDE - 0.1f) * unit, left + 8.15f * unit)) {
            canvas.drawRoundRect(start, 0f, start + (BESIDE - 0.25f) * unit, 8 * unit + 2 * top, unit * 0.3f, unit * 0.3f, fill)
        }
        letters.textSize = unit * 0.24f
        for (square in 0..63) {
            val across = square % 8
            val down = square / 8
            val light = (across + down) % 2 == 0
            box.set(left + across * unit, top + down * unit, left + (across + 1) * unit, top + (down + 1) * unit)
            fill.color = if (light) maple else walnut
            canvas.drawRect(box, fill)
            letters.color = if (light) walnut else maple
            val name = squareName(if (sight.fromBlack) 63 - square else square)
            if (across == 0) canvas.drawText(name.drop(1), box.left + unit * 0.06f, box.top + unit * 0.25f, letters)
            if (down == 7) canvas.drawText(name.take(1), box.right - unit * 0.2f, box.bottom - unit * 0.08f, letters)
        }
        for ((square, light) in marks()) {
            stroke.color = when (light) { Light.GREEN -> good; Light.BLUE -> busy; Light.RED -> bad }
            stroke.strokeWidth = unit * 0.11f
            val half = unit * 0.44f
            val spot = Spot.of(square)
            canvas.drawRoundRect(x(spot) - half, y(spot) - half, x(spot) + half, y(spot) + half, unit * 0.08f, unit * 0.08f, stroke)
        }
        // Pale: a piece that the page shows, but the board does not have there.
        sight.want?.let { want ->
            for (square in 0..63) {
                if (want[square] == EMPTY || connected && (want[square] == sight.board?.get(square) || screen.status.phase !in TARGET_SHOWN)) continue
                draw(canvas, want[square], Spot.of(square), 90)
            }
        }
        val chosen = chosen
        for (piece in pieces) {
            draw(canvas, piece.piece, piece.spot, 255)
            ring(canvas, piece, piece == chosen)
        }
        betterPlace(canvas)
    }

    private fun marks(): Map<Int, Light> {
        val sight = screen.sight
        val board = sight.board ?: return emptyMap()
        val want = sight.want
        if (screen.status.phase == Phase.MOVING && want != null) return board.diff(want).associateWith { Light.BLUE }
        return sight.lights
    }

    private fun draw(canvas: Canvas, piece: Char, spot: Spot, alpha: Int) {
        val white = piece.isUpperCase()
        val x = x(spot)
        val y = y(spot)
        fill.color = if (white) IVORY else EBONY
        fill.alpha = alpha
        canvas.drawCircle(x, y, unit * RADIUS, fill)
        val shape = shapes.getOrPut(piece) {
            context.getDrawable(SHAPES.getValue(piece.lowercaseChar()))!!.mutate().apply { setTint(if (white) EBONY else IVORY) }
        }
        val half = (unit * 0.27f).toInt()
        shape.alpha = alpha
        shape.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
        shape.draw(canvas)
    }

    private fun ring(canvas: Canvas, piece: DrawnPiece, chosen: Boolean) {
        val x = x(piece.spot)
        val y = y(piece.spot)
        val problem = piece.index != null && piece.index in screen.sight.problem?.pieces.orEmpty()
        if (problem || chosen) {
            stroke.color = if (problem) bad else CHOSEN
            stroke.strokeWidth = unit * 0.09f
            canvas.drawCircle(x, y, unit * (RADIUS + 0.06f), stroke)
        }
        val percent = piece.percent ?: return
        val radius = unit * (RADIUS - 0.06f)
        box.set(x - radius, y - radius, x + radius, y + radius)
        stroke.color = if (percent < 20) low else if (piece.piece.isUpperCase()) good else RING_ON_BLACK
        stroke.strokeWidth = unit * 0.06f
        canvas.drawArc(box, -90f, percent * 3.6f, false, stroke)
    }

    /** Shows where the piece that stops the motors should go. */
    private fun betterPlace(canvas: Canvas) {
        val sight = screen.sight
        val problem = sight.problem ?: return
        val to = (problem.to ?: return).let { if (sight.turned) it.rotated() else it }
        val from = (screen.pieces.getOrNull(problem.pieces.single())?.spot ?: return).let { if (sight.turned) it.rotated() else it }
        stroke.color = CHOSEN
        stroke.strokeWidth = unit * 0.06f
        stroke.pathEffect = DashPathEffect(floatArrayOf(unit * 0.12f, unit * 0.14f), 0f)
        canvas.drawCircle(x(to), y(to), unit * RADIUS, stroke)
        val length = from.distance(to).toFloat()
        val skip = (RADIUS + 0.1f) / length
        if (skip < 0.5f) {
            val dx = x(to) - x(from)
            val dy = y(to) - y(from)
            canvas.drawLine(x(from) + dx * skip, y(from) + dy * skip, x(to) - dx * skip, y(to) - dy * skip, stroke)
        }
        stroke.pathEffect = null
    }

    @SuppressLint("ClickableViewAccessibility") // The settings show the weakest piece as text.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val touched = pieces.minByOrNull { distance(it, event) }?.takeIf { distance(it, event) < unit * 0.6f }?.index
            chosenIndex = touched.takeIf { it != chosenIndex }
            onChoice()
            invalidate()
        }
        return true
    }

    private fun distance(piece: DrawnPiece, event: MotionEvent) = kotlin.math.hypot(x(piece.spot) - event.x, y(piece.spot) - event.y)

    private companion object {
        /** Space for a strip, and above and below the squares, in squares. */
        const val BESIDE = 1.75f
        const val OVER = 0.5f
        const val COLUMNS = 8 + 2 * BESIDE
        const val ROWS = 8 + 2 * OVER
        const val RADIUS = 0.4f
        const val IVORY = 0xFFFBF5E9.toInt()
        const val EBONY = 0xFF241F1D.toInt()
        const val RING_ON_BLACK = 0xFF6CCB92.toInt()
        const val CHOSEN = 0xFFFFFFFF.toInt()
        val TARGET_SHOWN = setOf(Phase.MOVING, Phase.STUCK)
        val SHAPES = mapOf(
            'p' to R.drawable.piece_p, 'r' to R.drawable.piece_r, 'n' to R.drawable.piece_n,
            'b' to R.drawable.piece_b, 'q' to R.drawable.piece_q, 'k' to R.drawable.piece_k,
        )
    }
}
