package com.skystory.tetheringshare.network;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.content.Context;

import com.skystory.tetheringshare.proxy.UpstreamConnector;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/** 휴대폰의 모바일 데이터(또는 현재 기본 네트워크)를 통해 인터넷 서버에 연결한다. */
public final class InternetConnection implements UpstreamConnector {

    public interface Listener {
        void onInternetAvailabilityChanged(boolean isInternetAvailable);
    }

    private static final int CONNECT_TIMEOUT_MS = 8_000;

    private final ConnectivityManager connectivityManager;
    private final Listener listener;

    private volatile Network activeNetwork;
    private boolean isRegistered;

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network availableNetwork) {
            activeNetwork = availableNetwork;
            listener.onInternetAvailabilityChanged(true);
        }

        @Override
        public void onLost(Network lostNetwork) {
            if (lostNetwork.equals(activeNetwork)) {
                activeNetwork = null;
                listener.onInternetAvailabilityChanged(false);
            }
        }
    };

    public InternetConnection(Context context, Listener listener) {
        this.connectivityManager = context.getSystemService(ConnectivityManager.class);
        this.listener = listener;
    }

    /** @param cellularOnly true면 Wi-Fi에 연결돼 있어도 모바일 데이터만 사용한다. */
    public void start(boolean cellularOnly) {
        if (cellularOnly) {
            NetworkRequest cellularRequest = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            connectivityManager.requestNetwork(cellularRequest, networkCallback);
        } else {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        }
        isRegistered = true;
    }

    public void stop() {
        if (isRegistered) {
            connectivityManager.unregisterNetworkCallback(networkCallback);
            isRegistered = false;
        }
        activeNetwork = null;
    }

    public boolean isAvailable() {
        return activeNetwork != null;
    }

    @Override
    public Socket connect(String targetHost, int targetPort) throws IOException {
        Network internetNetwork = activeNetwork;
        if (internetNetwork == null) {
            throw new IOException("공유하는 휴대폰이 인터넷에 연결되어 있지 않음");
        }

        IOException lastFailure = new IOException("서버 주소를 찾을 수 없음");
        for (InetAddress targetAddress : internetNetwork.getAllByName(targetHost)) {
            if (isPhoneInternalAddress(targetAddress)) {
                lastFailure = new IOException("허용되지 않는 주소");
                continue;
            }
            Socket originSocket = new Socket();
            try {
                internetNetwork.bindSocket(originSocket);
                originSocket.connect(new InetSocketAddress(targetAddress, targetPort), CONNECT_TIMEOUT_MS);
                return originSocket;
            } catch (IOException connectFailure) {
                originSocket.close();
                lastFailure = connectFailure;
            }
        }
        throw lastFailure;
    }

    @Override
    public DatagramSocket openUdpSocket() throws IOException {
        Network internetNetwork = activeNetwork;
        if (internetNetwork == null) {
            throw new IOException("공유하는 휴대폰이 인터넷에 연결되어 있지 않음");
        }
        DatagramSocket udpSocket = new DatagramSocket();
        internetNetwork.bindSocket(udpSocket);
        return udpSocket;
    }

    @Override
    public InetAddress[] resolveAddresses(String host) throws IOException {
        Network internetNetwork = activeNetwork;
        if (internetNetwork == null) {
            throw new IOException("공유하는 휴대폰이 인터넷에 연결되어 있지 않음");
        }
        return internetNetwork.getAllByName(host);
    }

    /** 접속한 기기가 이 휴대폰 내부에서만 열린 서비스에 닿지 못하게 막는다. */
    public static boolean isPhoneInternalAddress(InetAddress targetAddress) {
        return targetAddress.isLoopbackAddress()
                || targetAddress.isAnyLocalAddress()
                || targetAddress.isLinkLocalAddress();
    }
}
