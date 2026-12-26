package app.tickethelper

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.DAMAI
import app.tickethelper.core.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OpenerTest {
    private val context = ApplicationProvider.getApplicationContext<App>()
    private val show = Target("大麦", "cn.damai", DAMAI)

    private fun install(appId: String, opensLinks: Boolean) = shadowOf(context.packageManager).run {
        val activity = ComponentName(appId, "$appId.Main")
        addActivityIfNotPresent(activity)
        addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        if (opensLinks) addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("https")
            addDataAuthority("m.damai.cn", null)
        })
    }

    @Test fun 没装就用浏览器打开_没有链接就去应用商店() {
        val page = context.intentFor(show)
        assertEquals(DAMAI, page.dataString)
        assertNull(page.`package`)
        assertEquals("market://details?id=cn.damai", context.intentFor(show.copy(link = null)).dataString)
    }

    @Test fun 装了就在应用里打开演出页_倒数时只切回应用() {
        install("cn.damai", opensLinks = true)
        val page = context.intentFor(show)
        assertEquals("cn.damai" to DAMAI, page.`package` to page.dataString)
        val back = context.intentFor(show, resume = true)
        assertEquals("cn.damai.Main" to Intent.ACTION_MAIN, back.component?.className to back.action)
        assertNull(back.dataString)
    }

    @Test fun 应用不认这个链接_就打开应用() {
        install("cn.damai", opensLinks = false)
        assertEquals("cn.damai.Main", context.intentFor(show).component?.className)
    }
}
