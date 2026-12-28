package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.app.engine.KEPT_KIT_KEY_PREFIX
import io.silencelen.andvari.core.app.engine.KeptKitMemoryOnly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Several records leave a device's state together ([DeviceState.removeAll]): a store that is one file takes them out in one write,
 * so where that write is refused, every one of them stays.
 */
class SeveralRecordsGoInOneStepTest {
    private class MemoryFile : DeviceStateFile {
        var text: String? = null
        var writes = 0
        var refuses = false
        override fun read(): String? = text
        override fun replace(text: String) {
            if (refuses) throw IllegalStateException("the file can't be written now")
            this.text = text
            writes++
        }
    }

    /** A store with nothing but the calls that every store has. */
    private class Plain : DeviceState {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private fun DeviceState.holding(vararg keys: String) = apply { for (k in keys) set(k, "1") }

    @Test fun theyLeaveAFileInOneWrite() {
        val file = MemoryFile()
        val state = JsonDeviceState(file).holding("a", "b", "c")
        val before = file.writes
        state.removeAll(listOf("a", "c", "not here"))
        assertEquals(setOf("b"), state.keys(), "the others stay")
        assertEquals(1, file.writes - before, "the file is written once")
        state.removeAll(listOf("a", "not here"))
        assertEquals(1, file.writes - before, "nothing is written where none of them is there")
    }

    @Test fun whereTheFileRefusesTheWriteEveryOneStays() {
        val file = MemoryFile()
        val state = JsonDeviceState(file).holding("a", "b", "c")
        file.refuses = true
        assertFailsWith<IllegalStateException> { state.removeAll(listOf("a", "c")) }
        assertEquals(setOf("a", "b", "c"), state.keys(), "every one stays")
    }

    @Test fun aFileThatDoesNotReadIsNotWrittenOver() {
        val file = MemoryFile().also { it.text = "{not json" }
        assertFailsWith<IllegalStateException> { JsonDeviceState(file).removeAll(listOf("a")) }
        assertEquals("{not json", file.text)
    }

    @Test fun theOtherStoresTakeThemToo() {
        for (state in listOf(MemoryDeviceState(), Plain())) {
            state.holding("a", "b", "c").removeAll(listOf("a", "c", "not here"))
            assertEquals(listOf(null, "1", null), listOf("a", "b", "c").map { state.get(it) })
        }
    }

    /** A kit that is kept in memory only goes from there, and the rest from the file in one write. */
    @Test fun aKitInMemoryGoesWithTheRecordsOfTheFile() {
        val file = MemoryFile()
        val kit = KEPT_KIT_KEY_PREFIX + "origin|user"
        val state = KeptKitMemoryOnly(JsonDeviceState(file)).holding("a", "b", "c", kit)
        val before = file.writes
        state.removeAll(listOf("a", kit, "c"))
        assertEquals(setOf("b"), state.keys(), "the others stay")
        assertEquals(1, file.writes - before, "the file is written once")
        state.holding(kit).removeAll(listOf(kit))
        assertEquals(setOf("b"), state.keys())
        assertEquals(1, file.writes - before, "nothing is written where only the kit goes")
    }
}
