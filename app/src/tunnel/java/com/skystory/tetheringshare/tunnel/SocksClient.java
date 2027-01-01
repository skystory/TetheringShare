package com.skystory.tetheringshare.tunnel;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;

/** 공유하는 휴대폰의 SOCKS5 서버에 요청을 보낸다. */
final class SocksClient {

    private static final int SOCKS_VERSION = 5;
    private static final int COMMAND_CONNECT = 1;
    private static final int COMMAND_UDP_ASSOCIATE = 3;
    private static final int ADDRESS_IPV4 = 1;
    private static final int ADDRESS_IPV6 = 4;

    /** 공유하는 휴대폰이 인터넷 서버에 연결하는 시간까지 기다린다. */
    private static final int REPLY_TIMEOUT_MS = 25_000;

    private SocksClient() {
    }

    /** 인터넷 서버까지 이어진 TCP 연결을 돌려준다. */
    static Socket connectTcp(ProxyGateway proxyGateway, int targetAddress, int targetPort) throws IOException {
        Socket proxySocket = proxyGateway.connect(SharingProtocol.SOCKS_PROXY_PORT);
        try {
            request(proxySocket, COMMAND_CONNECT, targetAddress, targetPort);
            return proxySocket;
        } catch (IOException | RuntimeException requestFailure) {
            closeQuietly(proxySocket);
            throw requestFailure;
        }
    }

    /** UDP 중계를 요청한다. 제어 연결이 열려 있는 동안 중계가 유지된다. @return UDP를 보낼 포트 */
    static int requestUdpRelay(Socket controlSocket) throws IOException {
        return request(controlSocket, COMMAND_UDP_ASSOCIATE, 0, 0);
    }

    private static int request(Socket proxySocket, int command, int targetAddress, int targetPort)
            throws IOException {
        proxySocket.setTcpNoDelay(true);
        proxySocket.setSoTimeout(REPLY_TIMEOUT_MS);

        // 인증 방식 협상(3바이트)과 요청(10바이트)을 한 번에 보내 왕복을 줄인다.
        byte[] greetingAndRequest = new byte[13];
        greetingAndRequest[0] = SOCKS_VERSION;
        greetingAndRequest[1] = 1;
        greetingAndRequest[3] = SOCKS_VERSION;
        greetingAndRequest[4] = (byte) command;
        greetingAndRequest[6] = ADDRESS_IPV4;
        Ipv4Packets.writeInt32(greetingAndRequest, 7, targetAddress);
        Ipv4Packets.writeUint16(greetingAndRequest, 11, targetPort);
        proxySocket.getOutputStream().write(greetingAndRequest);

        DataInputStream proxyInput = new DataInputStream(proxySocket.getInputStream());
        if (proxyInput.readUnsignedByte() != SOCKS_VERSION || proxyInput.readUnsignedByte() != 0) {
            throw new IOException("SOCKS 협상 실패");
        }
        proxyInput.readUnsignedByte();
        int replyCode = proxyInput.readUnsignedByte();
        proxyInput.readUnsignedByte();
        int addressType = proxyInput.readUnsignedByte();
        proxyInput.readFully(new byte[addressType == ADDRESS_IPV6 ? 16 : 4]);
        int boundPort = proxyInput.readUnsignedShort();
        if (replyCode != 0) {
            throw new IOException("SOCKS 거절: " + replyCode);
        }
        proxySocket.setSoTimeout(0);
        return boundPort;
    }

    static void closeQuietly(java.io.Closeable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (IOException ignored) {
            // 이미 닫힌 연결이다.
        }
    }
}
