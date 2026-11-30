package com.yiyue.reader.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.ui.bookdetail.BookDetailScreen
import com.yiyue.reader.ui.bookshelf.BookshelfScreen
import com.yiyue.reader.ui.browser.BrowserScreen
import com.yiyue.reader.ui.browser.BrowserSessionState
import com.yiyue.reader.ui.glossary.GlossaryScreen
import com.yiyue.reader.ui.privacy.PrivacyShieldContainer
import com.yiyue.reader.ui.reader.LocalVolumeKeyDispatcher
import com.yiyue.reader.ui.reader.ReaderScreen
import com.yiyue.reader.ui.reader.VolumeKeyDispatcher
import com.yiyue.reader.ui.settings.SettingsScreen
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueTheme

private object Routes {
    const val BOOKSHELF = "bookshelf"
    const val BROWSER = "browser"
    const val SETTINGS = "settings"
    const val READER = "reader/{bookId}/{chapterIndex}"
    const val DETAIL = "book/{bookId}"
    const val GLOSSARY = "glossary/{bookId}"

    fun reader(bookId: String, chapterIndex: Int) = "reader/${Uri.encode(bookId)}/$chapterIndex"
    fun detail(bookId: String) = "book/${Uri.encode(bookId)}"
    fun glossary(bookId: String) = "glossary/${Uri.encode(bookId)}"
}

@Composable
fun YiYueRoot(
    incomingSharedUrl: String?,
    onConsumeSharedUrl: () -> Unit,
    volumeKeyDispatcher: VolumeKeyDispatcher,
) {
    val settings by AppContainer.settings.settings.collectAsState(initial = AppSettings())
    val jobs by AppContainer.batch.observeJobs().collectAsState(initial = emptyList())
    val activeJobCount = jobs.count { it.status == BatchStatus.RUNNING || it.status == BatchStatus.QUEUED }
    val browserSession = remember { BrowserSessionState() }

    DisposableEffect(Unit) {
        onDispose { browserSession.destroyAll() }
    }

    YiYueTheme(readingPrefs = settings.reading) {
        val palette = LocalYiYuePalette.current
        CompositionLocalProvider(LocalVolumeKeyDispatcher provides volumeKeyDispatcher) {
            PrivacyShieldContainer(blurInRecents = settings.privacy.blurInRecents) {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route

                val showBottomBar = currentRoute in setOf(
                    Routes.BOOKSHELF,
                    Routes.BROWSER,
                    Routes.SETTINGS,
                )

                // 外部浏览器「系统分享」网址进来时，无论当前在阅读器还是目录页都直接切到逛书页打开
                LaunchedEffect(incomingSharedUrl) {
                    if (!incomingSharedUrl.isNullOrBlank()) {
                        navController.navigate(Routes.BROWSER) {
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
                                    selected = currentRoute == Routes.BOOKSHELF,
                                    onClick = {
                                        navController.navigate(Routes.BOOKSHELF) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(Icons.Rounded.AutoStories, "书架") },
                                    label = { Text("书架") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = palette.accent,
                                        selectedTextColor = palette.accent,
                                        indicatorColor = palette.accent.copy(alpha = 0.14f),
                                    ),
                                )

                                NavigationBarItem(
                                    selected = currentRoute == Routes.BROWSER,
                                    onClick = {
                                        navController.navigate(Routes.BROWSER) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(Icons.Rounded.Public, "逛书") },
                                    label = { Text("逛书") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = palette.accent,
                                        selectedTextColor = palette.accent,
                                        indicatorColor = palette.accent.copy(alpha = 0.14f),
                                    ),
                                )

                                NavigationBarItem(
                                    selected = currentRoute == Routes.SETTINGS,
                                    onClick = {
                                        navController.navigate(Routes.SETTINGS) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        if (activeJobCount > 0) {
                                            BadgedBox(badge = { Badge { Text("$activeJobCount") } }) {
                                                Icon(Icons.Rounded.Tune, "任务与设置")
                                            }
                                        } else {
                                            Icon(Icons.Rounded.Tune, "任务与设置")
                                        }
                                    },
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
                            startDestination = Routes.BOOKSHELF,
                        ) {
                            composable(Routes.BOOKSHELF) {
                                BookshelfScreen(
                                    onOpenReader = { id, ch -> navController.navigate(Routes.reader(id, ch)) },
                                    onOpenDetail = { id -> navController.navigate(Routes.detail(id)) },
                                    onOpenGlossary = { id -> navController.navigate(Routes.glossary(id)) },
                                )
                            }

                            composable(Routes.BROWSER) {
                                BrowserScreen(
                                    session = browserSession,
                                    incomingSharedUrl = incomingSharedUrl,
                                    onConsumeSharedUrl = onConsumeSharedUrl,
                                    onOpenReader = { id, ch -> navController.navigate(Routes.reader(id, ch)) },
                                )
                            }

                            composable(Routes.SETTINGS) {
                                SettingsScreen()
                            }

                            composable(
                                route = Routes.READER,
                                arguments = listOf(
                                    navArgument("bookId") { type = NavType.StringType },
                                    navArgument("chapterIndex") { type = NavType.IntType },
                                ),
                            ) { entry ->
                                val bookId = Uri.decode(entry.arguments?.getString("bookId").orEmpty())
                                val chapterIndex = entry.arguments?.getInt("chapterIndex") ?: 0
                                ReaderScreen(
                                    bookId = bookId,
                                    initialChapterIndex = chapterIndex,
                                    onBack = { navController.popBackStack() },
                                    onOpenDetail = { id ->
                                        if (navController.previousBackStackEntry?.destination?.route == Routes.DETAIL) {
                                            navController.popBackStack()
                                        } else {
                                            navController.navigate(Routes.detail(id)) {
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    onOpenGlossary = { id ->
                                        navController.navigate(Routes.glossary(id)) {
                                            launchSingleTop = true
                                        }
                                    },
                                )
                            }

                            composable(
                                route = Routes.DETAIL,
                                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
                            ) { entry ->
                                val bookId = Uri.decode(entry.arguments?.getString("bookId").orEmpty())
                                BookDetailScreen(
                                    bookId = bookId,
                                    onBack = { navController.popBackStack() },
                                    onOpenReader = { id, ch ->
                                        val cameFromReader = navController.previousBackStackEntry?.destination?.route == Routes.READER
                                        navController.navigate(Routes.reader(id, ch)) {
                                            if (cameFromReader) {
                                                popUpTo(Routes.READER) { inclusive = true }
                                            }
                                            launchSingleTop = true
                                        }
                                    },
                                    onOpenGlossary = { id ->
                                        navController.navigate(Routes.glossary(id)) {
                                            launchSingleTop = true
                                        }
                                    },
                                )
                            }

                            composable(
                                route = Routes.GLOSSARY,
                                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
                            ) { entry ->
                                val bookId = Uri.decode(entry.arguments?.getString("bookId").orEmpty())
                                GlossaryScreen(
                                    bookId = bookId,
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
