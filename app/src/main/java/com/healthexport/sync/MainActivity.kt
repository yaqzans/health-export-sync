package com.healthexport.sync

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.healthexport.sync.data.HealthRecordMapper
import com.healthexport.sync.data.SampleData
import com.healthexport.sync.data.SheetsUploader
import com.healthexport.sync.data.SyncEngine
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.data.maskWebAppUrl
import com.healthexport.sync.data.parseSetupCode
import com.healthexport.sync.engine.LocalFiles
import com.healthexport.sync.google.AuthException
import com.healthexport.sync.google.DirectTarget
import com.healthexport.sync.google.GoogleAuth
import com.healthexport.sync.google.GoogleSetup
import com.healthexport.sync.status.Fix
import com.healthexport.sync.status.Light
import com.healthexport.sync.status.StatusView
import com.healthexport.sync.status.StatusWidget
import com.healthexport.sync.status.SyncProblem
import com.healthexport.sync.status.SyncStatus
import com.healthexport.sync.worker.SyncNotifier
import com.healthexport.sync.worker.SyncScheduler
import com.healthexport.sync.ui.*
import com.healthexport.sync.update.UpdateCheck
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val prefs = SyncPrefs(this)
        SyncNotifier.ensureChannel(this)
        // Progress text left over from a run that was killed with the app.
        if (!SyncEngine.isSyncRunning()) prefs.syncProgress = ""
        if (prefs.isConnected) {
            SyncScheduler.applySchedule(this, prefs.autoSyncEnabled, prefs.syncIntervalHours, replaceExisting = false)
        }
        setContent {
            AppTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    HealthExportScreen()
                }
            }
        }
    }
}

private const val DRIVE_TICK_HELP =
    "Almost there: on Google's screen, tick the box next to \"See, edit, create, and delete only the specific Google Drive files\", then tap Continue. Try signing in again now."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthExportScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { SyncPrefs(context) }
    val files = remember { LocalFiles(context) }

    var mode by remember { mutableStateOf(prefs.mode) }
    var connected by remember { mutableStateOf(prefs.isConnected) }
    var sheetUrl by remember { mutableStateOf(prefs.sheetUrl) }
    var email by remember { mutableStateOf(prefs.googleEmail) }
    var autoSyncEnabled by remember { mutableStateOf(prefs.autoSyncEnabled) }
    var intervalHours by remember { mutableStateOf(prefs.syncIntervalHours) }
    var syncProgress by remember { mutableStateOf(prefs.syncProgress) }
    var syncHistory by remember { mutableStateOf(prefs.getSyncHistory()) }
    var status by remember { mutableStateOf(SyncStatus.compute(context, prefs, SyncEngine.isSyncRunning())) }
    var dashboard by remember { mutableStateOf(DashboardModel.parse(files.loadDashboard())) }
    var batteryOk by remember { mutableStateOf(BackgroundGuide.ignoringBatteryOptimizations(context)) }

    var sdkStatus by remember { mutableIntStateOf(HealthConnectClient.getSdkStatus(context)) }
    var hcChecked by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
    var grantedCount by remember { mutableIntStateOf(0) }
    var backgroundGranted by remember { mutableStateOf(false) }
    var historyLimited by remember { mutableStateOf(false) }
    var requiredPermissions by remember { mutableStateOf(HealthRecordMapper.allReadPermissions) }

    var busy by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    var latestVersion by remember { mutableStateOf(prefs.latestVersion) }
    var showGuide by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var pendingForceNew by remember { mutableStateOf(false) }
    val googleAvailable = remember { GoogleAuth.isAvailable(context) }
    val guide = remember { BackgroundGuide.forThisPhone() }

    fun reload() {
        mode = prefs.mode
        connected = prefs.isConnected
        sheetUrl = prefs.sheetUrl
        email = prefs.googleEmail
        autoSyncEnabled = prefs.autoSyncEnabled
        intervalHours = prefs.syncIntervalHours
        syncProgress = prefs.syncProgress
        syncHistory = prefs.getSyncHistory()
        batteryOk = BackgroundGuide.ignoringBatteryOptimizations(context)
        status = SyncStatus.compute(context, prefs, SyncEngine.isSyncRunning())
        dashboard = DashboardModel.parse(files.loadDashboard())
    }

    suspend fun refreshHealthConnect() {
        sdkStatus = HealthConnectClient.getSdkStatus(context)
        if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
            hcChecked = true
            return
        }
        val client = HealthConnectClient.getOrCreate(context)
        val perms = HealthRecordMapper.allReadPermissions.toMutableSet()
        val bgAvail = client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        if (bgAvail) perms.add(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND)
        val histAvail = client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        if (histAvail) perms.add(HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY)
        requiredPermissions = perms
        val granted = client.permissionController.getGrantedPermissions()
        grantedCount = granted.count { it in HealthRecordMapper.allReadPermissions }
        backgroundGranted = !bgAvail || HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND in granted
        hcChecked = true
        historyLimited = histAvail && HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY !in granted
        // A permission problem the user just fixed should not keep the light red
        val p = prefs.problem
        if (grantedCount > 0 && p == SyncProblem.NO_PERMISSION.name) prefs.problem = ""
        if (backgroundGranted && p == SyncProblem.NO_BACKGROUND.name) prefs.problem = ""
    }

    val permissionLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        scope.launch {
            refreshHealthConnect()
            reload()
            banner = if (grantedCount > 0) null else "No health data was allowed. Tap Allow health data and switch on everything."
        }
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    // Test builds only: made-up records for phones without a watch
    val sampleLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { got ->
        scope.launch {
            if (got.containsAll(SampleData.writePermissions)) {
                busy = true
                runCatching { SampleData.write(HealthConnectClient.getOrCreate(context)) }
                    .onSuccess { banner = "Added $it sample records to Health Connect. Tap Sync now." }
                    .onFailure { banner = "Sample data failed: ${it.message}" }
                busy = false
            } else banner = "Sample data needs the write permissions (test builds only)."
            refreshHealthConnect()
        }
    }

    fun afterConnected(message: String) {
        reload()
        SyncScheduler.applySchedule(context, prefs.autoSyncEnabled, prefs.syncIntervalHours, replaceExisting = true)
        SyncScheduler.syncNow(context)
        SyncNotifier.refresh(context)
        banner = message
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    suspend fun finishSignIn(r: GoogleAuth.Result.Token) {
        banner = "Setting up your sheet..."
        runCatching { GoogleSetup.connect(context, r.accessToken, r.email, forceNew = pendingForceNew) }
            .onSuccess { reused ->
                afterConnected(
                    if (reused) "Found your sheet in Google Drive and carrying on with it. Syncing now."
                    else "Your sheet is ready in Google Drive. The first sync has started."
                )
            }
            .onFailure { banner = "Could not set up the sheet: ${it.message}" }
        pendingForceNew = false
    }

    val signInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        scope.launch {
            busy = true
            runCatching { GoogleAuth.fromIntent(context, res.data) }
                .onSuccess { r ->
                    when (r) {
                        is GoogleAuth.Result.Token -> finishSignIn(r)
                        is GoogleAuth.Result.NeedsUser -> banner = "Sign-in was not finished. Tap Sign in with Google to try again."
                        GoogleAuth.Result.DriveNotTicked -> banner = DRIVE_TICK_HELP
                    }
                }
                .onFailure { banner = it.message }
            busy = false
        }
    }

    fun startSignIn(forceNew: Boolean = false) {
        if (busy) return
        pendingForceNew = forceNew
        scope.launch {
            busy = true
            try {
                when (val r = GoogleAuth.authorize(context, null)) {
                    is GoogleAuth.Result.Token -> finishSignIn(r)
                    GoogleAuth.Result.DriveNotTicked -> banner = DRIVE_TICK_HELP
                    is GoogleAuth.Result.NeedsUser -> r.intent?.let {
                        signInLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build())
                    } ?: run { banner = "Google sign-in is not available right now." }
                }
            } catch (e: AuthException) {
                banner = e.message
            }
            busy = false
        }
    }

    fun openUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    fun openPlayStoreHc() {
        val pkg = "com.google.android.apps.healthdata"
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        } catch (_: ActivityNotFoundException) {
            openUrl("https://play.google.com/store/apps/details?id=$pkg")
        }
    }

    fun runFix(fix: Fix) {
        when (fix) {
            Fix.SIGN_IN -> startSignIn(forceNew = prefs.problem == SyncProblem.SHEET_FULL.name || prefs.problem == SyncProblem.SHEET_MISSING.name)
            Fix.OPEN_PERMISSIONS -> permissionLauncher.launch(requiredPermissions)
            Fix.INSTALL_HEALTH_CONNECT -> openPlayStoreHc()
            Fix.BACKGROUND_SETTINGS -> {
                showGuide = true
                if (!batteryOk) BackgroundGuide.openBatteryPrompt(context) else BackgroundGuide.openBrandScreen(context, guide)
            }
            Fix.SYNC_NOW -> { SyncScheduler.syncNow(context); banner = "Sync started." }
            Fix.TURN_ON_AUTO_SYNC -> {
                prefs.autoSyncEnabled = true
                SyncScheduler.applySchedule(context, true, prefs.syncIntervalHours, replaceExisting = true)
                reload()
            }
            Fix.OPEN_SHEET -> if (sheetUrl.isNotBlank()) openUrl(sheetUrl)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(prefs, lifecycleOwner) {
        val main = Handler(Looper.getMainLooper())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> main.post { reload() } }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { refreshHealthConnect(); reload(); SyncNotifier.refresh(context) }
        }
        prefs.registerListener(listener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            prefs.unregisterListener(listener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    // Short messages go away by themselves; problems stay in the status card
    LaunchedEffect(banner) {
        val keep = banner == DRIVE_TICK_HELP || banner?.startsWith("Could not") == true
        if (banner != null && !busy && !keep) {
            delay(10_000)
            banner = null
        }
    }
    LaunchedEffect(Unit) {
        UpdateCheck.refresh(prefs)
        latestVersion = prefs.latestVersion
    }
    // "Synced 5 min ago" stays true while the screen is open
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            status = SyncStatus.compute(context, prefs, SyncEngine.isSyncRunning())
        }
    }

    val hcReady = sdkStatus == HealthConnectClient.SDK_AVAILABLE && grantedCount > 0

    // Until Health Connect has answered, do not flash the setup steps at someone who is already set up
    val needsSetup = !connected || (hcChecked && !hcReady)

    AppShell(tab, { tab = it }, status, showTabs = connected) {
            // Problems show on every tab; a healthy sync only needs the small light in the corner
            if (!connected || tab == Tab.SYNC || status.light == Light.RED || status.light == Light.AMBER) {
                StatusCard(status, syncProgress, onFix = ::runFix)
            }
            banner?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 4.dp))
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (UpdateCheck.isNewer(latestVersion, BuildConfig.VERSION_NAME)) UpdatePanel(latestVersion) { openUrl(UpdateCheck.DOWNLOAD_URL) }

            if (needsSetup) {
                Panel {
                    run {
                        Text("Set up in 2 steps", style = MaterialTheme.typography.titleMedium)
                        Step(1, "Allow health data", hcReady) {
                            when (sdkStatus) {
                                HealthConnectClient.SDK_AVAILABLE -> {
                                    Text("The app reads your health data from Health Connect, on this phone.", style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = { permissionLauncher.launch(requiredPermissions) }, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (hcReady) "Allowed ($grantedCount kinds). Change" else "Allow health data")
                                    }
                                }
                                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                                    Text("Health Connect needs an update.", style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = ::openPlayStoreHc, modifier = Modifier.fillMaxWidth()) { Text("Open Play Store") }
                                }
                                else -> Text("Health Connect is not available on this phone.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Step(2, "Sign in with Google", connected) {
                            if (googleAvailable) {
                                Text(
                                    "The app makes one spreadsheet in your Google Drive and can only see that one file.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Button(onClick = { startSignIn() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (connected) "Signed in. Use another account" else "Sign in with Google")
                                }
                            } else {
                                Text(
                                    "This phone has no Google sign-in (no Google Play services). Use the setup code under Advanced below.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            if (connected && tab != Tab.SYNC) {
                val data = dashboard
                when {
                    mode != SyncPrefs.MODE_GOOGLE -> Panel {
                        Text("See your numbers here", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "This phone syncs with a setup code, which only sends data to your sheet. Sign in with Google to see charts and stats in the app too. The app then uses its own sheet; your old one stays as it is.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (googleAvailable) Button(onClick = { startSignIn() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Sign in with Google") }
                    }
                    data == null -> EmptyData()
                    tab == Tab.TODAY -> TodayTab(data, onCopyForAi = { text ->
                        copyPrivately(context, text)
                        Toast.makeText(context, "Copied. Now paste it into your AI chat.", Toast.LENGTH_LONG).show()
                    })
                    else -> TrendsTab(data)
                }
            }

            if (connected && tab == Tab.SYNC) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { SyncScheduler.syncNow(context); banner = "Sync started. You can close the app." },
                        enabled = syncProgress.isBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("Sync now") }
                    if (mode == SyncPrefs.MODE_GOOGLE && sheetUrl.isNotBlank()) {
                        OutlinedButton(onClick = { openUrl(sheetUrl) }, modifier = Modifier.weight(1f)) { Text("Open my sheet") }
                    }
                }
            }

            // Background syncing
            if (connected && tab == Tab.SYNC) {
                Panel {
                    run {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Automatic sync", style = MaterialTheme.typography.titleMedium)
                                Text("Runs in the background, even when the app is closed.", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = autoSyncEnabled, onCheckedChange = { on ->
                                prefs.autoSyncEnabled = on
                                SyncScheduler.applySchedule(context, on, intervalHours, replaceExisting = true)
                                reload()
                            })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Every", style = MaterialTheme.typography.bodyMedium)
                            listOf(1L, 6L, 12L, 24L).forEach { hrs ->
                                FilterChip(selected = intervalHours == hrs, onClick = {
                                    prefs.syncIntervalHours = hrs
                                    SyncScheduler.applySchedule(context, autoSyncEnabled, hrs, replaceExisting = true)
                                    reload()
                                }, label = { Text("${hrs}h") })
                            }
                        }
                        if (!batteryOk) {
                            OutlinedButton(onClick = { BackgroundGuide.openBatteryPrompt(context) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Let it run in the background (recommended)")
                            }
                        }
                        val widgets = remember { context.getSystemService(android.appwidget.AppWidgetManager::class.java) }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && widgets?.isRequestPinAppWidgetSupported == true) {
                            OutlinedButton(onClick = {
                                widgets.requestPinAppWidget(android.content.ComponentName(context, StatusWidget::class.java), null, null)
                            }, modifier = Modifier.fillMaxWidth()) { Text("Add the status light to your home screen") }
                        }
                        TextButton(onClick = { showGuide = !showGuide }) {
                            Text(if (showGuide) "Hide tips for ${guide.brand}" else "Sync stops sometimes? Tips for ${guide.brand}")
                        }
                        if (showGuide) {
                            guide.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) }
                            OutlinedButton(onClick = { BackgroundGuide.openBrandScreen(context, guide) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Open the setting")
                            }
                            Text("dontkillmyapp.com has pictures for most phones.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                Panel {
                    run {
                        Text("Older data", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "The first sync copies the last 30 days. This adds up to a year more, in the background.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (historyLimited) {
                            // Health Connect may not report this switch reliably, so this is a hint, not a warning
                            Text(
                                "Health Connect may only give the last 30 days. If older data is missing, switch on \"Access past data\".",
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(onClick = { permissionLauncher.launch(requiredPermissions) }) { Text("Allow past data") }
                        }
                        OutlinedButton(
                            onClick = { SyncScheduler.startFullHistory(context); banner = "Copying older data in the background. You can close the app." },
                            enabled = syncProgress.isBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Copy up to a year of history") }
                        TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide sync log" else "Show sync log") }
                        if (showLog) syncHistory.forEach { Text(Format.clocksIn(it), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }

            if (connected && tab == Tab.SYNC && mode == SyncPrefs.MODE_GOOGLE) dashboard?.let { d ->
                SourcesPanel(d, onTrust = { app ->
                    scope.launch {
                        busy = true
                        runCatching {
                            check(!SyncEngine.isSyncRunning()) { "a sync is running, try again when it is done." }
                            DirectTarget(context, prefs).saveTrustFirst(app)
                        }
                            .onSuccess { SyncScheduler.syncNow(context); banner = "Saved. Your numbers are being worked out again." }
                            .onFailure { banner = "Could not save that: ${it.message}" }
                        busy = false
                    }
                })
            }

            val settings = !connected || tab == Tab.SYNC
            if (settings && BuildConfig.DEBUG && sdkStatus == HealthConnectClient.SDK_AVAILABLE) {
                OutlinedButton(onClick = { sampleLauncher.launch(SampleData.writePermissions + requiredPermissions) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Test build: add 3 weeks of sample data")
                }
            }
            if (settings) TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "Hide advanced" else "Advanced") }
            if (settings && showAdvanced) {
                AdvancedSection(
                    prefs = prefs,
                    connectedGoogle = mode == SyncPrefs.MODE_GOOGLE && connected,
                    email = email,
                    busy = busy,
                    onBusy = { busy = it },
                    onBanner = { banner = it },
                    onConnectedScript = { afterConnected(it) },
                    onDisconnect = {
                        scope.launch {
                            GoogleSetup.disconnect(context)
                            SyncScheduler.applySchedule(context, false, prefs.syncIntervalHours)
                            reload()
                            SyncNotifier.refresh(context)
                            banner = "Disconnected. Your sheet is still in your Google Drive."
                        }
                    }
                )
            }
    }
}

/** Health data: ask Android not to show it in the clipboard preview. */
private fun copyPrivately(context: Context, text: String) {
    val clip = ClipData.newPlainText("Health data", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

@Composable
private fun UpdatePanel(version: String, onDownload: () -> Unit) {
    Panel {
        Text("Version $version is available", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Download it and open the file to update. Your settings and your sheet stay as they are.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) { Text("Download the update") }
    }
}

@Composable
private fun StatusCard(status: StatusView, progress: String, onFix: (Fix) -> Unit) {
    Panel {
        run {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).background(status.light.color(), CircleShape))
                Spacer(Modifier.width(10.dp))
                Text(status.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(status.detail, style = MaterialTheme.typography.bodyMedium)
            if (progress.isNotBlank()) {
                Text(progress, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (status.fix != null && status.fixLabel != null && status.light != Light.GREY) {
                Button(onClick = { onFix(status.fix) }, modifier = Modifier.fillMaxWidth()) { Text(status.fixLabel) }
            }
        }
    }
}

@Composable
private fun Step(n: Int, title: String, done: Boolean, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text((if (done) "✓ " else "$n. ") + title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/** Setup code route (phones without Google sign-in, or people who prefer their own script) and disconnect. */
@Composable
private fun AdvancedSection(
    prefs: SyncPrefs,
    connectedGoogle: Boolean,
    email: String,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    onBanner: (String) -> Unit,
    onConnectedScript: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val uploader = remember { SheetsUploader() }
    var setupCode by remember { mutableStateOf(prefs.setupCode) }
    Panel {
        run {
            if (connectedGoogle) {
                Text("Signed in as ${email.ifBlank { "your Google account" }}", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onDisconnect, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Disconnect (keeps the sheet in your Drive)")
                }
                HorizontalDivider()
            }
            Text("Connect with a setup code instead", style = MaterialTheme.typography.titleSmall)
            Text(
                "For phones without Google sign-in. You paste a script into your own sheet (see the website), then paste its setup code here." +
                    if (prefs.mode == SyncPrefs.MODE_SCRIPT && prefs.webhookUrl.isNotBlank()) "\nNow connected to: ${maskWebAppUrl(prefs.webhookUrl)}" else "",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = setupCode,
                onValueChange = { setupCode = it },
                label = { Text("Setup code") },
                placeholder = { Text("https://script.google.com/...#k=...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    val parsed = parseSetupCode(setupCode)
                    parsed.error?.let {
                        onBanner(it)
                        return@Button
                    }
                    scope.launch {
                        onBusy(true)
                        onBanner("Connecting to your sheet...")
                        runCatching { uploader.testConnection(parsed.url, parsed.token) }
                            .onSuccess { msg ->
                                if (prefs.mode == SyncPrefs.MODE_GOOGLE || prefs.webhookUrl != parsed.url) {
                                    prefs.syncedThroughMs = 0L
                                    prefs.lastSyncEpochMs = 0L
                                    prefs.connectedSinceMs = System.currentTimeMillis()
                                }
                                prefs.webhookUrl = parsed.url
                                prefs.secretToken = parsed.token
                                prefs.setupCode = setupCode.trim()
                                prefs.sheetConnected = true
                                prefs.mode = SyncPrefs.MODE_SCRIPT
                                prefs.problem = ""
                                onConnectedScript(msg)
                            }
                            .onFailure { onBanner("Could not connect: ${it.message}") }
                        onBusy(false)
                    }
                },
                enabled = !busy && setupCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Connect with setup code") }
        }
    }
}
