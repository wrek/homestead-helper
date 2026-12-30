package com.homesteadhelper

import android.content.Context
import android.view.View

/**
 * Optional-module hooks (v3.81).
 *
 * The core is platform-general and complete on
 * its own. A deployment may layer optional modules
 * onto a build — modules that live outside this
 * source tree and outside the public repo — and
 * the core reaches them only by this reflective
 * lookup: present, the module contributes its
 * surface; absent, the core runs exactly as it
 * does without it. The one module today is the
 * hosted dashboard (a WebView over the dashboard
 * page the install's configuration designates),
 * layered on the house builds only.
 */
object ModHooks {

    private val dashboardClass: Class<*>? by lazy {
        try {
            Class.forName("com.homesteadhelper.DashboardMod")
        } catch (t: Throwable) {
            null
        }
    }

    fun hasDashboard(): Boolean = dashboardClass != null

    fun buildDashboard(ctx: Context): View? {
        val cls = dashboardClass ?: return null
        return try {
            cls.getMethod("build", Context::class.java)
                .invoke(null, ctx) as? View
        } catch (t: Throwable) {
            null
        }
    }
}
