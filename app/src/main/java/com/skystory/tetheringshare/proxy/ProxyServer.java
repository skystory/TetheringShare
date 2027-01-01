package com.skystory.tetheringshare.proxy;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import com.skystory.tetheringshare.settings.DeviceAccessStore;
import com.skystory.tetheringshare.tunnel.SharingProtocol;

/**
 * 한 포트에서 두 가지 일을 하는 서버.
 * 프록시 요청은 인터넷으로 전달하고, 주소로 직접 접속하면 설정 안내 페이지를 보여준다.
 */
public final class ProxyServer extends ClientSocketServer {

    /** 실제로 존재할 수 없는 주소. 프록시 설정을 마친 기기만 이 주소로 앱에 도달한다. */
    public static final String PROXY_CHECK_HOST = "proxy-check.invalid";

    private static final int REQUEST_HEAD_TIMEOUT_MS = 30_000;
    private static final byte[] NOTHING = new byte[0];
    private static final byte[] TUNNEL_READY_RESPONSE =
            "HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    private final String ownHost;
    private final UpstreamConnector upstreamConnector;
    private final LocalSite localSite;
    private final ConnectedDevices connectedDevices;
    private final DeviceAccessStore deviceAccessStore;

    public ProxyServer(InetAddress listenAddress, int listenPort, UpstreamConnector upstreamConnector,
                       LocalSite localSite, ConnectedDevices connectedDevices,
                       DeviceAccessStore deviceAccessStore) {
        super(listenAddress, listenPort);
        this.ownHost = listenAddress.getHostAddress();
        this.upstreamConnector = upstreamConnector;
        this.localSite = localSite;
        this.connectedDevices = connectedDevices;
        this.deviceAccessStore = deviceAccessStore;
    }

    @Override
    void serveClient(Socket clientSocket) throws IOException {
        clientSocket.setSoTimeout(REQUEST_HEAD_TIMEOUT_MS);
        BufferedInputStream clientInput = new BufferedInputStream(clientSocket.getInputStream());

        ProxyRequest request;
        try {
            request = ProxyRequest.read(clientInput);
        } catch (ProtocolException malformedRequest) {
            respondError(clientSocket, "400 Bad Request", "잘못된 요청입니다.");
            return;
        }
        if (request == null) {
            return;
        }

        ConnectedDevice connectedDevice = connectedDevices.findOrAdd(clientSocket.getInetAddress().getHostAddress());
        connectedDevice.recordRequest(request.kind != ProxyRequest.Kind.DIRECT,
                request.findHeader("User-Agent"), decodeDeviceName(request.findHeader(SharingProtocol.DEVICE_NAME_HEADER)));
        connectedDevice.recordReportedId(request.findHeader(SharingProtocol.DEVICE_ID_HEADER));

        boolean isForThisApp = request.kind == ProxyRequest.Kind.DIRECT || isOwnHost(request.targetHost);
        boolean isDeviceAllowed = deviceAccessStore.isAllowed(connectedDevice.getAccessKey());
        if (!isForThisApp && !isDeviceAllowed) {
            // 허용되지 않은 기기: 안내 페이지로 돌려보내 승인을 기다리게 한다.
            if (request.kind == ProxyRequest.Kind.TUNNEL) {
                respondError(clientSocket, "403 Forbidden", "승인되지 않은 기기입니다. 공유하는 휴대폰에서 허용해 주세요.");
            } else {
                localSite.respond("/blocked", true, false)
                        .writeTo(clientSocket.getOutputStream(), !request.method.equals("HEAD"));
                clientSocket.shutdownOutput();
            }
        } else if (!isForThisApp) {
            relayToOrigin(clientSocket, clientInput, request, connectedDevice);
        } else if (request.kind == ProxyRequest.Kind.TUNNEL) {
            respondError(clientSocket, "403 Forbidden", "허용되지 않는 주소입니다.");
        } else {
            // 받는 앱으로 연결한 기기는 프록시를 거치지 않고 안내 페이지에 바로 접속한다.
            boolean requestedThroughProxy = request.kind == ProxyRequest.Kind.FORWARD
                    || connectedDevice.isReceiveAppRunning();
            localSite.respond(request.path, requestedThroughProxy, isDeviceAllowed)
                    .writeTo(clientSocket.getOutputStream(), !request.method.equals("HEAD"));
            clientSocket.shutdownOutput();
        }
    }

    private void relayToOrigin(Socket clientSocket, BufferedInputStream clientInput, ProxyRequest request,
                               ConnectedDevice connectedDevice) throws IOException {
        Socket originSocket;
        try {
            originSocket = upstreamConnector.connect(request.targetHost, request.targetPort);
        } catch (IOException connectFailure) {
            respondError(clientSocket, "502 Bad Gateway", "서버에 연결하지 못했습니다: " + connectFailure.getMessage());
            return;
        }

        boolean isTunnel = request.kind == ProxyRequest.Kind.TUNNEL;
        relay(clientSocket, clientInput, originSocket,
                isTunnel ? TUNNEL_READY_RESPONSE : NOTHING,
                isTunnel ? NOTHING : request.toOriginRequestHead(),
                connectedDevice.trafficCounter, connectedDevice.getRateLimiter());
    }

    private static String decodeDeviceName(String encodedName) {
        if (encodedName == null) {
            return null;
        }
        try {
            return URLDecoder.decode(encodedName, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException malformedName) {
            return null;
        }
    }

    private boolean isOwnHost(String requestedHost) {
        return requestedHost.equalsIgnoreCase(PROXY_CHECK_HOST) || requestedHost.equals(ownHost);
    }

    private static void respondError(Socket clientSocket, String statusLine, String message) throws IOException {
        LocalResponse.error(statusLine, message).writeTo(clientSocket.getOutputStream(), true);
    }
}
