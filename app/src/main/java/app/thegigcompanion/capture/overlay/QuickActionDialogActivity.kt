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
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.data.SharedNotes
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
            MODE_EDIT_PIN -> showEditExistingPinDialog(intent?.getStringExtra(EXTRA_PIN_ID))
            else -> showQuickNoteDialog()
        }
    }

    private fun showEditExistingPinDialog(pinId: String?) {
        val existingPin = pinId?.let { id ->
            DoorstepPinStore.readSavedPins(this).firstOrNull { it.id == id }
        }
        if (existingPin == null) {
            showQuickNoteDialog()
            return
        }

        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val labelInput = EditText(this).apply {
            hint = "Drop-off / Building label (optional)"
            setText(existingPin.label.orEmpty())
            setSingleLine(true)
        }
        val privateNoteLabel = android.widget.TextView(this).apply {
            text = "Private Gate Code / Note (optional · only you)"
            textSize = 11f
            setPadding(0, (10 * density).toInt(), 0, (2 * density).toInt())
        }
        val privateNoteInput = EditText(this).apply {
            hint = "Gate code, unit note, personal reminder (never shared)..."
            setText(existingPin.privateNote.orEmpty())
            setSingleLine(true)
        }
        val sharedTipLabel = android.widget.TextView(this).apply {
            text = if (SharedNotes.isEnabled(context)) SharedNoteCopy.SECTION else SharedNoteCopy.SECTION_OFF
            textSize = 11f
            setPadding(0, (10 * density).toInt(), 0, (2 * density).toInt())
        }
        val sharedTipInput = EditText(this).apply {
            hint = "Parking, entrance, or building hint..."
            setText(if (existingPin.privateOnly) "" else (existingPin.sharedTip ?: existingPin.notes).orEmpty())
            setSingleLine(true)
        }
        val sharedNudge = android.widget.TextView(this).apply {
            text = if (SharedNotes.isEnabled(context)) SharedNoteCopy.SECTION_HINT else PinContentFilter.SHARED_TIP_HELPER_NUDGE
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        activeNoteInput = privateNoteInput

        container.addView(labelInput)
        container.addView(privateNoteLabel)
        container.addView(privateNoteInput)
        container.addView(sharedTipLabel)
        val tagChips = if (SharedNotes.isEnabled(this)) NoteTagChips(this, existingPin.tags).also { container.addView(it) } else null
        container.addView(sharedTipInput)
        container.addView(sharedNudge)
        if (tagChips != null && !existingPin.privateNote.isNullOrBlank()) {
            container.addView(fillFromPrivateNoteButton(this, privateNoteInput, sharedTipInput, tagChips))
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Edit Private Pin")
            .setView(container)
            .setPositiveButton("Save", null)
            .setNeutralButton("Voice", null)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                launchVoiceToText()
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val labelText = labelInput.text?.toString()?.trim().orEmpty().ifBlank { null }
                val privateNoteText = privateNoteInput.text?.toString()?.trim().orEmpty()
                if (SharedNotes.isEnabled(this) && movePrivateParts(sharedTipInput, privateNoteInput)) return@setOnClickListener
                val sharedTipText = sharedTipInput.text?.toString()?.trim().orEmpty()

                val privateValidation = PinContentFilter.validate(labelText, privateNoteText)
                if (!privateValidation.allowed) {
                    privateNoteInput.error = privateValidation.errorMessage
                    Toast.makeText(
                        this,
                        privateValidation.errorMessage ?: PinContentFilter.REJECTION_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }
                val shareProblem = if (SharedNotes.isEnabled(this)) SharedNotes.problemWith(sharedTipText) else null
                if (shareProblem != null) {
                    sharedTipInput.error = shareProblem
                    Toast.makeText(this, shareProblem, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val sharedValidation = PinContentFilter.validateSharedTip(sharedTipText)
                if (!sharedValidation.allowed) {
                    sharedTipInput.error = sharedValidation.errorMessage
                    Toast.makeText(
                        this,
                        sharedValidation.errorMessage ?: PinContentFilter.SHARED_TIP_SENSITIVE_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }

                val updated = DoorstepPinStore.updatePin(
                    context = this,
                    id = existingPin.id,
                    label = labelText,
                    sharedTip = sharedTipText,
                    privateNote = privateNoteText.ifBlank { null },
                    tags = tagChips?.selected(),
                )
                val shareResult = updated?.let { SharedNotes.publish(this, it) }
                Toast.makeText(this, shareResult ?: "Private pin updated", Toast.LENGTH_LONG).show()
                dialog.dismiss()
                finish()
            }
        }
        dialog.show()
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
        val sharedTipLabel = android.widget.TextView(this).apply {
            text = if (SharedNotes.isEnabled(context)) SharedNoteCopy.SECTION else SharedNoteCopy.SECTION_OFF
            textSize = 11f
            setPadding(0, (10 * density).toInt(), 0, (2 * density).toInt())
        }
        val sharedTipInput = EditText(this).apply {
            hint = "Parking, entrance, or building hint..."
            setSingleLine(true)
        }
        val sharedNudge = android.widget.TextView(this).apply {
            text = if (SharedNotes.isEnabled(context)) SharedNoteCopy.SECTION_HINT else PinContentFilter.SHARED_TIP_HELPER_NUDGE
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        val privateNoteLabel = android.widget.TextView(this).apply {
            text = "Private Gate Code / Note (optional · only you)"
            textSize = 11f
            setPadding(0, (4 * density).toInt(), 0, (2 * density).toInt())
        }
        val privateNoteInput = EditText(this).apply {
            hint = "Gate code, unit note, personal reminder (never shared)..."
            setSingleLine(true)
        }
        activeNoteInput = privateNoteInput

        container.addView(addressInput)
        container.addView(sharedTipLabel)
        container.addView(sharedTipInput)
        container.addView(sharedNudge)
        container.addView(privateNoteLabel)
        container.addView(privateNoteInput)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Pin Drop-Off Notes")
            .setView(container)
            .setPositiveButton("Save Pin", null)
            .setNeutralButton("Voice", null)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                launchVoiceToText()
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (SharedNotes.isEnabled(this) && movePrivateParts(sharedTipInput, privateNoteInput)) return@setOnClickListener
                val sharedTipText = sharedTipInput.text?.toString()?.trim().orEmpty()
                val privateNoteText = privateNoteInput.text?.toString()?.trim().orEmpty()
                val addressText = addressInput.text?.toString()?.trim().orEmpty().ifBlank { null }

                val privateValidation = PinContentFilter.validate(addressText, privateNoteText)
                if (!privateValidation.allowed) {
                    privateNoteInput.error = privateValidation.errorMessage
                    Toast.makeText(
                        this,
                        privateValidation.errorMessage ?: PinContentFilter.REJECTION_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }
                val shareProblem = if (SharedNotes.isEnabled(this)) SharedNotes.problemWith(sharedTipText) else null
                if (shareProblem != null) {
                    sharedTipInput.error = shareProblem
                    Toast.makeText(this, shareProblem, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val sharedValidation = PinContentFilter.validateSharedTip(sharedTipText)
                if (!sharedValidation.allowed) {
                    sharedTipInput.error = sharedValidation.errorMessage
                    Toast.makeText(
                        this,
                        sharedValidation.errorMessage ?: PinContentFilter.SHARED_TIP_SENSITIVE_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }

                if (sharedTipText.isNotEmpty() || privateNoteText.isNotEmpty()) {
                    val combinedQuickNote = listOfNotNull(
                        sharedTipText.ifBlank { null },
                        privateNoteText.ifBlank { null },
                    ).joinToString(" · ")
                    ShiftStateStore.recordQuickNote(
                        context = this,
                        noteText = combinedQuickNote,
                        addressOrDrop = addressText,
                    )
                    var shareResult: String? = null
                    if (snapshot.lastLat != null && snapshot.lastLng != null &&
                        DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)
                    ) {
                        val pin = DoorstepPinStore.upsertPin(
                            context = this,
                            addressKey = addressText,
                            lat = snapshot.lastLat,
                            lng = snapshot.lastLng,
                            label = addressText,
                            notes = sharedTipText.ifBlank { null },
                            platform = snapshot.platform,
                            sharedTip = sharedTipText.ifBlank { null },
                            privateNote = privateNoteText.ifBlank { null },
                        )
                        if (sharedTipText.isNotEmpty()) shareResult = SharedNotes.publish(this, pin)
                    }
                    Toast.makeText(this, shareResult ?: "Pin note saved", Toast.LENGTH_LONG).show()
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
        const val EXTRA_PIN_ID = "gc_edit_pin_id"
        const val MODE_QUICK_NOTE = "quick_note"
        const val MODE_CASH_TIP = "cash_tip"
        const val MODE_EDIT_PIN = "edit_pin"
    }
}
