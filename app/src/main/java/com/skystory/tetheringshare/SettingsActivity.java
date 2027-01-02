package com.skystory.tetheringshare;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

import com.skystory.tetheringshare.settings.DeviceAccessStore;
import com.skystory.tetheringshare.settings.NetworkLabelFilter;
import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.settings.ShareSettings.LabelProblem;
import com.skystory.tetheringshare.stats.UsageStatsStore;

/** 공유 설정을 보고 바꾸는 별도 화면. */
public final class SettingsActivity extends ThemedActivity {

    private static final long BYTES_PER_GIGABYTE = 1024L * 1024L * 1024L;

    private static final String STATE_SELECTED_TAB = "selected_tab";

    private ShareSettings shareSettings;
    private UsageStatsStore usageStats;
    private int shownTabId;
    private DeviceAccessStore deviceAccessStore;

    private EditText networkLabelInput;
    private TextView networkLabelWarning;
    private EditText passphraseInput;
    private Spinner frequencyBandSpinner;
    private Spinner themeModeSpinner;
    private CheckBox cellularOnlyCheckBox;
    private CheckBox autoStartCheckBox;
    private EditText resetDayInput;
    private EditText dataLimitInput;
    private EditText idleMinutesInput;
    private EditText idleExitInput;
    private EditText speedLimitInput;
    private CheckBox whitelistCheckBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        shareSettings = new ShareSettings(this);
        usageStats = new UsageStatsStore(this);
        deviceAccessStore = new DeviceAccessStore(this);

        networkLabelInput = findViewById(R.id.network_label_input);
        networkLabelWarning = findViewById(R.id.network_label_warning);
        passphraseInput = findViewById(R.id.passphrase_input);
        frequencyBandSpinner = findViewById(R.id.frequency_band_spinner);
        themeModeSpinner = findViewById(R.id.theme_mode_spinner);
        cellularOnlyCheckBox = findViewById(R.id.cellular_only_checkbox);
        autoStartCheckBox = findViewById(R.id.auto_start_checkbox);
        resetDayInput = findViewById(R.id.reset_day_input);
        dataLimitInput = findViewById(R.id.data_limit_input);
        idleMinutesInput = findViewById(R.id.idle_minutes_input);
        idleExitInput = findViewById(R.id.idle_exit_input);
        speedLimitInput = findViewById(R.id.speed_limit_input);
        whitelistCheckBox = findViewById(R.id.whitelist_checkbox);

        networkLabelInput.setText(shareSettings.getNetworkLabel());
        networkLabelInput.setFilters(new InputFilter[]{new NetworkLabelFilter(this::showLabelProblem)});
        passphraseInput.setText(shareSettings.getPassphrase());
        frequencyBandSpinner.setSelection(shareSettings.getFrequencyBand());
        themeModeSpinner.setSelection(shareSettings.getThemeMode());
        cellularOnlyCheckBox.setChecked(shareSettings.isCellularOnly());
        autoStartCheckBox.setChecked(shareSettings.isAutoStartEnabled());
        resetDayInput.setText(String.valueOf(usageStats.getResetDay()));
        dataLimitInput.setText(formatGigabytes(usageStats.getDataLimitBytes()));
        idleMinutesInput.setText(formatZeroAsBlank(shareSettings.getIdleStopMinutes()));
        idleExitInput.setText(formatZeroAsBlank(shareSettings.getIdleExitMinutes()));
        speedLimitInput.setText(formatZeroAsBlank(shareSettings.getSpeedLimitKbps()));
        whitelistCheckBox.setChecked(deviceAccessStore.isWhitelistEnabled());

        findViewById(R.id.save_button).setOnClickListener(clickedView -> saveAndClose());
        findViewById(R.id.back_button).setOnClickListener(clickedView -> finish());
        findViewById(R.id.vpn_apk_button).setOnClickListener(clickedView -> shareVpnApk());
        setUpTabs(savedInstanceState);
        showAppVersion();
    }

    private void saveAndClose() {
        String networkLabel = networkLabelInput.getText().toString().trim();
        String passphrase = passphraseInput.getText().toString();
        if (!ShareSettings.isValidNetworkLabel(networkLabel)) {
            networkLabelInput.setError(getString(R.string.error_network_label));
            return;
        }
        if (!ShareSettings.isValidPassphrase(passphrase)) {
            passphraseInput.setError(getString(R.string.error_passphrase));
            return;
        }
        int resetDay = parseInt(resetDayInput, UsageStatsStore.MIN_RESET_DAY);
        if (resetDay < UsageStatsStore.MIN_RESET_DAY || resetDay > UsageStatsStore.MAX_RESET_DAY) {
            resetDayInput.setError(getString(R.string.error_reset_day));
            return;
        }

        shareSettings.save(networkLabel, passphrase, frequencyBandSpinner.getSelectedItemPosition(),
                cellularOnlyCheckBox.isChecked(), autoStartCheckBox.isChecked(),
                parseInt(idleMinutesInput, 0), parseInt(idleExitInput, 0), parseInt(speedLimitInput, 0));
        usageStats.setResetDay(resetDay);
        usageStats.setDataLimitBytes(parseDataLimitBytes());
        deviceAccessStore.setWhitelistEnabled(whitelistCheckBox.isChecked());
        shareSettings.saveThemeMode(themeModeSpinner.getSelectedItemPosition());

        int savedMessage = ShareStatusStoreActive()
                ? R.string.settings_saved_next_time
                : R.string.settings_saved;
        Toast.makeText(this, savedMessage, Toast.LENGTH_SHORT).show();
        finish();
    }

    private boolean ShareStatusStoreActive() {
        return com.skystory.tetheringshare.status.ShareStatusStore.getStatus().isActive();
    }

    private long parseDataLimitBytes() {
        String text = dataLimitInput.getText().toString().trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return (long) (Double.parseDouble(text) * BYTES_PER_GIGABYTE);
        } catch (NumberFormatException notANumber) {
            return 0;
        }
    }

    private static int parseInt(EditText input, int valueWhenBlank) {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            return valueWhenBlank;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException notANumber) {
            return valueWhenBlank;
        }
    }

    private static String formatGigabytes(long bytes) {
        if (bytes <= 0) {
            return "";
        }
        double gigabytes = (double) bytes / BYTES_PER_GIGABYTE;
        return gigabytes == Math.floor(gigabytes)
                ? String.valueOf((long) gigabytes)
                : String.valueOf(gigabytes);
    }

    private static String formatZeroAsBlank(int value) {
        return value <= 0 ? "" : String.valueOf(value);
    }

    /** 내장된 테더링쉐어VPN 설치 파일을 꺼내 공유(보내기/저장/설치)할 수 있게 한다. */
    private void showAppVersion() {
        TextView versionText = findViewById(R.id.version_text);
        try {
            PackageInfo packageInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionText.setText(getString(R.string.version_format, packageInfo.versionName, packageInfo.versionCode));
        } catch (PackageManager.NameNotFoundException unexpected) {
            versionText.setText("");
        }
    }

    /** 테마가 바뀌어 화면을 다시 만들 때 보던 탭을 기억한다. 입력하던 값은 안드로이드가 기억한다. */
    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_SELECTED_TAB, shownTabId);
    }

    private void setUpTabs(Bundle savedInstanceState) {
        int[] tabIds = {R.id.settings_tab_wifi, R.id.settings_tab_behavior,
                R.id.settings_tab_data, R.id.settings_tab_security, R.id.settings_tab_vpn};
        for (int tabId : tabIds) {
            findViewById(tabId).setOnClickListener(clickedTab -> selectTab(clickedTab.getId()));
        }
        selectTab(savedInstanceState == null
                ? R.id.settings_tab_wifi
                : savedInstanceState.getInt(STATE_SELECTED_TAB, R.id.settings_tab_wifi));
    }

    private void selectTab(int selectedTabId) {
        shownTabId = selectedTabId;
        showPanel(R.id.settings_tab_wifi, R.id.panel_wifi, selectedTabId);
        showPanel(R.id.settings_tab_behavior, R.id.panel_behavior, selectedTabId);
        showPanel(R.id.settings_tab_data, R.id.panel_data, selectedTabId);
        showPanel(R.id.settings_tab_security, R.id.panel_security, selectedTabId);
        showPanel(R.id.settings_tab_vpn, R.id.panel_vpn, selectedTabId);
    }

    private void showPanel(int tabId, int panelId, int selectedTabId) {
        boolean selected = tabId == selectedTabId;
        findViewById(tabId).setSelected(selected);
        findViewById(panelId).setVisibility(selected ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private void shareVpnApk() {
        File apkFile = new File(getCacheDir(), "TetheringShareVPN.apk");
        try (InputStream input = getAssets().open("tetheringshare-vpn.apk");
             FileOutputStream output = new FileOutputStream(apkFile)) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        } catch (IOException extractFailed) {
            Toast.makeText(this, R.string.vpn_apk_failed, Toast.LENGTH_LONG).show();
            return;
        }
        Uri apkUri = UpdateFileProvider.uriFor(this, apkFile);
        Intent shareIntent = new Intent(Intent.ACTION_SEND)
                .setType("application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_STREAM, apkUri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(shareIntent, getString(R.string.action_get_vpn_apk)));
    }

    private void showLabelProblem(LabelProblem labelProblem) {
        if (labelProblem == LabelProblem.NONE) {
            networkLabelWarning.setVisibility(View.GONE);
            return;
        }
        networkLabelWarning.setText(labelProblem == LabelProblem.BAD_START
                ? R.string.warning_label_start
                : R.string.warning_label_length);
        networkLabelWarning.setVisibility(View.VISIBLE);
    }
}
