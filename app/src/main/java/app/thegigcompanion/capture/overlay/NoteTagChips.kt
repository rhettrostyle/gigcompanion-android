package app.thegigcompanion.capture.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.thegigcompanion.android.data.NoteTag
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.data.SharedNotes

/** One-tap warnings to share, three to a row. */
@SuppressLint("ViewConstructor") // Only made in code
class NoteTagChips(context: Context, initial: List<NoteTag>) : LinearLayout(context) {
    private val picked = initial.toMutableSet()
    private val painters = mutableListOf<() -> Unit>()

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
                        painters.add(::paint)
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

    fun select(tags: List<NoteTag>) {
        picked.addAll(tags)
        painters.forEach { it() }
    }

    fun selected(): List<NoteTag> = NoteTag.entries.filter { it in picked }
}

/** Fills the shared part from the driver's private note. Nothing is shared until they check it and save. */
fun fillFromPrivateNoteButton(context: Context, privateInput: EditText, sharedInput: EditText, chips: NoteTagChips): TextView =
    TextView(context).apply {
        val density = resources.displayMetrics.density
        text = SharedNoteCopy.FILL
        textSize = 12f
        gravity = Gravity.CENTER_VERTICAL
        minHeight = (48f * density).toInt()
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(0xFF6EE7B7.toInt())
        setOnClickListener {
            val cleaned = SharedNotes.clean(privateInput.text.toString(), fromCustomer = true)
            val found = cleaned.text.isNotEmpty() || cleaned.tags.isNotEmpty()
            if (cleaned.text.isNotEmpty()) sharedInput.setText(cleaned.text)
            chips.select(cleaned.tags)
            Toast.makeText(context, if (found) SharedNoteCopy.FILLED else SharedNoteCopy.NOTHING_TO_SHARE, Toast.LENGTH_LONG).show()
        }
    }

/** Moves codes and personal details out of the shared note. True if the driver should look again before saving. */
fun movePrivateParts(sharedInput: EditText, privateInput: EditText): Boolean {
    val typed = sharedInput.text.toString()
    // Abusive words are refused, not moved
    if (SharedNotes.problemWith(typed) == null || !PinContentFilter.validate(typed).allowed) return false
    val cleaned = SharedNotes.clean(typed, fromCustomer = false)
    if (cleaned.removed.isEmpty()) return false
    sharedInput.setText(cleaned.text)
    privateInput.setText(listOf(privateInput.text.toString().trim(), cleaned.removed).filter { it.isNotEmpty() }.joinToString(" · "))
    Toast.makeText(sharedInput.context, SharedNoteCopy.MOVED, Toast.LENGTH_LONG).show()
    return true
}
