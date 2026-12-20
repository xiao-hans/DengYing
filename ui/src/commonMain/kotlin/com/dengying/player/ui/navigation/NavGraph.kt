package com.dengying.player.ui.navigation

import com.dengying.player.ui.components.PosterFlightOverlay
import com.dengying.player.ui.components.LocalPosterFlight
import com.dengying.player.ui.components.PosterFlight
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.savedstate.SavedState
import androidx.savedstate.read
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.ui.AppStartupSignals
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.NavTransitionSheet
import com.dengying.player.ui.components.NoopBackdrop
import com.dengying.player.ui.platform.videoSurfaceIsBelowCompose
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.pages.DetailScreen
import com.dengying.player.ui.pages.DownloadsScreen
import com.dengying.player.ui.pages.DiscoverHero
import com.dengying.player.ui.pages.DiscoverPlaybackRules
import com.dengying.player.ui.pages.FavoritesScreen
import com.dengying.player.ui.pages.HistoryScreen
import com.dengying.player.ui.pages.IndexScreen
import com.dengying.player.ui.pages.LiveChannelsScreen
import com.dengying.player.ui.pages.LoginScreen
import com.dengying.player.ui.pages.PlayerScreen
import com.dengying.player.ui.pages.RegisterScreen
import com.dengying.player.ui.pages.SearchScreen
import com.dengying.player.ui.pages.SettingsScreen
import com.dengying.player.ui.pages.SourceStatusScreen
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.platform.rememberFullscreenState
import com.dengying.player.ui.platform.systemBackNeedsHost
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.update.UpdateChecker
import com.dengying.player.ui.update.UpdateNoticeController
import com.dengying.player.ui.update.UpdateNoticeDialog
import com.dengying.player.ui.viewmodel.PlayerViewModel

/**
 * 应用统一导航宿主，在 `:ui` 内维护全部页面路由与单返回栈以保证横竖屏切换时返回栈稳定。
 *
 * @param debugRoute 仅用于调试构建的初始直达播放路由，消费后立即回调 [onDebugRouteConsumed] 清空以防重组重复跳转
 * @param onDebugRouteConsumed 调试路由消费完成后的回调，默认为空实现
 */
@Composable
fun DengYingNavHost(
    debugRoute: String? = null,
    onDebugRouteConsumed: () -> Unit = {},
    openRoute: String? = null,
    onOpenRouteConsumed: () -> Unit = {},
    /** 进程级冷启动（非重建/非转屏）才自动查更新；壳按 savedInstanceState 判定 */
    coldStartAutoCheck: Boolean = false,
) {
    val nav = rememberNavController()

    LaunchedEffect(debugRoute) {
        if (!debugRoute.isNullOrEmpty()) {
            onDebugRouteConsumed()
            nav.navigate(debugRoute)
        }
    }

    LaunchedEffect(openRoute) {
        if (!openRoute.isNullOrEmpty()) {
            onOpenRouteConsumed()
            nav.navigate(openRoute) {
                launchSingleTop = true
            }
        }
    }

    val backStackEntry by nav.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val fullscreen = rememberFullscreenState()

    LaunchedEffect(currentRoute) {
        if (currentRoute != null && !currentRoute.startsWith(Routes.PLAYER)) {
            fullscreen.exit()
        }
    }

    val updateDialogInfo = UpdateNoticeController.dialogInfo
    val rootDialogBackdrop = rememberLayerBackdrop()
    val deps = remember { UiDepsHolder.get() }
    LaunchedEffect(coldStartAutoCheck) {
        if (!coldStartAutoCheck) return@LaunchedEffect
        AppStartupSignals.awaitFirstContent(8_000)
        kotlinx.coroutines.withContext(com.dengying.player.data.net.NetPriority.Background) {
            UpdateNoticeController.autoCheckOnColdStart(deps)
        }
    }
    if (systemBackNeedsHost) {
        PlatformBackHandler(enabled = nav.previousBackStackEntry != null) {
            nav.popBackStack()
        }
    }
    val currentEntryId = backStackEntry?.id
    val navTrail = remember { mutableListOf<String>() }
    var isPopNav by remember { mutableStateOf(false) }
    if (currentEntryId != null && currentEntryId != navTrail.lastOrNull()) {
        val existingIdx = navTrail.indexOf(currentEntryId)
        if (existingIdx >= 0) {
            isPopNav = true
            while (navTrail.size > existingIdx + 1) navTrail.removeAt(navTrail.lastIndex)
        } else {
            isPopNav = false
            navTrail.add(currentEntryId)
        }
    }

    val isDark = Palette.IsDark
    val appBg = Palette.AppBg
    val keepTransparentForOhosPlayer =
        videoSurfaceIsBelowCompose && currentRoute?.startsWith(Routes.PLAYER) == true

    val posterFlight = remember { PosterFlight() }
    AdaptiveRoot {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (keepTransparentForOhosPlayer) Color.Transparent else appBg)
                .then(if (updateDialogInfo != null) Modifier.layerBackdrop(rootDialogBackdrop) else Modifier),
        ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalPosterFlight provides posterFlight) {
        NavHost(
            navController = nav,
            startDestination = Routes.INDEX,
            enterTransition = {
                slideInHorizontally(animationSpec = DyMotion.NavSlideSpring) { it }
            },
            exitTransition = {
                val target = targetState.destination.route.orEmpty()
                val verticalOrBloom = target.startsWith(Routes.SEARCH) ||
                    target.startsWith(Routes.LOGIN) ||
                    target.startsWith(Routes.REGISTER) ||
                    target.startsWith(Routes.PLAYER) ||
                    target.startsWith(Routes.LIVE_PLAYER) ||
                    (target.startsWith(Routes.DETAIL) && DiscoverHero.isPending())
                if (target.startsWith(Routes.DETAIL) && posterFlight.frame != null) {
                    fadeOut(tween(110, easing = DyMotion.ExitEase))
                } else if (verticalOrBloom) {
                    scaleOut(animationSpec = DyMotion.NavDepthSpring, targetScale = 0.95f)
                } else {
                    slideOutHorizontally(animationSpec = DyMotion.NavSlideSpring) { -(it * 0.28f).toInt() } +
                        scaleOut(animationSpec = DyMotion.NavDepthSpring, targetScale = 0.94f)
                }
            },
            popEnterTransition = {
                val from = initialState.destination.route.orEmpty()
                val verticalOrBloom = from.startsWith(Routes.SEARCH) ||
                    from.startsWith(Routes.LOGIN) ||
                    from.startsWith(Routes.REGISTER) ||
                    from.startsWith(Routes.PLAYER) ||
                    from.startsWith(Routes.LIVE_PLAYER)
                if (verticalOrBloom) {
                    scaleIn(animationSpec = DyMotion.NavDepthSpring, initialScale = 0.95f)
                } else {
                    slideInHorizontally(animationSpec = DyMotion.NavPopSlideSpring) { -(it * 0.28f).toInt() } +
                        scaleIn(animationSpec = DyMotion.NavDepthSpring, initialScale = 0.94f)
                }
            },
            popExitTransition = {
                slideOutHorizontally(animationSpec = DyMotion.NavPopSlideSpring) { it }
            },
        ) {

        composable(Routes.INDEX) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                IndexScreen(
                    onOpenSearch = { kw -> nav.navigate(Routes.search(kw)) },
                    onOpenFavorites = { nav.navigate(Routes.FAVORITES) },
                    onOpenHistory = { nav.navigate(Routes.HISTORY) },
                    onOpenDownloads = { nav.navigate(Routes.DOWNLOADS) },
                    onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                    onOpenSourceStatus = { nav.navigate(Routes.SOURCE_STATUS) },
                    onOpenLiveChannels = { nav.navigate(Routes.LIVE_CHANNELS) },
                    onOpenLogin = { nav.navigate(Routes.LOGIN) },
                    onOpenDetail = { route ->
                        if (!DiscoverPlaybackRules.isDiscoveryHandoffRoute(route)) {
                            DiscoverHero.clear()
                        }
                        nav.navigate(route)
                    },
                )
            }
        }

        composable(
            route = "${Routes.SEARCH}?kw={kw}",
            arguments = listOf(
                navArgument("kw") { type = NavType.StringType; defaultValue = "" },
            ),
            enterTransition = {
                fadeIn(tween(150, easing = DyMotion.FluidEase)) +
                    slideInVertically(spring(dampingRatio = 0.88f, stiffness = 400f)) { -it / 16 } +
                    scaleIn(
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 400f),
                        initialScale = 0.94f,
                        transformOrigin = TransformOrigin(0.5f, 0.08f),
                    )
            },
            popExitTransition = {
                fadeOut(tween(140, easing = DyMotion.ExitEase)) +
                    slideOutVertically(spring(dampingRatio = 0.92f, stiffness = 460f)) { -it / 16 } +
                    scaleOut(
                        animationSpec = spring(dampingRatio = 0.92f, stiffness = 460f),
                        targetScale = 0.95f,
                        transformOrigin = TransformOrigin(0.5f, 0.08f),
                    )
            },
        ) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
                verticalModal = true,
            ) {
                SearchScreen(
                    onBack = { nav.popBackStack() },
                    onOpenDetail = { route ->
                        if (!DiscoverPlaybackRules.isDiscoveryHandoffRoute(route)) {
                            DiscoverHero.clear()
                        }
                        nav.navigate(route)
                    },
                    initialKeyword = entry.arguments?.stringArg("kw") ?: "",
                )
            }
        }

        composable(
            route = "${Routes.LIVE_PLAYER}?url={url}&name={name}&source={source}&headers={headers}",
            arguments = listOf(
                navArgument("url") { type = NavType.StringType; defaultValue = "" },
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
                navArgument("source") { type = NavType.StringType; defaultValue = "" },
                navArgument("headers") { type = NavType.StringType; defaultValue = "" },
            ),
            enterTransition = {
                scaleIn(DyMotion.NavDepthSpring, initialScale = 0.93f) +
                    fadeIn(tween(180, easing = DyMotion.FluidEase))
            },
            popExitTransition = {
                slideOutVertically(DyMotion.NavPopSlideSpring) { it } +
                    fadeOut(tween(160, easing = DyMotion.ExitEase))
            },
        ) { entry ->
            val a = entry.arguments
            DetailScreen(
                vodId = 0L,
                source = dec(a?.stringArg("source")),
                name = dec(a?.stringArg("name")),
                pic = "",
                vodUri = "",
                resumeEpisode = -1,
                autoPlay = true,
                onBack = { nav.popBackStack() },
                onOpenPlayer = {},
                pageActive = backStackEntry?.id == entry.id,
                liveMode = true,
                liveUrl = dec(a?.stringArg("url")),
                liveHeaders = dec(a?.stringArg("headers")),
            )
        }

        composable(
            route = "${Routes.DETAIL}?vodId={vodId}&source={source}&name={name}&pic={pic}" +
                "&vodUri={vodUri}&resumeEpisode={resumeEpisode}&autoPlay={autoPlay}" +
                "&startAtMs={startAtMs}&year={year}",
            arguments = listOf(
                navArgument("vodId") { type = NavType.LongType; defaultValue = 0L },
                navArgument("source") { type = NavType.StringType; defaultValue = "" },
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
                navArgument("pic") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodUri") { type = NavType.StringType; defaultValue = "" },
                navArgument("resumeEpisode") { type = NavType.IntType; defaultValue = -1 },
                navArgument("autoPlay") { type = NavType.BoolType; defaultValue = false },
                navArgument("startAtMs") { type = NavType.LongType; defaultValue = -1L },
                navArgument("year") { type = NavType.IntType; defaultValue = 0 },
            ),
            enterTransition = {
                if (DiscoverHero.isPending() || posterFlight.frame != null) {
                    fadeIn(tween(170, easing = DyMotion.FluidEase))
                } else {
                    slideInHorizontally(animationSpec = DyMotion.NavSlideSpring) { it }
                }
            },
        ) { entry ->
            val a = entry.arguments
            val isTopEntry = currentEntryId == entry.id
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = isTopEntry,
                isPop = isPopNav,
            ) {
                DetailScreen(
                    vodId = a?.longArg("vodId") ?: 0L,
                    source = dec(a?.stringArg("source")),
                    name = dec(a?.stringArg("name")),
                    pic = dec(a?.stringArg("pic")),
                    vodUri = dec(a?.stringArg("vodUri")),
                    resumeEpisode = a?.intArg("resumeEpisode") ?: -1,
                    autoPlay = a?.boolArg("autoPlay") ?: false,
                    startAtMs = a?.longArg("startAtMs") ?: -1L,
                    year = a?.intArg("year") ?: 0,
                    onBack = { nav.popBackStack() },
                    onOpenPlayer = { route -> nav.navigate(route) },
                    pageActive = isTopEntry,
                )
            }
        }

        composable(
            route = "${Routes.PLAYER}?url={url}&title={title}&vodId={vodId}&source={source}" +
                "&vodName={vodName}&vodPic={vodPic}&vodUri={vodUri}&lineFrom={lineFrom}" +
                "&episodeIndex={episodeIndex}&episodeName={episodeName}" +
                "&altUrls={altUrls}&epUrls={epUrls}&epNames={epNames}&startAtMs={startAtMs}" +
                "&headersJson={headersJson}&localFile={localFile}&live={live}",
            enterTransition = {
                slideInVertically(animationSpec = DyMotion.NavSlideSpring) { it / 5 } +
                    scaleIn(DyMotion.NavDepthSpring, initialScale = 0.94f) +
                    fadeIn(tween(180, easing = DyMotion.FluidEase))
            },
            popExitTransition = {
                slideOutVertically(animationSpec = DyMotion.NavPopSlideSpring) { it }
            },
            exitTransition = {
                slideOutVertically(animationSpec = DyMotion.NavPopSlideSpring) { -it }
            },
            arguments = listOf(
                navArgument("url") { type = NavType.StringType; defaultValue = "" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodId") { type = NavType.LongType; defaultValue = 0L },
                navArgument("source") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodName") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodPic") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodUri") { type = NavType.StringType; defaultValue = "" },
                navArgument("lineFrom") { type = NavType.StringType; defaultValue = "" },
                navArgument("episodeIndex") { type = NavType.IntType; defaultValue = 0 },
                navArgument("episodeName") { type = NavType.StringType; defaultValue = "" },
                navArgument("altUrls") { type = NavType.StringType; defaultValue = "" },
                navArgument("epUrls") { type = NavType.StringType; defaultValue = "" },
                navArgument("epNames") { type = NavType.StringType; defaultValue = "" },
                navArgument("startAtMs") { type = NavType.LongType; defaultValue = 0L },
                navArgument("headersJson") { type = NavType.StringType; defaultValue = "" },
                navArgument("localFile") { type = NavType.BoolType; defaultValue = false },
                navArgument("live") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val a = entry.arguments
            val params = PlayerViewModel.PlayerParams(
                url = dec(a?.stringArg("url")),
                title = dec(a?.stringArg("title")),
                vodId = a?.longArg("vodId") ?: 0L,
                source = dec(a?.stringArg("source")),
                vodName = dec(a?.stringArg("vodName")),
                vodPic = dec(a?.stringArg("vodPic")),
                vodUri = dec(a?.stringArg("vodUri")),
                lineFrom = dec(a?.stringArg("lineFrom")),
                episodeIndex = a?.intArg("episodeIndex") ?: 0,
                episodeName = dec(a?.stringArg("episodeName")),
                altUrls = splitList(dec(a?.stringArg("altUrls"))),
                epUrls = splitList(dec(a?.stringArg("epUrls"))),
                epNames = splitList(dec(a?.stringArg("epNames"))),
                startAtMs = a?.longArg("startAtMs") ?: 0L,
                headersJson = dec(a?.stringArg("headersJson")),
                localFile = a?.boolArg("localFile") ?: false,
                live = a?.boolArg("live") ?: false,
            )
            PlayerScreen(
                params = params,
                onBack = {
                    val prev = nav.previousBackStackEntry?.destination?.route
                    if (prev != null && (prev.startsWith(Routes.DETAIL) || prev.startsWith(Routes.DOWNLOADS))) {
                        nav.popBackStack()
                    } else if (params.source.isNotEmpty() && params.vodId != 0L) {
                        nav.navigate(
                            Routes.detail(
                                vodId = params.vodId,
                                source = params.source,
                                name = params.vodName.ifEmpty { params.title },
                                pic = params.vodPic,
                                vodUri = params.vodUri,
                            ),
                        ) {
                            popUpTo(Routes.PLAYER) { inclusive = true }
                        }
                    } else {
                        nav.popBackStack()
                    }
                },
                fullscreen = fullscreen,
            )
        }

        composable(Routes.FAVORITES) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                FavoritesScreen(
                    onBack = { nav.popBackStack() },
                    onOpenDetail = { route -> nav.navigate(route) },
                    onOpenHistory = { nav.navigate(Routes.HISTORY) },
                    onOpenSourceStatus = { nav.navigate(Routes.SOURCE_STATUS) },
                )
            }
        }

        composable(Routes.HISTORY) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                HistoryScreen(
                    onBack = { nav.popBackStack() },
                    onOpenDetail = { route -> nav.navigate(route) },
                )
            }
        }

        composable(Routes.SOURCE_STATUS) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                SourceStatusScreen(onBack = { nav.popBackStack() })
            }
        }

        composable(Routes.LIVE_CHANNELS) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                LiveChannelsScreen(
                    onBack = { nav.popBackStack() },
                    onOpenLive = { route -> nav.navigate(route) },
                )
            }
        }

        composable(Routes.SETTINGS) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                SettingsScreen(onBack = { nav.popBackStack() })
            }
        }

        composable(Routes.DOWNLOADS) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
            ) {
                DownloadsScreen(
                    onBack = { nav.popBackStack() },
                    onOpenPlayer = { item ->
                        val localUrl = DownloadCenter.localPlayUrl(item)
                        if (localUrl.isNotEmpty()) {
                            nav.navigate(
                                Routes.player(
                                    url = localUrl,
                                    title = item.vodName,
                                    vodId = item.vodId,
                                    source = item.source,
                                    vodName = item.vodName,
                                    vodPic = item.vodPic,
                                    vodUri = "",
                                    lineFrom = "离线下载",
                                    episodeIndex = item.episodeIndex,
                                    episodeName = item.episodeName,
                                    altUrls = emptyList(),
                                    epUrls = emptyList(),
                                    epNames = emptyList(),
                                    localFile = true,
                                ),
                            )
                        }
                    },
                )
            }
        }

        composable(
            route = Routes.LOGIN,
            enterTransition = { slideInVertically(DyMotion.NavSlideSpring) { it } },
            popExitTransition = { slideOutVertically(DyMotion.NavPopSlideSpring) { it } },
        ) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
                verticalModal = true,
            ) {
                LoginScreen(
                    onBack = { nav.popBackStack() },
                    onOpenRegister = { nav.navigate(Routes.REGISTER) },
                )
            }
        }

        composable(
            route = Routes.REGISTER,
            enterTransition = { slideInVertically(DyMotion.NavSlideSpring) { it } },
            popExitTransition = { slideOutVertically(DyMotion.NavPopSlideSpring) { it } },
        ) { entry ->
            NavTransitionSheet(
                isDark = isDark,
                isCurrentEntry = currentEntryId == entry.id,
                isPop = isPopNav,
                verticalModal = true,
            ) {
                RegisterScreen(onBack = { nav.popBackStack() })
            }
        }
        }
        }
        PosterFlightOverlay(posterFlight, currentRoute?.startsWith(Routes.DETAIL) == true)
        }

        updateDialogInfo?.let { info ->
            UpdateNoticeDialog(
                info = info,
                ignored = UpdateNoticeController.isIgnored(info),
                onIgnoreChange = { ignored ->
                    UpdateNoticeController.setIgnored(deps, info, ignored)
                },
                onDismiss = { UpdateNoticeController.dismissDialog() },
                onCopy = {
                    deps.copyText(info.url)
                },
                onOpen = {
                    val opened = deps.openExternalUrl(info.url)
                    if (opened) UpdateNoticeController.dismissDialog()
                    opened
                },
                onOpenApk = {
                    val apkUrl = UpdateChecker.githubApkUrl(info.version)
                    val opened = apkUrl != null && deps.openExternalUrl(apkUrl)
                    if (opened) UpdateNoticeController.dismissDialog()
                    opened
                },
                backdrop = rootDialogBackdrop,
            )
        }
    }
}

/**
 * 应用根部窗口尺寸测量节点，仅测算一次当前约束并将 [AdaptiveSpec] 注入 `LocalAdaptiveSpec`。
 *
 * 窗口尺寸变化时仅触发组合更新，不重建导航栈、分页器或播放会话。
 */
@Composable
private fun AdaptiveRoot(content: @Composable () -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val adaptive = remember(maxWidth, maxHeight) {
            AdaptiveSpec.from(maxWidth.value, maxHeight.value)
        }
        CompositionLocalProvider(LocalAdaptiveSpec provides adaptive) {
            Box(modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

/** 跨平台 `SavedState` 路由参数安全读取扩展，键不存在或类型不匹配时返回 `null`，由调用方提供默认值兜底。 */
private fun SavedState.stringArg(key: String): String? = read { getStringOrNull(key) }
private fun SavedState.longArg(key: String): Long? = read { getLongOrNull(key) }
private fun SavedState.intArg(key: String): Int? = read { getIntOrNull(key) }
private fun SavedState.boolArg(key: String): Boolean? = read { getBooleanOrNull(key) }
