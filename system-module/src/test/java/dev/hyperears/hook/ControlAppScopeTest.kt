package dev.hyperears.hook

import dev.hyperears.integration.ControlAppCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlAppScopeTest {
    @Test
    fun onlyEdifierControllerPackagesAreDeclaredAsXposedScopes() {
        val stream = javaClass.classLoader
            ?.getResourceAsStream("META-INF/xposed/scope.list")
        assertNotNull(stream)
        val scopes = requireNotNull(stream)
            .bufferedReader()
            .useLines { lines ->
                lines.map(String::trim)
                    .filter(String::isNotEmpty)
                    .toSet()
            }

        // EdifierPods fork: scopes are trimmed to the Xiaomi core packages
        // plus the Edifier control apps. Other catalog entries stay for
        // presence/yield detection and must not become scopes again.
        val edifierPackages = setOf(
            ControlAppCatalog.edifierConnect.packageName,
            ControlAppCatalog.edifierConnex.packageName,
        )
        assertTrue(scopes.containsAll(edifierPackages))
        assertEquals(
            setOf(
                "com.android.bluetooth",
                "com.milink.service",
                "com.xiaomi.bluetooth",
            ) + edifierPackages,
            scopes,
        )
    }
}
