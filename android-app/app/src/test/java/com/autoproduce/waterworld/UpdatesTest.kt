package com.autoproduce.waterworld

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun onlyTheSameKeyMayReplace() {
        assertTrue(Updates.canReplace(setOf("a"), setOf("a")))
        assertFalse(Updates.canReplace(setOf("debug"), setOf("release")))
        assertTrue("unreadable signers are left to Android", Updates.canReplace(setOf("a"), emptySet()))
    }
}
