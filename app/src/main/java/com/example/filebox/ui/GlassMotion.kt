package com.example.filebox.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring

/**
 * 动效口径（沿用文件盒子既有 ContextMenuOverlay 的实测参数，Material 强调型曲线）。
 *
 * 这里集中放常量，菜单 / 对话框 / 悬浮条共用同一套缓动语言，避免各处各写一套。
 * 改时长前先想清楚：菜单的「遮罩比卡片晚收 40ms」是为了避免背景先变亮闪一下。
 */
object GlassMotion {
    /** Material 强调型减速 cubic-bezier(0.05, 0.7, 0.1, 1) */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Material 强调型加速 cubic-bezier(0.3, 0, 0.8, 0.15) */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Material 标准曲线 cubic-bezier(0.2, 0, 0, 1) */
    val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    const val MENU_IN_MS = 240
    const val SCRIM_IN_MS = 180
    const val MENU_OUT_MS = 130
    const val SCRIM_OUT_MS = 170
    const val MENU_MOVE_MS = 200
    const val HUD_MS = 150
    /** 输入框换行长高：跟对话框卡片同一套强调型减速节奏 */
    const val FIELD_GROW_MS = 220

    const val SCALE_IN_FROM = 0.82f
    const val SCALE_OUT_TO = 0.86f
    const val SCALE_MOVE_FROM = 0.97f

    // ── 菜单入场形变（2026-11-07，参考 miuix GlassMotion 的 popup morph 口径）──
    /** 横向起始缩放：从按钮的宽度方向"展开"出来（等比缩放会像整卡从远处冲过来） */
    const val MENU_SCALE_X_FROM = 0.62f
    /** 纵向起始缩放：比横向更小，先从扁条长成卡片，方向感更强 */
    const val MENU_SCALE_Y_FROM = 0.46f

    // ── 弹簧物理（M3 Expressive 口径，2026-10-24 起菜单改用弹簧替代 tween）──
    /** spatial：位置/缩放，damping 0.75 允许轻微过冲，落点后弹一下再定 */
    val SpatialSpring = spring<Float>(dampingRatio = 0.75f, stiffness = 500f)
    /**
     * 菜单几何（宽高形变）：miuix 的 popupMorph 是 damping 0.82 / response 0.33s，
     * 换算成 Compose 弹簧约 damping 0.82 / stiffness 380 —— 落点干脆、只留一丝回弹，
     * 原先 0.75/500 的过冲在玻璃卡上会被折射放大成"抖一下"。
     */
    val MenuGrowSpring = spring<Float>(dampingRatio = 0.82f, stiffness = 380f)
    /** effects：透明度必须临界阻尼。damping < 1 会冲到 >1 被 clamp，看着像卡顿 */
    val EffectsSpring = spring<Float>(dampingRatio = 1f, stiffness = 800f)
    /** 退场：快速收拢，不留尾巴 */
    val ExitSpring = spring<Float>(dampingRatio = 1f, stiffness = 900f)
    /** 遮罩：略慢于卡片，避免背景先变亮闪一下 */
    val ScrimSpring = spring<Float>(dampingRatio = 1f, stiffness = 700f)
    /** 换锚点的呼吸：无过冲，避免连续切换时抖动 */
    val MoveSpring = spring<Float>(dampingRatio = 1f, stiffness = 600f)

    /** 入场位移：菜单从锚点方向偏移这么多 dp 滑到终点（"从按钮里推出来"） */
    const val SLIDE_IN_DP = 12f

    /** 长按菜单遮罩浓度：压住背景又不至于看不见内容（2026-11-07 由 0x8A 减到 0x40，浅色风格不该压到发黑） */
    const val SCRIM_ARGB = 0x400B1220.toInt()

    /** 对话框遮罩：比长按菜单浅，弹窗本身是半透明玻璃卡 */
    const val DIALOG_SCRIM_ARGB = 0x520B1220.toInt()
}
