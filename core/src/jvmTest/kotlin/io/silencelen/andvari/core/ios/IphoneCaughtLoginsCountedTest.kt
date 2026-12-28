package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app hands its engine this phone's own queues: the logins that autofill caught and the passkeys it made. So
 * what the engine counts for its questions is what waits here. The app's own part runs only on an iPhone, so this reads
 * its sources, leaving out every line that is wholly a comment.
 */
class IphoneCaughtLoginsCountedTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    /** The source [name] of the iPhone's part holds each of [parts], in this order; white space and comment lines do not count. */
    private fun assertHolds(name: String, vararg parts: String) {
        val file = File(root, "core/src/iosMain/kotlin/io/silencelen/andvari/core/$name")
        assertTrue(file.isFile, "$file is there")
        val code = bare(file.readLines().filterNot { it.trimStart().let { l -> l.startsWith("//") || l.startsWith("*") || l.startsWith("/*") } }.joinToString("\n"))
        var from = 0
        for (part in parts) {
            val at = code.indexOf(bare(part), from)
            assertTrue(at >= 0, "$name does not hold this where it belongs: $part")
            from = at + bare(part).length
        }
    }

    private fun bare(text: String): String = text.filterNot { it.isWhitespace() }

    /** Attack: an engine without one of them, which would count none and say nothing before what waits is lost or left. */
    @Test
    fun theEngineGetsThisPhonesOwnQueues() {
        assertHolds(
            "ios/IosAppSeam.kt",
            "val saveQueue = layout.saveQueueDir?.let(::FileSaveQueue) ?: SaveQueueStore.None",
            // The whole call, so that each queue is the one the engine takes at that place.
            """
            contentStores = ContentStores(
                crypto,
                IosKeptStorage(IosFiles.dir(layout.keptDir, FileClasses.AFTER_FIRST_UNLOCK)),
                saveQueue,
                layout.fillSnapshotPath?.let { FileFillSnapshots(it, FileClasses.OPEN_OR_NEW) } ?: FillSnapshotStore.None,
                layout.useQueueDir?.let(::FileSaveQueue) ?: SaveQueueStore.None,
                layout.passkeyQueueDir?.let { FileSaveQueue(it, keepsAll = true, inBackup = true) } ?: SaveQueueStore.None,
            ),
            """,
        )
    }
}
