package com.jarves.mh.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for [WorkspaceToolExecutor.isBuildCommand] / `assembleTaskPattern`.
 *
 * The pattern must keep recognizing flavour-qualified Gradle assemble tasks
 * (`assembleOnlineDebug`, `assembleOfflineRelease`), which a plain
 * `contains("assembledebug")` check silently misses. If that behaviour regresses,
 * flavour builds stop being classified as build commands and the agent loses its
 * build-verification evidence.
 */
class AssembleTaskPatternTest {

    @Test
    fun `flavour-qualified debug assemble tasks are recognized as build commands`() {
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew assembleOnlineDebug"))
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew :app:assembleOnlineDebug"))
        assertTrue(WorkspaceToolExecutor.isBuildCommand("gradle assembleOfflineDebug"))
    }

    @Test
    fun `flavour-qualified release assemble tasks are recognized as build commands`() {
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew assembleOnlineRelease"))
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew assembleOfflineRelease"))
    }

    @Test
    fun `plain assemble tasks are still recognized`() {
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew assembleDebug"))
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew assembleRelease"))
        assertTrue(WorkspaceToolExecutor.isBuildCommand("./gradlew build assembleDebug --stacktrace"))
    }

    @Test
    fun `non-build commands are not misclassified`() {
        assertFalse(WorkspaceToolExecutor.isBuildCommand("./gradlew testOnlineDebugUnitTest"))
        assertFalse(WorkspaceToolExecutor.isBuildCommand("./gradlew --version"))
        assertFalse(WorkspaceToolExecutor.isBuildCommand("git status"))
        assertFalse(WorkspaceToolExecutor.isBuildCommand("npm test"))
    }
}
