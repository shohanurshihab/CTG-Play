package com.ctgplay.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember

sealed interface Screen {
    object Home : Screen
    object Search : Screen
    object MyList : Screen
    object Settings : Screen
    object Downloads : Screen
    data class Library(val url: String, val title: String) : Screen
    data class Detail(val movie: Movie) : Screen
}

private fun focusKey(s: Screen): String = when (s) {
    is Screen.Home -> "home"
    is Screen.Search -> "search"
    is Screen.MyList -> "list"
    is Screen.Library -> "lib:" + s.url
    else -> ""
}

private fun tabFor(s: Screen): String = when (s) {
    is Screen.Home -> "home"
    is Screen.Search -> "search"
    is Screen.MyList -> "list"
    is Screen.Settings -> "settings"
    else -> "library"
}

@Composable
fun App(onExit: () -> Unit) {
    val stack = remember { mutableStateListOf<Screen>(Screen.Home) }

    fun push(s: Screen) {
        Memory.restore = null
        stack.add(s)
    }

    fun navTo(s: Screen) {
        if (stack.last() == s) return
        Memory.reset()
        stack.clear()
        stack.add(Screen.Home)
        if (s != Screen.Home) stack.add(s)
    }

    BackHandler {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            Memory.restore = Memory.getFocus(focusKey(stack.last()))
        } else {
            onExit()
        }
    }

    val nav: (String) -> Unit = { id ->
        when (id) {
            "home" -> navTo(Screen.Home)
            "search" -> navTo(Screen.Search)
            "list" -> navTo(Screen.MyList)
            "library" -> navTo(Screen.Library(SOURCES, "Library"))
            "settings" -> navTo(Screen.Settings)
            else -> {}
        }
    }
    val open: (Movie) -> Unit = { push(Screen.Detail(it)) }

    when (val s = stack.last()) {
        is Screen.Detail -> DetailScreen(s.movie, onOpen = open)
        else -> Shell(tabFor(s), nav) {
            when (s) {
                is Screen.Home -> HomeScreen(onOpen = open)
                is Screen.Search -> SearchScreen(onOpen = open)
                is Screen.MyList -> MyListScreen(onOpen = open)
                is Screen.Settings -> SettingsScreen()
                is Screen.Downloads -> DownloadsScreen()
                is Screen.Library ->
                    if (s.url == SOURCES) {
                        LibraryRootScreen(onEnter = { push(it) })
                    } else {
                        LibraryScreen(s.url, s.title, onEnter = { push(it) }, onOpen = open)
                    }
                else -> {}
            }
        }
    }
}
