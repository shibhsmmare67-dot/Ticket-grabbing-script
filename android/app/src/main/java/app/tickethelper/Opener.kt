/** 打开购票 App 或网页。 */
package app.tickethelper

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import app.tickethelper.core.Target

/**
 * [resume] 为真时把 App 切回前台，停在用户刚才看的页面，倒数和有票时用；
 * 否则优先在 App 里打开演出链接，App 不认这个链接就打开 App，没装 App 才用浏览器。
 */
fun Context.intentFor(target: Target, resume: Boolean = false): Intent {
    val app = target.appId?.let(::launchIntent)
    val page = target.link?.let { Intent(Intent.ACTION_VIEW, it.toUri()) }
    val inApp = page?.takeIf { app != null }?.let { Intent(it).setPackage(target.appId) }
        ?.takeIf { it.resolveActivity(packageManager) != null }
    val intent = (if (resume) app else inApp) ?: app ?: page
        ?: Intent(Intent.ACTION_VIEW, "market://details?id=${target.appId}".toUri()) // 没装，去应用商店
    return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** 打开购票 App，并记下时刻：接下来一段时间用户多半在下单付款，见 [App.announce]。 */
fun Context.open(target: Target, resume: Boolean = false) {
    app.openedAt = TrueClock.now()
    target.search?.let { name ->
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, name))
        Toast.makeText(this, "已复制“$name”，在${target.name}里粘贴搜索就能找到", Toast.LENGTH_LONG).show()
    }
    openSafely(intentFor(target, resume), "打不开${target.name}，手机上没有对应的 App")
}

fun Context.openLink(link: String) = openSafely(
    Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "手机上没有能打开这个链接的 App",
)

fun Context.openSafely(intent: Intent, problem: String) = try {
    startActivity(intent)
} catch (_: ActivityNotFoundException) {
    Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
}

/** 和点桌面图标一样：已经开着的 App 会回到刚才的页面，不会重新打开。 */
private fun Context.launchIntent(appId: String): Intent? =
    packageManager.getLaunchIntentForPackage(appId)?.setPackage(null)
        ?.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

/** 亮着屏、没锁屏，说明正在用手机。 */
val Context.inUse: Boolean
    get() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

/** 安卓 10 起，App 在后台时不能自己打开别的 App，除非用户允许它“显示在其他应用上层”。 */
val Context.canJumpFromBackground: Boolean get() = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(this)

/** 没有界面。点通知时经过这里，好先做完 [open] 里的那些事。 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringArrayExtra(TARGET)?.let { (name, appId, link, search) ->
            open(Target(name, appId, link, search), intent.getBooleanExtra(RESUME, false))
        }
        finish()
    }

    companion object {
        private const val TARGET = "target"
        private const val RESUME = "resume"

        /** 只放文字，不放 [Target]：通知由系统保管，它不认识本 App 的类，碰到了可能会整个丢掉。 */
        fun intent(context: Context, target: Target, resume: Boolean): Intent = Intent(context, OpenActivity::class.java)
            .putExtra(TARGET, arrayOf(target.name, target.appId, target.link, target.search)).putExtra(RESUME, resume)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
