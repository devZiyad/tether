// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.nav

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.devziyad.tether.ui.folders.FoldersScreen

@Composable
fun TetherNav() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = Routes.FOLDERS) {
        composable(Routes.FOLDERS) { FoldersScreen(onBack = null) }
    }
}
