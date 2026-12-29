package com.skystory.tetheringshare.receive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.system.OsConstants;

import com.skystory.tetheringshare.MainActivity;
import com.skystory.tetheringshare.R;
import com.skystory.tetheringshare.proxy.PortForwarder;
import com.skystory.tetheringshare.settings.ShareSettings;

import java.io.IOException;

/**
 * 접속한 휴대폰에서 프록시를 자동으로 적용하는 서비스.
 * 일반 앱은 Wi-Fi의 프록시 설정을 바꿀 수 없으므로, VPN에 프록시 주소를 붙여 같은 효과를 낸다.
 */
public final class InternetReceiveService extends VpnService {

    private static final String ACTION_START = "com.skystory.tetheringshare.action.START_RECEIVING";
    private static final String ACTION_STOP = "com.skystory.tetheringshare.action.STOP_RECEIVING";

    private static final String NOTIFICATION_CHANNEL_ID = "receiving_status";
    private static final int NOTIFICATION_ID = 2;

    /** VPN을 만들려면 주소가 하나 필요하다. 실제 통신에는 쓰이지 않는다. */
    private static final String TUNNEL_ADDRESS = "10.111.222.1";
    private static final int TUNNEL_PREFIX_LENGTH = 32;

    private static final long SEARCH_TIMEOUT_MS = 20_000L;
    private static final long SEARCH_RETRY_DELAY_MS = 2_000L;

    /** 연결 상태는 모두 이 스레드에서만 바꾼다. */
    private HandlerThread workThread;
    private Handler workHandler;
    private ConnectivityManager connectivityManager;

    private boolean isReceiving;
    private SharingPhone sharingPhone;
    private PortForwarder portForwarder;
    private ParcelFileDescriptor tunnel;

    private final Runnable searchTimeout = () -> finishReceiving(getString(R.string.receive_wifi_not_found));

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network wifiNetwork, LinkProperties wifiProperties) {
            SharingPhone foundPhone = SharingPhone.fromWifi(wifiNetwork, wifiProperties);
            if (foundPhone != null) {
                connectTo(foundPhone);
            }
        }

        @Override
        public void onLost(Network lostNetwork) {
            if (sharingPhone != null && lostNetwork.equals(sharingPhone.wifiNetwork)) {
                finishReceiving(getString(R.string.receive_wifi_lost));
            }
        }
    };

    public static Intent createStartIntent(Context context) {
        return new Intent(context, InternetReceiveService.class).setAction(ACTION_START);
    }

    public static Intent createStopIntent(Context context) {
        return new Intent(context, InternetReceiveService.class).setAction(ACTION_STOP);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        workThread = new HandlerThread("internet-receive");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());
        connectivityManager = getSystemService(ConnectivityManager.class);

        NotificationChannel receivingChannel = new NotificationChannel(
                NOTIFICATION_CHANNEL_ID, getString(R.string.receive_channel_name), NotificationManager.IMPORTANCE_LOW);
        receivingChannel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(receivingChannel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);

        boolean shouldStop = intent != null && ACTION_STOP.equals(intent.getAction());
        workHandler.post(shouldStop ? () -> finishReceiving("") : this::startReceiving);
        return START_NOT_STICKY;
    }

    /** 사용자가 다른 VPN을 켜거나 시스템 설정에서 VPN을 끊으면 호출된다. */
    @Override
    public void onRevoke() {
        workHandler.post(() -> finishReceiving(getString(R.string.receive_vpn_revoked)));
    }

    @Override
    public void onDestroy() {
        workHandler.post(() -> {
            if (isReceiving) {
                releaseConnection();
                ReceiveStatus.update(ReceiveStatus.Phase.STOPPED, "");
            }
            workThread.quitSafely();
        });
        super.onDestroy();
    }

    private void startReceiving() {
        if (isReceiving) {
            return;
        }
        isReceiving = true;
        ReceiveStatus.update(ReceiveStatus.Phase.CONNECTING, getString(R.string.receive_searching));
        workHandler.postDelayed(searchTimeout, SEARCH_TIMEOUT_MS);

        NetworkRequest wifiRequest = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        connectivityManager.requestNetwork(wifiRequest, wifiCallback, workHandler);
    }

    private void connectTo(SharingPhone foundPhone) {
        if (!isReceiving || tunnel != null) {
            return;
        }
        if (!foundPhone.isRunningTetheringShare(readOwnDeviceName())) {
            workHandler.postDelayed(() -> connectTo(foundPhone), SEARCH_RETRY_DELAY_MS);
            return;
        }

        try {
            portForwarder = new PortForwarder(foundPhone.proxyHost, ShareSettings.PROXY_PORT,
                    (proxyHost, proxyPort) -> foundPhone.connect());
            portForwarder.start();
            tunnel = openTunnel(foundPhone, portForwarder.getLocalPort());
        } catch (IOException | PackageManager.NameNotFoundException | IllegalStateException openFailure) {
            tunnel = null;
        }
        if (tunnel == null) {
            finishReceiving(getString(R.string.receive_vpn_failed));
            return;
        }
        sharingPhone = foundPhone;
        workHandler.removeCallbacks(searchTimeout);
        ReceiveStatus.update(ReceiveStatus.Phase.CONNECTED, getString(R.string.receive_connected));
    }

    /**
     * 경로를 추가하지 않아 패킷은 VPN으로 들어오지 않는다.
     * 앱들에게 "이 프록시를 쓰라"고 알려주는 역할만 한다.
     */
    private ParcelFileDescriptor openTunnel(SharingPhone foundPhone, int localProxyPort)
            throws PackageManager.NameNotFoundException {
        PendingIntent openAppIntent = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Builder()
                .setSession(getString(R.string.app_name))
                .addAddress(TUNNEL_ADDRESS, TUNNEL_PREFIX_LENGTH)
                .allowFamily(OsConstants.AF_INET6)
                .addDisallowedApplication(getPackageName())
                .setHttpProxy(ProxyInfo.buildDirectProxy(PortForwarder.LOCAL_HOST, localProxyPort))
                .setUnderlyingNetworks(new Network[]{foundPhone.wifiNetwork})
                .setMetered(false)
                .setConfigureIntent(openAppIntent)
                .establish();
    }

    private String readOwnDeviceName() {
        String deviceName = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        return deviceName == null || deviceName.isEmpty() ? Build.MODEL : deviceName;
    }

    private void finishReceiving(String finalMessage) {
        releaseConnection();
        ReceiveStatus.update(ReceiveStatus.Phase.STOPPED, finalMessage);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releaseConnection() {
        workHandler.removeCallbacksAndMessages(null);
        if (isReceiving) {
            connectivityManager.unregisterNetworkCallback(wifiCallback);
            isReceiving = false;
        }
        if (tunnel != null) {
            try {
                tunnel.close();
            } catch (IOException ignored) {
                // 이미 닫힌 VPN이다.
            }
            tunnel = null;
        }
        if (portForwarder != null) {
            portForwarder.stop();
            portForwarder = null;
        }
        sharingPhone = null;
    }

    private Notification buildNotification() {
        PendingIntent openAppIntent = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopReceivingIntent = PendingIntent.getForegroundService(
                this, 0, createStopIntent(this), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tethering)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.receive_notification))
                .setContentIntent(openAppIntent)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.action_stop_receiving), stopReceivingIntent).build())
                .build();
    }
}
