package xyz.cirno.pseudodcdimming;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

import io.github.libxposed.service.XposedServiceHelper;

@SuppressLint("ViewTag")
public class SettingsActivity extends Activity {
    private static final String TAG = "SettingsActivity";
    private static final String PREF_GROUP = "config";

    private static final int ERROR_NO_PREFS = 0x1;
    private static final int ERROR_SERVICE_NOT_FOUND = 0x2;
    private static final int ERROR_VERSION_MISMATCH = 0x4;

    private IBacklightOverrideService service;
    private IBacklightOverrideStateListener listener;
    private android.content.SharedPreferences remotePrefs;
    private io.github.libxposed.service.XposedService xposedService;
    private boolean serviceConnected = false;

    private BacklightRequest requestBacklight = BacklightRequest.INVALID;
    private BacklightRequest overrideBacklight = BacklightRequest.INVALID;
    private float gain = 1.0f;

    private long lastNotificationTime = 0;
    private long lastUpdatedNotificationTime = 0;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // UI 控件
    private View errorBanner;
    private TextView errorTitle;
    private TextView errorMessage;
    private ViewGroup content;
    private android.widget.Switch enableSwitch;
    private TextView minimumBrightnessText;
    private TextView minimumBrightnessSummary;
    private android.widget.Switch gainTwiceSwitch;
    private TextView requestSummary;
    private TextView overrideSummary;
    private TextView gainSummary;
    private TextView hotReloadSummary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        showWallpaperBehind();
        setContentView(R.layout.settings_activity);

        errorBanner = findViewById(R.id.errorBanner);
        errorTitle = findViewById(R.id.errorTitle);
        errorMessage = findViewById(R.id.errorMessage);
        content = findViewById(R.id.content);
        applyWindowInsets();

        buildUi();

        service = ServiceDiscovery.getService();
        getRemotePreferences();

        listener = new IBacklightOverrideStateListener.Stub() {
            @Override
            public void onBacklightUpdated(BacklightRequest request, BacklightRequest override, float g) {
                lastNotificationTime = SystemClock.uptimeMillis();
                requestBacklight = request;
                overrideBacklight = override;
                gain = g;
            }
        };

        checkErrors();
        refreshFromService();
    }

    // 通过 libxposed service 拿到可写的远程偏好（与 system_server 同源）
    private void getRemotePreferences() {
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(io.github.libxposed.service.XposedService s) {
                    xposedService = s;
                    remotePrefs = s.getRemotePreferences(PREF_GROUP);
                    runOnUiThread(() -> {
                        serviceConnected = true;
                        checkErrors();
                        refreshFromService();
                    });
                }

                @Override
                public void onServiceDied(io.github.libxposed.service.XposedService s) {
                    serviceConnected = false;
                    xposedService = null;
                    remotePrefs = null;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 让窗口透出设备桌面壁纸（MIUIx 设置页观感）。
     * 需要 windowIsTranslucent + 半透明背景，否则壁纸会被窗口背景遮住。
     */
    private void showWallpaperBehind() {
        final var window = getWindow();
        // FLAG_SHOW_WALLPAPER 需要窗口背景透明，壁纸才会透出
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_OPAQUE);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                android.graphics.Color.TRANSPARENT));
        // Android 12+ 跨窗口模糊（设备支持时生效；XML 里没有对应公开属性）
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                window.setBackgroundBlurRadius(dp(80));
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------- UI 构建（HyperOS / MIUIx 观感） ----------

    /**
     * targetSdk 35+ 强制 edge-to-edge，内容会绘制到状态栏与导航栏下方，
     * 这里按系统栏高度给标题和内容留出空间。
     */
    private void applyWindowInsets() {
        final View spacer = findViewById(R.id.statusBarSpacer);
        final View root = findViewById(android.R.id.content);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = 0;
            int bottom = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                final var bars = insets.getInsets(
                        android.view.WindowInsets.Type.statusBars()
                                | android.view.WindowInsets.Type.navigationBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            final var lp = spacer.getLayoutParams();
            if (lp.height != top) {
                lp.height = top;
                spacer.setLayoutParams(lp);
            }
            content.setPadding(dp(20), dp(16), dp(20), dp(24) + bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    private void buildUi() {
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(12);

        // 1. 主开关卡片
        LinearLayout enableCard = card(cardLp);
        TextView enableTitle = cardTitle(enableCard, getString(R.string.pref_enable));
        TextView enableSummary = cardSummary(enableCard, getString(R.string.pref_enable_summary));
        enableSwitch = new android.widget.Switch(this);
        enableSwitch.setChecked(remotePrefs != null && remotePrefs.getBoolean("enabled", false));
        enableSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            writePref("enabled", isChecked);
            enableSummary.setText(isChecked ? getString(R.string.pref_enable_on) : getString(R.string.pref_enable_off));
            tryApplyPref();
        });
        enableCard.addView(enableSwitch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // 2. 最低亮度卡片
        LinearLayout brightnessCard = card(cardLp);
        cardTitle(brightnessCard, getString(R.string.pref_minimum_brightness));
        minimumBrightnessText = new android.widget.EditText(this);
        minimumBrightnessText.setHint("0.00");
        minimumBrightnessText.setOnEditorActionListener((v, actionId, event) -> {
            String txt = minimumBrightnessText.getText().toString().trim();
            if (txt.isEmpty()) return true;
            try {
                float v2 = Float.parseFloat(txt) / 100.0f;
                if (v2 < 0.0f || v2 > 1.0f) {
                    Toast.makeText(this, getString(R.string.err_range), Toast.LENGTH_SHORT).show();
                    return true;
                }
                writePref("minimum_brightness", v2);
                minimumBrightnessSummary.setText(String.format(Locale.ROOT, "%.5f%%", v2 * 100));
                tryApplyPref();
            } catch (NumberFormatException e) {
                Toast.makeText(this, getString(R.string.err_number), Toast.LENGTH_SHORT).show();
            }
            return true;
        });
        minimumBrightnessSummary = cardSummary(brightnessCard, "0.00000%");
        cardRow(brightnessCard, minimumBrightnessText);

        // 3. 增益二次应用开关
        LinearLayout gainCard = card(cardLp);
        cardTitle(gainCard, getString(R.string.pref_gain_twice));
        TextView gainSummaryText = cardSummary(gainCard, getString(R.string.pref_gain_twice_summary));
        gainTwiceSwitch = new android.widget.Switch(this);
        gainTwiceSwitch.setChecked(remotePrefs != null && remotePrefs.getBoolean("gain_applied_twice", false));
        gainTwiceSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            writePref("gain_applied_twice", isChecked);
            tryApplyPref();
        });
        gainCard.addView(gainTwiceSwitch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // 4. 状态卡片
        LinearLayout statusCard = card(cardLp);
        cardTitle(statusCard, getString(R.string.pref_status));
        requestSummary = cardSummary(statusCard, getString(R.string.status_request) + ": --");
        overrideSummary = cardSummary(statusCard, getString(R.string.status_override) + ": --");
        gainSummary = cardSummary(statusCard, getString(R.string.status_gain) + ": --");

        // 5. 项目主页
        LinearLayout projectCard = card(cardLp);
        cardTitle(projectCard, getString(R.string.pref_project));
        TextView projectSummary = cardSummary(projectCard, getString(R.string.pref_project_summary));
        projectCard.setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.project_url)))));

        // 6. 热重载
        LinearLayout reloadCard = card(cardLp);
        cardTitle(reloadCard, getString(R.string.pref_hot_reload));
        hotReloadSummary = cardSummary(reloadCard, getString(R.string.pref_hot_reload_summary));
        reloadCard.setOnClickListener(v -> triggerHotReload());

        content.addView(enableCard);
        content.addView(brightnessCard);
        content.addView(gainCard);
        content.addView(statusCard);
        content.addView(projectCard);
        content.addView(reloadCard);
    }

    /** 请求框架对正在运行的目标做热重载（API 102）。 */
    private void triggerHotReload() {
        final var svc = xposedService;
        if (svc == null) {
            toast(getString(R.string.hot_reload_no_service));
            return;
        }
        try {
            final var targets = svc.getRunningTargets();
            if (targets == null || targets.isEmpty()) {
                toast(getString(R.string.hot_reload_no_target));
                return;
            }
            hotReloadSummary.setText(getString(R.string.hot_reload_running));
            int requested = 0;
            for (final var target : targets) {
                // 只对仍运行旧代码的目标请求重载
                if (target.getState() != io.github.libxposed.service.HookedTarget.State.STALE) {
                    continue;
                }
                requested++;
                final String name = target.getProcessName();
                svc.hotReloadModule(target, null, (t, result) -> runOnUiThread(() -> {
                    String text = name + ": " + result.status();
                    if (result.message() != null) {
                        text += " (" + result.message() + ")";
                    }
                    toast(text);
                    if (hotReloadSummary != null) {
                        hotReloadSummary.setText(text);
                    }
                }));
            }
            if (requested == 0) {
                toast(getString(R.string.hot_reload_up_to_date));
            }
        } catch (Throwable t) {
            toast(getString(R.string.hot_reload_failed) + ": " + t);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** 去掉小数末尾多余的零，最多保留五位小数。 */
    private static String trimZeros(double value) {
        String s = String.format(Locale.ROOT, "%.5f", value);
        if (s.contains(".")) {
            s = s.replaceAll("0+$", "");
            if (s.endsWith(".")) {
                s = s.substring(0, s.length() - 1);
            }
        }
        return s;
    }

    private LinearLayout card(ViewGroup.LayoutParams lp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(getDrawable(R.drawable.miui_card));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setLayoutParams(lp);
        return c;
    }

    private TextView cardTitle(ViewGroup card, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.miui_title_text));
        t.setTextSize(16f);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setPadding(0, 0, 0, dp(8));
        card.addView(t);
        return t;
    }

    private TextView cardSummary(ViewGroup card, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.miui_summary_text));
        t.setTextSize(13f);
        t.setPadding(0, dp(2), 0, 0);
        card.addView(t);
        return t;
    }

    private void cardRow(ViewGroup card, View child) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(child, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(row);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    // ---------- 偏好读写 ----------

    private void writePref(String key, Object value) {
        if (remotePrefs == null) return;
        android.content.SharedPreferences.Editor e = remotePrefs.edit();
        if (value instanceof Boolean) e.putBoolean(key, (Boolean) value);
        else if (value instanceof Float) e.putFloat(key, (Float) value);
        else if (value instanceof String) e.putString(key, (String) value);
        e.apply();
    }

    private void tryApplyPref() {
        if (service == null) return;
        try {
            var pref = service.getPreference();
            pref.enabled = remotePrefs.getBoolean("enabled", false);
            pref.minimumOverrideBacklightLevel = remotePrefs.getFloat("minimum_brightness", 0.0f);
            pref.duplicateApplicationWorkaround = remotePrefs.getBoolean("gain_applied_twice", false);
            service.putPreference(pref);
        } catch (RemoteException ex) {
            Toast.makeText(this, getString(R.string.err_remote), Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshFromService() {
        if (service == null) return;
        try {
            var pref = service.getPreference();
            if (enableSwitch != null) {
                enableSwitch.setOnCheckedChangeListener(null);
                enableSwitch.setChecked(pref.enabled);
                enableSwitch.setOnCheckedChangeListener(null);
            }
            if (minimumBrightnessSummary != null) {
                String s = String.format(Locale.ROOT, "%.5f%%", pref.minimumOverrideBacklightLevel * 100);
                minimumBrightnessSummary.setText(s);
                // 输入框保留有效位数，不补零，避免出现 7.98000 这种别扭显示
                minimumBrightnessText.setText(trimZeros(pref.minimumOverrideBacklightLevel * 100));
            }
            if (gainTwiceSwitch != null) {
                gainTwiceSwitch.setOnCheckedChangeListener(null);
                gainTwiceSwitch.setChecked(pref.duplicateApplicationWorkaround);
                gainTwiceSwitch.setOnCheckedChangeListener(null);
            }
        } catch (RemoteException ignored) {
        }
        updateStatus();
    }

    // ---------- 状态 ----------

    private void checkErrors() {
        int level = 0;
        if (service == null && !serviceConnected) level |= ERROR_SERVICE_NOT_FOUND;
        if (ServiceDiscovery.isVersionMismatch()) level |= ERROR_VERSION_MISMATCH;
        if (remotePrefs == null) level |= ERROR_NO_PREFS;

        if ((level & ERROR_VERSION_MISMATCH) != 0) {
            setError(R.string.version_mismatch_title, R.string.version_mismatch_message);
        } else if ((level & ERROR_SERVICE_NOT_FOUND) != 0) {
            setError(R.string.not_loaded_title, R.string.not_loaded_message);
        } else if ((level & ERROR_NO_PREFS) != 0) {
            setError(R.string.no_prefs_title, R.string.no_prefs_message);
        } else {
            errorBanner.setVisibility(View.GONE);
        }
    }

    private void setError(int titleId, int messageId) {
        errorTitle.setText(titleId);
        errorMessage.setText(messageId);
        errorBanner.setVisibility(View.VISIBLE);
    }

    private void updateStatus() {
        if (lastUpdatedNotificationTime == lastNotificationTime) return;
        if (requestBacklight == BacklightRequest.INVALID || overrideBacklight == BacklightRequest.INVALID) return;
        requestSummary.setText(getString(R.string.status_request) + ": "
                + String.format(Locale.ROOT, "%.2f%%  (%.2f cd/m²)",
                requestBacklight.backlightLevel * 100, requestBacklight.backlightNits));
        overrideSummary.setText(getString(R.string.status_override) + ": "
                + String.format(Locale.ROOT, "%.2f%%  (%.2f cd/m²)",
                overrideBacklight.backlightLevel * 100, overrideBacklight.backlightNits));
        gainSummary.setText(getString(R.string.status_gain) + ": "
                + String.format(Locale.ROOT, "%.5f", gain));
        lastUpdatedNotificationTime = lastNotificationTime;
    }

    private final Runnable statusTick = this::updateStatus;

    @Override
    protected void onResume() {
        super.onResume();
        if (service != null) {
            try {
                service.registerBacklightOverrideStateListener(listener);
                uiHandler.postDelayed(statusTick, 100);
            } catch (RemoteException e) {
            }
        }
        refreshFromService();
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(statusTick);
        if (service != null) {
            try {
                service.removeBacklightOverrideStateListener(listener);
            } catch (RemoteException ignored) {
            }
        }
    }
}
