package com.skystory.tetheringshare.tunnel;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.Queue;

/** SOCKS5 서버를 거쳐 여러 인터넷 주소와 UDP를 주고받는 통로. */
final class SocksUdpChannel implements Runnable {

    interface Receiver {
        void onDatagram(int sourceAddress, int sourcePort, byte[] buffer, int payloadOffset, int payloadLength);
    }

    /** RSV(2) FRAG(1) ATYP(1) IPv4(4) PORT(2) */
    static final int SOCKS_UDP_HEADER_BYTES = 10;

    private static final int ADDRESS_IPV4 = 1;
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final int WAITING_DATAGRAM_LIMIT = 32;
    private static final int CONTROL_CHECK_INTERVAL_MS = 3_000;

    private final ProxyGateway proxyGateway;
    private final Receiver receiver;
    private final Queue<byte[]> waitingDatagrams = new ArrayDeque<>();

    private Socket controlSocket;
    private DatagramSocket udpSocket;
    private int relayPort;
    private boolean isReady;
    private volatile boolean isClosed;

    SocksUdpChannel(ProxyGateway proxyGateway, Receiver receiver) {
        this.proxyGateway = proxyGateway;
        this.receiver = receiver;
    }

    boolean isClosed() {
        return isClosed;
    }

    /** 통로를 열고, 닫힐 때까지 받은 데이터를 전달한다. */
    @Override
    public void run() {
        try {
            open();
            receiveUntilClosed();
        } catch (IOException | RuntimeException channelFailure) {
            // 공유하는 휴대폰과 끊겼다. 다음에 보낼 때 새 통로를 연다.
        } finally {
            close();
        }
    }

    private void open() throws IOException {
        Socket newControlSocket = proxyGateway.connect(SharingProtocol.SOCKS_PROXY_PORT);
        synchronized (this) {
            controlSocket = newControlSocket;
        }
        int openedRelayPort = SocksClient.requestUdpRelay(newControlSocket);
        DatagramSocket newUdpSocket = proxyGateway.openUdpSocket();
        newUdpSocket.setSoTimeout(CONTROL_CHECK_INTERVAL_MS);
        synchronized (this) {
            udpSocket = newUdpSocket;
            relayPort = openedRelayPort;
            isReady = true;
            for (byte[] waitingDatagram : waitingDatagrams) {
                sendNow(waitingDatagram);
            }
            waitingDatagrams.clear();
        }
        if (isClosed) {
            throw new IOException("여는 중에 닫힘");
        }
    }

    void send(int targetAddress, int targetPort, byte[] payload, int payloadOffset, int payloadLength) {
        byte[] datagram = new byte[SOCKS_UDP_HEADER_BYTES + payloadLength];
        datagram[3] = ADDRESS_IPV4;
        Ipv4Packets.writeInt32(datagram, 4, targetAddress);
        Ipv4Packets.writeUint16(datagram, 8, targetPort);
        System.arraycopy(payload, payloadOffset, datagram, SOCKS_UDP_HEADER_BYTES, payloadLength);
        synchronized (this) {
            if (isReady) {
                sendNow(datagram);
            } else if (!isClosed && waitingDatagrams.size() < WAITING_DATAGRAM_LIMIT) {
                waitingDatagrams.add(datagram);
            }
        }
    }

    private void sendNow(byte[] datagram) {
        try {
            udpSocket.send(new DatagramPacket(datagram, datagram.length, proxyGateway.getAddress(), relayPort));
        } catch (IOException datagramLost) {
            // UDP는 잃어버릴 수 있는 통신이라 앱이 알아서 다시 보낸다.
        }
    }

    private void receiveUntilClosed() throws IOException {
        byte[] receiveBuffer = new byte[BUFFER_BYTES];
        long nextControlCheckAtMs = System.currentTimeMillis() + CONTROL_CHECK_INTERVAL_MS;
        while (!isClosed) {
            DatagramPacket received = new DatagramPacket(receiveBuffer, receiveBuffer.length);
            try {
                udpSocket.receive(received);
                deliver(receiveBuffer, received.getLength());
            } catch (SocketTimeoutException nothingReceived) {
                // 조용한 동안에는 아래에서 제어 연결만 확인한다.
            }
            if (System.currentTimeMillis() >= nextControlCheckAtMs) {
                checkControlConnection();
                nextControlCheckAtMs = System.currentTimeMillis() + CONTROL_CHECK_INTERVAL_MS;
            }
        }
    }

    private void deliver(byte[] receiveBuffer, int receivedLength) {
        boolean isSupported = receivedLength >= SOCKS_UDP_HEADER_BYTES
                && receiveBuffer[2] == 0 && receiveBuffer[3] == ADDRESS_IPV4;
        if (isSupported) {
            receiver.onDatagram(Ipv4Packets.readInt32(receiveBuffer, 4), Ipv4Packets.readUint16(receiveBuffer, 8),
                    receiveBuffer, SOCKS_UDP_HEADER_BYTES, receivedLength - SOCKS_UDP_HEADER_BYTES);
        }
    }

    /** 공유하는 휴대폰이 중계를 끝냈는지 확인한다. UDP만 봐서는 알 수 없다. */
    private void checkControlConnection() throws IOException {
        controlSocket.setSoTimeout(1);
        try {
            if (controlSocket.getInputStream().read() == -1) {
                throw new IOException("UDP 중계가 끝남");
            }
        } catch (SocketTimeoutException stillOpen) {
            // 정상: 제어 연결로는 데이터가 오지 않는다.
        }
    }

    void close() {
        isClosed = true;
        synchronized (this) {
            isReady = false;
            waitingDatagrams.clear();
            SocksClient.closeQuietly(controlSocket);
            SocksClient.closeQuietly(udpSocket);
        }
    }
}
