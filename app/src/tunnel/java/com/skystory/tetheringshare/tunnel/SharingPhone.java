package com.skystory.tetheringshare.tunnel;

import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;

import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** 현재 Wi-Fi를 만든 휴대폰. 모바일 데이터가 켜져 있어도 반드시 Wi-Fi로 나가도록 소켓을 Wi-Fi에 묶는다. */
final class SharingPhone implements ProxyGateway {

    /** 공유하는 휴대폰이 알려준 상태. */
    static final class Reply {
        final boolean isDeviceAllowed;
        final boolean isInternetAvailable;

        Reply(boolean isDeviceAllowed, boolean isInternetAvailable) {
            this.isDeviceAllowed = isDeviceAllowed;
            this.isInternetAvailable = isInternetAvailable;
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int STATUS_REPLY_LIMIT_BYTES = 2_048;
    private static final String STATUS_SIGNATURE = "\"proxyConfigured\"";

    final Network wifiNetwork;
    private final InetAddress gatewayAddress;

    private SharingPhone(Network wifiNetwork, InetAddress gatewayAddress) {
        this.wifiNetwork = wifiNetwork;
        this.gatewayAddress = gatewayAddress;
    }

    /** @return Wi-Fi에 IPv4 게이트웨이가 아직 없으면 null */
    static SharingPhone fromWifi(Network wifiNetwork, LinkProperties wifiProperties) {
        for (RouteInfo route : wifiProperties.getRoutes()) {
            if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                return new SharingPhone(wifiNetwork, route.getGateway());
            }
        }
        return null;
    }

    boolean isSamePhone(SharingPhone otherPhone) {
        return otherPhone != null && wifiNetwork.equals(otherPhone.wifiNetwork)
                && gatewayAddress.equals(otherPhone.gatewayAddress);
    }

    @Override
    public InetAddress getAddress() {
        return gatewayAddress;
    }

    @Override
    public Socket connect(int port) throws IOException {
        Socket phoneSocket = new Socket();
        try {
            wifiNetwork.bindSocket(phoneSocket);
            phoneSocket.connect(new InetSocketAddress(gatewayAddress, port), CONNECT_TIMEOUT_MS);
            return phoneSocket;
        } catch (IOException | RuntimeException connectFailure) {
            phoneSocket.close();
            throw connectFailure;
        }
    }

    @Override
    public DatagramSocket openUdpSocket() throws IOException {
        DatagramSocket udpSocket = new DatagramSocket();
        try {
            wifiNetwork.bindSocket(udpSocket);
            return udpSocket;
        } catch (IOException | RuntimeException bindFailure) {
            udpSocket.close();
            throw bindFailure;
        }
    }

    /** @return 테더링쉐어를 실행 중이 아니거나 응답이 없으면 null */
    Reply askStatus(String ownDeviceName, String ownDeviceId) {
        try (Socket statusSocket = connect(SharingProtocol.HTTP_PROXY_PORT)) {
            statusSocket.setSoTimeout(CONNECT_TIMEOUT_MS);
            statusSocket.getOutputStream().write(buildStatusRequest(ownDeviceName, ownDeviceId));
            InputStream statusInput = statusSocket.getInputStream();
            byte[] replyBuffer = new byte[STATUS_REPLY_LIMIT_BYTES];
            int replyLength = 0;
            int readLength;
            while (replyLength < replyBuffer.length
                    && (readLength = statusInput.read(replyBuffer, replyLength, replyBuffer.length - replyLength)) != -1) {
                replyLength += readLength;
            }
            return parseReply(new String(replyBuffer, 0, replyLength, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException notReachable) {
            return null;
        }
    }

    /** 예전 버전은 deviceAllowed를 보내지 않으므로, 아니라고 분명히 답했을 때만 막힌 것으로 본다. */
    static Reply parseReply(String replyText) {
        if (!replyText.contains(STATUS_SIGNATURE)) {
            return null;
        }
        return new Reply(!replyText.contains("\"deviceAllowed\":false"),
                !replyText.contains("\"internetAvailable\":false"));
    }

    private static byte[] buildStatusRequest(String ownDeviceName, String ownDeviceId) throws IOException {
        String statusRequest = "GET /status HTTP/1.1\r\nHost: tethering-share\r\n"
                + SharingProtocol.DEVICE_NAME_HEADER + ": " + URLEncoder.encode(ownDeviceName, "UTF-8") + "\r\n"
                + SharingProtocol.DEVICE_ID_HEADER + ": " + ownDeviceId + "\r\n\r\n";
        return statusRequest.getBytes(StandardCharsets.US_ASCII);
    }
}
