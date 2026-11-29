package com.batterycutoff.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.batterycutoff.action.ActionExecutor
import com.batterycutoff.action.RootShell
import com.batterycutoff.action.ShizukuBridge
import com.batterycutoff.core.BatteryReader
import com.batterycutoff.core.BatterySnapshot
import com.batterycutoff.core.CutoffAction
import com.batterycutoff.core.Prefs
import com.batterycutoff.core.TriggerEngine
import com.batterycutoff.service.CutoffAccessibilityService
import com.batterycutoff.service.MonitorService
import com.batterycutoff.service.Watchdog
import rikka.shizuku.Shizuku
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

data class UiState(
    val battery: BatterySnapshot?,
    val enabled: Boolean,
    val threshold: Int,
    val action: CutoffAction,
    val grace: Int,
    val armed: Boolean,
    val lastTriggerAt: Long,
    val lastTriggerLevel: Int,
    val monitoring: Boolean,
    val pendingDeadline: Long,
    val pendingIsTest: Boolean,
    val notificationsOk: Boolean,
    val batteryOptOk: Boolean,
    val a11yEnabledInSettings: Boolean,
    val a11yConnected: Boolean,
    val shizukuRunning: Boolean,
    val shizukuGranted: Boolean,
    val rootOk: Boolean,
    val log: List<String>,
)

class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private var state by mutableStateOf<UiState?>(null)

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refresh()
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener { refresh() }
    private val shizukuDeadListener = Shizuku.OnBinderDeadListener { refresh() }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
        if (prefs.enabled) MonitorService.send(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        prefs.sp.registerOnSharedPreferenceChangeListener(prefsListener)
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addBinderDeadListener(shizukuDeadListener)
        }
        refresh()
        if (prefs.enabled) MonitorService.send(this)

        setContent {
            AppTheme {
                state?.let { s -> MainScreen(s, ::handle) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        runCatching { unregisterReceiver(batteryReceiver) }
        super.onStop()
    }

    override fun onDestroy() {
        prefs.sp.unregisterOnSharedPreferenceChangeListener(prefsListener)
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeBinderDeadListener(shizukuDeadListener)
        }
        super.onDestroy()
    }

    fun refresh() {
        state = UiState(
            battery = BatteryReader.read(this),
            enabled = prefs.enabled,
            threshold = prefs.threshold,
            action = prefs.action,
            grace = prefs.graceSeconds,
            armed = prefs.armed,
            lastTriggerAt = prefs.lastTriggerAt,
            lastTriggerLevel = prefs.lastTriggerLevel,
            monitoring = MonitorService.running,
            pendingDeadline = MonitorService.pendingDeadline,
            pendingIsTest = MonitorService.pendingIsTest,
            notificationsOk = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            batteryOptOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            a11yEnabledInSettings = isA11yEnabledInSettings(),
            a11yConnected = CutoffAccessibilityService.instance != null,
            shizukuRunning = ShizukuBridge.isRunning(),
            shizukuGranted = ShizukuBridge.hasPermission(),
            rootOk = prefs.rootConfirmed,
            log = prefs.logLines,
        )
    }

    private fun isA11yEnabledInSettings(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, CutoffAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    // ---------------------------------------------------------------- events

    sealed interface Ev {
        data class SetEnabled(val on: Boolean) : Ev
        data class SetThreshold(val value: Int, val final: Boolean) : Ev
        data class SetAction(val action: CutoffAction) : Ev
        data class SetGrace(val seconds: Int) : Ev
        data object AskNotifications : Ev
        data object AskBatteryOpt : Ev
        data object OpenAccessibility : Ev
        data object OpenAppInfo : Ev
        data object ShizukuSetup : Ev
        data object CheckRoot : Ev
        data object Test : Ev
        data object CancelPending : Ev
        data object ClearLog : Ev
    }

    private fun rearmForConfig() {
        prefs.armed = TriggerEngine.armedForNewConfig(prefs.threshold, BatteryReader.read(this))
    }

    @SuppressLint("BatteryLife")
    private fun handle(ev: Ev) {
        when (ev) {
            is Ev.SetEnabled -> {
                prefs.enabled = ev.on
                if (ev.on) {
                    rearmForConfig()
                    prefs.log("Automatic cutoff ON at ${prefs.threshold}% (${prefs.action.title})")
                    if (!state!!.notificationsOk && Build.VERSION.SDK_INT >= 33) {
                        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    MonitorService.send(this)
                    Watchdog.schedule(this)
                } else {
                    prefs.log("Automatic cutoff OFF")
                    MonitorService.send(this, MonitorService.ACTION_STOP)
                    Watchdog.cancel(this)
                }
            }
            is Ev.SetThreshold -> {
                prefs.threshold = ev.value
                if (ev.final) {
                    rearmForConfig()
                    prefs.log("Cutoff level set to ${ev.value}%")
                    if (prefs.enabled) MonitorService.send(this)
                }
            }
            is Ev.SetAction -> {
                prefs.action = ev.action
                prefs.log("Action: ${ev.action.title}")
                if (prefs.enabled) MonitorService.send(this)
            }
            is Ev.SetGrace -> prefs.graceSeconds = ev.seconds
            Ev.AskNotifications -> {
                // After two denials Android stops showing the dialog, so the second tap opens settings.
                val asked = prefs.sp.getBoolean("asked_notif", false)
                if (Build.VERSION.SDK_INT >= 33 && (!asked || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                    prefs.sp.edit().putBoolean("asked_notif", true).apply()
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    openSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            Ev.AskBatteryOpt -> openSafely(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
            Ev.OpenAccessibility -> {
                val comp = ComponentName(this, CutoffAccessibilityService::class.java).flattenToString()
                val direct = if (Build.VERSION.SDK_INT >= 30)
                    Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, comp)
                else null
                openSafely(*listOfNotNull(direct, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)).toTypedArray())
                toast("Find \"Battery Cutoff\" and turn it on")
            }
            Ev.OpenAppInfo -> openSafely(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
            Ev.ShizukuSetup -> when {
                ShizukuBridge.isRunning() && !ShizukuBridge.hasPermission() -> ShizukuBridge.requestPermission()
                ShizukuBridge.isRunning() -> toast("Shizuku is ready")
                else -> {
                    val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (launch != null) { startActivity(launch); toast("Start Shizuku, then come back") }
                    else openSafely(
                        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=moe.shizuku.privileged.api")),
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")),
                    )
                }
            }
            Ev.CheckRoot -> {
                toast("Checking root… approve the prompt if one appears")
                thread {
                    val ok = RootShell.check()
                    prefs.rootConfirmed = ok
                    runOnUiThread { toast(if (ok) "Root access granted" else "No root access") }
                }
            }
            Ev.Test -> {
                if (!state!!.notificationsOk && Build.VERSION.SDK_INT >= 33) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    toast("Allow notifications so you can see and cancel the countdown")
                    return
                }
                MonitorService.send(this, MonitorService.ACTION_TEST)
                toast(if (prefs.graceSeconds > 0) "Test countdown started. Cancel it from the notification." else "Running test now")
            }
            Ev.CancelPending -> MonitorService.send(this, MonitorService.ACTION_CANCEL)
            Ev.ClearLog -> prefs.clearLog()
        }
        refresh()
    }

    private fun openSafely(vararg intents: Intent) {
        for (i in intents) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        toast("Could not open settings on this device")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

// ==================================================================================== UI

private val Good = Color(0xFF2E7D32)
private val Warn = Color(0xFFE65100)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(s: UiState, on: (MainActivity.Ev) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("Battery Cutoff", fontWeight = FontWeight.SemiBold) }) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(s, on)
            ThresholdCard(s, on)
            ActionCard(s, on)
            SetupCard(s, on)
            TestCard(s, on)
            LogCard(s, on)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Surface(color = color.copy(alpha = 0.14f), contentColor = color, shape = RoundedCornerShape(50)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun StatusCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    val b = s.battery
    ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (b == null) "--%" else "${b.level}%", fontSize = 52.sp, fontWeight = FontWeight.Bold)
                    Text(b?.statusText ?: "Battery status unavailable", style = MaterialTheme.typography.bodyMedium)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Switch(checked = s.enabled, onCheckedChange = { on(MainActivity.Ev.SetEnabled(it)) })
                    Text(if (s.enabled) "Auto cutoff on" else "Auto cutoff off", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (b != null) {
                val levelColor = if (b.level <= s.threshold) Warn else Good
                LinearProgressIndicator(
                    progress = { b.level / 100f }, Modifier.fillMaxWidth().height(10.dp),
                    color = levelColor, trackColor = levelColor.copy(alpha = 0.15f), drawStopIndicator = {},
                )
            }
            val monitorOk = s.enabled && s.monitoring
            Pill(
                when {
                    !s.enabled -> "Monitoring off"
                    s.monitoring -> "Monitoring active · cutoff at ${s.threshold}%"
                    else -> "Monitoring NOT running, see Setup"
                },
                if (monitorOk) Good else if (s.enabled) Warn else MaterialTheme.colorScheme.outline,
            )
            if (s.enabled) Text(triggerStatus(s), style = MaterialTheme.typography.bodyMedium)
            if (s.pendingDeadline > 0L) {
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(s.pendingDeadline) {
                    while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(250) }
                }
                val left = ((s.pendingDeadline - now) / 1000).coerceAtLeast(0)
                Surface(color = Warn.copy(alpha = 0.12f), shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (s.pendingIsTest) "Test: " else "") + "acting in ${left}s",
                            Modifier.weight(1f), color = Warn, fontWeight = FontWeight.SemiBold,
                        )
                        Button(onClick = { on(MainActivity.Ev.CancelPending) }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}

private fun triggerStatus(s: UiState): String {
    val t = s.threshold
    val b = s.battery
    return when {
        b?.charging == true -> "Charging, nothing will happen while plugged in."
        s.armed -> "Armed: acts when the battery drops to $t%."
        s.lastTriggerAt > 0 && (b == null || b.level <= t) -> {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(s.lastTriggerAt))
            "Already triggered this cycle (at ${s.lastTriggerLevel}%, $time). Re-arms once charged above $t%."
        }
        else -> "Battery is already at or below $t%. It arms after you charge above $t%, so it won't shut down while you're setting it up."
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    var local by remember(s.threshold) { mutableFloatStateOf(s.threshold.toFloat()) }
    Section("Cutoff level") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { on(MainActivity.Ev.SetThreshold((s.threshold - 1).coerceAtLeast(1), true)) },
                contentPadding = PaddingValues(0.dp), modifier = Modifier.size(48.dp),
            ) { Text("−", fontSize = 22.sp) }
            Text(
                "${Math.round(local)}%", Modifier.weight(1f), fontSize = 36.sp, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FilledTonalButton(
                onClick = { on(MainActivity.Ev.SetThreshold((s.threshold + 1).coerceAtMost(100), true)) },
                contentPadding = PaddingValues(0.dp), modifier = Modifier.size(48.dp),
            ) { Text("+", fontSize = 22.sp) }
        }
        Slider(
            value = local, onValueChange = { local = Math.round(it).toFloat() }, valueRange = 1f..100f,
            onValueChangeFinished = { on(MainActivity.Ev.SetThreshold(Math.round(local), true)) },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 15, 20, 30).forEach { p ->
                FilterChip(selected = s.threshold == p, onClick = { on(MainActivity.Ev.SetThreshold(p, true)) }, label = { Text("$p%") })
            }
        }
        HorizontalDivider()
        Text("Countdown before acting: ${if (s.grace == 0) "none" else "${s.grace} s"}", style = MaterialTheme.typography.bodyMedium)
        var g by remember(s.grace) { mutableFloatStateOf(s.grace.toFloat()) }
        Slider(
            value = g, onValueChange = { g = it }, valueRange = 0f..60f, steps = 11,
            onValueChangeFinished = { on(MainActivity.Ev.SetGrace(g.toInt())) },
        )
        Text(
            "Gives you time to cancel from the notification or plug in a charger.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ActionCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    val ctx = LocalContext.current
    Section("When the level is reached") {
        CutoffAction.entries.forEach { a ->
            val r = ActionExecutor.readiness(ctx, a)
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected = s.action == a, onClick = { on(MainActivity.Ev.SetAction(a)) }, role = Role.RadioButton)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                RadioButton(selected = s.action == a, onClick = null, modifier = Modifier.padding(top = 2.dp, end = 10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(a.title, fontWeight = FontWeight.Medium)
                    Text(a.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Pill(r.detail, if (r.ready) Good else Warn)
                }
            }
        }
    }
}

@Composable
private fun SetupRow(title: String, why: String, ok: Boolean, okText: String, badText: String, button: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Pill(if (ok) okText else badText, if (ok) Good else Warn)
        }
        if (!ok && button != null) {
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onClick) { Text(button) }
        }
    }
}

@Composable
private fun SetupCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    Section("Setup") {
        SetupRow(
            "Notifications", "Recommended. Shows the countdown with a Cancel button, and alerts.",
            s.notificationsOk, "Allowed", "Not allowed", "Allow",
        ) { on(MainActivity.Ev.AskNotifications) }
        HorizontalDivider()
        SetupRow(
            "Ignore battery optimisation", "Recommended. Stops Android from pausing the monitor. On Samsung, Xiaomi, OnePlus, Oppo, Vivo and Huawei, also set the app's battery usage to \"Unrestricted\" or allow \"Auto-start\".",
            s.batteryOptOk, "Allowed", "Not allowed", "Allow",
        ) { on(MainActivity.Ev.AskBatteryOpt) }
        HorizontalDivider()
        SetupRow(
            "Accessibility service", "Needed for power off without root, lock screen and power menu. Only used at the moment of cutoff.",
            s.a11yConnected,
            "On",
            if (s.a11yEnabledInSettings) "Enabled but not connected, toggle it off and on" else "Off",
            "Turn on",
        ) { on(MainActivity.Ev.OpenAccessibility) }
        if (!s.a11yConnected && Build.VERSION.SDK_INT >= 33) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Switch greyed out, or a \"Restricted setting\" message? Android blocks Accessibility for apps installed from an APK until you allow it:\n" +
                            "1. Tap App info below\n2. Tap ⋮ (top right) → \"Allow restricted settings\" and confirm\n3. Come back and tap Turn on again",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { on(MainActivity.Ev.OpenAppInfo) }) { Text("App info") }
                }
            }
        }
        HorizontalDivider()
        SetupRow(
            "Shizuku (optional)", "Gives a real shutdown without root. Install Shizuku, start it with Wireless debugging, then grant access.",
            s.shizukuGranted, "Ready",
            if (s.shizukuRunning) "Running, permission needed" else "Not running",
            if (s.shizukuRunning) "Grant" else "Set up",
        ) { on(MainActivity.Ev.ShizukuSetup) }
        HorizontalDivider()
        SetupRow(
            "Root (optional)", "Only for rooted phones. Most reliable real shutdown.",
            s.rootOk, "Granted", "Not checked / not rooted", "Check root",
        ) { on(MainActivity.Ev.CheckRoot) }
    }
}

@Composable
private fun TestCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    Section("Test") {
        Text(
            "Runs the selected action now" + (if (s.grace > 0) " after the ${s.grace}s countdown" else "") +
                ". Doesn't change the armed state." +
                if (s.action.isShutdown) " Your phone WILL power off if it works, so save your work first." else "",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = { on(MainActivity.Ev.Test) }, enabled = s.pendingDeadline == 0L, modifier = Modifier.fillMaxWidth()) {
            Text("Test \"${s.action.title.substringBefore(" (")}\"")
        }
        Text(
            "To test the battery trigger itself, plug the phone into a computer and run:\n" +
                "adb shell dumpsys battery unplug\nadb shell dumpsys battery set level ${s.threshold}\n" +
                "Restore with: adb shell dumpsys battery reset",
            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LogCard(s: UiState, on: (MainActivity.Ev) -> Unit) {
    Section("Activity") {
        if (s.log.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
        s.log.take(15).forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        if (s.log.isNotEmpty()) TextButton(onClick = { on(MainActivity.Ev.ClearLog) }) { Text("Clear") }
    }
}
