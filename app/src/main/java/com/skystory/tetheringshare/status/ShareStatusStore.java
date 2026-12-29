package com.skystory.tetheringshare.status;

import android.os.Handler;
import android.os.Looper;

import com.skystory.tetheringshare.proxy.ConnectedDevices;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** 서비스가 기록한 공유 상태를 화면에 전달한다. */
public final class ShareStatusStore {

    public interface Listener {
        void onShareStatusChanged(ShareStatus shareStatus);
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Set<Listener> LISTENERS = new CopyOnWriteArraySet<>();

    private static volatile ShareStatus currentStatus = ShareStatus.stopped();
    private static volatile ConnectedDevices connectedDevices = new ConnectedDevices(0);

    private ShareStatusStore() {
    }

    public static ShareStatus getStatus() {
        return currentStatus;
    }

    public static void setStatus(ShareStatus newStatus) {
        currentStatus = newStatus;
        MAIN_HANDLER.post(() -> {
            for (Listener listener : LISTENERS) {
                listener.onShareStatusChanged(newStatus);
            }
        });
    }

    public static ConnectedDevices getConnectedDevices() {
        return connectedDevices;
    }

    public static void resetConnectedDevices(long speedLimitBytesPerSecond) {
        connectedDevices = new ConnectedDevices(speedLimitBytesPerSecond);
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
        listener.onShareStatusChanged(currentStatus);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }
}
