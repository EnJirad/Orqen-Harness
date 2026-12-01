package com.jarves.mh.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the tool-result budget used by `AgenticToolLoop`.
 *
 * The agent's feedback loop is only as good as the output it receives. The old code did
 * `stdout.take(1600)`, which keeps the *head* of a build log — dependency downloads and Gradle
 * progress — and throws away the tail, which is where `BUILD FAILED`, the failing test and the
 * compile error actually are. That is the difference between an agent that fixes the build and one
 * that reports "I could not determine the error".
 */
class ToolResultElisionTest {

    @Test
    fun shortOutputIsReturnedUnchanged() {
        val text = "BUILD SUCCESSFUL in 1s"
        assertEquals(text, elideForAgent(text, 8_000))
    }

    @Test
    fun longOutputKeepsTheFailureAtTheEnd() {
        val head = "> Task :app:preBuild\n> Downloading dependencies…\n".repeat(500)
        val failure = "> Task :app:compileDebugKotlin FAILED\ne: Foo.kt:42: unresolved reference: bar"
        val text = head + failure

        val elided = elideForAgent(text, 8_000)

        assertTrue("result must respect the budget", elided.length <= 8_000)
        assertTrue("the failure at the end must survive", elided.endsWith(failure))
        assertTrue("the beginning must still be present", elided.startsWith("> Task :app:preBuild"))
        assertTrue("elision must be visible, not silent", elided.contains("chars elided"))
    }

    @Test
    fun elisionIsBoundedExactly() {
        val text = "x".repeat(50_000)
        assertEquals(2_000, elideForAgent(text, 2_000).length)
    }

    @Test
    fun zeroBudgetNeverDropsEverything() {
        assertEquals("keep", elideForAgent("keep", 0))
    }
}
