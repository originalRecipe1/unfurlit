package io.github.originalrecipe1.unfurlit.ui.home

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.originalrecipe1.unfurlit.intents.SelectedDomains
import io.github.originalrecipe1.unfurlit.ui.theme.UnfurlitTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Open links dialog leads to the help for links that keep opening in another app. */
class OpenLinksHelpTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun requireOpenByDefault() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
    }

    @Test
    fun opensTheHelpAndReturnsToTheDialog() {
        composeRule.setContent {
            UnfurlitTheme {
                OpenLinksDialog(
                    onDismissRequest = {},
                    readSelectedDomains = { SelectedDomains(enabled = 0, total = 40) },
                    openSettings = { true },
                )
            }
        }

        composeRule.onNodeWithText("Links still open somewhere else?").performClick()

        composeRule.onNodeWithText(HELP_TITLE).assertExists()
        composeRule.onNodeWithText("Another app has the links").assertExists()
        composeRule.onNodeWithText("Samsung: hidden Meta apps").assertExists()
        composeRule.onNodeWithText("A site you added is gone again").assertExists()

        // Both dialogs have a Close button; the help is on top and comes last.
        composeRule.onAllNodesWithText("Close").onLast().performClick()

        composeRule.onNodeWithText(HELP_TITLE).assertDoesNotExist()
        composeRule.onNodeWithText("Open links in Unfurlit").assertExists()
    }

    private companion object {
        const val HELP_TITLE = "If links open somewhere else"
    }
}
