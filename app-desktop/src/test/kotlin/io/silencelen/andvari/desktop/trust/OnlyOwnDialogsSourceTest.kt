package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Once a dialog of the app is gone, the Close under a notice counts only a second later ([OnlyTelling]), and so does a yes
 * that waits ([SteadyPress]). The app's own [AlertDialog] and [BasicAlertDialog] see to that; the library's don't. So only
 * the app's own may use the library's. What else of the library can lie over a page in the app's window is listed here by
 * file, each with the reason why this test lets it stand.
 */
class OnlyOwnDialogsSourceTest {
    private val fromTheLibrary = Regex("""androidx\.compose\.(?:material3|material|ui\.window|foundation)\.(?:\*|\w*(?:Dialog|Popup|Sheet|Menu|Tooltip|Snackbar)\w*)""")

    @Test
    fun everyScreenDrawsTheAppsOwnDialog() {
        val found = File("src/main/kotlin/io/silencelen/andvari/desktop").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> fromTheLibrary.findAll(f.readText()).map { "${f.name}: ${it.value.substringAfterLast('.')}" } }.toSortedSet().toList()
        assertEquals(
            listOf(
                // The tips on the bar beside the pages of the open vault, where no such notice stands.
                "AccountScreens.kt: TooltipArea",
                // The menus of the menu bar: a notice's Close hears of them by itself.
                "Main.kt: MenuBar",
                "OnlyTelling.kt: AlertDialog",
                "OnlyTelling.kt: BasicAlertDialog",
                // The look of the library's dialog, for the app's own one.
                "QuestionDialog.kt: AlertDialogDefaults",
                // Menus on the operator's pages and on those of the open vault, where no such notice stands.
                "OperatorScreens.kt: DropdownMenu",
                "TrustUi.kt: DropdownMenuItem",
                "VaultItemsScreens.kt: DropdownMenu",
                // The menu of a text field: a case in OnlyTellingsCloseWaitsTest checks that it can't lie over the Close.
                "TrustUi.kt: ContextMenuState",
            ).sorted(),
            found, "the library's own that lie over a page, by file",
        )
    }
}
