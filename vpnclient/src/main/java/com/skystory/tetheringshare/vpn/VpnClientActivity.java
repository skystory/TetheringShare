package com.skystory.tetheringshare.vpn;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.theme.SystemThemeActivity;
import com.skystory.tetheringshare.tunnel.ReceiveStatus;
import com.skystory.tetheringshare.tunnel.ReceiveTraffic;

import java.util.ArrayList;
import java.util.List;

/** 테더링쉐어VPN 메인 화면: 사용량·현재 Wi-Fi 표시와 '인터넷 받기' 버튼. */
public final class VpnClientActivity extends SystemThemeActivity implements ReceiveStatus.Listener {

    private static final int VPN_CONSENT_REQUEST_CODE = 1;
    private static final int PERMISSION_REQUEST_CODE = 2;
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

        // 화면을 돌리는 등으로 다시 만들어질 때는 처음에 한 일을 반복하지 않는다.
        if (savedInstanceState == null && !startReceivingIfOpenedByLink(getIntent())) {
            requestMissingPermissions();
        }
    }

    /** 앱이 이미 떠 있을 때 안내 페이지의 버튼을 누르면 호출된다. */
    @Override
    protected void onNewIntent(Intent newIntent) {
        super.onNewIntent(newIntent);
        startReceivingIfOpenedByLink(newIntent);
    }

    /** 설정 안내 링크(tetheringsharevpn://receive)로 열렸으면 바로 시작한다. */
    private boolean startReceivingIfOpenedByLink(Intent openingIntent) {
        boolean shouldStart = openingIntent.getData() != null && !ReceiveStatus.getCurrent().isActive();
        if (shouldStart) {
            startReceiving();
        }
        return shouldStart;
    }

    @Override
    protected void onStart() {
        super.onStart();
        ReceiveStatus.addListener(this);
        refresh();
    }

    @Override
    protected void onStop() {
        mainHandler.removeCallbacks(refresher);
        ReceiveStatus.removeListener(this);
        super.onStop();
    }

    @Override
    public void onReceiveStatusChanged(ReceiveStatus receiveStatus) {
        boolean isReceiving = receiveStatus.isActive();
        receiveButton.setEnabled(true);
        receiveButton.setText(isReceiving ? R.string.action_stop_receiving : R.string.action_start_receiving);
        if (!receiveStatus.message.isEmpty()) {
            statusText.setText(receiveStatus.message);
        } else if (!isReceiving) {
            statusText.setText(R.string.state_idle);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VPN_CONSENT_REQUEST_CODE) {
            if (resultCode == RESULT_OK) {
                startForegroundService(VpnReceiveService.createStartIntent(this));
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

    /** 위치는 Wi-Fi 이름을, 알림은 연결 상태를 보여주는 데 쓴다. 거절해도 받기는 된다. */
    private void requestMissingPermissions() {
        List<String> missingPermissions = new ArrayList<>();
        // 안드로이드 12부터는 정확한 위치를 대략적인 위치와 함께 요청해야 창이 뜬다.
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            missingPermissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
            missingPermissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            missingPermissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missingPermissions.isEmpty()) {
            requestPermissions(missingPermissions.toArray(new String[0]), PERMISSION_REQUEST_CODE);
        }
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void toggleReceiving() {
        if (ReceiveStatus.getCurrent().isActive()) {
            // 서비스가 실제로 멈추기 전에 먼저 화면으로 반응을 보여준다.
            receiveButton.setEnabled(false);
            receiveButton.setText(R.string.action_stopping);
            statusText.setText(R.string.state_stopping);
            startForegroundService(VpnReceiveService.createStopIntent(this));
        } else {
            startReceiving();
        }
    }

    private void startReceiving() {
        Intent consent = VpnService.prepare(this);
        if (consent == null) {
            startForegroundService(VpnReceiveService.createStartIntent(this));
        } else {
            startActivityForResult(consent, VPN_CONSENT_REQUEST_CODE);
        }
    }

    private void refresh() {
        ReceiveTraffic receiveTraffic = ReceiveStatus.getTraffic();
        downloadedText.setText(Formatter.formatFileSize(this, receiveTraffic.getDownloadedBytes()));
        uploadedText.setText(Formatter.formatFileSize(this, receiveTraffic.getUploadedBytes()));
        wifiText.setText(getString(R.string.current_wifi, currentWifiName()));
        mainHandler.removeCallbacks(refresher);
        mainHandler.postDelayed(refresher, REFRESH_INTERVAL_MS);
    }

    /** 연결된 Wi-Fi 이름. 권한이 없거나 알 수 없으면 대체 문구. */
    private String currentWifiName() {
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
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
