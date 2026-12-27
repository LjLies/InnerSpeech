// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.transcribe

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import io.github.ljlies.innerspeech.R

/**
 * Speech apps on F-Droid known to work with Inner Speech (docs/research.md §1), best fit
 * first: Marmalade (Android 13 and newer) writes down while you speak, correcting earlier words
 * as it goes, and is also the phone's voice input that asking by voice uses; it was faster and
 * better than Scrib on LjL's phone (2026-12-21). Scrib writes down while you speak, adding only,
 * and gives each sentence's time; Anti-Vocale only once you've finished, and its service must be
 * turned on in its settings first.
 */
object Suggestions {
    data class App(val pkg: String, val name: String, val about: Int, val minSdk: Int = 0)

    val APPS = listOf(
        App("app.marmalade.stt", "Marmalade STT", R.string.engine_about_marmalade, minSdk = 33),
        App("org.scrib.transcriber", "Scrib", R.string.engine_about_scrib),
        App("com.antivocale.app", "Anti-Vocale", R.string.engine_about_antivocale),
    )

    /** F-Droid and the clients that use its repositories, in order of preference. */
    val STORES = listOf("org.fdroid.fdroid", "org.fdroid.basic", "com.looker.droidify", "com.machiav3lli.fdroid")

    fun usable(app: App) = Build.VERSION.SDK_INT >= app.minSdk

    fun installed(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Opens a speech app as near as it lets others to where its model is chosen: Scrib and
     * Anti-Vocale have an extra for that tab; Marmalade (1.3.1) has none, so it just opens, as any
     * other app does. Null if it has no screen to open.
     */
    fun modelsIntent(context: Context, pkg: String): Intent? {
        val direct = when (pkg) {
            "org.scrib.transcriber" -> Intent().setClassName(pkg, "$pkg.MainActivity").putExtra("$pkg.OPEN_TAB", "Home")
            "com.antivocale.app" -> Intent().setClassName(pkg, "$pkg.MainActivity").putExtra("navigate_to_model_tab", true)
            else -> null
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return direct?.takeIf { it.resolveActivity(context.packageManager) != null }
            ?: context.packageManager.getLaunchIntentForPackage(pkg)
    }

    /** Where a speech app has its models, for one that [modelsIntent] can't open right there. */
    fun modelsWhere(pkg: String): Int? = if (pkg == "app.marmalade.stt") R.string.compare_where_marmalade else null

    /** Opens the app's page in an F-Droid client if there's one, else any store, else the web. */
    fun open(context: Context, pkg: String) {
        val market = Intent(Intent.ACTION_VIEW, "market://details?id=$pkg".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val store = STORES.firstOrNull { installed(context, it) }
        val tries = listOfNotNull(
            store?.let { Intent(market).setPackage(it) },
            market,
            Intent(Intent.ACTION_VIEW, "https://f-droid.org/packages/$pkg/".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        for (intent in tries) {
            try {
                context.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // the next way
            }
        }
    }
}
