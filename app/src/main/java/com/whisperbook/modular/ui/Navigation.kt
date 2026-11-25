package com.whisperbook.modular.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * The screens of the app. The speaker sheet is not one: it rises over the reading page. [Book] holds
 * what belongs to one story (its chapters, changes, cleanup, parts); [Settings] only what belongs to
 * the whole app; [Library] every saved book (the owner, 2026-11-23: library and settings apart).
 * [Models] lists the model packs like a list of extensions, and [ModelPack] is one pack's own page,
 * ready for packs that arrive as plugins.
 */
internal enum class Screen { Home, Reading, Contents, People, Book, Settings, Library, Models, ModelPack, Benchmark }

/**
 * Where each screen lives: the shelf, then reading, then contents, the people or the story's own
 * page; the library and the app's settings off the shelf, the model packs under Settings.
 */
internal object Navigation {
    /** The screens under [screen], oldest first: what system back walks through. */
    fun stackFor(screen: Screen): List<Screen> =
        when (screen) {
            Screen.Home -> listOf(Screen.Home)
            Screen.Reading -> listOf(Screen.Home, Screen.Reading)
            Screen.Contents -> listOf(Screen.Home, Screen.Reading, Screen.Contents)
            Screen.People -> listOf(Screen.Home, Screen.Reading, Screen.People)
            Screen.Book -> listOf(Screen.Home, Screen.Reading, Screen.Book)
            Screen.Settings -> listOf(Screen.Home, Screen.Settings)
            Screen.Library -> listOf(Screen.Home, Screen.Library)
            Screen.Models -> listOf(Screen.Home, Screen.Settings, Screen.Models)
            Screen.ModelPack -> listOf(Screen.Home, Screen.Settings, Screen.Models, Screen.ModelPack)
            Screen.Benchmark -> listOf(Screen.Home, Screen.Settings, Screen.Benchmark)
        }

    /** The screens that belong to the whole app: they stay when no story is open. */
    private val appScreens = setOf(Screen.Home, Screen.Settings, Screen.Library, Screen.Models, Screen.ModelPack, Screen.Benchmark)

    /** One step back; the shelf is the last screen and stays. */
    fun back(stack: List<Screen>): List<Screen> = if (stack.size > 1) stack.dropLast(1) else stack

    /**
     * The top screen swapped for [screen], what is under it kept: going from one tab of Settings to the
     * other, back still leads where the listener came from (the shelf or the reading page).
     */
    fun switchTo(stack: List<Screen>, screen: Screen): List<Screen> =
        if (stack.last() == screen) stack else stack.dropLast(1) + screen

    /**
     * [screen] opened over the top one, what is under it kept: the model packs from Settings, however
     * Settings was reached, so back returns to Settings and then where the listener came from.
     */
    fun push(stack: List<Screen>, screen: Screen): List<Screen> =
        if (stack.last() == screen) stack else stack + screen

    /** A screen that needs an open story falls back to the shelf when there is none. */
    fun without(stack: List<Screen>, story: Boolean): List<Screen> =
        if (story) stack
        else stack.filter { it in appScreens }.ifEmpty { listOf(Screen.Home) }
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

    /** Swaps the top screen for [screen], keeping what is under it: the tabs of Settings. */
    fun switchTo(screen: Screen) {
        stack = Navigation.switchTo(stack, screen)
    }

    /** Opens [screen] over the top one, keeping the way back. */
    fun push(screen: Screen) {
        stack = Navigation.push(stack, screen)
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
