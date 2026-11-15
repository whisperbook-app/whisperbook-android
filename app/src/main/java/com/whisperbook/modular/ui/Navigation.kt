package com.whisperbook.modular.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** The screens of the app. The speaker sheet is not one: it rises over the reading page. */
internal enum class Screen { Home, Reading, Contents, People, Settings }

/** Where each screen lives: the shelf, then reading, then contents or the people; settings off the shelf. */
internal object Navigation {
    /** The screens under [screen], oldest first: what system back walks through. */
    fun stackFor(screen: Screen): List<Screen> =
        when (screen) {
            Screen.Home -> listOf(Screen.Home)
            Screen.Reading -> listOf(Screen.Home, Screen.Reading)
            Screen.Contents -> listOf(Screen.Home, Screen.Reading, Screen.Contents)
            Screen.People -> listOf(Screen.Home, Screen.Reading, Screen.People)
            Screen.Settings -> listOf(Screen.Home, Screen.Settings)
        }

    /** One step back; the shelf is the last screen and stays. */
    fun back(stack: List<Screen>): List<Screen> = if (stack.size > 1) stack.dropLast(1) else stack

    /** A screen that needs an open story falls back to the shelf when there is none. */
    fun without(stack: List<Screen>, story: Boolean): List<Screen> =
        if (story) stack
        else stack.filter { it == Screen.Home || it == Screen.Settings }.ifEmpty { listOf(Screen.Home) }
}

/** The small navigation state of the app. */
internal class Nav(initial: List<Screen>) {
    var stack by mutableStateOf(initial)
        private set

    val current: Screen
        get() = stack.last()

    val canGoBack: Boolean
        get() = stack.size > 1

    fun open(screen: Screen) {
        stack = Navigation.stackFor(screen)
    }

    fun back() {
        stack = Navigation.back(stack)
    }

    fun requireStory(story: Boolean) {
        val allowed = Navigation.without(stack, story)
        if (allowed != stack) stack = allowed
    }
}

@Composable
internal fun rememberNav(): Nav =
    rememberSaveable(
        saver =
            Saver(
                save = { nav -> ArrayList(nav.stack.map { it.name }) },
                restore = { names -> Nav(names.map { Screen.valueOf(it) }) },
            )
    ) {
        Nav(Navigation.stackFor(Screen.Home))
    }
