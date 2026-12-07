package com.adolfstreamx.app.ui.screens

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.adolfstreamx.app.data.AuthPhase
import com.adolfstreamx.app.data.SecureStorageState
import com.adolfstreamx.app.ui.theme.StreamXColors

@Composable
fun AuthScreen(
    authPhase: AuthPhase,
    isOnline: Boolean,
    secureStorageState: SecureStorageState,
    onRecoverSecureStorage: () -> Unit,
    onSaveApiCredentials: (String, String) -> Unit,
    onSubmitPhone: (String) -> Unit,
    onSubmitCode: (String) -> Unit,
    onSubmitPassword: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF07160D),
                        StreamXColors.VoidBlack,
                        StreamXColors.VoidBlack,
                    )
                )
            )
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                StreamXColors.DeepEmerald,
                                Color(0xFF0B3820),
                            )
                        )
                    )
                    .border(1.5.dp, StreamXColors.NeonEmerald.copy(alpha = 0.65f), RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = StreamXColors.NeonEmerald,
                    modifier = Modifier.size(44.dp),
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "Adolf-StreamX",
                style = MaterialTheme.typography.headlineMedium,
                color = StreamXColors.TextPrimary,
            )
            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                shape = CircleShape,
                color = StreamXColors.DeepEmerald,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    StreamXColors.NeonEmerald.copy(alpha = 0.35f)
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = StreamXColors.NeonEmerald,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "TDLIB DIRECT • 0 SERVER BANDWIDTH",
                        style = MaterialTheme.typography.labelSmall,
                        color = StreamXColors.MintGlow,
                    )
                }
            }

            if (secureStorageState is SecureStorageState.Error) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StreamXColors.DangerRed.copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        StreamXColors.DangerRed.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "Encrypted Storage Error",
                            style = MaterialTheme.typography.titleMedium,
                            color = StreamXColors.DangerRed,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = secureStorageState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = StreamXColors.TextPrimary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onRecoverSecureStorage,
                            border = androidx.compose.foundation.BorderStroke(1.dp, StreamXColors.NeonEmerald),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Reset Secure Storage", color = StreamXColors.NeonEmerald)
                        }
                    }
                }
            }

            if (!isOnline) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StreamXColors.WarningAmber.copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        StreamXColors.WarningAmber.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "No internet connection detected. Connect to Wi-Fi or mobile data to sign in.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = StreamXColors.WarningAmber,
                        modifier = Modifier.padding(14.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = StreamXColors.CardSurface,
                border = androidx.compose.foundation.BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (authPhase) {
                        AuthPhase.NeedsApiKeys -> {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Telegram API Setup",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Enter your Telegram API ID and API Hash from my.telegram.org. Stored encrypted on this device only.",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(16.dp))

                            StreamXTextField(
                                value = apiId,
                                onValueChange = { apiId = it.filter(Char::isDigit) },
                                label = "API ID (numbers)",
                                placeholder = "12345678",
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Next,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            StreamXTextField(
                                value = apiHash,
                                onValueChange = { apiHash = it },
                                label = "API Hash",
                                placeholder = "32-character hex string",
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Done,
                                onDone = { onSaveApiCredentials(apiId, apiHash) },
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            EmeraldButton(
                                text = "Continue",
                                onClick = { onSaveApiCredentials(apiId, apiHash) },
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org"))
                                        )
                                    }
                                }
                            ) {
                                Text(
                                    text = "Get API ID & Hash at my.telegram.org",
                                    color = StreamXColors.MintGlow,
                                )
                            }
                        }

                        AuthPhase.Initializing,
                        AuthPhase.Ready -> {
                            CircularProgressIndicator(
                                color = StreamXColors.NeonEmerald,
                                trackColor = StreamXColors.DeepEmerald,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Connecting to Telegram...",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Initializing encrypted MTProto session",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }

                        AuthPhase.WaitPhone -> {
                            Icon(
                                imageVector = Icons.Rounded.Phone,
                                contentDescription = null,
                                tint = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Sign in with Telegram",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Stream movies & files directly from Telegram to your phone with zero proxy bandwidth.",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            StreamXTextField(
                                value = phone,
                                onValueChange = { phone = it },
                                label = "Phone Number (with country code)",
                                placeholder = "+919876543210",
                                keyboardType = KeyboardType.Phone,
                                imeAction = ImeAction.Done,
                                onDone = { onSubmitPhone(phone) },
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            EmeraldButton(
                                text = "Send Verification Code",
                                onClick = { onSubmitPhone(phone) },
                            )
                        }

                        is AuthPhase.WaitCode -> {
                            Icon(
                                imageVector = Icons.Rounded.Sms,
                                contentDescription = null,
                                tint = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Enter Telegram Code",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = authPhase.codeHint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = StreamXColors.MintGlow,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            StreamXTextField(
                                value = code,
                                onValueChange = { code = it.filter(Char::isDigit) },
                                label = "5-digit OTP Code",
                                placeholder = "12345",
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done,
                                onDone = { onSubmitCode(code) },
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            EmeraldButton(
                                text = "Verify Code",
                                onClick = { onSubmitCode(code) },
                            )
                        }

                        is AuthPhase.WaitPassword -> {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Two-Step Verification",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            if (authPhase.passwordHint.isNotBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Hint: ${authPhase.passwordHint}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = StreamXColors.MintGlow,
                                )
                            }
                            Spacer(modifier = Modifier.height(18.dp))
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("Cloud Password") },
                                singleLine = true,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPassword = !showPassword }) {
                                        Icon(
                                            imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = null,
                                            tint = StreamXColors.TextSecondary,
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { onSubmitPassword(password) }),
                                colors = streamXFieldColors(),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            EmeraldButton(
                                text = "Unlock Account",
                                onClick = { onSubmitPassword(password) },
                            )
                        }

                        is AuthPhase.Error -> {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = StreamXColors.DangerRed,
                                modifier = Modifier.size(32.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Authentication Issue",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = authPhase.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = StreamXColors.DangerRed,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            OutlinedButton(
                                onClick = onRetry,
                                shape = RoundedCornerShape(14.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, StreamXColors.NeonEmerald),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = StreamXColors.NeonEmerald,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Try Again",
                                    color = StreamXColors.NeonEmerald,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamXTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    keyboardType: KeyboardType,
    imeAction: ImeAction,
    onDone: () -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = StreamXColors.TextMuted) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        colors = streamXFieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun streamXFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = StreamXColors.NeonEmerald,
    unfocusedBorderColor = StreamXColors.EmeraldBorder,
    focusedLabelColor = StreamXColors.NeonEmerald,
    unfocusedLabelColor = StreamXColors.TextSecondary,
    cursorColor = StreamXColors.NeonEmerald,
    focusedTextColor = StreamXColors.TextPrimary,
    unfocusedTextColor = StreamXColors.TextPrimary,
    focusedContainerColor = StreamXColors.ObsidianSurface,
    unfocusedContainerColor = StreamXColors.ObsidianSurface,
)

@Composable
private fun EmeraldButton(
    text: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = StreamXColors.NeonEmerald,
            contentColor = StreamXColors.VoidBlack,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        Text(
            text = text,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
            color = StreamXColors.VoidBlack,
        )
    }
}
