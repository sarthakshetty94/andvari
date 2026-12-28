package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.KEPT_KIT_KEY_PREFIX
import io.silencelen.andvari.core.client.DeviceStateFile
import io.silencelen.andvari.core.client.JsonDeviceState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Several records leave the computer's state together: those of the state's own file in one write, and a recovery kit's record,
 * which lies apart, in one write of its file.
 */
class HeldKitApartTakesSeveralRecordsTest {
    private class MemoryFile : DeviceStateFile {
        var text: String? = null
        var writes = 0
        override fun read(): String? = text
        override fun replace(text: String) {
            this.text = text
            writes++
        }
    }

    @Test fun eachFileIsWrittenOnce() {
        val main = MemoryFile()
        val held = MemoryFile()
        val state = HeldKitApartState(JsonDeviceState(main), JsonDeviceState(held))
        val kits = listOf("u1", "u2").map { KEPT_KIT_KEY_PREFIX + "https://h.example|" + it }
        for (k in listOf("a", "b", "c") + kits) state.set(k, "1")
        val before = main.writes to held.writes
        state.removeAll(listOf("a", "c") + kits)
        assertEquals(setOf("b"), state.keys(), "the others stay")
        assertEquals(before.first + 1 to before.second + 1, main.writes to held.writes, "each file is written once")
        state.removeAll(listOf("b"))
        assertEquals(before.first + 2 to before.second + 1, main.writes to held.writes, "the kit's file isn't written where no kit goes")
    }
}
