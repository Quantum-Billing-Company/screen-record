package com.quantumbilling.screenrecorder.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.record.Actions
import com.quantumbilling.screenrecorder.record.RecorderState

class MainActivity : AppCompatActivity() {
    private val tab: MutableIntState = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tab.intValue = tabFor(intent)
        setContent { QRecTheme { MainScreen(tab) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tabFor(intent).let { if (it >= 0) tab.intValue = it }
    }

    private fun tabFor(i: Intent?): Int = when {
        i?.action == Actions.OPEN_RECORDINGS || i?.getStringExtra("tab") == "library" -> 1
        i?.getStringExtra("tab") == "settings" -> 2
        i?.getStringExtra("tab") == "about" -> 3
        else -> 0
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(tab: MutableIntState) {
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        RecorderState.messages.collect { snackbar.showSnackbar(ctx.getString(it)) }
    }
    val current = tab.intValue
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = current == 0, onClick = { tab.intValue = 0 },
                    icon = { Icon(Icons.Filled.FiberManualRecord, null) }, label = { Text(stringResource(R.string.tab_record)) })
                NavigationBarItem(selected = current == 1, onClick = { tab.intValue = 1 },
                    icon = { Icon(Icons.Filled.VideoLibrary, null) }, label = { Text(stringResource(R.string.tab_library)) })
                NavigationBarItem(selected = current >= 2, onClick = { tab.intValue = 2 },
                    icon = { Icon(Icons.Filled.Settings, null) }, label = { Text(stringResource(R.string.tab_settings)) })
            }
        },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (current) {
            0 -> HomeScreen(m, onOpenLibrary = { tab.intValue = 1 })
            1 -> LibraryScreen(m)
            2 -> SettingsScreen(m, onAbout = { tab.intValue = 3 })
            else -> AboutScreen(m)
        }
    }
}
