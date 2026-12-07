package com.wangzan101.mika.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnvVarStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun roundtripPersists() {
        val s = EnvVarStore(tmp.root)
        s.set("MIKA_TRANSLATE_BASE", "https://x/chat/completions")
        val s2 = EnvVarStore(tmp.root)
        assertEquals("https://x/chat/completions", s2.all()["MIKA_TRANSLATE_BASE"])
    }

    @Test fun removeAndClear() {
        val s = EnvVarStore(tmp.root)
        s.set("A", "1")
        s.set("B", "2")
        s.remove("A")
        assertFalse(s.all().containsKey("A"))
        assertTrue(s.all().containsKey("B"))
        s.clear()
        assertTrue(s.all().isEmpty())
    }

    @Test fun emptyValueRemovesKey() {
        val s = EnvVarStore(tmp.root)
        s.set("A", "1")
        s.set("A", "")
        assertFalse(s.all().containsKey("A"))
    }

    @Test fun saveUpdatesInPlaceAndRenamesAtomically() {
        val s = EnvVarStore(tmp.root)
        s.set("OLD_KEY", "v1")
        s.set("KEEP", "k")

        s.save("NEW_KEY", "v2", previousKey = "OLD_KEY")
        assertEquals(mapOf("NEW_KEY" to "v2", "KEEP" to "k"), s.all())
        assertEquals(mapOf("NEW_KEY" to "v2", "KEEP" to "k"), EnvVarStore(tmp.root).all())

        s.save("NEW_KEY", "v3", previousKey = "NEW_KEY")
        assertEquals(mapOf("NEW_KEY" to "v3", "KEEP" to "k"), s.all())
        assertEquals(mapOf("NEW_KEY" to "v3", "KEEP" to "k"), EnvVarStore(tmp.root).all())
    }

    @Test fun saveRenameOntoExistingKeyReplacesTarget() {
        val s = EnvVarStore(tmp.root)
        s.set("A", "1")
        s.set("B", "2")

        s.save("B", "3", previousKey = "A")
        assertEquals(mapOf("B" to "3"), s.all())
        assertEquals(mapOf("B" to "3"), EnvVarStore(tmp.root).all())
    }

    @Test fun saveRenameWithEmptyValueRemovesPreviousKey() {
        val s = EnvVarStore(tmp.root)
        s.set("OLD_KEY", "v1")

        s.save("NEW_KEY", "", previousKey = "OLD_KEY")
        assertTrue(s.all().isEmpty())
        assertTrue(EnvVarStore(tmp.root).all().isEmpty())
    }
}
