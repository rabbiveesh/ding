package app.ding.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileChangeStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aSavedChangeIsReadBackAfterReopening() {
        FileChangeStore(folder.root).put("changes:a.1.000000", byteArrayOf(1, 2, 3))

        val values = FileChangeStore(folder.root).valuesUnder("changes:")

        assertEquals(1, values.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), values[0])
    }

    @Test
    fun onlyEntriesUnderThePrefixAreRead() {
        val store = FileChangeStore(folder.root)
        store.put("changes:a", byteArrayOf(1))
        store.put("other:b", byteArrayOf(2))

        assertEquals(1, store.valuesUnder("changes:").size)
    }

    @Test
    fun anEmptyPhoneHasNoChanges() {
        assertEquals(0, FileChangeStore(folder.root.resolve("missing")).valuesUnder("changes:").size)
    }

    @Test
    fun anEntryIsFoundByItsKeyAndListedUnderItsPrefix() {
        val store = FileChangeStore(folder.root)
        store.put("changes:a/b", byteArrayOf(7))
        store.put("runs:c", byteArrayOf(8))

        assertEquals(listOf("changes:a/b"), store.keysUnder("changes:"))
        assertArrayEquals(byteArrayOf(7), store.get("changes:a/b"))
        assertNull(store.get("changes:missing"))
    }
}
