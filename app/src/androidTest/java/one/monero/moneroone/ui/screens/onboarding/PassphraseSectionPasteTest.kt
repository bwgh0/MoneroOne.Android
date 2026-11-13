package one.monero.moneroone.ui.screens.onboarding

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.ui.theme.MoneroOneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DA7: the real passphrase fields of Create and Restore. A paste goes
 * through the field's own paste action (the Paste menu's code), with a
 * clipboard of the test's own, so the system clipboard stays as it is.
 *
 * A copy from a notes app or a password manager can end with a line break.
 * Nobody sees it in the field: Create then made a wallet that the written
 * passphrase cannot restore, and Restore opened another (empty) wallet.
 */
@RunWith(AndroidJUnit4::class)
class PassphraseSectionPasteTest {
    @get:Rule val rule = createComposeRule()

    private var passphrase by mutableStateOf("")
    private var confirmation by mutableStateOf("")

    private val clipboard = object : ClipboardManager {
        var held: AnnotatedString? = null
        override fun setText(annotatedString: AnnotatedString) { held = annotatedString }
        override fun getText(): AnnotatedString? = held
    }

    /** Restore shows one field, Create two. */
    private fun show(create: Boolean) {
        rule.setContent {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                MoneroOneTheme {
                    PassphraseSection(
                        isOn = true,
                        onToggle = {},
                        passphrase = passphrase,
                        onPassphraseChange = { passphrase = it },
                        confirmation = if (create) confirmation else null,
                        onConfirmationChange = if (create) ({ confirmation = it }) else null
                    )
                }
            }
        }
    }

    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasContentDescription(label))

    private fun paste(label: String, text: String) {
        clipboard.held = AnnotatedString(text)
        field(label).performSemanticsAction(SemanticsActions.PasteText)
        rule.waitForIdle()
    }

    /** What the field itself holds: dots while hidden, the text while shown. */
    private fun shownIn(label: String): String =
        field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun clear() {
        passphrase = ""
        confirmation = ""
        rule.waitForIdle()
    }

    @Test fun aPastedLineBreakNeverReachesAHiddenRestorePassphrase() {
        show(create = false)
        val label = tr("Passphrase")

        paste(label, "a\n")
        assertEquals("a", passphrase)
        clear()
        paste(label, "a\r\n")
        assertEquals("a", passphrase)
        clear()
        paste(label, "a\tb\u2028c\u2029d\u0085e\u0000f\r")
        assertEquals("abcdef", passphrase)
        assertEquals("The field holds what the screen got", 6, shownIn(label).length)
        clear()
        paste(label, "correct horse ")
        assertEquals("Spaces are part of a passphrase: no trim", "correct horse ", passphrase)
        clear()
        paste(label, "a b")
        assertEquals("a b", passphrase)
    }

    @Test fun aPastedLineBreakNeverReachesAShownPassphrase() {
        show(create = false)
        val label = tr("Passphrase")
        rule.onNodeWithContentDescription(tr("Show passphrase")).performClick()

        paste(label, "a\n")
        assertEquals("a", passphrase)
        assertEquals("a", shownIn(label))
        clear()
        paste(label, "a\tb\u2028c\u2029d\u0085e\u0000f\r\n")
        assertEquals("abcdef", passphrase)
        assertEquals("The field holds what the screen got", "abcdef", shownIn(label))
        clear()
        paste(label, " correct horse")
        assertEquals(" correct horse", passphrase)
        // A paste after the text that is there: the line break goes, the rest stays.
        paste(label, "\n")
        assertEquals(" correct horse", passphrase)
        paste(label, " 2\n")
        assertEquals(" correct horse 2", passphrase)
        assertEquals(" correct horse 2", shownIn(label))
    }

    @Test fun createGetsTheSamePassphraseFromBothFieldsWithNoLineBreak() {
        show(create = true)

        paste(tr("Passphrase"), "pass phrase 1\n")
        paste(tr("Confirm Passphrase"), "pass phrase 1\n")
        assertEquals("pass phrase 1", passphrase)
        assertEquals("pass phrase 1", confirmation)
        assertTrue(canUsePassphrase(passphrase, confirmation))
    }

    /** Text that reaches the field by another way than a paste (a keyboard app's commit). */
    @Test fun insertedControlCharactersNeverReachThePassphrase() {
        show(create = false)
        val label = tr("Passphrase")

        field(label).performTextInput("a\t")
        field(label).performTextInput("b\u2029")
        field(label).performTextInput(" c")
        assertEquals("ab c", passphrase)

        rule.onNodeWithContentDescription(tr("Show passphrase")).performClick()
        field(label).performTextInput("\u001Bd")
        field(label).performTextInput("\u2028")
        field(label).performTextInput(" e")
        assertEquals("ab cd e", passphrase)
        assertEquals("ab cd e", shownIn(label))
    }
}
