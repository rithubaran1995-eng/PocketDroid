package com.example.pocketdroid.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.pocketdroid.data.LocalNetworkAddress
import com.example.pocketdroid.data.LocalNetworkAddressMonitor
import com.example.pocketdroid.data.NetworkAddressType
import com.example.pocketdroid.ui.theme.MonospaceBodyStyle
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URI

sealed interface QrRenderState {
    data object Loading : QrRenderState
    data class Ready(val bitmap: Bitmap) : QrRenderState
    data class Error(val reason: String) : QrRenderState
}

internal fun validateQrPayload(content: String, sizePx: Int): String? {
    if (sizePx <= 0) return "Invalid QR dimensions."
    val trimmed = content.trim()
    if (trimmed.isEmpty()) return "Local link is empty."
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "Local link is malformed."
    val scheme = uri.scheme?.lowercase().orEmpty()
    if (scheme != "http" && scheme != "https") return "Unsupported link scheme."
    if (uri.host.isNullOrBlank()) return "Local link is missing a host."
    return null
}

@Composable
fun LocalNetworkCard(
    isN8nRunning: Boolean,
    port: Int,
    allowLanAccess: Boolean,
    addresses: List<LocalNetworkAddress>,
    onCopyLink: (String) -> Unit,
    onShareLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
    developerMode: Boolean = false,
    onOpenSettings: (() -> Unit)? = null,
    onOpenRemoteLinkApps: (() -> Unit)? = null,
    qrStateOverride: QrRenderState? = null,
) {
    var otherExpanded by rememberSaveable { mutableStateOf(initialExpanded) }
    val primary = addresses.firstOrNull()
    val others = if (addresses.size > 1) addresses.drop(1) else emptyList()

    SectionCard(
        title = "Connect on local network",
        modifier = modifier,
        trailing = {
            if (isN8nRunning && primary != null && allowLanAccess) {
                StatusBadge(label = primary.type.label, tone = BadgeTone.PRIMARY)
            } else if (!allowLanAccess) {
                StatusBadge(label = "Local only", tone = BadgeTone.NEUTRAL)
            } else {
                StatusBadge(label = if (isN8nRunning) "No address" else "Offline", tone = BadgeTone.NEUTRAL)
            }
        },
    ) {
        when {
            !isN8nRunning -> {
                Text(
                    text = "Start the server to get a link",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            !allowLanAccess -> {
                Text(
                    text = if (developerMode) {
                        "Local network access is turned off in Settings. n8n is listening only on 127.0.0.1:$port."
                    } else {
                        "Only this phone can open your server right now. Turn on Wi-Fi sharing in Settings to connect other devices."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onOpenSettings != null) {
                    TonalActionButton(
                        text = "Enable Wi-Fi Sharing",
                        onClick = onOpenSettings,
                        icon = Icons.Outlined.Settings,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            primary == null -> {
                Text(
                    text = "No local network address found. Turn on the hotspot or join Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                val primaryUrl = LocalNetworkAddressMonitor.buildLocalUrl(primary.ip, port)
                if (primaryUrl.isEmpty()) {
                    Text(
                        text = "Unable to build a valid local link for ${primary.ip}:$port.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    val computedQrState by produceState<QrRenderState>(initialValue = QrRenderState.Loading, primaryUrl) {
                        value = withContext(Dispatchers.Default) {
                            generateQrBitmap(primaryUrl, QR_PIXEL_SIZE)
                        }
                    }
                    val qrState = qrStateOverride ?: computedQrState

                    SelectionContainer {
                        Text(
                            text = primaryUrl,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = if (developerMode) {
                            "${primary.type.label} (${primary.interfaceName})"
                        } else {
                            primary.type.label
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    when (qrState) {
                        is QrRenderState.Loading -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(192.dp)
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant,
                                            RoundedCornerShape(12.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                }
                            }
                        }
                        is QrRenderState.Ready -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .background(Color.White, RoundedCornerShape(12.dp))
                                        .padding(12.dp),
                                ) {
                                    Image(
                                        bitmap = qrState.bitmap.asImageBitmap(),
                                        contentDescription = "QR code for $primaryUrl",
                                        filterQuality = FilterQuality.None,
                                        modifier = Modifier
                                            .size(168.dp)
                                            .semantics { contentDescription = "QR code for $primaryUrl" },
                                    )
                                }
                            }
                        }
                        is QrRenderState.Error -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "Couldn't create QR code",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Text(
                                        text = qrState.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TonalActionButton(
                            text = "Copy link",
                            onClick = { onCopyLink(primaryUrl) },
                            icon = Icons.Outlined.ContentCopy,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedActionButton(
                            text = "Share link",
                            onClick = { onShareLink(primaryUrl) },
                            icon = Icons.Outlined.Share,
                            modifier = Modifier.weight(1f),
                        )
                    }

                if (others.isNotEmpty()) {
                    HorizontalDivider()
                    TextButton(
                        onClick = { otherExpanded = !otherExpanded },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(text = "Other addresses (${others.size})")
                            Icon(
                                imageVector = if (otherExpanded) {
                                    Icons.Outlined.ExpandLess
                                } else {
                                    Icons.Outlined.ExpandMore
                                },
                                contentDescription = if (otherExpanded) "Collapse other addresses" else "Expand other addresses",
                            )
                        }
                    }
                    AnimatedVisibility(visible = otherExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        others.forEach { addr ->
                            val url = LocalNetworkAddressMonitor.buildLocalUrl(addr.ip, port)
                            if (url.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        SelectionContainer {
                                            Text(
                                                text = url,
                                                style = MonospaceBodyStyle,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                        Text(
                                            text = if (developerMode) {
                                                "${addr.type.label} (${addr.interfaceName})"
                                            } else {
                                                addr.type.label
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onCopyLink(url) },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "Copy $url",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
        }

        if (allowLanAccess) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Anyone on this network can reach the n8n login page. Use a strong hotspot password and strong n8n passwords.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Text(
            text = "Works for devices on the same Wi-Fi or on this phone's hotspot. Not verified from other devices.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onOpenRemoteLinkApps != null) {
            TextButton(
                onClick = onOpenRemoteLinkApps,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(text = "Need access from outside your Wi-Fi? Try Instant Web Link")
            }
        }
    }
}

private fun generateQrBitmap(content: String, sizePx: Int): QrRenderState {
    val validationError = validateQrPayload(content, sizePx)
    if (validationError != null) {
        return QrRenderState.Error(validationError)
    }
    return try {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content.trim(), BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
        QrRenderState.Ready(bitmap)
    } catch (e: WriterException) {
        QrRenderState.Error(e.message ?: "QR encoder failed.")
    } catch (e: IllegalArgumentException) {
        QrRenderState.Error(e.message ?: "Invalid QR input.")
    } catch (e: Exception) {
        QrRenderState.Error(e.message ?: "Unexpected QR error.")
    }
}

private const val QR_PIXEL_SIZE = 320

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LocalNetworkCardRunningPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LocalNetworkCard(
            isN8nRunning = true,
            port = 5678,
            allowLanAccess = true,
            addresses = listOf(
                LocalNetworkAddress("ap0", "192.168.43.1", NetworkAddressType.HOTSPOT),
                LocalNetworkAddress("wlan0", "192.168.1.42", NetworkAddressType.WIFI_OR_HOTSPOT),
                LocalNetworkAddress("rndis0", "10.0.0.2", NetworkAddressType.USB_ETHERNET),
            ),
            onCopyLink = {},
            onShareLink = {},
            initialExpanded = true,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LocalNetworkCardLocalOnlyPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LocalNetworkCard(
            isN8nRunning = true,
            port = 5678,
            allowLanAccess = false,
            addresses = emptyList(),
            onCopyLink = {},
            onShareLink = {},
            onOpenSettings = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LocalNetworkCardQrErrorPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LocalNetworkCard(
            isN8nRunning = true,
            port = 5678,
            allowLanAccess = true,
            addresses = listOf(
                LocalNetworkAddress("wlan0", "192.168.1.42", NetworkAddressType.WIFI_OR_HOTSPOT),
            ),
            onCopyLink = {},
            onShareLink = {},
            qrStateOverride = QrRenderState.Error("QR encoder failed."),
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LocalNetworkCardStoppedPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LocalNetworkCard(
            isN8nRunning = false,
            port = 5678,
            allowLanAccess = false,
            addresses = emptyList(),
            onCopyLink = {},
            onShareLink = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LocalNetworkCardNoAddressPreview() {
    PocketDroidTheme(dynamicColor = false) {
        LocalNetworkCard(
            isN8nRunning = true,
            port = 5678,
            allowLanAccess = true,
            addresses = emptyList(),
            onCopyLink = {},
            onShareLink = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}
