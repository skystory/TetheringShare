package com.skystory.tetheringshare.vpn.net;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;

/** 프록시가 실제 인터넷 서버에 연결할 때 사용하는 통로. */
public interface UpstreamConnector {

    Socket connect(String targetHost, int targetPort) throws IOException;

    /** 인터넷으로 나가는 UDP 소켓. SOCKS5 UDP 중계에 쓴다. */
    default DatagramSocket openUdpSocket() throws IOException {
        throw new IOException("UDP를 지원하지 않음");
    }

    /** 호스트 이름을 인터넷 쪽 네트워크로 해석한다. */
    default InetAddress[] resolveAddresses(String host) throws IOException {
        return InetAddress.getAllByName(host);
    }
}
