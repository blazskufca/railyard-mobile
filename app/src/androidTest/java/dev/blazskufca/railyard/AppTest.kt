package dev.blazskufca.railyard

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.NotificationManager
import android.os.Build
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.getSystemService
import androidx.test.rule.GrantPermissionRule
import dev.blazskufca.railyard.service.RailyardEngine
import org.connectbot.terminal.UrlScanScope
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/** The app as its user has it: one kernel from the first screen to its end. */
@OptIn(ExperimentalTestApi::class)
class AppTest {
    private val linux = Linux()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val permissions =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(POST_NOTIFICATIONS) else GrantPermissionRule.grant()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissions).around(linux).around(compose)

    @Test
    fun aKernelFromTheFirstScreenToItsEnd() {
        find(hasText("No Linux kernels yet"))
        click(hasText("New kernel"))
        val name = hasSetTextAction() and hasText("Name")
        click(hasText("Create & start"))
        find(hasText("Enter a name for the kernel."))
        find(name).performTextReplacement("Dev 1")
        click(hasText("Create & start"))
        find(hasText("The name must be", substring = true)) // which the engine says
        find(name).performTextReplacement("dev-1")
        click(hasText("Create & start"))
        awaitState("Running")
        compose.waitUntil(TIMEOUT) { serviceNotifications() == 1 }

        // Keys go through the terminal to Linux, and what Linux prints is there to see.
        val terminal = RailyardEngine.session(RailyardEngine.kernels.value.single().id).emulator
        terminal.pasteText("echo https://example.com/$((6 * 7))\r")
        compose.waitUntil(TIMEOUT) { terminal.getUrls(UrlScanScope.CurrentView).any { it.url == "https://example.com/42" } }

        click(hasText("Settings"))
        find(hasText("Stop the kernel to change its settings or shared folders."))
        click(hasContentDescription("Stop kernel"))
        awaitState("Stopped")
        compose.waitUntil(TIMEOUT) { serviceNotifications() == 0 }

        find(hasSetTextAction() and hasText("Memory")).performTextReplacement("192")
        click(hasText("Save changes"))
        find(hasText("Settings saved"))
        assertEquals(192, RailyardEngine.kernels.value.single().spec.memoryMiB)
        compose.waitUntilDoesNotExist(hasText("Settings saved"), TIMEOUT) // as it covers the button

        find(hasText("Delete")).performScrollTo()
        click(hasText("Delete"))
        find(hasText("Delete dev-1?"))
        click(hasText("Delete") and !hasText("Its disk", substring = true))
        find(hasText("No Linux kernels yet"))
    }

    private fun find(matcher: SemanticsMatcher) = with(compose) {
        waitUntilExactlyOneExists(matcher, TIMEOUT)
        onNode(matcher)
    }

    /** In the header. The list of kernels has it too, and is there but out of sight. */
    private fun awaitState(state: String) = compose.waitUntilNodeCount(hasText("$state  ·  BusyBox"), 2, TIMEOUT)

    private fun click(matcher: SemanticsMatcher) = find(matcher and isEnabled()).performClick()

    /** The one that keeps the app alive while a kernel runs. */
    private fun serviceNotifications() = checkNotNull(compose.activity.getSystemService<NotificationManager>())
        .activeNotifications.count { it.id == 1001 }
}
