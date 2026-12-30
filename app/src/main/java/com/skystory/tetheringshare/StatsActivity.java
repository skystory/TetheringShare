package com.skystory.tetheringshare;

import android.content.Context;
import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.skystory.tetheringshare.stats.UsageStatsStore;
import com.skystory.tetheringshare.stats.UsageStatsStore.DeviceUsage;
import com.skystory.tetheringshare.stats.UsageStatsStore.PeriodSummary;

import java.util.List;

/** 초기화 일자 이후의 전체·기기별 데이터 사용량을 그래프와 목록으로 보여준다. */
public final class StatsActivity extends Activity {

    private static final long REFRESH_INTERVAL_MS = 2_000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = this::refresh;

    private UsageStatsStore usageStats;

    private TextView periodText;
    private TextView totalDownloadText;
    private TextView totalUploadText;
    private UsageBarChartView barChart;
    private TextView emptyText;
    private LinearLayout deviceListContainer;
    private TextView historyTitle;
    private LinearLayout historyContainer;

    private int appliedThemeMode;

    @Override
    protected void attachBaseContext(Context baseContext) {
        appliedThemeMode = new com.skystory.tetheringshare.settings.ShareSettings(baseContext).getThemeMode();
        super.attachBaseContext(ThemeHelper.applyTheme(baseContext));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_stats);
        usageStats = new UsageStatsStore(this);

        periodText = findViewById(R.id.period_text);
        totalDownloadText = findViewById(R.id.total_download_text);
        totalUploadText = findViewById(R.id.total_upload_text);
        barChart = findViewById(R.id.usage_bar_chart);
        emptyText = findViewById(R.id.empty_text);
        deviceListContainer = findViewById(R.id.device_list_container);
        historyTitle = findViewById(R.id.history_title);
        historyContainer = findViewById(R.id.history_container);

        findViewById(R.id.back_button).setOnClickListener(clickedView -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedThemeMode != new com.skystory.tetheringshare.settings.ShareSettings(this).getThemeMode()) {
            recreate();
            return;
        }
        refresh();
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(refresher);
        super.onPause();
    }

    private void refresh() {
        usageStats.maybeRollover();

        periodText.setText(getString(R.string.stats_period,
                DateUtils.formatDateTime(this, usageStats.getPeriodStart(),
                        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_NUMERIC_DATE)));
        totalDownloadText.setText(Formatter.formatFileSize(this, usageStats.getTotalDownloaded()));
        totalUploadText.setText(Formatter.formatFileSize(this, usageStats.getTotalUploaded()));

        List<DeviceUsage> devices = usageStats.listDevices();
        boolean hasData = !devices.isEmpty();
        emptyText.setVisibility(hasData ? View.GONE : View.VISIBLE);
        barChart.setVisibility(hasData ? View.VISIBLE : View.GONE);
        barChart.setDevices(devices);
        showDeviceList(devices);
        showHistory();

        mainHandler.postDelayed(refresher, REFRESH_INTERVAL_MS);
    }

    private void showHistory() {
        List<PeriodSummary> history = usageStats.listHistory();
        historyTitle.setVisibility(history.isEmpty() ? View.GONE : View.VISIBLE);
        historyContainer.removeAllViews();
        for (PeriodSummary period : history) {
            View row = getLayoutInflater().inflate(R.layout.item_usage_device, historyContainer, false);
            ((TextView) row.findViewById(R.id.device_name_text)).setText(getString(R.string.stats_history_entry,
                    formatDate(period.startMs), formatDate(period.endMs)));
            ((TextView) row.findViewById(R.id.device_total_text)).setText(
                    Formatter.formatFileSize(this, period.getTotalBytes()));
            ((TextView) row.findViewById(R.id.device_detail_text)).setText(getString(R.string.device_traffic,
                    Formatter.formatShortFileSize(this, period.downloadedBytes),
                    Formatter.formatShortFileSize(this, period.uploadedBytes)));
            historyContainer.addView(row);
        }
    }

    private CharSequence formatDate(long timeMs) {
        return DateUtils.formatDateTime(this, timeMs,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_NUMERIC_DATE);
    }

    private void showDeviceList(List<DeviceUsage> devices) {
        deviceListContainer.removeAllViews();
        for (DeviceUsage device : devices) {
            View deviceRow = getLayoutInflater().inflate(
                    R.layout.item_usage_device, deviceListContainer, false);
            ((TextView) deviceRow.findViewById(R.id.device_name_text)).setText(device.name);
            ((TextView) deviceRow.findViewById(R.id.device_total_text)).setText(
                    Formatter.formatFileSize(this, device.getTotalBytes()));
            ((TextView) deviceRow.findViewById(R.id.device_detail_text)).setText(getString(
                    R.string.device_traffic,
                    Formatter.formatShortFileSize(this, device.downloadedBytes),
                    Formatter.formatShortFileSize(this, device.uploadedBytes)));
            deviceListContainer.addView(deviceRow);
        }
    }
}
