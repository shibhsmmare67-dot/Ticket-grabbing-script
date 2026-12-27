package app.tickethelper

import android.content.ClipboardManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.tickethelper.core.DAMAI
import app.tickethelper.core.Target
import app.tickethelper.core.WECHAT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class OpenerTest {
    private val context = ApplicationProvider.getApplicationContext<App>()
    private val show = Target("大麦", "cn.damai", DAMAI)

    @Test fun 没装就用浏览器打开_没有链接就去应用商店() {
        val page = context.intentFor(show)
        assertEquals(DAMAI, page.dataString)
        assertNull(page.`package`)
        assertEquals("market://details?id=cn.damai", context.intentFor(show.copy(link = null)).dataString)
    }

    @Test fun 装了就在应用里打开演出页_倒数时只切回应用() {
        context.install("cn.damai", site = "m.damai.cn")
        val page = context.intentFor(show)
        assertEquals("cn.damai" to DAMAI, page.`package` to page.dataString)
        val back = context.intentFor(show, resume = true)
        assertEquals("cn.damai.Main" to Intent.ACTION_MAIN, back.component?.className to back.action)
        assertNull(back.dataString)
    }

    @Test fun 应用不认这个链接_就打开应用() {
        context.install("cn.damai")
        assertEquals("cn.damai.Main", context.intentFor(show).component?.className)
    }

    @Test fun 点通知经过的页面_原样打开_然后关掉自己() {
        context.install(WECHAT)
        for ((target, resume) in listOf(show to false, Target("微信", WECHAT, null, "故宫博物院") to true)) {
            val page = Robolectric.buildActivity(OpenActivity::class.java, OpenActivity.intent(context, target, resume)).create().get()
            assertTrue(page.isFinishing)
            val opened = shadowOf(context).nextStartedActivity
            assertTrue("和直接打开的一样", opened.filterEquals(context.intentFor(target, resume)))
        }
    }

    @Test fun 打开微信时顺便复制小程序的名字() {
        context.install(WECHAT)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        context.open(show)
        assertNull("别的 App 不动剪贴板", clipboard.primaryClip)
        context.open(Target("微信", WECHAT, null, "故宫博物院"))
        assertEquals("故宫博物院", clipboard.primaryClip?.getItemAt(0)?.text)
        assertEquals("已复制“故宫博物院”，在微信里粘贴搜索就能找到", ShadowToast.getTextOfLatestToast())
    }

    @Test fun 小程序链接直接交给系统打开() {
        val intent = context.intentFor(Target("微信小程序", null, "weixin://dl/business/?t=abc"), resume = true)
        assertEquals(Intent.ACTION_VIEW to "weixin://dl/business/?t=abc", intent.action to intent.dataString)
    }
}
