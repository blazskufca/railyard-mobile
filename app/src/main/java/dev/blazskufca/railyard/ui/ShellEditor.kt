package dev.blazskufca.railyard.ui

import android.graphics.Typeface
import android.text.InputType
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.model.DefaultGrammarDefinition
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.widget.CodeEditor
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IThemeSource

/** Atom's grammar for shell scripts, as VS Code had it (MIT). It gives each part of a script a name. */
private const val GRAMMAR = "shellscript/shell-unix-bash.tmLanguage.json"

/** A field for a shell script, in colors: Sora Editor (https://github.com/Rosemoe/sora-editor), which is a View. */
@Composable
fun ShellEditor(text: String, onTextChange: (String) -> Unit, isEditable: Boolean, modifier: Modifier = Modifier) {
    val currentOnTextChange by rememberUpdatedState(onTextChange)
    val isDark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    key(isDark) {
        AndroidView(
            factory = { context ->
                CodeEditor(context).apply {
                    val grammar = IGrammarSource.fromInputStream(context.assets.open(GRAMMAR), GRAMMAR, null)
                    val definition = DefaultGrammarDefinition.withGrammarSource(grammar, "shell", "source.shell")
                    setEditorLanguage(TextMateLanguage.create(definition, false))
                    colorScheme = TextMateColorScheme.create(colors.textMateTheme(isDark))
                    typefaceText = Typeface.MONOSPACE
                    typefaceLineNumber = Typeface.MONOSPACE
                    setTextSize(13f)
                    // A plain keyboard: no suggestions, no corrections, no capitals.
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    isDisableSoftKbdIfHardKbdAvailable = false // Android has a setting for that
                    subscribeAlways(ContentChangeEvent::class.java) { currentOnTextChange(it.editor.text.toString()) }
                }
            },
            modifier = modifier,
            onRelease = CodeEditor::release,
            update = {
                it.isEditable = isEditable
                if (it.text.toString() != text) it.setText(text)
            },
        )
    }
}

/** The app's colors as a theme in the format of VS Code, by the names that the grammar gives. */
private fun ColorScheme.textMateTheme(isDark: Boolean): ThemeModel {
    fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)
    val name = if (isDark) "dark" else "light"
    val json = """
        {
          "name": "$name",
          "colors": {
            "editor.background": "${hex(background)}",
            "editor.lineHighlightBackground": "${hex(surfaceContainer)}",
            "editor.selectionBackground": "${hex(primaryContainer)}",
            "editorCursor.foreground": "${hex(primary)}",
            "editorLineNumber.foreground": "${hex(outline)}",
            "editorLineNumber.activeForeground": "${hex(onSurfaceVariant)}"
          },
          "tokenColors": [
            { "settings": { "foreground": "${hex(onBackground)}" } },
            { "scope": "comment", "settings": { "foreground": "${hex(onSurfaceVariant)}" } },
            { "scope": "string", "settings": { "foreground": "${hex(secondary)}" } },
            { "scope": "string.interpolated", "settings": { "foreground": "${hex(onBackground)}" } },
            { "scope": "variable, punctuation.definition.variable", "settings": { "foreground": "${hex(tertiary)}" } },
            { "scope": "keyword.control, storage", "settings": { "foreground": "${hex(primary)}" } }
          ]
        }
    """
    return ThemeModel(IThemeSource.fromString(IThemeSource.ContentType.JSON, json), name).apply { this.isDark = isDark }
}
