package com.skystory.tetheringshare.vpn;

import android.os.Handler;
import android.os.Looper;

import com.skystory.tetheringshare.vpn.net.TrafficCounter;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** 수신 상태와 사용량을 화면에 전달한다. */
public final class ClientState {

    public enum Phase { STOPPED, CONNECTING, CONNECTED }

    public interface Listener {
        void onStateChanged(ClientState state);
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Set<Listener> LISTENERS = new CopyOnWriteArraySet<>();

    private static volatile ClientState current = new ClientState(Phase.STOPPED, "");
    private static volatile TrafficCounter trafficCounter = new TrafficCounter();

    public final Phase phase;
    public final String message;

    private ClientState(Phase phase, String message) {
        this.phase = phase;
        this.message = message;
    }

    public boolean isActive() {
        return phase != Phase.STOPPED;
    }

    public static ClientState getCurrent() {
        return current;
    }

    public static TrafficCounter getTrafficCounter() {
        return trafficCounter;
    }

    static void setTrafficCounter(TrafficCounter counter) {
        trafficCounter = counter;
    }

    static void update(Phase phase, String message) {
        ClientState state = new ClientState(phase, message);
        current = state;
        MAIN_HANDLER.post(() -> {
            for (Listener listener : LISTENERS) {
                listener.onStateChanged(state);
            }
        });
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
        listener.onStateChanged(current);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }
}
