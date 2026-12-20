// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.nav

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.devziyad.tether.ui.addgame.AddGameScreen
import io.github.devziyad.tether.ui.editgame.EditGameScreen
import io.github.devziyad.tether.ui.folders.FoldersScreen
import io.github.devziyad.tether.ui.game.GameScreen
import io.github.devziyad.tether.ui.library.LibraryScreen
import io.github.devziyad.tether.ui.managed.ManagedGamesScreen
import io.github.devziyad.tether.ui.registry.RegistryScreen
import io.github.devziyad.tether.ui.steam.SteamScreen
import io.github.devziyad.tether.ui.sync.SyncLogScreen
import io.github.devziyad.tether.ui.sync.SyncSettingsScreen

@Composable
fun TetherNav() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = Routes.LIBRARY) {
        composable(Routes.LIBRARY) {
            LibraryScreen(
                onOpenGame = { nav.navigate(Routes.game(it)) },
                onOpenFolders = { nav.navigate(Routes.FOLDERS) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                onOpenSync = { nav.navigate(Routes.SYNC) },
                onAddGame = { nav.navigate(Routes.ADD_GAME) },
                onOpenManaged = { nav.navigate(Routes.MANAGED_GAMES) },
            )
        }
        composable(Routes.GAME, arguments = listOf(navArgument("gameId") { type = NavType.StringType })) { entry ->
            val gameId = entry.arguments?.getString("gameId").orEmpty()
            GameScreen(onBack = { nav.popBackStack() }, onEdit = { nav.navigate(Routes.editGame(gameId)) })
        }
        composable(Routes.EDIT_GAME, arguments = listOf(navArgument("gameId") { type = NavType.StringType })) {
            EditGameScreen(onBack = { nav.popBackStack() })
        }
        composable(Routes.MANAGED_GAMES) { ManagedGamesScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.SETTINGS) { RegistryScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.SYNC) {
            SyncSettingsScreen(
                onBack = { nav.popBackStack() },
                onOpenLog = { nav.navigate(Routes.SYNC_LOG) },
                onOpenSteam = { nav.navigate(Routes.STEAM) },
            )
        }
        composable(Routes.STEAM) { SteamScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.SYNC_LOG) { SyncLogScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.ADD_GAME) {
            AddGameScreen(
                onBack = { nav.popBackStack() },
                onAdded = { id -> nav.navigate(Routes.game(id)) { popUpTo(Routes.LIBRARY) } },
            )
        }
        composable(Routes.FOLDERS) { FoldersScreen(onBack = { nav.popBackStack() }) }
    }
}
