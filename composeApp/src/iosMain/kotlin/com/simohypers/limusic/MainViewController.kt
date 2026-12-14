package com.simohypers.limusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import com.simohypers.limusic.ui.theme.AppTheme
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.app_name
import org.jetbrains.compose.resources.stringResource
import platform.UIKit.UIViewController

/**
 * Entry point for iosApp (ContentView.swift). Shows a placeholder until Koin starts on iOS (task 2.2);
 * then this becomes `ComposeUIViewController { App() }`.
 */
@Suppress("ktlint:standard:function-naming", "FunctionName")
fun MainViewController(): UIViewController =
    ComposeUIViewController {
        AppTheme {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(Res.string.app_name),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }
    }
