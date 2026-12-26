package com.example.ui.music

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.network.YouTubeMusicClient
import com.example.music.YouTubeMusicAuth
import com.example.ui.theme.*
import org.json.JSONObject

/**
 * Clean-room compact in-app browser dialog for optional YouTube Music sign-in.
 *
 * Users sign in directly on `accounts.google.com` (2FA and passkeys work normally),
 * then pick their channel if they have more than one and tap **Save session**.
 * Only the session cookie and public `ytcfg` identity fields are saved locally
 * in private SharedPreferences; credentials are never seen or logged by app code.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeMusicLoginDialog(
    onSignedIn: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val palette = Appearance.palette
    var webView by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(YouTubeMusicAuth.LOGIN_URL) }
    var onMusicOrigin by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }

    val shape = RoundedCornerShape(20.dp)

    fun captureSession() {
        val view = webView ?: return
        val cookie = CookieManager.getInstance().getCookie(YouTubeMusicAuth.MUSIC_ORIGIN)
        if (!YouTubeMusicAuth.hasApiSid(cookie)) {
            Toast.makeText(context, "Finish signing in to YouTube Music first.", Toast.LENGTH_SHORT).show()
            return
        }
        isSaving = true
        CookieManager.getInstance().flush()
        val probeJs = """
            (function() {
              try {
                if (typeof ytcfg === 'undefined' || !ytcfg.get) return null;
                return JSON.stringify({
                  loggedIn: !!ytcfg.get('LOGGED_IN'),
                  dataSyncId: ytcfg.get('DATASYNC_ID') || null,
                  pageId: ytcfg.get('DELEGATED_SESSION_ID') || null,
                  authUser: String(ytcfg.get('SESSION_INDEX') || '0'),
                  visitorData: ytcfg.get('VISITOR_DATA') || null,
                  clientVersion: ytcfg.get('INNERTUBE_CLIENT_VERSION') || null
                });
              } catch (e) { return null; }
            })();
        """.trimIndent()

        view.evaluateJavascript(probeJs) { raw ->
            val parsed = parseProbeJson(raw)
            val loggedIn = parsed?.optBoolean("loggedIn", false) == true
            if (parsed == null || !loggedIn) {
                isSaving = false
                Toast.makeText(context, "YouTube Music isn't signed in yet. Complete login, then tap Save.", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val session = YouTubeMusicAuth.Session(
                cookie = cookie.orEmpty(),
                dataSyncId = parsed.optString("dataSyncId").takeIf { it.isNotBlank() && it != "null" },
                pageId = parsed.optString("pageId").takeIf { it.isNotBlank() && it != "null" },
                authUser = parsed.optString("authUser", "0").ifBlank { "0" },
                visitorData = parsed.optString("visitorData").takeIf { it.isNotBlank() && it != "null" },
                clientVersion = parsed.optString("clientVersion").takeIf { it.isNotBlank() && it != "null" },
                accountLabel = "Connected"
            )
            YouTubeMusicAuth.saveSession(context, session)
            YouTubeMusicClient.clearDiscoveryCaches()
            isSaving = false
            Toast.makeText(context, "Signed in to YouTube Music!", Toast.LENGTH_SHORT).show()
            onSignedIn()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.86f)
                .clip(shape)
                .background(palette.surface)
                .border(1.dp, palette.outline.copy(alpha = 0.65f), shape)
        ) {
            // Compact browser header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceElevated)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = TextPrimary, modifier = Modifier.size(20.dp))
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = "YouTube Music",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = BrandMusicGreen, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(4.dp))
                        val host = runCatching { android.net.Uri.parse(currentUrl).host }.getOrNull().orEmpty()
                        Text(
                            text = host.ifBlank { "accounts.google.com" },
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                TextButton(
                    enabled = onMusicOrigin && !isSaving,
                    onClick = { captureSession() }
                ) {
                    Text(
                        text = if (isSaving) "Saving..." else "Save",
                        color = if (onMusicOrigin && !isSaving) BrandMusicGreen else TextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    color = AccentContent,
                    trackColor = palette.outline.copy(alpha = 0.25f),
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }

            // Hint banner when on music.youtube.com
            if (onMusicOrigin) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BrandMusicGreen.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = "Signed in? Select your channel if needed, then tap Save.",
                        color = TextPrimary,
                        fontSize = 12.sp
                    )
                }
            }

            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        clearCache(true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = settings.userAgentString.replace("; wv", "")
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                val next = url.orEmpty()
                                currentUrl = next
                                onMusicOrigin = next.startsWith(YouTubeMusicAuth.MUSIC_ORIGIN)
                            }
                        }
                        webView = this
                        loadUrl(YouTubeMusicAuth.LOGIN_URL)
                    }
                }
            )
        }
    }
}

private fun parseProbeJson(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return runCatching {
        val unquoted = if (raw.startsWith("\"") && raw.endsWith("\"")) {
            JSONObject("{\"v\":$raw}").optString("v")
        } else raw
        if (unquoted.isBlank() || unquoted == "null") null else JSONObject(unquoted)
    }.getOrNull()
}
