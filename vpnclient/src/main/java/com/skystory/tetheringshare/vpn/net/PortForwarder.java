package com.skystory.tetheringshare.vpn.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

/** 이 휴대폰 안의 주소(127.0.0.1)로 들어온 연결을 공유하는 휴대폰의 프록시로 그대로 넘긴다. */
public final class PortForwarder extends ClientSocketServer {

    public static final String LOCAL_HOST = "127.0.0.1";

    private static final int ANY_FREE_PORT = 0;
    private static final byte[] NOTHING = new byte[0];

    private final String proxyHost;
    private final int proxyPort;
    private final UpstreamConnector upstreamConnector;
    private final TrafficCounter trafficCounter = new TrafficCounter();

    public TrafficCounter getTrafficCounter() {
        return trafficCounter;
    }

    public PortForwarder(String proxyHost, int proxyPort, UpstreamConnector upstreamConnector)
            throws IOException {
        super(InetAddress.getByName(LOCAL_HOST), ANY_FREE_PORT);
        this.proxyHost = proxyHost;
        this.proxyPort = proxyPort;
        this.upstreamConnector = upstreamConnector;
    }

    @Override
    void serveClient(Socket clientSocket) throws IOException {
        Socket proxySocket = upstreamConnector.connect(proxyHost, proxyPort);
        relay(clientSocket, clientSocket.getInputStream(), proxySocket, NOTHING, NOTHING, trafficCounter, null);
    }
}
