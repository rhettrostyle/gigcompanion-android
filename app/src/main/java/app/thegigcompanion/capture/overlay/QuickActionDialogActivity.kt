package app.thegigcompanion.capture.overlay

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.location.ShiftStateStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Lightweight translucent dialog host for floating Quick Note (text or voice-to-text)
 * and custom Cash Tip entry while staying over DoorDash / Spark / Google Maps.
 */
class QuickActionDialogActivity : AppCompatActivity() {

    private var activeNoteInput: EditText? = null

    private val speechRecognizerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                val input = activeNoteInput
                if (input != null) {
                    val existing = input.text?.toString()?.trim().orEmpty()
                    val merged = if (existing.isEmpty()) spoken else "$existing · $spoken"
                    input.setText(merged)
                    input.setSelection(merged.length)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_CASH_TIP -> showCashTipDialog()
            else -> showQuickNoteDialog()
        }
    }

    private fun showQuickNoteDialog() {
        val snapshot = ShiftStateStore.read(this)
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val activeDropTitle = snapshot.activeOffer?.title?.takeIf { it.isNotBlank() }
        val addressInput = EditText(this).apply {
            hint = "Drop-off / Address (optional)"
            setText(activeDropTitle.orEmpty())
            setSingleLine(true)
        }
        val noteInput = EditText(this).apply {
            hint = "Gate code, rear door, or drop note..."
            setSingleLine(true)
        }
        activeNoteInput = noteInput

        container.addView(addressInput)
        container.addView(noteInput)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Quick Drop Note")
            .setView(container)
            .setPositiveButton("Save Note", null)
            .setNeutralButton("Voice", null)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                launchVoiceToText()
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val noteText = noteInput.text?.toString()?.trim().orEmpty()
                val addressText = addressInput.text?.toString()?.trim().orEmpty().ifBlank { null }
                val validation = PinContentFilter.validate(addressText, noteText)
                if (!validation.allowed) {
                    noteInput.error = validation.errorMessage
                    Toast.makeText(
                        this,
                        validation.errorMessage ?: PinContentFilter.REJECTION_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }
                if (noteText.isNotEmpty()) {
                    ShiftStateStore.recordQuickNote(
                        context = this,
                        noteText = noteText,
                        addressOrDrop = addressText,
                    )
                    if (snapshot.lastLat != null && snapshot.lastLng != null &&
                        DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)
                    ) {
                        DoorstepPinStore.upsertPin(
                            context = this,
                            addressKey = addressText,
                            lat = snapshot.lastLat,
                            lng = snapshot.lastLng,
                            label = addressText,
                            notes = noteText,
                            platform = snapshot.platform,
                        )
                    }
                    Toast.makeText(this, "Note saved", Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
                finish()
            }
        }
        dialog.show()
    }

    private fun showCashTipDialog() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val amountInput = EditText(this).apply {
            hint = "Cash tip amount (e.g. 7.50)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
        }
        container.addView(amountInput)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add Cash Tip")
            .setView(container)
            .setPositiveButton("Add Tip") { _, _ ->
                val amount = amountInput.text?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
                if (amount > 0.0) {
                    ShiftStateStore.recordCashTip(this, amount)
                    Toast.makeText(
                        this,
                        String.format(Locale.US, "Added +$%.2f cash tip", amount),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun launchVoiceToText() {
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak gate code or delivery note")
        }
        try {
            speechRecognizerLauncher.launch(speechIntent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice input unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_MODE = "gc_quick_dialog_mode"
        const val MODE_QUICK_NOTE = "quick_note"
        const val MODE_CASH_TIP = "cash_tip"
    }
}
