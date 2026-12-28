package io.silencelen.andvari.app.trust

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * As a dialog, a sheet or a menu goes from over the page, every press that waits begins its second anew. The app's own
 * ones, in LinesToldOnce.kt, see to that. One of Material's or Compose's does not, so no other file of the app's screens
 * names one, by an import or by its full name.
 */
class OnlyOwnDialogsSourceTest {
    private val theirs = Regex(
        """androidx\.compose\.(?:ui\.window\.(?:\*|\w+)|foundation\.(?:\*|BasicTooltipBox\b)|""" +
            """material3?\.(?:\*|(?:\w*Dialog|ModalBottomSheet|DropdownMenu|DropdownMenuPopup|ExposedDropdownMenu\w*|TooltipBox)\b))""",
    )

    /** What [source] names of them, in its order, comments and strings left out. */
    private fun namedIn(source: String): List<String> = theirs.findAll(RemovalScan.code(source)).map { it.value.removePrefix("androidx.compose.") }.toList()

    /** A tooltip takes no press and goes by itself. */
    private val letOff = setOf("VaultHome.kt: material3.TooltipBox")

    @Test
    fun noOtherScreenNamesADialogASheetOrAMenuOfMaterialsOrComposesOwn() {
        val folder = File("src/main/kotlin/io/silencelen/andvari/app/trust")
        val screens = folder.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
        assertTrue(screens.size > 30 && screens.any { it.name == "VaultHome.kt" }, "bed: the app's screens are read: ${screens.size}")
        val named = screens.filter { it.name != "LinesToldOnce.kt" }.flatMap { f -> namedIn(f.readText()).map { "${f.name}: $it" } }
        assertTrue(named.containsAll(letOff), "bed: the search finds the tooltip that is let off: $named")
        assertEquals(emptyList(), named.filterNot { it in letOff }, "each screen draws the dialogs, sheets and menus of LinesToldOnce.kt")
    }

    /** What only belongs in one of them (an item of a menu, a sheet's state) opens no window, and may be named. */
    @Test
    fun theSearchFindsThemByImportAndByFullName() {
        val planted = """
            import androidx.compose.material3.AlertDialog
            import androidx.compose.material3.DropdownMenuItem
            import androidx.compose.material3.rememberModalBottomSheetState
            import androidx.compose.ui.window.Popup as Over
            import androidx.compose.material3.*
            // androidx.compose.material3.DatePickerDialog
            fun sheet() = androidx.compose.material3.ModalBottomSheet(onDismissRequest = {}) {}
            fun menu() = androidx.compose.material3.DropdownMenu(expanded = true, onDismissRequest = {}) {}
            val said = "androidx.compose.ui.window.Dialog"
        """.trimIndent()
        val found = listOf("material3.AlertDialog", "ui.window.Popup", "material3.*", "material3.ModalBottomSheet", "material3.DropdownMenu")
        assertEquals(found, namedIn(planted), "each is found once, and no mention in a comment or a string")
    }
}
