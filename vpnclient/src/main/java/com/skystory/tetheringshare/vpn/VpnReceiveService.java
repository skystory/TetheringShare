package com.skystory.tetheringshare.vpn;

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

import com.skystory.tetheringshare.vpn.net.PortForwarder;
import com.skystory.tetheringshare.vpn.net.SharingPhone;

import java.io.IOException;

/** 테더링쉐어 Wi-Fi를 찾아 프록시에 연결하고, VPN으로 이 폰 전체에 프록시를 적용한다. */
public final class VpnReceiveService extends VpnService {

    private static final String ACTION_START = "com.skystory.tetheringshare.vpn.START";
    private static final String ACTION_STOP = "com.skystory.tetheringshare.vpn.STOP";
    private static final String CHANNEL_ID = "vpn_status";
    private static final int NOTIFICATION_ID = 1;
    private static final String TUNNEL_ADDRESS = "10.111.222.1";
    private static final int TUNNEL_PREFIX_LENGTH = 32;
    private static final long SEARCH_TIMEOUT_MS = 20_000L;
    private static final long RETRY_DELAY_MS = 2_000L;

    private HandlerThread workThread;
    private Handler workHandler;
    private ConnectivityManager connectivityManager;

    private boolean isReceiving;
    private SharingPhone sharingPhone;
    private PortForwarder portForwarder;
    private ParcelFileDescriptor tunnel;

    private final Runnable searchTimeout = () -> finish(getString(R.string.state_not_found));

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            SharingPhone found = SharingPhone.fromWifi(network, properties);
            if (found != null) {
                connectTo(found);
            }
        }

        @Override
        public void onLost(Network network) {
            if (sharingPhone != null && network.equals(sharingPhone.wifiNetwork)) {
                finish(getString(R.string.state_wifi_lost));
            }
        }
    };

    public static Intent startIntent(Context context) {
        return new Intent(context, VpnReceiveService.class).setAction(ACTION_START);
    }

    public static Intent stopIntent(Context context) {
        return new Intent(context, VpnReceiveService.class).setAction(ACTION_STOP);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        workThread = new HandlerThread("vpn-receive");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());
        connectivityManager = getSystemService(ConnectivityManager.class);

        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        boolean stop = intent != null && ACTION_STOP.equals(intent.getAction());
        workHandler.post(stop ? () -> finish("") : this::startReceiving);
        return START_NOT_STICKY;
    }

    @Override
    public void onRevoke() {
        workHandler.post(() -> finish(getString(R.string.state_vpn_revoked)));
    }

    @Override
    public void onDestroy() {
        workHandler.post(() -> {
            if (isReceiving) {
                release();
                ClientState.update(ClientState.Phase.STOPPED, "");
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
        ClientState.update(ClientState.Phase.CONNECTING, getString(R.string.state_searching));
        workHandler.postDelayed(searchTimeout, SEARCH_TIMEOUT_MS);

        NetworkRequest wifiRequest = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        connectivityManager.requestNetwork(wifiRequest, wifiCallback, workHandler);
    }

    private void connectTo(SharingPhone found) {
        if (!isReceiving || tunnel != null) {
            return;
        }
        if (!found.isRunningTetheringShare(ownDeviceName())) {
            workHandler.postDelayed(() -> connectTo(found), RETRY_DELAY_MS);
            return;
        }
        try {
            portForwarder = new PortForwarder(found.proxyHost, SharingPhone.PROXY_PORT,
                    (host, port) -> found.connect());
            portForwarder.start();
            ClientState.setTrafficCounter(portForwarder.getTrafficCounter());
            tunnel = openTunnel(found, portForwarder.getLocalPort());
        } catch (IOException | PackageManager.NameNotFoundException | IllegalStateException failure) {
            tunnel = null;
        }
        if (tunnel == null) {
            finish(getString(R.string.state_vpn_failed));
            return;
        }
        sharingPhone = found;
        workHandler.removeCallbacks(searchTimeout);
        ClientState.update(ClientState.Phase.CONNECTED, getString(R.string.state_connected));
    }

    private ParcelFileDescriptor openTunnel(SharingPhone found, int localProxyPort)
            throws PackageManager.NameNotFoundException {
        PendingIntent openApp = PendingIntent.getActivity(
                this, 0, new Intent(this, VpnClientActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Builder()
                .setSession(getString(R.string.app_name))
                .addAddress(TUNNEL_ADDRESS, TUNNEL_PREFIX_LENGTH)
                .allowFamily(OsConstants.AF_INET6)
                .addDisallowedApplication(getPackageName())
                .setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", localProxyPort))
                .setUnderlyingNetworks(new Network[]{found.wifiNetwork})
                .setMetered(false)
                .setConfigureIntent(openApp)
                .establish();
    }

    private String ownDeviceName() {
        String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        return name == null || name.isEmpty() ? Build.MODEL : name;
    }

    private void finish(String message) {
        release();
        ClientState.update(ClientState.Phase.STOPPED, message);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void release() {
        workHandler.removeCallbacksAndMessages(null);
        if (isReceiving) {
            connectivityManager.unregisterNetworkCallback(wifiCallback);
            isReceiving = false;
        }
        if (tunnel != null) {
            try {
                tunnel.close();
            } catch (IOException ignored) {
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
        PendingIntent openApp = PendingIntent.getActivity(
                this, 0, new Intent(this, VpnClientActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getForegroundService(
                this, 0, stopIntent(this), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_vpn)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notification_text))
                .setContentIntent(openApp)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.action_stop), stop).build())
                .build();
    }
}
