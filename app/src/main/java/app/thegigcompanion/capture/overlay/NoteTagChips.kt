package app.thegigcompanion.capture.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import app.thegigcompanion.android.data.NoteTag

/** One-tap warnings to share, three to a row. */
@SuppressLint("ViewConstructor") // Only made in code
class NoteTagChips(context: Context, initial: List<NoteTag>) : LinearLayout(context) {
    private val picked = initial.toMutableSet()

    init {
        orientation = VERTICAL
        val density = resources.displayMetrics.density
        fun dp(value: Float) = (value * density).toInt()
        NoteTag.entries.chunked(3).forEach { row ->
            val line = LinearLayout(context).apply { setPadding(0, dp(5f), 0, 0) }
            row.forEachIndexed { index, tag ->
                line.addView(
                    TextView(context).apply {
                        text = tag.label
                        textSize = 11.5f
                        gravity = Gravity.CENTER
                        minHeight = dp(48f)
                        setPadding(dp(4f), 0, dp(4f), 0)
                        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                            .apply { if (index > 0) marginStart = dp(6f) }
                        fun paint() {
                            val on = tag in picked
                            isSelected = on
                            setTextColor(if (on) 0xFF090D16.toInt() else 0xFFF8FAFC.toInt())
                            background = GradientDrawable().apply {
                                cornerRadius = 12f * density
                                setColor(if (on) 0xFFFDE68A.toInt() else 0xFF131A29.toInt())
                                setStroke(dp(1f).coerceAtLeast(1), 0xFF334155.toInt())
                            }
                        }
                        paint()
                        setOnClickListener {
                            if (!picked.remove(tag)) picked.add(tag)
                            paint()
                        }
                    },
                )
            }
            addView(line)
        }
    }

    fun selected(): List<NoteTag> = NoteTag.entries.filter { it in picked }
}
