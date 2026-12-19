package xyz.cirno.pseudodcdimming

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import java.util.Locale

/**
 * 设置页（Miuix / HyperOS 风格）。
 *
 * 偏好通过 libxposed service 的远程偏好读写，system_server 侧读同一份，
 * 因此 enabled 不会再恒为 false。
 */
class MiuixSettingsActivity : ComponentActivity() {

    private var service: IBacklightOverrideService? = null
    private var remotePrefs: android.content.SharedPreferences? = null
    private var xposedService: XposedService? = null

    var enabled by mutableStateOf(false)
    var minimumBrightness by mutableStateOf(0.0f)
    /** 输入框里显示的原始文本，避免精度被格式化截断 */
    var minimumBrightnessText by mutableStateOf("0")
    var gainAppliedTwice by mutableStateOf(false)

    var requestBacklight by mutableStateOf<BacklightRequest?>(null)
    var overrideBacklight by mutableStateOf<BacklightRequest?>(null)
    var gain by mutableStateOf(1.0f)

    var serviceConnected by mutableStateOf(false)
    var versionMismatch by mutableStateOf(false)
    /** 远程偏好加载完成时自增，用于让输入框刷新显示 */
    var prefsRevision by mutableIntStateOf(0)

    private val stateListener = object : IBacklightOverrideStateListener.Stub() {
        override fun onBacklightUpdated(
            request: BacklightRequest?,
            override: BacklightRequest?,
            g: Float
        ) {
            runOnUiThread {
                requestBacklight = request
                overrideBacklight = override
                gain = g
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyWallpaperWindow()

        service = ServiceDiscovery.getService()
        versionMismatch = ServiceDiscovery.isVersionMismatch()

        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(s: XposedService) {
                xposedService = s
                remotePrefs = try {
                    s.getRemotePreferences("config")
                } catch (t: Throwable) {
                    null
                }
                runOnUiThread {
                    serviceConnected = true
                    readPrefs()
                    syncFromService()
                }
            }

            override fun onServiceDied(s: XposedService) {
                runOnUiThread {
                    serviceConnected = false
                    remotePrefs = null
                }
            }
        })

        readPrefs()
        syncFromService()

        setContent {
            MiuixApp(isDark = isSystemInDarkTheme(), state = this)
        }
    }

    /** 让窗口透出设备壁纸（MIUIx 观感），并尝试跨窗口模糊。 */
    private fun applyWallpaperWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                window.setBackgroundBlurRadius((120 * resources.displayMetrics.density).toInt())
            } catch (_: Throwable) {
            }
        }
    }

    fun readPrefs() {
        val p = remotePrefs ?: return
        enabled = p.getBoolean("enabled", false)
        minimumBrightness = p.getFloat("minimum_brightness", 0.0f)
        minimumBrightnessText = percentInputText(minimumBrightness)
        gainAppliedTwice = p.getBoolean("gain_applied_twice", false)
        prefsRevision++
    }

    fun writeEnabled(value: Boolean) {
        enabled = value
        remotePrefs?.edit()?.putBoolean("enabled", value)?.apply()
        applyToService()
    }

    fun writeMinimumBrightness(percent: Float) {
        val level = (percent / 100f).coerceIn(0f, 1f)
        minimumBrightness = level
        remotePrefs?.edit()?.putFloat("minimum_brightness", level)?.apply()
        applyToService()
    }

    fun writeGainAppliedTwice(value: Boolean) {
        gainAppliedTwice = value
        remotePrefs?.edit()?.putBoolean("gain_applied_twice", value)?.apply()
        applyToService()
    }

    /** 远程偏好已写，再推一次给 system_server 侧的服务，确保立即生效。 */
    private fun applyToService() {
        val svc = service ?: return
        try {
            val pref = svc.preference
            pref.enabled = enabled
            pref.minimumOverrideBacklightLevel = minimumBrightness
            pref.duplicateApplicationWorkaround = gainAppliedTwice
            svc.putPreference(pref)
        } catch (_: RemoteException) {
        }
    }

    /** 远程偏好不可用时，从 service 侧读取当前值。 */
    fun syncFromService() {
        val svc = service ?: return
        try {
            val pref = svc.preference
            if (remotePrefs == null) {
                enabled = pref.enabled
                minimumBrightness = pref.minimumOverrideBacklightLevel
                minimumBrightnessText = percentInputText(minimumBrightness)
                gainAppliedTwice = pref.duplicateApplicationWorkaround
                prefsRevision++
            }
        } catch (_: RemoteException) {
        }
    }

    fun triggerHotReload(onResult: (String) -> Unit) {
        val svc = xposedService
        if (svc == null) {
            onResult(getString(R.string.hot_reload_no_service))
            return
        }
        try {
            val targets = svc.runningTargets
            if (targets.isNullOrEmpty()) {
                onResult(getString(R.string.hot_reload_no_target))
                return
            }
            var requested = 0
            for (target in targets) {
                if (target.state != io.github.libxposed.service.HookedTarget.State.STALE) continue
                requested++
                val name = target.processName
                svc.hotReloadModule(target, null) { _, result ->
                    val text = buildString {
                        append(name)
                        append(": ")
                        append(result.status())
                        result.message()?.let { append(" (").append(it).append(")") }
                    }
                    runOnUiThread { onResult(text) }
                }
            }
            if (requested == 0) onResult(getString(R.string.hot_reload_up_to_date))
        } catch (t: Throwable) {
            onResult(getString(R.string.hot_reload_failed) + ": " + t)
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            service?.registerBacklightOverrideStateListener(stateListener)
        } catch (_: RemoteException) {
        }
        readPrefs()
        syncFromService()
    }

    override fun onPause() {
        super.onPause()
        try {
            service?.removeBacklightOverrideStateListener(stateListener)
        } catch (_: RemoteException) {
        }
    }
}

@Composable
private fun MiuixApp(isDark: Boolean, state: MiuixSettingsActivity) {
    val colors = if (isDark) darkColorScheme() else lightColorScheme()
    MiuixTheme(colors = colors) {
        val context = LocalContext.current
        var hotReloadMessage by remember { mutableStateOf("") }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = context.getString(R.string.app_name),
                    color = Color.Transparent,
                )
            },
            containerColor = Color.Transparent,
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!state.serviceConnected || state.versionMismatch) {
                    item {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            insideMargin = PaddingValues(16.dp),
                        ) {
                            val title = if (state.versionMismatch) {
                                R.string.version_mismatch_title
                            } else {
                                R.string.not_loaded_title
                            }
                            val message = if (state.versionMismatch) {
                                R.string.version_mismatch_message
                            } else {
                                R.string.not_loaded_message
                            }
                            Text(
                                text = context.getString(title),
                                color = MiuixTheme.colorScheme.error,
                            )
                            Text(
                                text = context.getString(message),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        SwitchPreference(
                            title = context.getString(R.string.pref_enable),
                            summary = context.getString(R.string.pref_enable_summary),
                            checked = state.enabled,
                            onCheckedChange = { state.writeEnabled(it) },
                        )
                    }
                }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        SwitchPreference(
                            title = context.getString(R.string.pref_gain_twice),
                            summary = context.getString(R.string.pref_gain_twice_summary),
                            checked = state.gainAppliedTwice,
                            onCheckedChange = { state.writeGainAppliedTwice(it) },
                        )
                    }
                }

                item { SmallTitle(context.getString(R.string.pref_minimum_brightness)) }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                    ) {
                        Column {
                            TextField(
                                value = state.minimumBrightnessText,
                                onValueChange = { v ->
                                    val cleaned = v.filter { it.isDigit() || it == '.' }
                                    state.minimumBrightnessText = cleaned
                                    cleaned.toFloatOrNull()?.let { f ->
                                        if (f in 0f..100f) state.writeMinimumBrightness(f)
                                    }
                                },
                                label = context.getString(R.string.pref_minimum_brightness),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = formatPercent(state.minimumBrightness) + "%",
                                modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                item { SmallTitle(context.getString(R.string.pref_status)) }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                    ) {
                        val req = state.requestBacklight
                        val ovr = state.overrideBacklight
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = context.getString(R.string.status_request) + ": " + (
                                        if (req == null) "--" else String.format(
                                            Locale.ROOT, "%.2f%%  (%.2f cd/m²)",
                                            req.backlightLevel * 100, req.backlightNits
                                        )
                                        ),
                            )
                            Text(
                                text = context.getString(R.string.status_override) + ": " + (
                                        if (ovr == null) "--" else String.format(
                                            Locale.ROOT, "%.2f%%  (%.2f cd/m²)",
                                            ovr.backlightLevel * 100, ovr.backlightNits
                                        )
                                        ),
                            )
                            Text(
                                text = context.getString(R.string.status_gain) + ": " +
                                        String.format(Locale.ROOT, "%.5f", state.gain),
                            )
                        }
                    }
                }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        ArrowPreference(
                            title = context.getString(R.string.pref_project),
                            summary = context.getString(R.string.pref_project_summary),
                            onClick = {
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(context.getString(R.string.project_url))
                                    )
                                )
                            },
                        )
                    }
                }

                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        ArrowPreference(
                            title = context.getString(R.string.pref_hot_reload),
                            summary = context.getString(R.string.pref_hot_reload_summary),
                            onClick = { state.triggerHotReload { msg -> hotReloadMessage = msg } },
                        )
                    }
                }

                if (hotReloadMessage.isNotEmpty()) {
                    item {
                        Text(
                            text = hotReloadMessage,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

private fun formatPercent(level: Float): String {
    return formatAdaptive(level * 100f)
}

/** 输入框用的文本：与 formatPercent 同样的自适应格式。 */
private fun percentInputText(level: Float): String {
    return formatAdaptive(level * 100f)
}

/**
 * 自适应小数位数：按 Float 精度（7 位有效数字）显示，去掉末尾多余的零，不截断。
 */
private fun formatAdaptive(value: Float): String {
    if (value == 0f) return "0"
    var s = String.format(Locale.ROOT, "%.7g", value)
    if (s.contains('E') || s.contains('e')) {
        s = java.math.BigDecimal(s).stripTrailingZeros().toPlainString()
    }
    if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
    return s
}
