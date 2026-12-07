package com.pocketagent.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.pocketagent.app.service.AgentForegroundService
import com.pocketagent.app.ui.ChatScreen
import com.pocketagent.app.ui.SettingsScreen
import com.pocketagent.app.ui.SkillsScreen
import com.pocketagent.app.ui.theme.PocketAgentTheme

class MainActivity : ComponentActivity() {

    private var pendingStartServiceAfterPermission = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (pendingStartServiceAfterPermission) {
            pendingStartServiceAfterPermission = false
            val app = application as PocketAgentApp
            app.settings.setBackgroundServiceEnabled(true)
            runCatching {
                AgentForegroundService.start(this)
            }.onFailure { err ->
                Toast.makeText(
                    this,
                    "Không thể bật dịch vụ ngầm: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
            if (!granted) {
                Toast.makeText(
                    this,
                    "Chưa cấp quyền thông báo; dịch vụ chạy ngầm vẫn được khởi chạy nhưng có thể không hiện thanh trạng thái.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as PocketAgentApp
        requestNotificationPermissionIfNeeded()

        if (app.settings.current.backgroundServiceEnabled) {
            runCatching { AgentForegroundService.start(this) }
        }

        setContent {
            PocketAgentTheme {
                PocketAgentRoot(
                    app = app,
                    onToggleBackgroundService = { enabled ->
                        handleBackgroundServiceToggle(app, enabled)
                    }
                )
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleBackgroundServiceToggle(app: PocketAgentApp, enabled: Boolean) {
        if (enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingStartServiceAfterPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
            app.settings.setBackgroundServiceEnabled(true)
            runCatching {
                AgentForegroundService.start(this)
            }.onFailure { err ->
                app.settings.setBackgroundServiceEnabled(false)
                Toast.makeText(this, "Không thể bật dịch vụ ngầm: ${err.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            app.settings.setBackgroundServiceEnabled(false)
            runCatching { AgentForegroundService.stop(this) }
        }
    }
}

@Composable
private fun PocketAgentRoot(
    app: PocketAgentApp,
    onToggleBackgroundService: (Boolean) -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Email, contentDescription = "Chat") },
                    label = { Text("Chat") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Build, contentDescription = "Skills") },
                    label = { Text("Skills") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Cài đặt") },
                    label = { Text("Cài đặt") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> ChatScreen(
                    agentEngine = app.agentEngine,
                    onSendMessage = { text -> app.dispatchUserMessage(text) }
                )

                1 -> SkillsScreen(skillManager = app.skillManager)

                2 -> SettingsScreen(
                    settings = app.settings,
                    onToggleBackgroundService = onToggleBackgroundService
                )
            }
        }
    }
}
