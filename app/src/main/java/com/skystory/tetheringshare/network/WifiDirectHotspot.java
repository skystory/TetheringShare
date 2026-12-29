package com.skystory.tetheringshare.network;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;

import com.skystory.tetheringshare.settings.ShareSettings;

import java.net.InetAddress;

/** 이름과 비밀번호가 고정된 Wi-Fi Direct 그룹을 만들어 일반 Wi-Fi처럼 접속할 수 있게 한다. */
public final class WifiDirectHotspot {

    public interface Listener {
        void onHotspotReady(InetAddress hotspotAddress);

        void onConnectedDeviceCountChanged(int connectedDeviceCount);

        void onHotspotLost();

        void onHotspotFailed(String reason);
    }

    private static final int MAX_CREATE_ATTEMPTS = 5;
    private static final long CREATE_RETRY_DELAY_MS = 1_000L;
    private static final long READY_TIMEOUT_MS = 20_000L;

    private final Context context;
    private final Handler workHandler;
    private final Listener listener;
    private final WifiP2pManager wifiP2pManager;
    private final Runnable readyTimeout = () -> fail("핫스팟이 제시간에 켜지지 않았습니다. Wi-Fi를 껐다 켠 뒤 다시 시도하세요.");

    private WifiP2pManager.Channel wifiP2pChannel;
    private String networkName;
    private String passphrase;
    private int frequencyBand;
    private int createAttemptCount;
    private boolean isStarted;
    private boolean isReady;

    private final BroadcastReceiver wifiDirectReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context receiverContext, Intent intent) {
            if (!isStarted) {
                return;
            }
            if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(intent.getAction())) {
                int wifiP2pState = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE, WifiP2pManager.WIFI_P2P_STATE_ENABLED);
                if (wifiP2pState == WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
                    fail("Wi-Fi가 꺼져 있습니다. Wi-Fi를 켠 뒤 다시 시도하세요.");
                }
            } else {
                checkGroup();
            }
        }
    };

    /** @param workHandler 모든 콜백이 순서대로 실행될 스레드의 핸들러 */
    public WifiDirectHotspot(Context context, Handler workHandler, Listener listener) {
        this.context = context;
        this.workHandler = workHandler;
        this.listener = listener;
        this.wifiP2pManager = context.getSystemService(WifiP2pManager.class);
    }

    public void start(ShareSettings shareSettings) {
        networkName = shareSettings.getNetworkName();
        passphrase = shareSettings.getPassphrase();
        frequencyBand = shareSettings.getFrequencyBand();
        createAttemptCount = 0;
        isReady = false;
        isStarted = true;

        if (wifiP2pManager != null) {
            wifiP2pChannel = wifiP2pManager.initialize(context, workHandler.getLooper(), null);
        }

        IntentFilter wifiDirectEvents = new IntentFilter();
        wifiDirectEvents.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        wifiDirectEvents.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        context.registerReceiver(wifiDirectReceiver, wifiDirectEvents, null, workHandler);

        if (wifiP2pChannel == null) {
            fail("이 기기는 Wi-Fi Direct를 지원하지 않습니다.");
            return;
        }
        if (!context.getSystemService(WifiManager.class).isWifiEnabled()) {
            fail("Wi-Fi가 꺼져 있습니다. Wi-Fi를 켠 뒤 다시 시도하세요.");
            return;
        }
        workHandler.postDelayed(readyTimeout, READY_TIMEOUT_MS);
        removeOldGroupThenCreate();
    }

    public void stop() {
        if (!isStarted) {
            return;
        }
        isStarted = false;
        workHandler.removeCallbacks(readyTimeout);
        context.unregisterReceiver(wifiDirectReceiver);

        if (wifiP2pChannel != null) {
            WifiP2pManager.Channel closingChannel = wifiP2pChannel;
            wifiP2pChannel = null;
            wifiP2pManager.removeGroup(closingChannel, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    closingChannel.close();
                }

                @Override
                public void onFailure(int failureReason) {
                    closingChannel.close();
                }
            });
        }
    }

    private void removeOldGroupThenCreate() {
        wifiP2pManager.removeGroup(wifiP2pChannel, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                createGroup();
            }

            @Override
            public void onFailure(int failureReason) {
                // 지울 그룹이 없어도 실패로 알려주므로 그대로 진행한다.
                createGroup();
            }
        });
    }

    private void createGroup() {
        if (!isStarted || isReady) {
            return;
        }
        createAttemptCount++;
        try {
            WifiP2pConfig hotspotConfig = new WifiP2pConfig.Builder()
                    .setNetworkName(networkName)
                    .setPassphrase(passphrase)
                    .setGroupOperatingBand(frequencyBand)
                    .build();
            wifiP2pManager.createGroup(wifiP2pChannel, hotspotConfig, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    checkGroup();
                }

                @Override
                public void onFailure(int failureReason) {
                    retryCreateOrFail(failureReason);
                }
            });
        } catch (SecurityException permissionMissing) {
            fail("핫스팟을 만들 권한이 없습니다. 앱을 열어 권한을 허용하세요.");
        } catch (IllegalArgumentException invalidSettings) {
            fail("Wi-Fi 이름이나 비밀번호 형식이 올바르지 않습니다.");
        }
    }

    private void retryCreateOrFail(int failureReason) {
        if (!isStarted) {
            return;
        }
        if (createAttemptCount < MAX_CREATE_ATTEMPTS) {
            workHandler.postDelayed(this::createGroup, CREATE_RETRY_DELAY_MS);
            return;
        }
        fail(describeFailure(failureReason));
    }

    /** 현재 그룹이 이 앱이 만든 그룹인지 확인하고, 상태 변화를 알린다. */
    private void checkGroup() {
        if (!isStarted) {
            return;
        }
        try {
            wifiP2pManager.requestGroupInfo(wifiP2pChannel, wifiP2pGroup -> {
                if (!isStarted) {
                    return;
                }
                if (isOwnGroup(wifiP2pGroup)) {
                    handleOwnGroup(wifiP2pGroup.getClientList().size());
                } else if (isReady) {
                    isReady = false;
                    listener.onHotspotLost();
                }
            });
        } catch (SecurityException permissionMissing) {
            fail("주변 기기 권한이 없어 핫스팟 상태를 확인할 수 없습니다.");
        }
    }

    private boolean isOwnGroup(WifiP2pGroup wifiP2pGroup) {
        return wifiP2pGroup != null
                && wifiP2pGroup.isGroupOwner()
                && networkName.equals(wifiP2pGroup.getNetworkName());
    }

    private void handleOwnGroup(int connectedDeviceCount) {
        if (isReady) {
            listener.onConnectedDeviceCountChanged(connectedDeviceCount);
            return;
        }
        wifiP2pManager.requestConnectionInfo(wifiP2pChannel, (WifiP2pInfo connectionInfo) -> {
            boolean isAddressReady = connectionInfo != null
                    && connectionInfo.groupFormed
                    && connectionInfo.groupOwnerAddress != null;
            if (isStarted && !isReady && isAddressReady) {
                isReady = true;
                workHandler.removeCallbacks(readyTimeout);
                listener.onHotspotReady(connectionInfo.groupOwnerAddress);
            }
        });
    }

    private void fail(String reason) {
        if (isStarted) {
            stop();
            listener.onHotspotFailed(reason);
        }
    }

    private static String describeFailure(int failureReason) {
        if (failureReason == WifiP2pManager.P2P_UNSUPPORTED) {
            return "이 기기는 Wi-Fi Direct를 지원하지 않습니다.";
        }
        if (failureReason == WifiP2pManager.BUSY) {
            return "Wi-Fi Direct가 사용 중입니다. 기본 핫스팟이나 화면 미러링을 끄고 다시 시도하세요.";
        }
        return "핫스팟을 만들지 못했습니다. 기본 핫스팟을 끄고 Wi-Fi를 켠 뒤 다시 시도하세요.";
    }
}
