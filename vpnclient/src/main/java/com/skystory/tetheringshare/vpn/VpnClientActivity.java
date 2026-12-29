package com.skystory.tetheringshare.vpn;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.vpn.net.TrafficCounter;

/** 테더링쉐어VPN 메인 화면: 사용량·현재 Wi-Fi 표시와 '인터넷 받기' 버튼. */
public final class VpnClientActivity extends Activity implements ClientState.Listener {

    private static final int VPN_CONSENT_REQUEST_CODE = 1;
    private static final int LOCATION_PERMISSION_REQUEST_CODE = 2;
    private static final long REFRESH_INTERVAL_MS = 1_000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = this::refresh;

    private TextView statusText;
    private TextView wifiText;
    private TextView downloadedText;
    private TextView uploadedText;
    private Button receiveButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vpn_client);

        statusText = findViewById(R.id.status_text);
        wifiText = findViewById(R.id.wifi_text);
        downloadedText = findViewById(R.id.downloaded_text);
        uploadedText = findViewById(R.id.uploaded_text);
        receiveButton = findViewById(R.id.receive_button);
        receiveButton.setOnClickListener(clickedView -> toggleReceiving());

        // Wi-Fi 이름(SSID)을 보여주려면 위치 권한이 필요하다.
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, LOCATION_PERMISSION_REQUEST_CODE);
        }

        // 설정 안내 링크(tetheringsharevpn://receive)로 열렸으면 바로 시작한다.
        boolean openedByLink = getIntent().getData() != null;
        if (savedInstanceState == null && openedByLink && !ClientState.getCurrent().isActive()) {
            startReceiving();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        ClientState.addListener(this);
        refresh();
    }

    @Override
    protected void onStop() {
        mainHandler.removeCallbacks(refresher);
        ClientState.removeListener(this);
        super.onStop();
    }

    @Override
    public void onStateChanged(ClientState state) {
        boolean active = state.isActive();
        receiveButton.setText(active ? R.string.action_stop_receiving : R.string.action_start_receiving);
        if (!state.message.isEmpty()) {
            statusText.setText(state.message);
        } else if (!active) {
            statusText.setText(R.string.state_idle);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VPN_CONSENT_REQUEST_CODE) {
            if (resultCode == RESULT_OK) {
                startForegroundService(VpnReceiveService.startIntent(this));
            } else {
                Toast.makeText(this, R.string.message_vpn_permission, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    private void toggleReceiving() {
        if (ClientState.getCurrent().isActive()) {
            startForegroundService(VpnReceiveService.stopIntent(this));
        } else {
            startReceiving();
        }
    }

    private void startReceiving() {
        Intent consent = VpnService.prepare(this);
        if (consent == null) {
            startForegroundService(VpnReceiveService.startIntent(this));
        } else {
            startActivityForResult(consent, VPN_CONSENT_REQUEST_CODE);
        }
    }

    private void refresh() {
        TrafficCounter counter = ClientState.getTrafficCounter();
        downloadedText.setText(Formatter.formatFileSize(this, counter.getDownloadedBytes()));
        uploadedText.setText(Formatter.formatFileSize(this, counter.getUploadedBytes()));
        wifiText.setText(getString(R.string.current_wifi, currentWifiName()));
        mainHandler.postDelayed(refresher, REFRESH_INTERVAL_MS);
    }

    /** 연결된 Wi-Fi 이름. 권한이 없거나 알 수 없으면 대체 문구. */
    private String currentWifiName() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return getString(R.string.wifi_unknown);
        }
        WifiManager wifiManager = getApplicationContext().getSystemService(WifiManager.class);
        String ssid = wifiManager.getConnectionInfo().getSSID();
        if (ssid == null || ssid.contains("unknown") || ssid.equals("<unknown ssid>")) {
            return getString(R.string.wifi_unknown);
        }
        return ssid.replace("\"", "");
    }
}
