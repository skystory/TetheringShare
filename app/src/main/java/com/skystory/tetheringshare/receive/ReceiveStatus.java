package com.skystory.tetheringshare.receive;

import android.os.Handler;
import android.os.Looper;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** 다른 휴대폰의 인터넷을 받는 기능의 현재 상태. */
public final class ReceiveStatus {

    public enum Phase { STOPPED, CONNECTING, CONNECTED }

    public interface Listener {
        void onReceiveStatusChanged(ReceiveStatus receiveStatus);
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Set<Listener> LISTENERS = new CopyOnWriteArraySet<>();

    private static volatile ReceiveStatus currentStatus = new ReceiveStatus(Phase.STOPPED, "");

    public final Phase phase;
    public final String message;

    private ReceiveStatus(Phase phase, String message) {
        this.phase = phase;
        this.message = message;
    }

    public boolean isActive() {
        return phase != Phase.STOPPED;
    }

    public static ReceiveStatus getCurrent() {
        return currentStatus;
    }

    static void update(Phase newPhase, String newMessage) {
        ReceiveStatus newStatus = new ReceiveStatus(newPhase, newMessage);
        currentStatus = newStatus;
        MAIN_HANDLER.post(() -> {
            for (Listener listener : LISTENERS) {
                listener.onReceiveStatusChanged(newStatus);
            }
        });
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
        listener.onReceiveStatusChanged(currentStatus);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }
}
