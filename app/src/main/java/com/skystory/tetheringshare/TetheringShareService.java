package com.skystory.tetheringshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import com.skystory.tetheringshare.guide.SetupGuideSite;
import com.skystory.tetheringshare.network.InternetConnection;
import com.skystory.tetheringshare.network.WifiDirectHotspot;
import com.skystory.tetheringshare.proxy.ConnectedDevice;
import com.skystory.tetheringshare.proxy.ConnectedDevices;
import com.skystory.tetheringshare.proxy.ProxyServer;
import com.skystory.tetheringshare.proxy.Socks5Server;
import com.skystory.tetheringshare.proxy.TrafficCounter;
import com.skystory.tetheringshare.settings.DeviceAccessStore;
import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.status.ShareStatus;
import com.skystory.tetheringshare.stats.UsageStatsStore;
import com.skystory.tetheringshare.status.ShareStatusStore;
import com.skystory.tetheringshare.tunnel.TransferSpeed;
import com.skystory.tetheringshare.tunnel.TransferText;
import com.skystory.tetheringshare.widget.TetheringWidgetProvider;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/** 화면이 꺼져도 핫스팟과 프록시 서버를 유지하는 포그라운드 서비스. */
public final class TetheringShareService extends Service
        implements WifiDirectHotspot.Listener, InternetConnection.Listener {

    private static final String ACTION_START = "com.skystory.tetheringshare.action.START";
    private static final String ACTION_STOP = "com.skystory.tetheringshare.action.STOP";
    private static final String ACTION_TOGGLE = "com.skystory.tetheringshare.action.TOGGLE";

    private static final String NOTIFICATION_CHANNEL_ID = "sharing_status";
    private static final int NOTIFICATION_ID = 1;

    private static final int MAX_RECOVERY_ATTEMPTS = 5;
    private static final long RECOVERY_DELAY_MS = 2_000L;
    private static final long STABLE_RUNNING_MS = 60_000L;
    private static final int MAX_SERVER_START_ATTEMPTS = 6;
    private static final long SERVER_START_RETRY_DELAY_MS = 500L;
    private static final long USAGE_FLUSH_INTERVAL_MS = 5_000L;
    private static final long NOTIFICATION_INTERVAL_MS = 3_000L;

    /** 핫스팟·서버 상태는 모두 이 스레드에서만 바꾼다. */
    private HandlerThread workThread;
    private Handler workHandler;

    private ShareSettings shareSettings;
    private WifiDirectHotspot wifiDirectHotspot;
    private InternetConnection internetConnection;
    private ProxyServer proxyServer;
    private PowerManager.WakeLock wakeLock;
    private UsageStatsStore usageStats;
    private DeviceAccessStore deviceAccessStore;
    private Socks5Server socks5Server;
    private long noDeviceSinceMs;
    private final Runnable usageFlusher = this::flushUsageAndReschedule;
    private final TransferSpeed transferSpeed = new TransferSpeed();
    private final Runnable notificationRefresher = this::refreshNotification;

    private boolean isSharing;
    private String hotspotHost;
    private int connectedDeviceCount;
    private int recoveryAttemptCount;
    private long hotspotReadyAtMs;

    public static Intent createStartIntent(Context context) {
        return new Intent(context, TetheringShareService.class).setAction(ACTION_START);
    }

    public static Intent createStopIntent(Context context) {
        return new Intent(context, TetheringShareService.class).setAction(ACTION_STOP);
    }

    public static Intent createToggleIntent(Context context) {
        return new Intent(context, TetheringShareService.class).setAction(ACTION_TOGGLE);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        workThread = new HandlerThread("tethering-share");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());

        shareSettings = new ShareSettings(this);
        wifiDirectHotspot = new WifiDirectHotspot(this, workHandler, this);
        internetConnection = new InternetConnection(this, this);
        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TetheringShare:sharing");
        usageStats = new UsageStatsStore(this);
        deviceAccessStore = new DeviceAccessStore(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        showForegroundNotification();

        // 시스템이 서비스를 되살린 경우에는 intent가 없으며, 이때는 공유를 다시 시작한다.
        String requestedAction = intent == null ? ACTION_START : intent.getAction();
        workHandler.post(() -> handleAction(requestedAction));
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        workHandler.post(() -> {
            if (isSharing) {
                releaseResources();
                publishStatus(ShareStatus.stopped());
            }
            workThread.quitSafely();
        });
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handleAction(String requestedAction) {
        boolean shouldStop = ACTION_STOP.equals(requestedAction)
                || (ACTION_TOGGLE.equals(requestedAction) && isSharing);
        if (shouldStop) {
            finishSharing(ShareStatus.stopped());
        } else if (!isSharing) {
            startSharing();
        }
    }

    private void startSharing() {
        isSharing = true;
        recoveryAttemptCount = 0;
        connectedDeviceCount = 0;
        DeviceAccessStore.forgetIpApprovals();
        ShareStatusStore.resetConnectedDevices((long) shareSettings.getSpeedLimitKbps() * 1024L);
        publishStatus(ShareStatus.starting("핫스팟을 켜는 중"));

        wakeLock.acquire();
        usageStats.maybeRollover();
        noDeviceSinceMs = 0;
        workHandler.postDelayed(usageFlusher, USAGE_FLUSH_INTERVAL_MS);
        workHandler.postDelayed(notificationRefresher, NOTIFICATION_INTERVAL_MS);
        internetConnection.start(shareSettings.isCellularOnly());
        wifiDirectHotspot.start(shareSettings);
    }

    private void finishSharing(ShareStatus finalStatus) {
        releaseResources();
        publishStatus(finalStatus);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releaseResources() {
        workHandler.removeCallbacks(usageFlusher);
        workHandler.removeCallbacks(notificationRefresher);
        flushUsageOnce();
        isSharing = false;
        hotspotHost = null;
        stopProxyServer();
        wifiDirectHotspot.stop();
        internetConnection.stop();
        if (wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    @Override
    public void onHotspotReady(InetAddress hotspotAddress) {
        startProxyServer(hotspotAddress, 1);
    }

    /** 핫스팟 직후에는 IP 주소가 아직 할당되지 않았을 수 있어 몇 번 더 시도한다. */
    private void startProxyServer(InetAddress hotspotAddress, int attemptNumber) {
        if (!isSharing || proxyServer != null) {
            return;
        }
        String proxyHost = hotspotAddress.getHostAddress();
        SetupGuideSite setupGuideSite = new SetupGuideSite(
                readAssetText("setup-guide.html"),
                readAssetText("windows-proxy.bat"),
                shareSettings.getNetworkName(),
                shareSettings.getPassphrase(),
                proxyHost,
                ShareSettings.PROXY_PORT,
                copyEmbeddedVpnApk(),
                internetConnection::isAvailable);
        ProxyServer newProxyServer = new ProxyServer(
                hotspotAddress, ShareSettings.PROXY_PORT, internetConnection,
                setupGuideSite, ShareStatusStore.getConnectedDevices(), deviceAccessStore);
        Socks5Server newSocks5Server = new Socks5Server(
                hotspotAddress, ShareSettings.SOCKS_PORT, internetConnection,
                ShareStatusStore.getConnectedDevices(), deviceAccessStore);
        try {
            newProxyServer.start();
            newSocks5Server.start();
        } catch (IOException startFailure) {
            newProxyServer.stop();
            newSocks5Server.stop();
            if (attemptNumber < MAX_SERVER_START_ATTEMPTS) {
                workHandler.postDelayed(
                        () -> startProxyServer(hotspotAddress, attemptNumber + 1), SERVER_START_RETRY_DELAY_MS);
            } else {
                finishSharing(ShareStatus.failed(
                        "프록시 서버를 켜지 못했습니다. " + ShareSettings.PROXY_PORT + " 포트를 쓰는 앱(NetShare 등)을 종료하세요."));
            }
            return;
        }
        proxyServer = newProxyServer;
        socks5Server = newSocks5Server;
        hotspotHost = proxyHost;
        hotspotReadyAtMs = System.currentTimeMillis();
        publishRunningStatus();
    }

    @Override
    public void onConnectedDeviceCountChanged(int newConnectedDeviceCount) {
        connectedDeviceCount = newConnectedDeviceCount;
        publishRunningStatus();
    }

    @Override
    public void onHotspotLost() {
        boolean wasStable = System.currentTimeMillis() - hotspotReadyAtMs > STABLE_RUNNING_MS;
        recoveryAttemptCount = wasStable ? 1 : recoveryAttemptCount + 1;

        hotspotHost = null;
        connectedDeviceCount = 0;
        stopProxyServer();
        wifiDirectHotspot.stop();

        if (recoveryAttemptCount > MAX_RECOVERY_ATTEMPTS) {
            finishSharing(ShareStatus.failed("핫스팟이 계속 끊어져 공유를 중지했습니다."));
            return;
        }
        publishStatus(ShareStatus.starting("핫스팟이 끊겨 다시 켜는 중"));
        workHandler.postDelayed(() -> {
            if (isSharing) {
                wifiDirectHotspot.start(shareSettings);
            }
        }, RECOVERY_DELAY_MS);
    }

    @Override
    public void onHotspotFailed(String reason) {
        finishSharing(ShareStatus.failed(reason));
    }

    @Override
    public void onInternetAvailabilityChanged(boolean isInternetAvailable) {
        workHandler.post(this::publishRunningStatus);
    }

    private void flushUsageAndReschedule() {
        flushUsageOnce();
        checkDataLimit();
        checkIdleTimeout();
        if (isSharing) {
            workHandler.postDelayed(usageFlusher, USAGE_FLUSH_INTERVAL_MS);
        }
    }

    /** 데이터 한도의 80%·100%에 처음 닿으면 알리고, 한도에 닿으면 공유를 멈춘다. */
    private void checkDataLimit() {
        if (!isSharing) {
            return;
        }
        if (usageStats.consumeWarnThresholdReached()) {
            notifyInfo(getString(R.string.notify_limit_warning_title),
                    getString(R.string.notify_limit_warning_text));
        }
        if (usageStats.consumeLimitReached()) {
            notifyInfo(getString(R.string.notify_limit_reached_title),
                    getString(R.string.notify_limit_reached_text));
            finishSharing(ShareStatus.failed(getString(R.string.status_limit_reached)));
        }
    }

    /** 연결된 기기가 정해진 시간 동안 없으면 공유를 자동으로 멈춘다. */
    private void checkIdleTimeout() {
        int idleStopMinutes = shareSettings.getIdleStopMinutes();
        int idleExitMinutes = shareSettings.getIdleExitMinutes();
        if (!isSharing || (idleStopMinutes <= 0 && idleExitMinutes <= 0)) {
            noDeviceSinceMs = 0;
            return;
        }
        if (connectedDeviceCount > 0) {
            noDeviceSinceMs = 0;
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (noDeviceSinceMs == 0) {
            noDeviceSinceMs = nowMs;
            return;
        }
        long idleElapsedMs = nowMs - noDeviceSinceMs;
        // 앱 자동 종료가 먼저 도달하면 공유 중지보다 우선해 앱까지 완전히 종료한다.
        if (idleExitMinutes > 0 && idleElapsedMs >= idleExitMinutes * 60_000L) {
            notifyInfo(getString(R.string.app_name), getString(R.string.status_idle_exited));
            requestAppExit();
            return;
        }
        if (idleStopMinutes > 0 && idleElapsedMs >= idleStopMinutes * 60_000L) {
            notifyInfo(getString(R.string.app_name), getString(R.string.status_idle_stopped));
            finishSharing(ShareStatus.failed(getString(R.string.status_idle_stopped)));
        }
    }

    /** 공유를 멈추고 앱(액티비티+프로세스)까지 완전히 종료한다. */
    private void requestAppExit() {
        // 공유를 멈추고(서비스 종료), 떠 있는 화면이 있으면 작업 목록에서도 제거하도록 알린다.
        // START_STICKY 재시작으로 공유가 되살아나는 것을 막기 위해 프로세스 강제 종료는 하지 않는다.
        finishSharing(ShareStatus.failed(getString(R.string.status_idle_exited)));
        AppExitSignal.requestExit();
    }

    /** 공유 알림과 별개로, 사용자가 알아야 할 일을 한 번 알린다. */
    private void notifyInfo(String title, String text) {
        android.app.Notification notification = new android.app.Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tethering)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify((int) System.currentTimeMillis(), notification);
    }

    /** 각 기기의 늘어난 사용량을 영구 통계에 더한다. */
    private void flushUsageOnce() {
        List<UsageStatsStore.DeviceUsage> deltas = new ArrayList<>();
        for (ConnectedDevice connectedDevice : ShareStatusStore.getConnectedDevices().listAll()) {
            long[] trafficDelta = connectedDevice.takeTrafficDelta();
            if (trafficDelta[0] > 0 || trafficDelta[1] > 0) {
                deltas.add(new UsageStatsStore.DeviceUsage(
                        connectedDevice.getName(), trafficDelta[0], trafficDelta[1]));
            }
        }
        if (!deltas.isEmpty()) {
            usageStats.addUsage(deltas);
        }
    }

    private void stopProxyServer() {
        if (proxyServer != null) {
            proxyServer.stop();
            proxyServer = null;
        }
        if (socks5Server != null) {
            socks5Server.stop();
            socks5Server = null;
        }
    }

    private void publishRunningStatus() {
        if (isSharing && hotspotHost != null) {
            publishStatus(ShareStatus.running(hotspotHost, connectedDeviceCount, internetConnection.isAvailable()));
        }
    }

    private void publishStatus(ShareStatus newStatus) {
        ShareStatusStore.setStatus(newStatus);
        TetheringWidgetProvider.refreshAll(this, newStatus);
        if (newStatus.isActive()) {
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification(newStatus));
        }
    }

    /** 공유 중 알림의 속도와 사용량을 새로 고친다. 화면이 꺼져 있으면 볼 사람이 없어 쉬어 간다. */
    private void refreshNotification() {
        if (!isSharing) {
            return;
        }
        ShareStatus shareStatus = ShareStatusStore.getStatus();
        boolean isShown = shareStatus.phase == ShareStatus.Phase.RUNNING
                && getSystemService(PowerManager.class).isInteractive();
        if (isShown) {
            TrafficCounter totalTraffic = ShareStatusStore.getConnectedDevices().getTotalTraffic();
            transferSpeed.measure(totalTraffic.getDownloadedBytes(), totalTraffic.getUploadedBytes(),
                    SystemClock.elapsedRealtime());
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification(shareStatus));
        }
        workHandler.postDelayed(notificationRefresher, NOTIFICATION_INTERVAL_MS);
    }

    /** 내장된 테더링쉐어VPN 설치 파일을 캐시로 꺼내, 접속 기기에 내려줄 수 있게 한다. */
    private File copyEmbeddedVpnApk() {
        File apkFile = new File(getCacheDir(), "TetheringShareVPN.apk");
        try (java.io.InputStream input = getAssets().open("tetheringshare-vpn.apk");
             java.io.FileOutputStream output = new java.io.FileOutputStream(apkFile)) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        } catch (IOException copyFailed) {
            throw new IllegalStateException("내장 VPN 앱을 꺼내지 못함", copyFailed);
        }
        return apkFile;
    }

    private String readAssetText(String assetName) {
        try {
            return AssetTextReader.read(this, assetName);
        } catch (IOException missingAsset) {
            throw new IllegalStateException("앱에 파일이 없음: " + assetName, missingAsset);
        }
    }

    private void showForegroundNotification() {
        startForeground(
                NOTIFICATION_ID,
                buildNotification(ShareStatusStore.getStatus()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    }

    private void createNotificationChannel() {
        NotificationChannel sharingChannel = new NotificationChannel(
                NOTIFICATION_CHANNEL_ID, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW);
        sharingChannel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(sharingChannel);
    }

    private Notification buildNotification(ShareStatus shareStatus) {
        PendingIntent openAppIntent = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopSharingIntent = PendingIntent.getForegroundService(
                this, 0, createStopIntent(this), PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder notificationBuilder = new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tethering)
                .setContentTitle(StatusText.describe(this, shareStatus))
                .setContentIntent(openAppIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        null, getString(R.string.action_stop), stopSharingIntent).build());
        if (shareStatus.phase == ShareStatus.Phase.RUNNING) {
            TrafficCounter totalTraffic = ShareStatusStore.getConnectedDevices().getTotalTraffic();
            notificationBuilder.setContentText(TransferText.describe(this, transferSpeed,
                    totalTraffic.getDownloadedBytes() + totalTraffic.getUploadedBytes()));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            notificationBuilder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return notificationBuilder.build();
    }
}
