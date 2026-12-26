/** 打开购票 App 或网页。 */
package app.tickethelper

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import app.tickethelper.core.Target

/**
 * [resume] 为真时把 App 切回前台，停在用户刚才看的页面，倒数时用；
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

fun Context.isInstalled(target: Target) = target.appId != null && launchIntent(target.appId) != null

fun Context.open(target: Target, resume: Boolean = false) = openSafely(intentFor(target, resume), "没有找到${target.name} App")

fun Context.openLink(link: String) = openSafely(
    Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "手机上没有浏览器",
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
