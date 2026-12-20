package com.dashwise

import android.content.pm.ApplicationInfo
import androidx.car.app.validation.HostValidator
import com.dashwise.auto.DashWiseCarAppService
import com.dashwise.auto.DashWiseCarService
import com.dashwise.auto.DashboardCarAppService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Which apps may connect to the car services. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarHostTest {
    private fun validators(debuggable: Boolean): List<HostValidator> {
        val info = RuntimeEnvironment.getApplication().applicationInfo
        info.flags = if (debuggable) info.flags or ApplicationInfo.FLAG_DEBUGGABLE else info.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        return listOf<Class<out DashWiseCarService>>(DashWiseCarAppService::class.java, DashboardCarAppService::class.java)
            .map { Robolectric.setupService(it).createHostValidator() }
    }

    @Test
    fun publishedBuildOnlyLetsTheRealCarHostsIn() = validators(debuggable = false).forEach {
        assertEquals(
            setOf("com.google.android.projection.gearhead", "com.google.android.apps.automotive.templates.host"),
            it.allowedHosts.keys,
        )
    }

    @Test
    fun debugBuildLetsEveryHostIn() = validators(debuggable = true).forEach {
        assertSame(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR, it)
    }
}
