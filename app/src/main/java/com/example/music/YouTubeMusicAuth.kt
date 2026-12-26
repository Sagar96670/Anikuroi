package com.example.music

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest

/**
 * Clean-room local session store for optional YouTube Music sign-in.
 *
 * Stores the WebView session cookies and `ytcfg` identity metadata strictly on
 * device in private SharedPreferences (`cinemusic_yt_auth`) so CineVault can
 * send standard `SAPISIDHASH` headers on `WEB_REMIX` discovery, history, and
 * recommendation calls. Credentials/cookies are never logged or committed.
 */
object YouTubeMusicAuth {
    private const val PREFS_NAME = "cinemusic_yt_auth"
    private const val KEY_COOKIE = "yt_cookie"
    private const val KEY_DATA_SYNC_ID = "yt_data_sync_id"
    private const val KEY_PAGE_ID = "yt_page_id"
    private const val KEY_AUTH_USER = "yt_auth_user"
    private const val KEY_VISITOR_DATA = "yt_visitor_data"
    private const val KEY_CLIENT_VERSION = "yt_client_version"
    private const val KEY_ACCOUNT_LABEL = "yt_account_label"

    const val MUSIC_ORIGIN = "https://music.youtube.com"
    const val LOGIN_URL =
        "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&prompt=select_account&continue=https%3A%2F%2Fmusic.youtube.com%2F"

    data class Session(
        val cookie: String,
        val dataSyncId: String? = null,
        val pageId: String? = null,
        val authUser: String = "0",
        val visitorData: String? = null,
        val clientVersion: String? = null,
        val accountLabel: String? = null
    )

    private var prefs: SharedPreferences? = null

    @Volatile
    var session: Session? = null
        private set

    var isSignedIn by mutableStateOf(false)
        private set

    var accountLabel by mutableStateOf("")
        private set

    fun initialize(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        val cookie = p.getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() && hasApiSid(it) }
        if (cookie != null) {
            val loaded = Session(
                cookie = cookie,
                dataSyncId = p.getString(KEY_DATA_SYNC_ID, null)?.takeIf { it.isNotBlank() },
                pageId = p.getString(KEY_PAGE_ID, null)?.takeIf { it.isNotBlank() },
                authUser = p.getString(KEY_AUTH_USER, "0")?.takeIf { it.isNotBlank() } ?: "0",
                visitorData = p.getString(KEY_VISITOR_DATA, null)?.takeIf { it.isNotBlank() },
                clientVersion = p.getString(KEY_CLIENT_VERSION, null)?.takeIf { it.isNotBlank() },
                accountLabel = p.getString(KEY_ACCOUNT_LABEL, null)?.takeIf { it.isNotBlank() }
            )
            session = loaded
            isSignedIn = true
            accountLabel = loaded.accountLabel.orEmpty()
        } else {
            session = null
            isSignedIn = false
            accountLabel = ""
        }
    }

    fun hasApiSid(cookie: String?): Boolean {
        if (cookie.isNullOrBlank()) return false
        val map = parseCookies(cookie)
        return !map["SAPISID"].isNullOrBlank() ||
            !map["__Secure-3PAPISID"].isNullOrBlank() ||
            !map["__Secure-1PAPISID"].isNullOrBlank()
    }

    fun parseCookies(cookieHeader: String): Map<String, String> = buildMap {
        cookieHeader.split(";").forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty()) put(k, v)
            }
        }
    }

    fun normalizeDataSyncId(raw: String?): String? {
        val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // Google often returns "12345||67890" — the active delegated/personal prefix is before "||".
        return clean.substringBefore("||").trim().takeIf { it.isNotBlank() }
    }

    /**
     * Builds the standard `Authorization` header for authenticated YouTube Music
     * `WEB_REMIX` requests (`SAPISIDHASH` / `SAPISID1PHASH` / `SAPISID3PHASH`).
     */
    fun buildAuthorizationHeader(
        cookie: String?,
        origin: String = MUSIC_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String? {
        if (cookie.isNullOrBlank()) return null
        val jar = parseCookies(cookie)
        val parts = mutableListOf<String>()
        fun addHash(scheme: String, key: String) {
            val value = jar[key]?.takeIf { it.isNotBlank() } ?: return
            val digest = sha1Hex("$timestampSec $value $origin") ?: return
            parts.add("$scheme ${timestampSec}_$digest")
        }
        val primarySid = jar["SAPISID"] ?: jar["__Secure-3PAPISID"] ?: jar["__Secure-1PAPISID"]
        if (!primarySid.isNullOrBlank()) {
            sha1Hex("$timestampSec $primarySid $origin")?.let { parts.add("SAPISIDHASH ${timestampSec}_$it") }
        }
        addHash("SAPISID1PHASH", "__Secure-1PAPISID")
        addHash("SAPISID3PHASH", "__Secure-3PAPISID")
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun sha1Hex(input: String): String? = runCatching {
        MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun saveSession(context: Context, captured: Session) {
        val clean = captured.copy(
            dataSyncId = normalizeDataSyncId(captured.dataSyncId),
            pageId = captured.pageId?.takeIf { it.isNotBlank() },
            authUser = captured.authUser.ifBlank { "0" },
            visitorData = captured.visitorData?.takeIf { it.isNotBlank() },
            clientVersion = captured.clientVersion?.takeIf { it.isNotBlank() },
            accountLabel = captured.accountLabel?.takeIf { it.isNotBlank() }
        )
        session = clean
        isSignedIn = true
        accountLabel = clean.accountLabel.orEmpty()
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        p.edit()
            .putString(KEY_COOKIE, clean.cookie)
            .putString(KEY_DATA_SYNC_ID, clean.dataSyncId)
            .putString(KEY_PAGE_ID, clean.pageId)
            .putString(KEY_AUTH_USER, clean.authUser)
            .putString(KEY_VISITOR_DATA, clean.visitorData)
            .putString(KEY_CLIENT_VERSION, clean.clientVersion)
            .putString(KEY_ACCOUNT_LABEL, clean.accountLabel)
            .apply()
    }

    fun signOut(context: Context) {
        session = null
        isSignedIn = false
        accountLabel = ""
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        p.edit().clear().apply()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }
}
