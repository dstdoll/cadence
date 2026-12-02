package app.cadence.feature.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionsChecklistTest {
    @Test
    fun evaluatesAllGrantedOnlyWhenEveryItemIsGranted() {
        val partial = PermissionSnapshot(
            notificationsGranted = true,
            batteryUnrestricted = false,
            installAppsGranted = true,
        )
        assertFalse(partial.allGranted)

        val complete = PermissionSnapshot(
            notificationsGranted = true,
            batteryUnrestricted = true,
            installAppsGranted = true,
        )
        assertTrue(complete.allGranted)
    }
}
