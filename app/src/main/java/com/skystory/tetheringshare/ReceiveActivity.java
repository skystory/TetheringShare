package com.skystory.tetheringshare;

import android.content.Context;
import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.skystory.tetheringshare.receive.InternetReceiveService;
import com.skystory.tetheringshare.receive.ReceiveStatus;
import com.skystory.tetheringshare.status.ShareStatusStore;

/** 다른 휴대폰이 공유한 인터넷을 받는 별도 화면. QR 링크로도 열린다. */
public final class ReceiveActivity extends Activity implements ReceiveStatus.Listener {

    private static final int VPN_CONSENT_REQUEST_CODE = 1;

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

        // QR 링크(tetheringshare://receive)로 열렸으면 바로 시작한다.
        boolean openedByLink = getIntent().getData() != null;
        if (savedInstanceState == null && openedByLink && !ReceiveStatus.getCurrent().isActive()) {
            startReceiving();
        }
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

    private void toggleReceiving() {
        if (ReceiveStatus.getCurrent().isActive()) {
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
