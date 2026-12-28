package io.silencelen.andvari.core.client

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Asks the disk to take the rename that gave [target] its name, and waits for the answer. The system may otherwise write a
 * rename to the disk some time after the call that made it. Whoever writes a new file puts its bytes on the disk before the
 * rename; this is the step after it.
 *
 * Which of two calls does it depends on how the disk is formatted, so both are made: first for the file under its new name,
 * then for its folder, which Java can't open on Windows. It throws nothing, and says nothing where the disk refuses: the
 * file is whole and in its place by now, and the system writes the rename in its own time.
 */
fun renameOnDisk(target: File) {
    val path = target.absoluteFile.toPath()
    runCatching { force(path, StandardOpenOption.WRITE) }
    runCatching { force(path.parent, StandardOpenOption.READ) }
}

private fun force(path: Path, vararg options: OpenOption) = FileChannel.open(path, *options).use { it.force(true) }
