package io.github.nanomuse.hands.vscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证来宾无法通过伪造会话、复用令牌或特权命令绕回主屏。 */
class ScreenCallRegistryTest {
    private fun registry() = ScreenCallAuthorizer(
        belongsTo = { peer, roots -> peer in roots || peer == 102 && 100 in roots },
    )

    @Test fun should_acceptDescendant_when_hostRegisteredScope() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        assertEquals("chat-a", registry.requireSession("chat-a", scope.environment, 102))
    }

    @Test fun should_rejectForgedSession_when_tokenOwnerDiffers() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        expectDenied { registry.requireSession("chat-b", scope.environment, 102) }
    }

    @Test fun should_rejectForgedPeer_when_environmentWasCopied() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        expectDenied { registry.requireSession("chat-a", scope.environment, 999) }
    }

    @Test fun should_rejectMissingPeer_when_requestPidIsUntrusted() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        expectDenied { registry.requireSession("chat-a", scope.environment, null) }
    }

    @Test fun should_rejectMissingPid_when_shellIdentityUnavailable() {
        val registry = registry()
        val scope = registry.register("chat-a", null)
        expectDenied { registry.requireSession("chat-a", scope.environment, 100) }
    }

    @Test fun should_rejectClosedScope_when_backgroundChildKeepsToken() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        scope.close()
        expectDenied { registry.requireSession("chat-a", scope.environment, 102) }
    }

    @Test fun should_keepNewScope_when_oldScopeClosesLate() {
        val registry = registry()
        val old = registry.register("chat-a", 100)
        val current = registry.register("chat-a", 100)
        old.close()
        assertEquals("chat-a", registry.requireSession("chat-a", current.environment, 102))
    }

    @Test fun should_revokeOnlyOwner_when_sessionStops() {
        val registry = registry()
        val first = registry.register("chat-a", 100)
        val second = registry.register("chat-b", 200)
        registry.revokeSession("chat-a")
        expectDenied { registry.requireSession("chat-a", first.environment, 102) }
        assertEquals("chat-b", registry.requireSession("chat-b", second.environment, 200))
    }

    @Test fun should_rejectChangedEnvironmentOwner_when_realTokenRemains() {
        val registry = registry()
        val scope = registry.register("chat-a", 100)
        val forged = scope.environment + ("MINIS_SCREEN_SESSION_ID" to "chat-b")
        expectDenied { registry.requireSession("chat-a", forged, 102) }
    }

    @Test fun should_issueDifferentTokens_when_shellIsReused() {
        val registry = registry()
        val first = registry.register("chat-a", 100)
        val second = registry.register("chat-a", 100)
        assertFalse(first.environment["MINIS_SCREEN_TOKEN"] == second.environment["MINIS_SCREEN_TOKEN"])
    }

    @Test fun should_denyPrivilegedBypass_when_commandIsNotReviewedUtility() {
        listOf("exec" to "input", "settings" to "set", "activity" to "broadcast",
            "package" to "install", "display" to "set", "file" to "push",
            "user" to "switch", "unknown" to "anything").forEach { (group, action) ->
            assertEquals(ScreenLegacyRoute.REJECT, ScreenLegacyAccess.shizuku(group, action))
        }
    }

    @Test fun should_rejectUnsupportedA11yBeforeDisplayCreation_when_groupHasNoEquivalent() {
        listOf("notify" to "once", "gesture" to "pinch", "ui" to "windows", "event" to "watch")
            .forEach { (group, action) -> assertFalse(ScreenLegacyAccess.accessibility(group, action)) }
        assertTrue(ScreenLegacyAccess.accessibility("ui", "screenshot"))
        assertTrue(ScreenLegacyAccess.accessibility("tap", "node"))
    }

    @Test fun should_routeScreenCommands_when_legacySyntaxIsUsed() {
        listOf("input" to "tap", "input" to "keyevent", "activity" to "start",
            "activity" to "top").forEach { (group, action) ->
            assertEquals(ScreenLegacyRoute.VIRTUAL_SCREEN, ScreenLegacyAccess.shizuku(group, action))
        }
    }

    @Test fun should_keepReadOnlyUtilities_when_actionWasReviewed() {
        listOf("package" to "list", "package" to "info", "package" to "path",
            "device" to "battery", "device" to "info", "device" to "usage").forEach { (group, action) ->
            assertEquals(ScreenLegacyRoute.UTILITY, ScreenLegacyAccess.shizuku(group, action))
        }
    }

    @Test fun should_denyGlobalKeys_when_nameOrNumericCodeIsUsed() {
        listOf("HOME", "3", "RECENTS", "187", "POWER", "26", "NOTIFICATIONS", "83")
            .forEach { assertEquals(null, ScreenLegacyAccess.keyCode(it)) }
        assertEquals(4, ScreenLegacyAccess.keyCode("BACK"))
        assertEquals(66, ScreenLegacyAccess.keyCode("KEYCODE_ENTER"))
        assertEquals(4, ScreenLegacyAccess.keyCode("4"))
    }

    @Test fun should_rejectNodeFromOtherOwnerOrObservation_when_idIsReused() {
        val ownership = ScreenNodeOwnership()
        ownership.replace("chat-a", "shot-a", setOf("node-a"))
        assertTrue(ownership.owns("chat-a", "shot-a", "node-a"))
        assertFalse(ownership.owns("chat-b", "shot-a", "node-a"))
        ownership.replace("chat-a", "shot-b", setOf("node-b"))
        assertFalse(ownership.owns("chat-a", "shot-a", "node-a"))
        assertFalse(ownership.owns("chat-a", "shot-b", "node-a"))
    }

    private fun expectDenied(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("Expected SCREEN_CALL_UNTRUSTED, got $error", error?.message == "SCREEN_CALL_UNTRUSTED")
    }
}
