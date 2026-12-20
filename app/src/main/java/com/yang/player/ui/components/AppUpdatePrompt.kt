package com.yang.player.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yang.player.BuildConfig
import com.yang.player.data.AppUpdates
import com.yang.player.data.YangRelease
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
internal fun AppUpdatePrompt(manualRequest: Int) {
    val context = LocalContext.current
    val updates = remember(context) { AppUpdates(context.applicationContext) }
    val accent = LocalArtworkAccent.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<YangRelease?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val install = { file: File ->
        try {
            val uri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID + ".updates", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
            release = null
        } catch (_: Exception) {
            message = "No se pudo abrir el instalador de Android."
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) {
            apk?.let(install)
        } else {
            message = "Android necesita que permitas instalar actualizaciones desde Yang."
        }
    }
    fun prepareInstallation(file: File) {
        if (context.packageManager.canRequestPackageInstalls()) {
            install(file)
        } else {
            try {
                permission.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            } catch (_: Exception) {
                message = "No se pudo abrir el permiso de instalación de Android."
            }
        }
    }

    LaunchedEffect(updates, manualRequest) {
        if (downloading) return@LaunchedEffect
        message = if (manualRequest > 0) "Buscando actualizaciones…" else null
        try {
            val found = updates.check(force = manualRequest > 0)
            release = found
            apk = null
            message = if (found == null && manualRequest > 0) "Ya tienes la última versión de Yang." else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = if (manualRequest > 0) "No se pudo comprobar la actualización en GitHub." else null
        }
    }

    val offer = release
    if (offer != null || message != null) {
        val dismiss = {
            if (!downloading) {
                if (offer != null) updates.dismiss(offer.version)
                release = null
                message = null
            }
        }
        val onPrimaryColor = if (accent.luminance() > 0.55f) Color(0xFF0E0E12) else Color.White

        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = !downloading,
                dismissOnClickOutside = !downloading
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 400.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(lerp(BackgroundDark, accent, 0.14f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(28.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.18f))
                        .border(1.dp, accent.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (offer != null) Icons.Rounded.SystemUpdate else Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (offer == null) "Actualizaciones" else "Nueva actualización",
                    color = TextWhite,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                if (offer != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.18f))
                                .border(1.dp, accent.copy(alpha = 0.38f), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "v${BuildConfig.VERSION_NAME} → v${offer.version}",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            val sizeMb = String.format(Locale.US, "%.1f MB", offer.size / (1024f * 1024f))
                            Text(
                                text = sizeMb,
                                color = TextMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (offer != null && offer.notes.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Novedades",
                            color = TextWhite.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = offer.notes,
                            color = TextMuted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                }

                val detail = if (downloading) "Descargando actualización… $progress%" else message
                if (detail != null) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = detail,
                        color = if (downloading) TextWhite else TextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                }

                if (downloading) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = accent,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                }

                Spacer(Modifier.height(20.dp))

                Button(
                    enabled = !downloading,
                    onClick = {
                        if (offer == null) dismiss()
                        else if (apk?.isFile == true) apk?.let(::prepareInstallation)
                        else scope.launch {
                            message = null
                            downloading = true
                            progress = 0
                            try {
                                val file = updates.download(offer) { progress = it }
                                apk = file
                                prepareInstallation(file)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                message = error.message ?: "No se pudo descargar la actualización."
                            } finally {
                                downloading = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = onPrimaryColor,
                        disabledContainerColor = accent.copy(alpha = 0.45f),
                        disabledContentColor = onPrimaryColor.copy(alpha = 0.7f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(
                        text = when {
                            offer == null -> "Entendido"
                            apk?.isFile == true -> "Instalar ahora"
                            downloading -> "Descargando… $progress%"
                            else -> "Actualizar ahora"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (offer != null) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = dismiss,
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Más tarde",
                            color = TextMuted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}
