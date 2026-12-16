package com.example.filebox

import android.app.Activity
import android.content.res.Configuration
import androidx.core.view.WindowCompat

/**
 * 系统栏图标明暗（v1.26.0 自动夜间模式）。
 *
 * 状态栏/导航栏底色由 edge-to-edge + 应用背景决定（[MainActivity.setupEdgeToEdge] 里刷透明），
 * 这里只负责「图标用深色还是浅色」：
 *  - 浅色背景（浅色模式）→ 深色图标
 *  - 深色背景（深色模式）→ 浅色图标
 *
 * 注：本 App minSdk 29 ≥ API 27（O_MR1），浅色导航栏图标始终可用，
 * 因此不需要「API 26 退回深色底」的兼容分支。
 */
object SystemBars {

    /** 当前是否深色模式（与 values-night / isSystemInDarkTheme 同一判据）。 */
    @JvmStatic
    fun isNight(activity: Activity): Boolean =
        (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** Java 侧（MainActivity）直接 `SystemBars.apply(this)` 调用，所以这里加 @JvmStatic。 */
    @JvmStatic
    fun apply(activity: Activity) {
        val night = isNight(activity)
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }
}
