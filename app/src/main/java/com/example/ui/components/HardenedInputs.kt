package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

val LocalSuppressNextStopLock = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Hardened multiline notes input hosted in an Android EditText to guarantee:
 * - IME_FLAG_NO_PERSONALIZED_LEARNING (keyboard will not learn private vocabulary)
 * - Autocorrect & suggestions disabled
 * - Autofill disabled (IMPORTANT_FOR_AUTOFILL_NO)
 * - Clipboard copy/cut blocked via ActionMode callback
 * - Accessibility sensitivity set on API 34+
 */
@Composable
fun HardenedNotesEditText(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier
) {
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    AndroidView(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 110.dp),
        factory = { ctx ->
            EditText(ctx).apply {
                this.hint = hint
                setText(currentValue)
                setTextColor(textColor)
                setHintTextColor(hintColor)
                background = null
                textSize = 15f
                typeface = Typeface.SANS_SERIF
                minLines = 3
                maxLines = 8
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
                }
                filterTouchesWhenObscured = true
                // Prevent clipboard copy/cut leakage from private notes
                val blockCopyCallback = object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
                    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
                    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false
                    override fun onDestroyActionMode(mode: ActionMode?) {}
                }
                customSelectionActionModeCallback = blockCopyCallback
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    customInsertionActionModeCallback = blockCopyCallback
                }

                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        val txt = s?.toString() ?: ""
                        if (txt != currentValue) currentOnValueChange(txt)
                    }
                })
            }
        },
        update = { editText ->
            editText.setTextColor(textColor)
            editText.setHintTextColor(hintColor)
            if (editText.text?.toString() != value) {
                editText.setText(value)
                editText.setSelection(value.length)
            }
        }
    )
}

fun copySensitiveTextToClipboard(context: Context, label: String, secretText: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, secretText)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    cm.setPrimaryClip(clip)
}
