package com.example.annotator.storage

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Regression tests for the "annotations all gone" bug: edits were only ever written 500ms
 * after the last change, so an app kill (onPause, process death) before that debounce fired
 * lost the pending write entirely. [Autosave.flush] gives every such exit point (image change,
 * onPause, export) a synchronous path that bypasses the timer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutosaveTest {

    @Test
    fun `flush writes immediately without waiting for the debounce`() = runTest {
        val autosave = Autosave(TestScope(testScheduler), debounceMillis = 500)
        var written: String? = null

        autosave.schedule { written = "first" }
        assertEquals(null, written, "schedule() alone must not write synchronously")

        autosave.flush()
        assertEquals("first", written)
    }

    @Test
    fun `flush after app kill simulation does not lose the pending write`() = runTest {
        val autosave = Autosave(TestScope(testScheduler), debounceMillis = 500)
        var written: String? = null

        autosave.schedule { written = "state-before-kill" }
        // Simulate the app being killed 100ms after the edit -- well before the 500ms
        // debounce would have fired on its own.
        advanceTimeBy(100)
        assertEquals(null, written)

        autosave.flush()
        assertEquals("state-before-kill", written)
    }

    @Test
    fun `flush is idempotent once nothing is pending`() = runTest {
        val autosave = Autosave(TestScope(testScheduler), debounceMillis = 500)
        var writeCount = 0

        autosave.schedule { writeCount++ }
        autosave.flush()
        autosave.flush()

        assertEquals(1, writeCount)
    }

    @Test
    fun `a later schedule cancels the earlier pending write`() = runTest {
        val autosave = Autosave(TestScope(testScheduler), debounceMillis = 500)
        var written: String? = null

        autosave.schedule { written = "stale" }
        autosave.schedule { written = "latest" }
        autosave.flush()

        assertEquals("latest", written)
    }

    @Test
    fun `the debounce still fires on its own if nothing flushes it`() = runTest {
        val autosave = Autosave(TestScope(testScheduler), debounceMillis = 500)
        var written: String? = null

        autosave.schedule { written = "debounced" }
        advanceUntilIdle()

        assertEquals("debounced", written)
    }
}
