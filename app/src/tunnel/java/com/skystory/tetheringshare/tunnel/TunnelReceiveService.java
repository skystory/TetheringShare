package com.skystory.tetheringshare.tunnel;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 테더링쉐어 Wi-Fi를 찾아, 이 휴대폰 모든 앱의 통신을 VPN으로 모아 공유하는 휴대폰으로 보낸다.
 * Wi-Fi가 잠깐 끊겨도 VPN을 유지한 채 다시 연결한다. 테더링쉐어와 테더링쉐어VPN이 함께 쓴다.
 */
public abstract class TunnelReceiveService extends VpnService {

    protected enum Message {
        SEARCHING, CONNECTED, NO_INTERNET, WAITING_APPROVAL, RECONNECTING,
        NOT_FOUND, LOST, VPN_REVOKED, VPN_FAILED
    }

    protected static final String ACTION_STOP = "com.skystory.tetheringshare.tunnel.STOP_RECEIVING";

    private static final String NOTIFICATION_CHANNEL_ID = "receiving_status";
    private static final int ONGOING_NOTIFICATION_ID = 2;
    private static final int ENDED_NOTIFICATION_ID = 3;

    private static final String TUNNEL_ADDRESS = "10.111.222.1";
    private static final int TUNNEL_PREFIX_LENGTH = 32;
    /** UDP에 SOCKS 헤더 10바이트가 붙어도 Wi-Fi의 1500바이트를 넘지 않는 크기. */
    private static final int TUNNEL_MTU = 1_490;
    private static final String[] DNS_SERVERS = {"8.8.8.8", "1.1.1.1"};

    private static final long SEARCH_TIMEOUT_MS = 20_000L;
    private static final long RECONNECT_TIMEOUT_MS = 2 * 60_000L;
    private static final long SEARCH_INTERVAL_MS = 2_000L;
    private static final long CONNECTED_CHECK_INTERVAL_MS = 15_000L;
    private static final int MISSED_CHECK_LIMIT = 2;
    private static final long NOTIFICATION_INTERVAL_MS = 3_000L;

    /** 연결 상태는 모두 이 스레드에서만 바꾼다. 여기서는 통신을 기다리지 않아 중지가 바로 처리된다. */
    private HandlerThread workThread;
    private Handler workHandler;
    private ExecutorService checkExecutor;
    private ConnectivityManager connectivityManager;

    private int handledStartId;
    private boolean isReceiving;
    private boolean hasConnectedOnce;
    private boolean isWaitingForPhone;
    private final Map<Network, SharingPhone> phonesByWifi = new HashMap<>();
    private volatile SharingPhone connectedPhone;
    private volatile InetAddress lastGatewayAddress;
    private TunnelEngine tunnelEngine;
    private int newestCheckNumber;
    private int missedCheckCount;

    private final TransferSpeed transferSpeed = new TransferSpeed();
    private volatile Message shownMessage = Message.SEARCHING;

    private final Runnable phoneChecker = this::checkPhones;
    private final Runnable notificationRefresher = this::refreshNotification;
    private final Runnable giveUpTimer = () -> finishReceiving(hasConnectedOnce ? Message.LOST : Message.NOT_FOUND);

    /** 재연결로 상대가 바뀌어도 열린 터널은 그대로 쓴다. */
    private final ProxyGateway currentGateway = new ProxyGateway() {
        @Override
        public InetAddress getAddress() {
            return lastGatewayAddress;
        }

        @Override
        public Socket connect(int port) throws IOException {
            return requirePhone().connect(port);
        }

        @Override
        public DatagramSocket openUdpSocket() throws IOException {
            return requirePhone().openUdpSocket();
        }

        private SharingPhone requirePhone() throws IOException {
            SharingPhone sharingPhone = connectedPhone;
            if (sharingPhone == null) {
                throw new IOException("공유하는 휴대폰과 다시 연결하는 중");
            }
            return sharingPhone;
        }
    };

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network wifiNetwork, LinkProperties wifiProperties) {
            SharingPhone foundPhone = SharingPhone.fromWifi(wifiNetwork, wifiProperties);
            if (isReceiving && foundPhone != null && !foundPhone.isSamePhone(phonesByWifi.get(wifiNetwork))) {
                phonesByWifi.put(wifiNetwork, foundPhone);
                checkPhones();
            }
        }

        @Override
        public void onLost(Network lostNetwork) {
            SharingPhone lostPhone = phonesByWifi.remove(lostNetwork);
            if (isReceiving && lostPhone != null && lostPhone == connectedPhone) {
                connectedPhone = null;
                tunnelEngine.resetConnections();
                waitForPhoneAgain();
                checkPhones();
            }
        }
    };

    protected abstract String describe(Message message);

    protected abstract Class<? extends Activity> getScreenClass();

    protected abstract String getAppName();

    protected abstract String getChannelName();

    protected abstract String getStopLabel();

    protected abstract int getNotificationIcon();

    // ------------------------------------------------------------- 서비스 생명 주기

    @Override
    public void onCreate() {
        super.onCreate();
        workThread = new HandlerThread("internet-receive");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());
        checkExecutor = Executors.newCachedThreadPool();
        connectivityManager = getSystemService(ConnectivityManager.class);

        NotificationChannel receivingChannel = new NotificationChannel(
                NOTIFICATION_CHANNEL_ID, getChannelName(), NotificationManager.IMPORTANCE_LOW);
        receivingChannel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(receivingChannel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        showForegroundNotification();

        boolean shouldStop = intent != null && ACTION_STOP.equals(intent.getAction());
        workHandler.post(() -> {
            handledStartId = startId;
            if (shouldStop) {
                finishReceiving(null);
            } else {
                startReceiving();
            }
        });
        return START_NOT_STICKY;
    }

    /** 사용자가 다른 VPN을 켜거나 시스템 설정에서 VPN을 끊으면 호출된다. */
    @Override
    public void onRevoke() {
        workHandler.post(() -> finishReceiving(Message.VPN_REVOKED));
    }

    @Override
    public void onDestroy() {
        workHandler.post(() -> {
            if (isReceiving) {
                releaseConnection();
                ReceiveStatus.update(ReceiveStatus.Phase.STOPPED, "");
            }
            checkExecutor.shutdownNow();
            workThread.quitSafely();
        });
        super.onDestroy();
    }

    private void startReceiving() {
        if (isReceiving) {
            return;
        }
        // 바로 앞의 중지 처리가 알림을 지웠을 수 있어 다시 올린다.
        showForegroundNotification();
        isReceiving = true;
        hasConnectedOnce = false;
        isWaitingForPhone = true;
        missedCheckCount = 0;
        getSystemService(NotificationManager.class).cancel(ENDED_NOTIFICATION_ID);
        showStatus(ReceiveStatus.Phase.CONNECTING, Message.SEARCHING);
        workHandler.postDelayed(giveUpTimer, SEARCH_TIMEOUT_MS);

        NetworkRequest wifiRequest = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        connectivityManager.requestNetwork(wifiRequest, wifiCallback, workHandler);
    }

    /** @param endReason 사용자가 직접 중지했으면 null */
    private void finishReceiving(Message endReason) {
        boolean wasReceiving = isReceiving;
        releaseConnection();
        String endMessage = endReason == null ? "" : describe(endReason);
        ReceiveStatus.update(ReceiveStatus.Phase.STOPPED, endMessage);
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (wasReceiving && endReason != null) {
            // 모르는 사이에 이 휴대폰의 모바일 데이터를 쓰게 되므로 알려준다.
            getSystemService(NotificationManager.class).notify(ENDED_NOTIFICATION_ID, buildEndedNotification(endMessage));
        }
        // 그사이 사용자가 다시 시작했다면 서비스를 끝내지 않는다.
        stopSelf(handledStartId);
    }

    private void releaseConnection() {
        workHandler.removeCallbacks(giveUpTimer);
        workHandler.removeCallbacks(phoneChecker);
        workHandler.removeCallbacks(notificationRefresher);
        newestCheckNumber++;
        if (isReceiving) {
            connectivityManager.unregisterNetworkCallback(wifiCallback);
            isReceiving = false;
        }
        if (tunnelEngine != null) {
            tunnelEngine.stop();
            tunnelEngine = null;
        }
        connectedPhone = null;
        phonesByWifi.clear();
    }

    // ------------------------------------------------------------- 공유하는 휴대폰 찾기와 재연결

    /** 연결 중에도 주기적으로 물어본다. 상대가 공유를 다시 시작해도 이 기기를 바로 알아보게 된다. */
    private void checkPhones() {
        workHandler.removeCallbacks(phoneChecker);
        if (!isReceiving) {
            return;
        }
        int checkNumber = ++newestCheckNumber;
        List<SharingPhone> candidatePhones = new ArrayList<>(phonesByWifi.values());
        if (candidatePhones.remove(connectedPhone)) {
            candidatePhones.add(0, connectedPhone);
        }
        String ownDeviceName = OwnDevice.readName(this);
        String ownDeviceId = OwnDevice.readId(this);
        checkExecutor.execute(() -> {
            for (SharingPhone candidatePhone : candidatePhones) {
                SharingPhone.Reply phoneReply = candidatePhone.askStatus(ownDeviceName, ownDeviceId);
                if (phoneReply != null) {
                    workHandler.post(() -> handleCheckResult(checkNumber, candidatePhone, phoneReply));
                    return;
                }
            }
            workHandler.post(() -> handleCheckResult(checkNumber, null, null));
        });
    }

    private void handleCheckResult(int checkNumber, SharingPhone answeredPhone, SharingPhone.Reply phoneReply) {
        boolean isOutdated = checkNumber != newestCheckNumber || !isReceiving;
        if (isOutdated) {
            return;
        }
        if (answeredPhone == null) {
            missedCheckCount++;
            if (!isWaitingForPhone && missedCheckCount >= MISSED_CHECK_LIMIT) {
                waitForPhoneAgain();
            }
        } else if (!useSharingPhone(answeredPhone, phoneReply)) {
            finishReceiving(Message.VPN_FAILED);
            return;
        }
        boolean shouldCheckSoon = isWaitingForPhone || missedCheckCount > 0 || shownMessage != Message.CONNECTED;
        workHandler.postDelayed(phoneChecker, shouldCheckSoon ? SEARCH_INTERVAL_MS : CONNECTED_CHECK_INTERVAL_MS);
    }

    private void waitForPhoneAgain() {
        if (isWaitingForPhone) {
            return;
        }
        isWaitingForPhone = true;
        showStatus(ReceiveStatus.Phase.CONNECTING, Message.RECONNECTING);
        workHandler.postDelayed(giveUpTimer, RECONNECT_TIMEOUT_MS);
    }

    /** @return VPN을 열지 못하면 false */
    private boolean useSharingPhone(SharingPhone answeredPhone, SharingPhone.Reply phoneReply) {
        missedCheckCount = 0;
        isWaitingForPhone = false;
        workHandler.removeCallbacks(giveUpTimer);

        boolean isNewPhone = answeredPhone != connectedPhone;
        connectedPhone = answeredPhone;
        lastGatewayAddress = answeredPhone.getAddress();
        if (tunnelEngine == null) {
            tunnelEngine = openTunnelEngine(answeredPhone);
            if (tunnelEngine == null) {
                return false;
            }
            hasConnectedOnce = true;
            workHandler.post(notificationRefresher);
        } else if (isNewPhone) {
            setUnderlyingNetworks(new Network[]{answeredPhone.wifiNetwork});
            tunnelEngine.resetConnections();
        }

        Message connectionMessage = !phoneReply.isDeviceAllowed ? Message.WAITING_APPROVAL
                : !phoneReply.isInternetAvailable ? Message.NO_INTERNET
                : Message.CONNECTED;
        boolean isAlreadyShown = ReceiveStatus.getCurrent().phase == ReceiveStatus.Phase.CONNECTED
                && shownMessage == connectionMessage;
        if (!isAlreadyShown) {
            showStatus(ReceiveStatus.Phase.CONNECTED, connectionMessage);
        }
        return true;
    }

    /** IPv6 경로를 넣지 않으면 안드로이드가 IPv6를 막아, 앱들이 터널을 비켜 가지 않고 IPv4를 쓴다. */
    private TunnelEngine openTunnelEngine(SharingPhone sharingPhone) {
        ParcelFileDescriptor tunnel = null;
        try {
            Builder tunnelBuilder = new Builder()
                    .setSession(getAppName())
                    .setMtu(TUNNEL_MTU)
                    .addAddress(TUNNEL_ADDRESS, TUNNEL_PREFIX_LENGTH)
                    .addRoute("0.0.0.0", 0)
                    .addDisallowedApplication(getPackageName())
                    .setUnderlyingNetworks(new Network[]{sharingPhone.wifiNetwork})
                    .setMetered(false)
                    .setConfigureIntent(buildOpenAppIntent());
            for (String dnsServer : DNS_SERVERS) {
                tunnelBuilder.addDnsServer(dnsServer);
            }
            tunnel = tunnelBuilder.establish();
            if (tunnel == null) {
                return null;
            }
            TunnelEngine newEngine = new TunnelEngine(new VpnPacketDevice(tunnel), TUNNEL_MTU,
                    currentGateway, ReceiveStatus.startNewTraffic());
            newEngine.start();
            return newEngine;
        } catch (IOException | PackageManager.NameNotFoundException | RuntimeException openFailure) {
            SocksClient.closeQuietly(tunnel);
            return null;
        }
    }

    // ------------------------------------------------------------- 화면과 알림

    private void showForegroundNotification() {
        startForeground(ONGOING_NOTIFICATION_ID, buildOngoingNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    }

    private void showStatus(ReceiveStatus.Phase phase, Message message) {
        shownMessage = message;
        ReceiveStatus.update(phase, describe(message));
        getSystemService(NotificationManager.class).notify(ONGOING_NOTIFICATION_ID, buildOngoingNotification());
    }

    private void refreshNotification() {
        if (!isReceiving) {
            return;
        }
        // 화면이 꺼져 있으면 볼 사람이 없으므로 배터리를 아낀다.
        if (getSystemService(PowerManager.class).isInteractive()) {
            ReceiveTraffic receiveTraffic = ReceiveStatus.getTraffic();
            transferSpeed.measure(receiveTraffic.getDownloadedBytes(), receiveTraffic.getUploadedBytes(),
                    SystemClock.elapsedRealtime());
            getSystemService(NotificationManager.class).notify(ONGOING_NOTIFICATION_ID, buildOngoingNotification());
        }
        workHandler.postDelayed(notificationRefresher, NOTIFICATION_INTERVAL_MS);
    }

    private Notification buildOngoingNotification() {
        PendingIntent stopReceivingIntent = PendingIntent.getForegroundService(
                this, 0, new Intent(this, getClass()).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder notificationBuilder = new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(getNotificationIcon())
                .setContentTitle(describe(shownMessage))
                .setContentIntent(buildOpenAppIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, getStopLabel(), stopReceivingIntent).build());
        if (ReceiveStatus.getCurrent().phase == ReceiveStatus.Phase.CONNECTED) {
            ReceiveTraffic receiveTraffic = ReceiveStatus.getTraffic();
            notificationBuilder.setContentText(TransferText.describe(this, transferSpeed,
                    receiveTraffic.getDownloadedBytes() + receiveTraffic.getUploadedBytes()));
        }
        return notificationBuilder.build();
    }

    private Notification buildEndedNotification(String endMessage) {
        return new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(getNotificationIcon())
                .setContentTitle(getAppName())
                .setContentText(endMessage)
                .setStyle(new Notification.BigTextStyle().bigText(endMessage))
                .setContentIntent(buildOpenAppIntent())
                .setAutoCancel(true)
                .build();
    }

    private PendingIntent buildOpenAppIntent() {
        return PendingIntent.getActivity(
                this, 0, new Intent(this, getScreenClass()), PendingIntent.FLAG_IMMUTABLE);
    }
}
