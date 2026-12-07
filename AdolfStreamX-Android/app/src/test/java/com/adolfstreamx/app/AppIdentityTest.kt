package com.adolfstreamx.app

import android.app.Application
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppIdentityTest {

    @Test
    fun `applicationId and FileProvider authority resolve to com adolf stream`() {
        assertEquals("com.adolf.stream", BuildConfig.APPLICATION_ID)
        assertEquals("com.adolfstreamx.app", AdolfStreamXApp::class.java.packageName)

        val context = RuntimeEnvironment.getApplication()
        assertEquals("com.adolf.stream", context.packageName)

        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo("com.adolf.stream", PackageManager.GET_PROVIDERS)
        val authorities = pkgInfo.providers?.mapNotNull { it.authority } ?: emptyList()
        assertNotNull(pkgInfo)
        assertTrue(
            "Expected FileProvider authority com.adolf.stream.fileprovider in $authorities",
            "com.adolf.stream.fileprovider" in authorities,
        )
        assertFalse(
            "Legacy authority com.adolfstreamx.app.fileprovider must not remain in $authorities",
            "com.adolfstreamx.app.fileprovider" in authorities,
        )
    }
}
