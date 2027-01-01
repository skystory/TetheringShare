package com.skystory.tetheringshare.tunnel;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;

/** 공유하는 휴대폰으로 나가는 통로. */
interface ProxyGateway {

    /** 공유하는 휴대폰의 주소(예: 192.168.49.1) */
    InetAddress getAddress();

    /** 공유하는 휴대폰의 포트에 TCP로 연결한다. */
    Socket connect(int port) throws IOException;

    /** 공유하는 휴대폰과 UDP를 주고받을 소켓을 연다. */
    DatagramSocket openUdpSocket() throws IOException;
}
