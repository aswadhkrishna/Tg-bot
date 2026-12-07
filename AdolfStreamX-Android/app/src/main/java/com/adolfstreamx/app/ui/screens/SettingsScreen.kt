package com.adolfstreamx.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adolfstreamx.app.data.SecureStorageState
import com.adolfstreamx.app.data.UserProfile
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.theme.StreamXColors

@Composable
fun SettingsScreen(
    userProfile: UserProfile?,
    activeChatTitle: String,
    cacheSizeBytes: Long,
    secureStorageState: SecureStorageState,
    onRecoverSecureStorage: () -> Unit,
    onRefreshCacheSize: () -> Unit,
    onClearCache: () -> Unit,
    onLogout: () -> Unit,
) {
    var showLogoutDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onRefreshCacheSize()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StreamXColors.VoidBlack)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Account & Storage",
            style = MaterialTheme.typography.headlineMedium,
        )

        // Profile Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = StreamXColors.CardSurface,
            border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(StreamXColors.DeepEmerald)
                        .border(1.dp, StreamXColors.NeonEmerald, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = StreamXColors.NeonEmerald,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = userProfile?.fullName ?: "Telegram User",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    val handle = userProfile?.username?.let { "@$it" } ?: "No username"
                    Text(
                        text = "$handle • ID ${userProfile?.id ?: 0L}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!userProfile?.phoneNumber.isNullOrBlank()) {
                        Text(
                            text = "+${userProfile?.phoneNumber}",
                            style = MaterialTheme.typography.labelMedium,
                            color = StreamXColors.MintGlow,
                        )
                    }
                }
            }
        }

        // Architecture Badge
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = StreamXColors.DeepEmerald,
            border = BorderStroke(1.dp, StreamXColors.NeonEmerald.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = StreamXColors.NeonEmerald)
                Column {
                    Text(
                        text = "Direct TDLib MTProto Engine",
                        style = MaterialTheme.typography.titleMedium,
                        color = StreamXColors.MintGlow,
                    )
                    Text(
                        text = "Active library source: $activeChatTitle. All streams, downloads & uploads go directly between Telegram and this phone (0 backend bandwidth).",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        // Cache Card
        if (secureStorageState is SecureStorageState.Error) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StreamXColors.DangerRed.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, StreamXColors.DangerRed.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Encrypted Storage Error",
                        style = MaterialTheme.typography.titleMedium,
                        color = StreamXColors.DangerRed,
                    )
                    Text(
                        text = secureStorageState.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(
                        onClick = onRecoverSecureStorage,
                        border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Recover Secure Storage", color = StreamXColors.NeonEmerald)
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = StreamXColors.CardSurface,
            border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Storage, contentDescription = null, tint = StreamXColors.NeonEmerald)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("Stream & File Cache", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${formatBytes(cacheSizeBytes)} used on device",
                            style = MaterialTheme.typography.bodyMedium,
                            color = StreamXColors.MintGlow,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onClearCache,
                    border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = StreamXColors.NeonEmerald)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Clear Stream Cache", color = StreamXColors.NeonEmerald)
                }
            }
        }

        // Logout Button
        OutlinedButton(
            onClick = { showLogoutDialog = true },
            border = BorderStroke(1.dp, StreamXColors.DangerRed.copy(alpha = 0.7f)),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = StreamXColors.DangerRed),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Log Out of Telegram", fontWeight = FontWeight.Bold)
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            containerColor = StreamXColors.CardElevated,
            titleContentColor = StreamXColors.TextPrimary,
            textContentColor = StreamXColors.TextSecondary,
            title = { Text("Log Out?") },
            text = { Text("This will end your TDLib session on this device and clear local cached Telegram data.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        onLogout()
                    }
                ) {
                    Text("Log Out", color = StreamXColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Cancel", color = StreamXColors.MintGlow)
                }
            },
        )
    }
}
