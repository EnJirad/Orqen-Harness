package com.jarves.mh.startup

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jarves.mh.MainActivity
import com.jarves.mh.ui.MainViewModel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Cold-start smoke tests.
 *
 * The Owner reported "open the app and it closes immediately". A launch crash lives either in the
 * ViewModel constructor (which builds the whole initial UI state from preferences, the key vault and
 * on-disk state) or in the first Compose frame. Both are exercised here on a real Android runtime so
 * the failure is caught with a stack trace instead of only on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppStartupTest {

    @Test
    fun viewModelConstructsOnColdStart() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = MainViewModel(application)
        ShadowLooper.idleMainLooper()
        assertNotNull("initial UI state must be available immediately", viewModel.state.value)
        assertTrue(
            "cold start must not report an install in progress",
            viewModel.state.value.devStackInstalling == null,
        )
    }

    @Test
    fun mainActivityReachesFirstFrame() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.setup()
        ShadowLooper.idleMainLooper()
        assertNotNull(controller.get())
    }
}
