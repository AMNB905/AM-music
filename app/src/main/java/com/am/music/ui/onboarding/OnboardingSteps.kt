package com.am.music.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.am.music.ui.navigation.Screen

/**
 * 引导的步骤表：手把手，一步步逼着用户动手。
 *
 * 前四步是「真的要点的」——点底部入口、点小播放器进播放页、点封面看歌词，
 * 每一步的洞都对着真实控件，点击直接落到控件上，App 真会切 tab / 进播放页 / 开歌词；
 * 只有真变化了这一步才算过。后两步讲完剩下的（队列、怎么再看一次）就收工。
 */
@Composable
fun rememberOnboardingSteps(): List<OnboardingStep> = remember {
    listOf(
        OnboardingStep(
            title = "跟着点，一分钟上手",
            body = "跟着高亮的地方点，走一遍最常用的几个手势。",
            icon = OnboardingIcon.Sparkle,
        ),
        OnboardingStep(
            title = "第一步：切个 tab",
            body = "底部五个入口：在线、榜单、本地、歌单、设置。先点「榜单」。",
            targetLabel = OnboardingTargets.BOTTOM_TABS,
            icon = OnboardingIcon.Tabs,
            action = OnboardingAction.Tap(
                target = OnboardingTargets.BOTTOM_TABS,
                expectRoute = OnboardingAction.Tap.ANY_TAB,
            ),
            hint = "点底部的「榜单」",
        ),
        OnboardingStep(
            title = "第二步：点小播放器进播放页",
            body = "歌在放时底部会浮起小播放器，点封面进播放页。",
            targetLabel = OnboardingTargets.MINI_PLAYER,
            icon = OnboardingIcon.Player,
            action = OnboardingAction.Tap(
                target = OnboardingTargets.MINI_PLAYER,
                expectRoute = Screen.Player.route,
            ),
            hint = "点这颗小播放器的封面",
        ),
        OnboardingStep(
            title = "第三步：点封面看歌词",
            body = "点封面切到歌词；下滑或轻点空白回封面。",
            targetLabel = OnboardingTargets.PLAYER_COVER,
            icon = OnboardingIcon.Lyrics,
            action = OnboardingAction.Tap(
                target = OnboardingTargets.PLAYER_COVER,
                expectSignal = OnboardingSignal.LyricsOpened,
            ),
            hint = "点一下封面",
        ),
        OnboardingStep(
            title = "第四步：队列里能拖动、能插队",
            body = "队列图标里可长按拖动排序、拖到边缘自动滚屏；歌曲菜单的「下一首播放」可插队。",
            icon = OnboardingIcon.Queue,
        ),
        OnboardingStep(
            title = "走完了，开始听歌",
            body = "设置 → 关于 → 「再看一遍新手引导」，可以重走一次。",
            icon = OnboardingIcon.Sparkle,
        ),
    )
}

/** 锚点标签：根页面按这些名字登记控件位置，文案表按同名引用。 */
object OnboardingTargets {
    const val BOTTOM_TABS = "bottom_tabs"
    const val MINI_PLAYER = "mini_player"
    const val PLAYER_COVER = "player_cover"
    const val PLAYER_QUEUE_MENU = "player_queue_menu"
}
