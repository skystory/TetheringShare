package com.skystory.tetheringshare;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.settings.DeviceAccessStore;
import com.skystory.tetheringshare.settings.NetworkLabelFilter;
import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.settings.ShareSettings.LabelProblem;
import com.skystory.tetheringshare.stats.UsageStatsStore;

/** 공유 설정을 보고 바꾸는 별도 화면. */
public final class SettingsActivity extends Activity {

    private static final long BYTES_PER_GIGABYTE = 1024L * 1024L * 1024L;

    private ShareSettings shareSettings;
    private UsageStatsStore usageStats;
    private DeviceAccessStore deviceAccessStore;

    private EditText networkLabelInput;
    private TextView networkLabelWarning;
    private EditText passphraseInput;
    private Spinner frequencyBandSpinner;
    private CheckBox cellularOnlyCheckBox;
    private CheckBox autoStartCheckBox;
    private EditText resetDayInput;
    private EditText dataLimitInput;
    private EditText idleMinutesInput;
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
        cellularOnlyCheckBox = findViewById(R.id.cellular_only_checkbox);
        autoStartCheckBox = findViewById(R.id.auto_start_checkbox);
        resetDayInput = findViewById(R.id.reset_day_input);
        dataLimitInput = findViewById(R.id.data_limit_input);
        idleMinutesInput = findViewById(R.id.idle_minutes_input);
        speedLimitInput = findViewById(R.id.speed_limit_input);
        whitelistCheckBox = findViewById(R.id.whitelist_checkbox);

        networkLabelInput.setText(shareSettings.getNetworkLabel());
        networkLabelInput.setFilters(new InputFilter[]{new NetworkLabelFilter(this::showLabelProblem)});
        passphraseInput.setText(shareSettings.getPassphrase());
        frequencyBandSpinner.setSelection(shareSettings.getFrequencyBand());
        cellularOnlyCheckBox.setChecked(shareSettings.isCellularOnly());
        autoStartCheckBox.setChecked(shareSettings.isAutoStartEnabled());
        resetDayInput.setText(String.valueOf(usageStats.getResetDay()));
        dataLimitInput.setText(formatGigabytes(usageStats.getDataLimitBytes()));
        idleMinutesInput.setText(formatZeroAsBlank(shareSettings.getIdleStopMinutes()));
        speedLimitInput.setText(formatZeroAsBlank(shareSettings.getSpeedLimitKbps()));
        whitelistCheckBox.setChecked(deviceAccessStore.isWhitelistEnabled());

        findViewById(R.id.save_button).setOnClickListener(clickedView -> saveAndClose());
        findViewById(R.id.back_button).setOnClickListener(clickedView -> finish());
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
                parseInt(idleMinutesInput, 0), parseInt(speedLimitInput, 0));
        usageStats.setResetDay(resetDay);
        usageStats.setDataLimitBytes(parseDataLimitBytes());
        deviceAccessStore.setWhitelistEnabled(whitelistCheckBox.isChecked());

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
