package com.skystory.tetheringshare;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.receive.InternetReceiveService;
import com.skystory.tetheringshare.status.ShareStatusStore;
import com.skystory.tetheringshare.tunnel.ReceiveStatus;

/** 다른 휴대폰이 공유한 인터넷을 받는 별도 화면. QR 링크로도 열린다. */
public final class ReceiveActivity extends Activity implements ReceiveStatus.Listener {

    private static final int VPN_CONSENT_REQUEST_CODE = 1;
    private static final int NOTIFICATION_PERMISSION_REQUEST_CODE = 2;

    private TextView statusText;
    private Button receiveButton;

    private int appliedThemeMode;

    @Override
    protected void attachBaseContext(Context baseContext) {
        appliedThemeMode = new com.skystory.tetheringshare.settings.ShareSettings(baseContext).getThemeMode();
        super.attachBaseContext(ThemeHelper.applyTheme(baseContext));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_receive);

        statusText = findViewById(R.id.receive_status_text);
        receiveButton = findViewById(R.id.receive_button);
        receiveButton.setOnClickListener(clickedView -> toggleReceiving());
        findViewById(R.id.back_button).setOnClickListener(clickedView -> finish());

        // 화면을 돌리는 등으로 다시 만들어질 때는 처음에 한 일을 반복하지 않는다.
        if (savedInstanceState == null && !startReceivingIfOpenedByLink(getIntent())) {
            requestNotificationPermission();
        }
    }

    /** 앱이 이미 떠 있을 때 링크를 열면 호출된다. */
    @Override
    protected void onNewIntent(Intent newIntent) {
        super.onNewIntent(newIntent);
        startReceivingIfOpenedByLink(newIntent);
    }

    /** QR 링크(tetheringshare://receive)로 열렸으면 바로 시작한다. */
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
    }

    @Override
    protected void onStop() {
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
            statusText.setText(R.string.receive_idle);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent resultData) {
        super.onActivityResult(requestCode, resultCode, resultData);
        if (requestCode != VPN_CONSENT_REQUEST_CODE) {
            return;
        }
        if (resultCode == RESULT_OK) {
            startForegroundService(InternetReceiveService.createStartIntent(this));
        } else {
            showMessage(R.string.message_vpn_permission_needed);
        }
    }

    /** 연결 상태와 끊김을 알림으로 보여주려면 안드로이드 13부터 권한이 필요하다. 거절해도 받기는 된다. */
    private void requestNotificationPermission() {
        boolean isNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        if (isNeeded) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST_CODE);
        }
    }

    private void toggleReceiving() {
        if (ReceiveStatus.getCurrent().isActive()) {
            // 서비스가 실제로 멈추기 전에 먼저 화면으로 반응을 보여준다.
            receiveButton.setEnabled(false);
            receiveButton.setText(R.string.action_stopping);
            statusText.setText(R.string.receive_stopping);
            startForegroundService(InternetReceiveService.createStopIntent(this));
        } else {
            startReceiving();
        }
    }

    private void startReceiving() {
        if (ShareStatusStore.getStatus().isActive()) {
            showMessage(R.string.message_stop_sharing_first);
            return;
        }
        // 처음 한 번은 안드로이드가 VPN 연결 허용 여부를 묻는다.
        Intent vpnConsentIntent = VpnService.prepare(this);
        if (vpnConsentIntent == null) {
            startForegroundService(InternetReceiveService.createStartIntent(this));
        } else {
            startActivityForResult(vpnConsentIntent, VPN_CONSENT_REQUEST_CODE);
        }
    }

    private void showMessage(int messageResource) {
        Toast.makeText(this, messageResource, Toast.LENGTH_LONG).show();
    }
}
