package com.yiyue.reader.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.ui.bookdetail.BookDetailScreen
import com.yiyue.reader.ui.bookshelf.BookshelfScreen
import com.yiyue.reader.ui.browser.BrowserScreen
import com.yiyue.reader.ui.glossary.GlossaryScreen
import com.yiyue.reader.ui.privacy.PrivacyShieldContainer
import com.yiyue.reader.ui.reader.LocalVolumeKeyDispatcher
import com.yiyue.reader.ui.reader.ReaderScreen
import com.yiyue.reader.ui.reader.VolumeKeyDispatcher
import com.yiyue.reader.ui.settings.SettingsScreen
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import com.yiyue.reader.ui.theme.YiYueTheme
import kotlinx.serialization.Serializable

/**
 * Navigation Compose 2.8+ 类型安全路由定义，消除手写字符串模板与 URI 编解码错误。
 */
@Serializable
sealed interface YiYueRoute {
    @Serializable
    data object Bookshelf : YiYueRoute

    @Serializable
    data object Browser : YiYueRoute

    @Serializable
    data object Settings : YiYueRoute

    @Serializable
    data class Reader(
        val bookId: String,
        val chapterIndex: Int,
        val targetParagraph: Int = -1,
    ) : YiYueRoute

    @Serializable
    data class BookDetail(val bookId: String) : YiYueRoute

    @Serializable
    data class Glossary(val bookId: String) : YiYueRoute
}

@Composable
fun YiYueRoot(
    incomingSharedUrl: String?,
    onConsumeSharedUrl: () -> Unit,
    volumeKeyDispatcher: VolumeKeyDispatcher,
) {
    val rootVm: RootViewModel = viewModel()
    val browserSession = rootVm.browserSession
    val settings by AppContainer.settings.settings.collectAsStateWithLifecycle()

    YiYueTheme(readingPrefs = settings.reading) {
        val palette = LocalYiYuePalette.current
        CompositionLocalProvider(LocalVolumeKeyDispatcher provides volumeKeyDispatcher) {
            PrivacyShieldContainer(blurInRecents = settings.privacy.blurInRecents) {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentDestination = backStackEntry?.destination

                val isBookshelf = currentDestination?.hierarchy?.any { it.hasRoute<YiYueRoute.Bookshelf>() } == true
                val isBrowser = currentDestination?.hierarchy?.any { it.hasRoute<YiYueRoute.Browser>() } == true
                val isSettings = currentDestination?.hierarchy?.any { it.hasRoute<YiYueRoute.Settings>() } == true
                val showBottomBar = isBookshelf || isBrowser || isSettings

                // 外部浏览器「系统分享」网址进来时，无论当前在阅读器还是目录页都直接切到逛书页打开
                LaunchedEffect(incomingSharedUrl) {
                    if (!incomingSharedUrl.isNullOrBlank()) {
                        navController.navigate(YiYueRoute.Browser) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = false
                            }
                            launchSingleTop = true
                            restoreState = false
                        }
                    }
                }

                Scaffold(
                    containerColor = palette.background,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        if (showBottomBar) {
                            NavigationBar(
                                containerColor = palette.surface,
                                tonalElevation = 2.dp,
                            ) {
                                NavigationBarItem(
                                    selected = isBookshelf,
                                    onClick = {
                                        navController.navigate(YiYueRoute.Bookshelf) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(YiYueIcons.AutoStories, "书架") },
                                    label = { Text("书架") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = palette.accent,
                                        selectedTextColor = palette.accent,
                                        indicatorColor = palette.accent.copy(alpha = 0.14f),
                                    ),
                                )

                                NavigationBarItem(
                                    selected = isBrowser,
                                    onClick = {
                                        navController.navigate(YiYueRoute.Browser) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(YiYueIcons.Public, "逛书") },
                                    label = { Text("逛书") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = palette.accent,
                                        selectedTextColor = palette.accent,
                                        indicatorColor = palette.accent.copy(alpha = 0.14f),
                                    ),
                                )

                                NavigationBarItem(
                                    selected = isSettings,
                                    onClick = {
                                        navController.navigate(YiYueRoute.Settings) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { SettingsNavIcon() },
                                    label = { Text("任务与设置") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = palette.accent,
                                        selectedTextColor = palette.accent,
                                        indicatorColor = palette.accent.copy(alpha = 0.14f),
                                    ),
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = YiYueRoute.Bookshelf,
                            enterTransition = {
                                slideInHorizontally(animationSpec = tween(240)) { it / 6 } +
                                    fadeIn(animationSpec = tween(220))
                            },
                            exitTransition = {
                                slideOutHorizontally(animationSpec = tween(220)) { -it / 10 } +
                                    fadeOut(animationSpec = tween(160))
                            },
                            popEnterTransition = {
                                slideInHorizontally(animationSpec = tween(220)) { -it / 10 } +
                                    fadeIn(animationSpec = tween(200))
                            },
                            popExitTransition = {
                                slideOutHorizontally(animationSpec = tween(220)) { it / 6 } +
                                    fadeOut(animationSpec = tween(180))
                            },
                        ) {
                            composable<YiYueRoute.Bookshelf>(
                                enterTransition = { fadeIn(tween(180)) },
                                exitTransition = { fadeOut(tween(140)) },
                                popEnterTransition = { fadeIn(tween(180)) },
                                popExitTransition = { fadeOut(tween(140)) },
                            ) {
                                BookshelfScreen(
                                    onOpenReader = { id, ch -> navController.navigate(YiYueRoute.Reader(id, ch)) },
                                    onOpenDetail = { id -> navController.navigate(YiYueRoute.BookDetail(id)) },
                                    onOpenGlossary = { id -> navController.navigate(YiYueRoute.Glossary(id)) },
                                )
                            }

                            composable<YiYueRoute.Browser>(
                                enterTransition = { fadeIn(tween(180)) },
                                exitTransition = { fadeOut(tween(140)) },
                                popEnterTransition = { fadeIn(tween(180)) },
                                popExitTransition = { fadeOut(tween(140)) },
                            ) {
                                BrowserScreen(
                                    session = browserSession,
                                    incomingSharedUrl = incomingSharedUrl,
                                    onConsumeSharedUrl = onConsumeSharedUrl,
                                    onOpenReader = { id, ch -> navController.navigate(YiYueRoute.Reader(id, ch)) },
                                )
                            }

                            composable<YiYueRoute.Settings>(
                                enterTransition = { fadeIn(tween(180)) },
                                exitTransition = { fadeOut(tween(140)) },
                                popEnterTransition = { fadeIn(tween(180)) },
                                popExitTransition = { fadeOut(tween(140)) },
                            ) {
                                SettingsScreen()
                            }

                            composable<YiYueRoute.Reader> { entry ->
                                val route = entry.toRoute<YiYueRoute.Reader>()
                                ReaderScreen(
                                    bookId = route.bookId,
                                    initialChapterIndex = route.chapterIndex,
                                    initialTargetParagraph = route.targetParagraph,
                                    onBack = { navController.popBackStack() },
                                    onOpenDetail = { id ->
                                        if (navController.previousBackStackEntry?.destination?.hasRoute<YiYueRoute.BookDetail>() == true) {
                                            navController.popBackStack()
                                        } else {
                                            navController.navigate(YiYueRoute.BookDetail(id)) {
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    onOpenGlossary = { id ->
                                        navController.navigate(YiYueRoute.Glossary(id)) {
                                            launchSingleTop = true
                                        }
                                    },
                                )
                            }

                            composable<YiYueRoute.BookDetail> { entry ->
                                val route = entry.toRoute<YiYueRoute.BookDetail>()
                                BookDetailScreen(
                                    bookId = route.bookId,
                                    onBack = { navController.popBackStack() },
                                    onOpenReader = { id, ch, para ->
                                        val cameFromReader = navController.previousBackStackEntry?.destination?.hasRoute<YiYueRoute.Reader>() == true
                                        navController.navigate(YiYueRoute.Reader(id, ch, para)) {
                                            if (cameFromReader) {
                                                popUpTo<YiYueRoute.Reader> { inclusive = true }
                                            }
                                            launchSingleTop = true
                                        }
                                    },
                                    onOpenGlossary = { id ->
                                        navController.navigate(YiYueRoute.Glossary(id)) {
                                            launchSingleTop = true
                                        }
                                    },
                                )
                            }

                            composable<YiYueRoute.Glossary> { entry ->
                                val route = entry.toRoute<YiYueRoute.Glossary>()
                                GlossaryScreen(
                                    bookId = route.bookId,
                                    onBack = { navController.popBackStack() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavIcon() {
    val jobsFlow = remember { AppContainer.batch.observeJobs() }
    val jobs by jobsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeJobCount = jobs.count { it.status == BatchStatus.RUNNING || it.status == BatchStatus.QUEUED }
    if (activeJobCount > 0) {
        BadgedBox(badge = { Badge { Text("$activeJobCount") } }) {
            Icon(YiYueIcons.Tune, "任务与设置")
        }
    } else {
        Icon(YiYueIcons.Tune, "任务与设置")
    }
}
