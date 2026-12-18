package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `keystore standbyAlias alternates cleanly between active and backup aliases`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val km = com.example.security.KeystoreManager(context)
    val alt = km.standbyAlias(com.example.security.KeystoreManager.KEY_ALIAS)
    org.junit.Assert.assertNotEquals(com.example.security.KeystoreManager.KEY_ALIAS, alt)
    org.junit.Assert.assertEquals(com.example.security.KeystoreManager.KEY_ALIAS, km.standbyAlias(alt))
  }

  @Test
  fun `mainActivity launches cleanly on API 36 without SecurityException`() {
    // Install-time permissions are granted on a device but not by Robolectric's default shadow.
    org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
      .grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS)
    val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    org.junit.Assert.assertNotNull(activity)
    assertTrue("Touches under overlays must be filtered", activity.window.decorView.filterTouchesWhenObscured)
    controller.pause().stop().destroy()
  }

  @Test
  fun `mainActivity still launches if the overlay permission is missing`() {
    val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
    org.junit.Assert.assertNotNull(controller.get())
    controller.pause().stop().destroy()
  }
}
