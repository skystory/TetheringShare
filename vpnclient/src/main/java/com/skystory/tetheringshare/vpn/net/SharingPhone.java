package com.skystory.tetheringshare.vpn.net;

import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** 현재 Wi-Fi를 만든 휴대폰(테더링쉐어). 프록시가 살아 있는지 확인하고 연결한다. */
public final class SharingPhone {

    /** 테더링쉐어의 프록시 포트와 기기 이름 헤더(두 앱이 같아야 한다). */
    public static final int PROXY_PORT = 8282;
    public static final String DEVICE_NAME_HEADER = "X-Tethering-Device";

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int STATUS_REPLY_LIMIT_BYTES = 2_048;
    private static final String STATUS_SIGNATURE = "proxyConfigured";

    public final Network wifiNetwork;
    public final String proxyHost;

    private SharingPhone(Network wifiNetwork, String proxyHost) {
        this.wifiNetwork = wifiNetwork;
        this.proxyHost = proxyHost;
    }

    /** @return Wi-Fi에 IPv4 게이트웨이가 아직 없으면 null */
    public static SharingPhone fromWifi(Network wifiNetwork, LinkProperties wifiProperties) {
        for (RouteInfo route : wifiProperties.getRoutes()) {
            if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                return new SharingPhone(wifiNetwork, route.getGateway().getHostAddress());
            }
        }
        return null;
    }

    public Socket connect() throws IOException {
        Socket proxySocket = new Socket();
        try {
            wifiNetwork.bindSocket(proxySocket);
            proxySocket.connect(new InetSocketAddress(proxyHost, PROXY_PORT), CONNECT_TIMEOUT_MS);
            return proxySocket;
        } catch (IOException connectFailure) {
            proxySocket.close();
            throw connectFailure;
        }
    }

    public boolean isRunningTetheringShare(String ownDeviceName) {
        try (Socket statusSocket = connect()) {
            statusSocket.setSoTimeout(CONNECT_TIMEOUT_MS);
            statusSocket.getOutputStream().write(buildStatusRequest(ownDeviceName));
            InputStream statusInput = statusSocket.getInputStream();
            StringBuilder statusReply = new StringBuilder();
            int nextByte;
            while (statusReply.length() < STATUS_REPLY_LIMIT_BYTES && (nextByte = statusInput.read()) != -1) {
                statusReply.append((char) nextByte);
            }
            return statusReply.indexOf(STATUS_SIGNATURE) >= 0;
        } catch (IOException notReachable) {
            return false;
        }
    }

    private static byte[] buildStatusRequest(String ownDeviceName) throws IOException {
        String statusRequest = "GET /status HTTP/1.1\r\nHost: tethering-share\r\n"
                + DEVICE_NAME_HEADER + ": " + URLEncoder.encode(ownDeviceName, "UTF-8") + "\r\n\r\n";
        return statusRequest.getBytes(StandardCharsets.US_ASCII);
    }
}
