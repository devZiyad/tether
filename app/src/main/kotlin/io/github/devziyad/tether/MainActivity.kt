// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import io.github.devziyad.tether.ui.TetherRoot
import io.github.devziyad.tether.ui.theme.TetherTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TetherTheme {
                TetherRoot()
            }
        }
    }
}
