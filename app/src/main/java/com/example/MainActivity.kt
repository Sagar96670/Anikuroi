package com.example

import com.example.ads.UnityAdsController
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.FacebookAuthProvider
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.facebook.FacebookCallback
import com.facebook.FacebookException
import com.facebook.FacebookSdk
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult
import com.facebook.CallbackManager

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.example.data.network.LocalMovieBoxServer
import com.example.ui.screens.MovieBoxApp
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.MovieViewModel
import com.example.util.AppNotificationHelper

class MainActivity : AppCompatActivity() {
    private var viewModel: MovieViewModel? = null
    private var localServer: LocalMovieBoxServer? = null
    private var isSocialUserSignedIn by mutableStateOf(false)
    private var isGuestSession by mutableStateOf(false)
    private var socialAuthMessage by mutableStateOf("")
    private var isSocialAuthLoading by mutableStateOf(false)
    private var authStatusText by mutableStateOf("Checking sign-in configuration…")
    private var firebaseAuth: FirebaseAuth? = null
    private var googleSignInClient: GoogleSignInClient? = null
    private var isFacebookLoginConfigured = false
    private val facebookCallbackManager: CallbackManager = CallbackManager.Factory.create()
    private var authStateListener: FirebaseAuth.AuthStateListener? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            runCatching {
                val prefs = com.example.data.preferences.PreferencesManager(this)
                if (!prefs.welcomeNotificationSent) {
                    AppNotificationHelper.showWelcomeNotification(this)
                    prefs.welcomeNotificationSent = true
                }
            }.onFailure { Log.w(TAG, "Welcome notification could not be shown", it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Guard ViewModel construction so a startup exception leaves a diagnostic
        // screen open instead of making Android close the Activity.
        runCatching { enableEdgeToEdge() }
            .onFailure { Log.w(TAG, "Edge-to-edge setup unavailable", it) }

        // A previous process crash is shown before starting network services or the ViewModel.
        CrashReporter.pendingReport(this)?.let { report ->
            setContent {
                MyApplicationTheme {
                    CrashReportScreen(
                        report = report,
                        onContinue = {
                            CrashReporter.clearPendingReport(this)
                            recreate()
                        }
                    )
                }
            }
            return
        }

        // Only initialize optional authentication SDKs after the saved-crash screen
        // has had a chance to appear. SDK/configuration failures remain non-fatal.
        runCatching { configureAuthentication() }
            .onFailure {
                Log.e(TAG, "Authentication initialization failed; continuing without sign-in", it)
                firebaseAuth = null
                googleSignInClient = null
                isFacebookLoginConfigured = false
                authStatusText = "Sign-in is temporarily unavailable. You can continue as a guest."
            }
        isSocialUserSignedIn = runCatching { firebaseAuth?.currentUser != null }.getOrDefault(false)

        // Preserve the upstream startup dependency order: DNS, the local proxy,
        // Cast, and Coil must be ready before MovieViewModel starts its initial
        // repository requests and before the first Compose screen is composed.
        runCatching { initializeOptionalServices() }
            .onFailure { Log.e(TAG, "Optional startup service initialization failed", it) }

        val model = try {
            ViewModelProvider(this)[MovieViewModel::class.java]
        } catch (error: Throwable) {
            Log.e(TAG, "MovieViewModel creation failed during launch", error)
            setContent {
                MyApplicationTheme {
                    StartupFailureScreen(
                        message = "${error.javaClass.simpleName}: ${error.message ?: "No additional details"}",
                        onRetry = { recreate() }
                    )
                }
            }
            return
        }

        viewModel = model
        // Compose owns composition and effect execution. Do not wrap composable
        // calls in try/catch: the Compose compiler rejects that pattern.
        setContent {
            MyApplicationTheme {
                MovieBoxApp(
                    viewModel = model,
                    isSocialUserSignedIn = isSocialUserSignedIn,
                    isGuestSession = isGuestSession,
                    socialAuthMessage = socialAuthMessage,
                    isSocialAuthLoading = isSocialAuthLoading,
                    authStatusText = authStatusText,
                    onGoogleSignIn = { beginGoogleSignIn() },
                    onFacebookSignIn = { beginFacebookSignIn() },
                    onContinueAsGuest = {
                        isGuestSession = true
                        socialAuthMessage = ""
                        authStatusText = "Guest access is active. No Firebase session is being used."
                    }
                )
            }
        }

        runCatching { model.handleNotificationIntent(intent) }
            .onFailure { Log.e(TAG, "Could not process launch notification intent", it) }
    }


    private fun configureAuthentication() {
        val firebaseAppAvailable = runCatching { FirebaseApp.getApps(this).isNotEmpty() }.getOrDefault(false)
        if (!firebaseAppAvailable) {
            firebaseAuth = null
            authStatusText = "Firebase is not configured for this build. Add the Firebase app configuration to enable sign-in."
            return
        }

        firebaseAuth = runCatching { FirebaseAuth.getInstance() }
            .onFailure { Log.e(TAG, "Firebase Authentication initialization failed", it) }
            .getOrNull()

        val webClientIdResource = resources.getIdentifier("default_web_client_id", "string", packageName)
        val webClientId = if (webClientIdResource != 0) getString(webClientIdResource) else ""
        if (webClientId.isNotBlank()) {
            val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .build()
            googleSignInClient = GoogleSignIn.getClient(this, options)
        }

        val facebookAppId = runCatching { getString(com.example.R.string.facebook_app_id) }.getOrDefault("0")
        val facebookClientToken = runCatching { getString(com.example.R.string.facebook_client_token) }.getOrDefault("0")
        if (facebookAppId.isNotBlank() && facebookAppId != "0" &&
            facebookClientToken.isNotBlank() && facebookClientToken != "0"
        ) {
            runCatching {
                FacebookSdk.setApplicationId(facebookAppId)
                FacebookSdk.setClientToken(facebookClientToken)
                FacebookSdk.sdkInitialize(applicationContext)
                LoginManager.getInstance().registerCallback(
                    facebookCallbackManager,
                    object : FacebookCallback<LoginResult> {
                        override fun onSuccess(result: LoginResult) {
                            signInToFirebase(FacebookAuthProvider.getCredential(result.accessToken.token), "Facebook")
                        }
                        override fun onCancel() {
                            isSocialAuthLoading = false
                            socialAuthMessage = "Facebook sign-in was cancelled."
                        }
                        override fun onError(error: FacebookException) {
                            isSocialAuthLoading = false
                            socialAuthMessage = error.localizedMessage ?: "Facebook sign-in failed."
                            Log.e(TAG, "Facebook Login failed", error)
                        }
                    }
                )
                isFacebookLoginConfigured = true
            }.onFailure {
                isFacebookLoginConfigured = false
                Log.e(TAG, "Facebook Login could not be initialized", it)
            }
        }

        val availableProviders = buildList {
            if (googleSignInClient != null) add("Google")
            if (isFacebookLoginConfigured) add("Facebook")
        }
        authStatusText = when {
            firebaseAuth == null -> "Firebase Authentication could not be initialized. Check the Firebase app configuration."
            availableProviders.isEmpty() -> "Firebase is connected, but Google and Facebook provider settings are missing."
            else -> "Firebase Authentication is connected. Available sign-in: ${availableProviders.joinToString(" and ")}."
        }
        authStateListener = FirebaseAuth.AuthStateListener { auth ->
            isSocialUserSignedIn = auth.currentUser != null
            if (isSocialUserSignedIn) {
                socialAuthMessage = ""
                isSocialAuthLoading = false
            }
        }
    }

    override fun onStart() {
        super.onStart()
        authStateListener?.let { listener -> firebaseAuth?.addAuthStateListener(listener) }
    }

    override fun onStop() {
        authStateListener?.let { listener -> firebaseAuth?.removeAuthStateListener(listener) }
        super.onStop()
    }

    private fun beginGoogleSignIn() {
        val auth = firebaseAuth
        val client = googleSignInClient
        if (auth == null || client == null) {
            isSocialAuthLoading = false
            socialAuthMessage = "Google sign-in is not configured. Add google-services.json and enable Google in Firebase Authentication."
            return
        }
        isSocialAuthLoading = true
        socialAuthMessage = ""
        runCatching { startActivityForResult(client.signInIntent, GOOGLE_SIGN_IN_REQUEST) }
            .onFailure {
                isSocialAuthLoading = false
                socialAuthMessage = it.localizedMessage ?: "Could not start Google sign-in."
                Log.e(TAG, "Could not launch Google Sign-In", it)
            }
    }

    private fun beginFacebookSignIn() {
        if (firebaseAuth == null || !isFacebookLoginConfigured) {
            isSocialAuthLoading = false
            socialAuthMessage = "Facebook sign-in is not configured. Add the Facebook App ID and Client Token, then enable Facebook in Firebase Authentication."
            return
        }
        isSocialAuthLoading = true
        socialAuthMessage = ""
        runCatching { LoginManager.getInstance().logInWithReadPermissions(this, listOf("email", "public_profile")) }
            .onFailure {
                isSocialAuthLoading = false
                socialAuthMessage = it.localizedMessage ?: "Could not start Facebook sign-in."
                Log.e(TAG, "Could not launch Facebook Login", it)
            }
    }

    private fun signInToFirebase(credential: AuthCredential, provider: String) {
        val auth = firebaseAuth
        if (auth == null) {
            isSocialAuthLoading = false
            socialAuthMessage = "Firebase Authentication is not configured for this build."
            return
        }
        isSocialAuthLoading = true
        auth.signInWithCredential(credential)
            .addOnCompleteListener(this) { task ->
                isSocialAuthLoading = false
                if (task.isSuccessful && auth.currentUser != null) {
                    isSocialUserSignedIn = true
                    socialAuthMessage = ""
                    Log.i(TAG, "${provider} sign-in completed through Firebase Authentication")
                } else {
                    socialAuthMessage = task.exception?.localizedMessage
                        ?: "${provider} sign-in could not be completed by Firebase."
                    Log.e(TAG, "${provider} Firebase sign-in failed", task.exception)
                }
            }
    }

    @Deprecated("Required by the Facebook Login SDK callback flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        facebookCallbackManager.onActivityResult(requestCode, resultCode, data)
        if (requestCode == GOOGLE_SIGN_IN_REQUEST) {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            try {
                val account = task.getResult(ApiException::class.java)
                val idToken = account.idToken
                if (idToken.isNullOrBlank()) {
                    isSocialAuthLoading = false
                    socialAuthMessage = "Google did not return an ID token. Check the Firebase Web client ID and SHA fingerprints."
                } else {
                    signInToFirebase(GoogleAuthProvider.getCredential(idToken, null), "Google")
                }
            } catch (error: ApiException) {
                isSocialAuthLoading = false
                socialAuthMessage = error.localizedMessage ?: "Google sign-in failed (status ${error.statusCode})."
                Log.e(TAG, "Google Sign-In failed", error)
            }
        }
    }


    private fun initializeOptionalServices() {
        runCatching { UnityAdsController.initialize(applicationContext) }
            .onFailure { Log.w(TAG, "Unity Ads initialization unavailable; ads will fail open", it) }

        // Do not terminate the app based on heuristic instrumentation checks.
        // Such checks can produce false positives on ordinary devices and emulators.

        runCatching { AppNotificationHelper.ensureChannels(this) }
            .onFailure { Log.w(TAG, "Notification channels unavailable", it) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !runCatching { AppNotificationHelper.hasNotificationPermission(this) }.getOrDefault(false)
        ) {
            runCatching {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }.onFailure { Log.w(TAG, "Notification permission request unavailable", it) }
        } else {
            runCatching {
                val prefs = com.example.data.preferences.PreferencesManager(this)
                if (!prefs.welcomeNotificationSent) {
                    AppNotificationHelper.showWelcomeNotification(this)
                    prefs.welcomeNotificationSent = true
                }
            }.onFailure { Log.w(TAG, "Welcome notification unavailable", it) }
        }

        runCatching {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
        }.onFailure { Log.w(TAG, "Cast initialization skipped", it) }

        runCatching {
            com.example.data.network.AppDohDns.init(applicationContext)
        }.onFailure { Log.w(TAG, "DNS-over-HTTPS initialization skipped; system DNS remains available", it) }

        runCatching {
            com.example.data.network.MovieBoxLocalRouter.getInstance(applicationContext)
        }.onFailure { Log.w(TAG, "MovieBox router initialization failed", it) }

        runCatching {
            localServer = LocalMovieBoxServer.getInstance(applicationContext, 3000)
            localServer?.start()
        }.onFailure { Log.w(TAG, "Optional local proxy server could not start", it) }

        // A poster optimization is optional. Coil's default loader remains usable
        // if a custom cache, DNS client, or connection pool cannot be constructed.
        runCatching {
            val imageDispatcher = okhttp3.Dispatcher().apply {
                maxRequests = 128
                maxRequestsPerHost = 48
            }
            val imageOkHttpClient = okhttp3.OkHttpClient.Builder()
                .dns(com.example.data.network.AppDohDns)
                .dispatcher(imageDispatcher)
                .connectionPool(
                    com.example.data.network.AppDohDns.registerConnectionPool(
                        okhttp3.ConnectionPool(64, 15, java.util.concurrent.TimeUnit.MINUTES)
                    )
                )
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()

            val imageLoader = coil.ImageLoader.Builder(applicationContext)
                .components { add(coil.decode.SvgDecoder.Factory()) }
                .okHttpClient(imageOkHttpClient)
                .memoryCache {
                    coil.memory.MemoryCache.Builder(applicationContext)
                        .maxSizePercent(0.35)
                        .strongReferencesEnabled(true)
                        .build()
                }
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(applicationContext.cacheDir.resolve("image_cache"))
                        .maxSizeBytes(250L * 1024 * 1024)
                        .build()
                }
                .respectCacheHeaders(false)
                .crossfade(false)
                .allowHardware(true)
                .allowRgb565(true)
                .build()
            coil.Coil.setImageLoader(imageLoader)
        }.onFailure { Log.w(TAG, "Custom image loader unavailable; using Coil default", it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel?.let { model ->
            runCatching { model.handleNotificationIntent(intent) }
                .onFailure { Log.w(TAG, "Could not process notification intent", it) }
        }
    }

    override fun onDestroy() {
        if (!com.example.cast.CastForegroundService.isCasting) {
            runCatching { localServer?.stop() }
                .onFailure { Log.w(TAG, "Could not stop local proxy cleanly", it) }
        }
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (viewModel?.playInfo != null) {
            runCatching {
                val pipBuilder = android.app.PictureInPictureParams.Builder()
                pipBuilder.setAspectRatio(android.util.Rational(16, 9))
                enterPictureInPictureMode(pipBuilder.build())
            }.onFailure { Log.w(TAG, "Picture-in-picture is unavailable", it) }
        }
    }

    companion object {
        private const val TAG = "AniKuroiMain"
        private const val GOOGLE_SIGN_IN_REQUEST = 9101
    }
}


@androidx.compose.runtime.Composable
private fun StartupFailureScreen(message: String, onRetry: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF08080C)) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "AniKuroi could not finish starting",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "A startup component failed. The Activity is staying open so the problem can be diagnosed.",
                modifier = Modifier.padding(top = 12.dp),
                color = Color.LightGray
            )
            Text(
                text = message,
                modifier = Modifier.padding(top = 16.dp),
                color = Color(0xFFFFB4AB),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "Full details were logged with the tag AniKuroiMain.",
                modifier = Modifier.padding(top = 12.dp),
                color = Color.LightGray,
                style = MaterialTheme.typography.bodySmall
            )
            Button(onClick = onRetry, modifier = Modifier.padding(top = 24.dp)) {
                Text("Retry")
            }
        }
    }
}


@androidx.compose.runtime.Composable
private fun CrashReportScreen(report: String, onContinue: () -> Unit) {
    val context = LocalContext.current
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF08080C)) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "AniKuroi detected a crash",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "The previous run stopped unexpectedly. Crash details are saved on this device.",
                modifier = Modifier.padding(top = 12.dp),
                color = Color.LightGray
            )
            SelectionContainer {
                Text(
                    text = report,
                    modifier = Modifier.padding(top = 18.dp),
                    color = Color(0xFFFFB4AB),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                onClick = {
                    runCatching {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("AniKuroi crash report", report))
                        Toast.makeText(context, "Crash report copied", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, "Could not copy crash report", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp)
            ) {
                Text("Copy crash report")
            }
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Text("Continue to AniKuroi")
            }
        }
    }
}
