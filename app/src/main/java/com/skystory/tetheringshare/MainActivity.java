package com.skystory.tetheringshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.location.LocationManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.guide.SetupGuideSite;
import com.skystory.tetheringshare.proxy.ConnectedDevice;
import com.skystory.tetheringshare.proxy.ConnectedDevices;
import com.skystory.tetheringshare.proxy.TrafficCounter;
import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.status.ShareStatus;
import com.skystory.tetheringshare.status.ShareStatusStore;
import com.skystory.tetheringshare.update.UpdateChecker;
import com.skystory.tetheringshare.update.UpdateInfo;
import com.skystory.tetheringshare.update.UpdateInstaller;
import com.skystory.tetheringshare.widget.TetheringWidgetProvider;

import java.util.List;

/** 인터넷을 공유하는 메인 화면. 공유 중에는 탭으로 QR·기기 목록을 보여준다. */
public final class MainActivity extends Activity implements ShareStatusStore.Listener {

    private static final int PERMISSION_REQUEST_CODE = 1;
    private static final long USAGE_REFRESH_INTERVAL_MS = 1_000L;
    private static final int QR_IMAGE_SIZE_PX = 800;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable usageRefresher = this::refreshUsage;

    private ShareSettings shareSettings;
    private String shownGuideUrl;

    private TextView statusText;
    private TextView wifiNameText;
    private Button toggleButton;
    private View trafficSection;
    private TextView downloadedText;
    private TextView uploadedText;
    private View connectSection;
    private View idleHint;
    private Button devicesTab;
    private TextView devicesSummaryText;
    private DeviceListAdapter deviceListAdapter;

    private int appliedThemeMode;

    private final AppExitSignal.Listener exitListener = this::exitApp;

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedThemeMode != new com.skystory.tetheringshare.settings.ShareSettings(this).getThemeMode()) {
            recreate();
            return;
        }
    }

    @Override
    protected void attachBaseContext(Context baseContext) {
        appliedThemeMode = new com.skystory.tetheringshare.settings.ShareSettings(baseContext).getThemeMode();
        super.attachBaseContext(ThemeHelper.applyTheme(baseContext));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        shareSettings = new ShareSettings(this);
        AppExitSignal.setListener(exitListener);

        statusText = findViewById(R.id.status_text);
        wifiNameText = findViewById(R.id.wifi_name_text);
        toggleButton = findViewById(R.id.toggle_button);
        trafficSection = findViewById(R.id.traffic_section);
        downloadedText = findViewById(R.id.downloaded_text);
        uploadedText = findViewById(R.id.uploaded_text);
        connectSection = findViewById(R.id.connect_section);
        idleHint = findViewById(R.id.idle_hint);
        devicesTab = findViewById(R.id.devices_tab);
        devicesSummaryText = findViewById(R.id.devices_summary_text);

        deviceListAdapter = new DeviceListAdapter(this, new com.skystory.tetheringshare.settings.DeviceAccessStore(this));
        ListView deviceList = findViewById(R.id.device_list);
        deviceList.setAdapter(deviceListAdapter);
        setUpTabs();

        toggleButton.setOnClickListener(clickedView -> toggleSharing());
        findViewById(R.id.settings_top_button).setOnClickListener(clickedView ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.stats_top_button).setOnClickListener(clickedView ->
                startActivity(new Intent(this, StatsActivity.class)));
        findViewById(R.id.receive_top_button).setOnClickListener(clickedView ->
                startActivity(new Intent(this, ReceiveActivity.class)));
        findViewById(R.id.exit_button).setOnClickListener(clickedView -> exitApp());
        findViewById(R.id.preview_guide_button).setOnClickListener(clickedView -> openGuidePage());

        if (savedInstanceState == null) {
            maybeAutoStart();
            // 지난번 설치 파일을 지우고(자동 삭제), 새 버전이 있으면 안내한다.
            UpdateInstaller.deleteLeftoverApk(this);
            new UpdateChecker(this).checkInBackground(this::promptUpdateIfAvailable);
        }
    }

    private void promptUpdateIfAvailable(UpdateInfo availableUpdate) {
        if (availableUpdate == null || isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.update_available_title)
                .setMessage(getString(R.string.update_available_message, availableUpdate.versionName))
                .setPositiveButton(R.string.update_now, (dialog, which) ->
                        new UpdateInstaller(this).downloadAndInstall(availableUpdate.apkDownloadUrl))
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ShareStatusStore.addListener(this);
        wifiNameText.setText(getString(R.string.wifi_name, shareSettings.getNetworkName()));
        refreshUsage();
    }

    @Override
    protected void onStop() {
        mainHandler.removeCallbacks(usageRefresher);
        ShareStatusStore.removeListener(this);
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != PERMISSION_REQUEST_CODE) {
            return;
        }
        if (SharePermissions.canCreateHotspot(this)) {
            // 권한이 생겼으므로 위젯의 전원 버튼이 바로 동작하도록 갱신한다.
            TetheringWidgetProvider.refreshAll(this, ShareStatusStore.getStatus());
            startSharing();
        } else {
            showMessage(R.string.message_permission_needed);
        }
    }

    @Override
    public void onShareStatusChanged(ShareStatus shareStatus) {
        boolean isRunning = shareStatus.phase == ShareStatus.Phase.RUNNING;
        boolean isActive = shareStatus.isActive();

        statusText.setText(StatusText.describe(this, shareStatus));
        toggleButton.setText(isActive ? R.string.action_stop : R.string.action_start);
        trafficSection.setVisibility(isRunning ? View.VISIBLE : View.GONE);
        connectSection.setVisibility(isRunning ? View.VISIBLE : View.GONE);
        idleHint.setVisibility(isActive ? View.GONE : View.VISIBLE);

        if (isRunning) {
            showConnectGuide(SetupGuideSite.buildGuideUrl(shareStatus.proxyHost, ShareSettings.PROXY_PORT));
        } else {
            shownGuideUrl = null;
        }
    }

    /** 자동 시작이 켜져 있고 바로 시작할 수 있을 때만 조용히 공유를 시작한다. */
    private void maybeAutoStart() {
        boolean canStartNow = shareSettings.isAutoStartEnabled()
                && !ShareStatusStore.getStatus().isActive()
                && SharePermissions.canCreateHotspot(this)
                && getSystemService(WifiManager.class).isWifiEnabled()
                && !isLocationNeededButOff();
        if (canStartNow) {
            startForegroundService(TetheringShareService.createStartIntent(this));
        }
    }

    private void setUpTabs() {
        int[] tabIds = {R.id.wifi_tab, R.id.guide_tab, R.id.devices_tab};
        for (int tabId : tabIds) {
            findViewById(tabId).setOnClickListener(clickedTab -> selectTab(clickedTab.getId()));
        }
        selectTab(R.id.wifi_tab);
    }

    private void selectTab(int selectedTabId) {
        showTab(R.id.wifi_tab, R.id.wifi_panel, selectedTabId);
        showTab(R.id.guide_tab, R.id.guide_panel, selectedTabId);
        showTab(R.id.devices_tab, R.id.devices_panel, selectedTabId);
    }

    private void showTab(int tabId, int panelId, int selectedTabId) {
        boolean isSelected = tabId == selectedTabId;
        findViewById(tabId).setSelected(isSelected);
        findViewById(panelId).setVisibility(isSelected ? View.VISIBLE : View.GONE);
    }

    private void toggleSharing() {
        if (ShareStatusStore.getStatus().isActive()) {
            startForegroundService(TetheringShareService.createStopIntent(this));
        } else {
            startSharing();
        }
    }

    private void startSharing() {
        if (!SharePermissions.canCreateHotspot(this)) {
            requestPermissions(SharePermissions.listToRequest(), PERMISSION_REQUEST_CODE);
            return;
        }
        if (!getSystemService(WifiManager.class).isWifiEnabled()) {
            showMessage(R.string.message_turn_on_wifi);
            startActivity(new Intent(Settings.Panel.ACTION_WIFI));
            return;
        }
        if (isLocationNeededButOff()) {
            showMessage(R.string.message_turn_on_location);
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            return;
        }
        startForegroundService(TetheringShareService.createStartIntent(this));
        askBatteryExemptionOnce();
    }

    /** 배터리 최적화 예외를 처음 한 번만 권한다. */
    private void askBatteryExemptionOnce() {
        boolean isAlreadyExempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        if (isAlreadyExempt || shareSettings.wasBatteryExemptionAsked()) {
            return;
        }
        shareSettings.markBatteryExemptionAsked();
        new AlertDialog.Builder(this)
                .setTitle(R.string.battery_title)
                .setMessage(R.string.battery_message)
                .setPositiveButton(R.string.battery_allow, (dialog, which) -> openBatteryExemptionRequest())
                .setNegativeButton(R.string.battery_later, null)
                .show();
    }

    private void openBatteryExemptionRequest() {
        Uri ownPackageUri = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, ownPackageUri));
        } catch (ActivityNotFoundException requestScreenMissing) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ownPackageUri));
        }
    }

    /** 안드로이드 12 이하는 위치가 꺼져 있으면 핫스팟 정보를 읽을 수 없다. */
    private boolean isLocationNeededButOff() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && !getSystemService(LocationManager.class).isLocationEnabled();
    }

    private void showConnectGuide(String guideUrl) {
        if (guideUrl.equals(shownGuideUrl)) {
            return;
        }
        shownGuideUrl = guideUrl;

        String networkName = shareSettings.getNetworkName();
        String passphrase = shareSettings.getPassphrase();

        ImageView wifiQrImage = findViewById(R.id.wifi_qr_image);
        wifiQrImage.setImageBitmap(QrCodeImage.create(
                QrCodeImage.buildWifiContent(networkName, passphrase), QR_IMAGE_SIZE_PX));
        ImageView guideQrImage = findViewById(R.id.guide_qr_image);
        guideQrImage.setImageBitmap(QrCodeImage.create(guideUrl, QR_IMAGE_SIZE_PX));

        TextView wifiInfoText = findViewById(R.id.wifi_info_text);
        wifiInfoText.setText(getString(R.string.wifi_info, networkName, passphrase));
        TextView guideUrlText = findViewById(R.id.guide_url_text);
        guideUrlText.setText(guideUrl);
    }

    private void openGuidePage() {
        if (shownGuideUrl != null) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(shownGuideUrl)));
        }
    }

    /** 데이터 사용량과 연결된 기기 목록을 1초마다 새로 보여준다. */
    private void refreshUsage() {
        ShareStatus shareStatus = ShareStatusStore.getStatus();
        ConnectedDevices connectedDevices = ShareStatusStore.getConnectedDevices();
        TrafficCounter totalTraffic = connectedDevices.getTotalTraffic();
        downloadedText.setText(Formatter.formatFileSize(this, totalTraffic.getDownloadedBytes()));
        uploadedText.setText(Formatter.formatFileSize(this, totalTraffic.getUploadedBytes()));

        int connectedDeviceCount = shareStatus.connectedDeviceCount;
        List<ConnectedDevice> knownDevices = connectedDevices.listMostRecent(connectedDeviceCount);
        deviceListAdapter.showDevices(knownDevices);
        devicesTab.setText(getString(R.string.tab_devices, connectedDeviceCount));
        devicesSummaryText.setText(describeDevices(connectedDeviceCount, knownDevices.size()));

        mainHandler.postDelayed(usageRefresher, USAGE_REFRESH_INTERVAL_MS);
    }

    private String describeDevices(int connectedDeviceCount, int knownDeviceCount) {
        if (connectedDeviceCount == 0) {
            return getString(R.string.devices_none);
        }
        int unknownDeviceCount = connectedDeviceCount - knownDeviceCount;
        return unknownDeviceCount > 0
                ? getString(R.string.devices_some_unknown, unknownDeviceCount)
                : getString(R.string.devices_all_known);
    }

    @Override
    protected void onDestroy() {
        AppExitSignal.clearListener(exitListener);
        super.onDestroy();
    }

    /** 공유를 멈추고 앱을 완전히 닫는다. */
    private void exitApp() {
        if (ShareStatusStore.getStatus().isActive()) {
            startForegroundService(TetheringShareService.createStopIntent(this));
        }
        finishAndRemoveTask();
    }

    private void showMessage(int messageResource) {
        Toast.makeText(this, messageResource, Toast.LENGTH_LONG).show();
    }
}
