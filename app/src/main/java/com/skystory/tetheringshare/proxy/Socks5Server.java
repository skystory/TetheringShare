package com.skystory.tetheringshare.proxy;

import com.skystory.tetheringshare.settings.DeviceAccessStore;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * SOCKS5 프록시. TCP(CONNECT)와 UDP(ASSOCIATE)를 모두 중계해,
 * HTTP 프록시로는 안 되는 UDP 통신(게임·음성 등)까지 전달한다.
 */
public final class Socks5Server extends ClientSocketServer {

    private static final byte SOCKS_VERSION = 0x05;
    private static final byte METHOD_NO_AUTH = 0x00;
    private static final byte CMD_CONNECT = 0x01;
    private static final byte CMD_UDP_ASSOCIATE = 0x03;
    private static final byte ATYP_IPV4 = 0x01;
    private static final byte ATYP_DOMAIN = 0x03;
    private static final byte ATYP_IPV6 = 0x04;

    private static final byte REPLY_OK = 0x00;
    private static final byte REPLY_GENERAL_FAILURE = 0x01;
    private static final byte REPLY_NOT_ALLOWED = 0x02;
    private static final byte REPLY_HOST_UNREACHABLE = 0x04;
    private static final byte REPLY_COMMAND_UNSUPPORTED = 0x07;

    private static final int CONTROL_TIMEOUT_MS = 60_000;
    private static final int UDP_BUFFER_BYTES = 64 * 1024;
    /** 상대가 말없이 사라진 경우를 위한 한도. 통신 중이면 끊지 않는다. */
    private static final long UDP_IDLE_LIMIT_MS = 3 * 60_000L;
    private static final int UDP_SEND_FAILURE_LIMIT = 5;

    private final InetAddress listenAddress;
    private final UpstreamConnector upstreamConnector;
    private final ConnectedDevices connectedDevices;
    private final DeviceAccessStore deviceAccessStore;

    public Socks5Server(InetAddress listenAddress, int listenPort, UpstreamConnector upstreamConnector,
                        ConnectedDevices connectedDevices, DeviceAccessStore deviceAccessStore) {
        super(listenAddress, listenPort);
        this.listenAddress = listenAddress;
        this.upstreamConnector = upstreamConnector;
        this.connectedDevices = connectedDevices;
        this.deviceAccessStore = deviceAccessStore;
    }

    @Override
    void serveClient(Socket clientSocket) throws IOException {
        clientSocket.setSoTimeout(CONTROL_TIMEOUT_MS);
        DataInputStream clientInput = new DataInputStream(clientSocket.getInputStream());
        OutputStream clientOutput = clientSocket.getOutputStream();

        if (!negotiateNoAuth(clientInput, clientOutput)) {
            return;
        }

        // 요청: VER CMD RSV ATYP DST.ADDR DST.PORT
        if (clientInput.readUnsignedByte() != (SOCKS_VERSION & 0xFF)) {
            return;
        }
        int command = clientInput.readUnsignedByte();
        clientInput.readUnsignedByte(); // RSV
        Target target = readTarget(clientInput);

        ConnectedDevice connectedDevice =
                connectedDevices.findOrAdd(clientSocket.getInetAddress().getHostAddress());
        connectedDevice.recordRequest(true, null, null);
        if (!deviceAccessStore.isAllowed(connectedDevice.getAccessKey())) {
            sendReply(clientOutput, REPLY_NOT_ALLOWED);
            return;
        }

        if (command == (CMD_CONNECT & 0xFF)) {
            handleConnect(clientSocket, clientInput, clientOutput, target, connectedDevice);
        } else if (command == (CMD_UDP_ASSOCIATE & 0xFF)) {
            handleUdpAssociate(clientSocket, clientInput, clientOutput, connectedDevice);
        } else {
            sendReply(clientOutput, REPLY_COMMAND_UNSUPPORTED);
        }
    }

    private boolean negotiateNoAuth(DataInputStream clientInput, OutputStream clientOutput) throws IOException {
        if (clientInput.readUnsignedByte() != (SOCKS_VERSION & 0xFF)) {
            return false;
        }
        int methodCount = clientInput.readUnsignedByte();
        skipFully(clientInput, methodCount);
        clientOutput.write(new byte[]{SOCKS_VERSION, METHOD_NO_AUTH});
        clientOutput.flush();
        return true;
    }

    private void handleConnect(Socket clientSocket, InputStream clientInput, OutputStream clientOutput,
                               Target target, ConnectedDevice connectedDevice) throws IOException {
        Socket originSocket;
        try {
            originSocket = upstreamConnector.connect(target.host, target.port);
        } catch (IOException connectFailure) {
            sendReply(clientOutput, REPLY_HOST_UNREACHABLE);
            return;
        }
        sendReply(clientOutput, REPLY_OK);
        relay(clientSocket, clientInput, originSocket, NOTHING, NOTHING,
                connectedDevice.trafficCounter, connectedDevice.getRateLimiter());
    }

    /**
     * UDP 중계. 클라이언트가 보내는 UDP 데이터그램을 받아 인터넷으로 보내고,
     * 응답을 다시 클라이언트로 돌려준다. 제어 연결(TCP)이 닫히면 중계도 끝낸다.
     */
    private void handleUdpAssociate(Socket clientSocket, InputStream controlInput, OutputStream clientOutput,
                                    ConnectedDevice connectedDevice) throws IOException {
        DatagramSocket clientUdpSocket = new DatagramSocket(0, listenAddress);
        DatagramSocket internetUdpSocket;
        try {
            internetUdpSocket = upstreamConnector.openUdpSocket();
        } catch (IOException noUdp) {
            clientUdpSocket.close();
            sendReply(clientOutput, REPLY_GENERAL_FAILURE);
            return;
        }

        sendUdpAssociateReply(clientOutput, clientUdpSocket.getLocalPort());

        UdpRelay udpRelay = new UdpRelay(
                clientSocket, clientUdpSocket, internetUdpSocket, connectedDevice);
        Thread fromClientThread = new Thread(udpRelay::pumpClientToInternet, "socks-udp-out");
        Thread fromInternetThread = new Thread(udpRelay::pumpInternetToClient, "socks-udp-in");
        fromClientThread.start();
        fromInternetThread.start();
        try {
            waitUntilControlCloses(controlInput, udpRelay);
        } finally {
            clientUdpSocket.close();
            internetUdpSocket.close();
        }
    }

    /** 제어 연결이 열려 있는 동안 기다린다. 제어 연결로는 데이터가 오지 않으므로 읽기 시간 초과는 정상이다. */
    private static void waitUntilControlCloses(InputStream controlInput, UdpRelay udpRelay) throws IOException {
        while (true) {
            try {
                if (controlInput.read() == -1) {
                    return;
                }
            } catch (SocketTimeoutException stillOpen) {
                if (udpRelay.isIdleTooLong()) {
                    return;
                }
            }
        }
    }

    /** 한 UDP 연결(association)의 양방향 중계. */
    private final class UdpRelay {
        private final DatagramSocket clientUdpSocket;
        private final DatagramSocket internetUdpSocket;
        private final Socket controlSocket;
        private final InetAddress clientAddress;
        private final ConnectedDevice connectedDevice;
        private volatile InetSocketAddress clientEndpoint;
        private volatile long lastTransferAtMs = System.currentTimeMillis();
        private int consecutiveSendFailures;

        UdpRelay(Socket controlSocket, DatagramSocket clientUdpSocket, DatagramSocket internetUdpSocket,
                 ConnectedDevice connectedDevice) {
            this.controlSocket = controlSocket;
            this.clientUdpSocket = clientUdpSocket;
            this.internetUdpSocket = internetUdpSocket;
            this.clientAddress = controlSocket.getInetAddress();
            this.connectedDevice = connectedDevice;
        }

        boolean isIdleTooLong() {
            return System.currentTimeMillis() - lastTransferAtMs > UDP_IDLE_LIMIT_MS;
        }

        void pumpClientToInternet() {
            byte[] buffer = new byte[UDP_BUFFER_BYTES];
            while (!clientUdpSocket.isClosed()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    clientUdpSocket.receive(packet);
                } catch (IOException closed) {
                    return;
                }
                // 중계를 요청한 기기가 보낸 것만 받는다.
                if (!packet.getAddress().equals(clientAddress)) {
                    continue;
                }
                clientEndpoint = new InetSocketAddress(packet.getAddress(), packet.getPort());
                try {
                    forwardToInternet(packet);
                } catch (IOException | RuntimeException undeliverable) {
                    // 주소를 못 찾거나 형식이 틀린 데이터그램 하나 때문에 중계를 멈추지 않는다.
                }
            }
        }

        /** SOCKS UDP 헤더(RSV2 FRAG1 ATYP ADDR PORT)를 벗겨 실제 목적지로 보낸다. */
        private void forwardToInternet(DatagramPacket packet) throws IOException {
            byte[] data = packet.getData();
            int length = packet.getLength();
            if (length < 4 || data[2] != 0) {
                return; // 조각난(FRAG) 패킷은 지원하지 않는다.
            }
            int offset = 3;
            int addressType = data[offset++];
            InetAddress targetAddress;
            if (addressType == ATYP_IPV4 || addressType == ATYP_IPV6) {
                int addressLength = addressType == ATYP_IPV4 ? 4 : 16;
                byte[] rawAddress = new byte[addressLength];
                System.arraycopy(data, offset, rawAddress, 0, addressLength);
                offset += addressLength;
                targetAddress = InetAddress.getByAddress(rawAddress);
            } else if (addressType == ATYP_DOMAIN) {
                int domainLength = data[offset++] & 0xFF;
                String domain = new String(data, offset, domainLength, java.nio.charset.StandardCharsets.US_ASCII);
                offset += domainLength;
                targetAddress = firstPublicAddress(domain);
            } else {
                return;
            }
            int targetPort = ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
            offset += 2;
            if (offset > length) {
                return; // 헤더가 잘린 패킷이다.
            }
            if (targetAddress == null || isInternalAddress(targetAddress)) {
                return;
            }
            int payloadLength = length - offset;
            limitSpeed(payloadLength);
            try {
                internetUdpSocket.send(new DatagramPacket(data, offset, payloadLength, targetAddress, targetPort));
                consecutiveSendFailures = 0;
            } catch (IOException sendFailure) {
                // 모바일 데이터가 바뀌면 이전 소켓은 계속 실패한다. 끝내면 상대가 새 중계를 연다.
                if (++consecutiveSendFailures >= UDP_SEND_FAILURE_LIMIT) {
                    endRelay();
                }
                return;
            }
            lastTransferAtMs = System.currentTimeMillis();
            connectedDevice.trafficCounter.addUploaded(payloadLength);
        }

        void pumpInternetToClient() {
            byte[] buffer = new byte[UDP_BUFFER_BYTES];
            while (!internetUdpSocket.isClosed()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    internetUdpSocket.receive(packet);
                } catch (IOException closed) {
                    endRelay();
                    return;
                }
                try {
                    forwardToClient(packet);
                } catch (IOException undeliverable) {
                    // 상대에게 보내지 못한 데이터그램은 버린다.
                }
            }
        }

        /** 인터넷에서 온 응답에 SOCKS UDP 헤더를 붙여 클라이언트로 돌려준다. */
        private void forwardToClient(DatagramPacket packet) throws IOException {
            InetSocketAddress endpoint = clientEndpoint;
            if (endpoint == null) {
                return;
            }
            byte[] rawAddress = packet.getAddress().getAddress();
            byte addressType = rawAddress.length == 4 ? ATYP_IPV4 : ATYP_IPV6;
            int headerLength = 3 + 1 + rawAddress.length + 2;
            byte[] wrapped = new byte[headerLength + packet.getLength()];
            wrapped[0] = 0;
            wrapped[1] = 0;
            wrapped[2] = 0; // FRAG
            wrapped[3] = addressType;
            System.arraycopy(rawAddress, 0, wrapped, 4, rawAddress.length);
            int portIndex = 4 + rawAddress.length;
            wrapped[portIndex] = (byte) (packet.getPort() >> 8);
            wrapped[portIndex + 1] = (byte) packet.getPort();
            System.arraycopy(packet.getData(), 0, wrapped, headerLength, packet.getLength());

            limitSpeed(packet.getLength());
            clientUdpSocket.send(new DatagramPacket(wrapped, wrapped.length, endpoint));
            lastTransferAtMs = System.currentTimeMillis();
            connectedDevice.trafficCounter.addDownloaded(packet.getLength());
        }

        private void endRelay() {
            SocketRelay.closeQuietly(controlSocket);
        }

        private void limitSpeed(int byteCount) {
            RateLimiter rateLimiter = connectedDevice.getRateLimiter();
            if (rateLimiter != null) {
                rateLimiter.acquire(byteCount);
            }
        }

        private InetAddress firstPublicAddress(String domain) throws IOException {
            for (InetAddress candidate : upstreamConnector.resolveAddresses(domain)) {
                if (!isInternalAddress(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
    }

    private static boolean isInternalAddress(InetAddress address) {
        return address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress();
    }

    private Target readTarget(DataInputStream clientInput) throws IOException {
        int addressType = clientInput.readUnsignedByte();
        String host;
        if (addressType == (ATYP_IPV4 & 0xFF)) {
            host = readIpAddress(clientInput, 4);
        } else if (addressType == (ATYP_IPV6 & 0xFF)) {
            host = readIpAddress(clientInput, 16);
        } else if (addressType == (ATYP_DOMAIN & 0xFF)) {
            int domainLength = clientInput.readUnsignedByte();
            byte[] domain = new byte[domainLength];
            clientInput.readFully(domain);
            host = new String(domain, java.nio.charset.StandardCharsets.US_ASCII);
        } else {
            throw new IOException("지원하지 않는 주소 형식");
        }
        int port = clientInput.readUnsignedShort();
        return new Target(host, port);
    }

    private static String readIpAddress(DataInputStream clientInput, int byteCount) throws IOException {
        byte[] rawAddress = new byte[byteCount];
        clientInput.readFully(rawAddress);
        return InetAddress.getByAddress(rawAddress).getHostAddress();
    }

    private void sendReply(OutputStream clientOutput, byte replyCode) throws IOException {
        // VER REP RSV ATYP BND.ADDR(0.0.0.0) BND.PORT(0)
        clientOutput.write(new byte[]{SOCKS_VERSION, replyCode, 0, ATYP_IPV4, 0, 0, 0, 0, 0, 0});
        clientOutput.flush();
    }

    private void sendUdpAssociateReply(OutputStream clientOutput, int boundPort) throws IOException {
        byte[] boundAddress = listenAddress.getAddress();
        byte addressType = boundAddress.length == 4 ? ATYP_IPV4 : ATYP_IPV6;
        byte[] reply = new byte[4 + boundAddress.length + 2];
        reply[0] = SOCKS_VERSION;
        reply[1] = REPLY_OK;
        reply[2] = 0;
        reply[3] = addressType;
        System.arraycopy(boundAddress, 0, reply, 4, boundAddress.length);
        reply[4 + boundAddress.length] = (byte) (boundPort >> 8);
        reply[5 + boundAddress.length] = (byte) boundPort;
        clientOutput.write(reply);
        clientOutput.flush();
    }

    private static void skipFully(InputStream input, int byteCount) throws IOException {
        for (int remaining = byteCount; remaining > 0; remaining--) {
            if (input.read() == -1) {
                throw new IOException("연결이 일찍 끊김");
            }
        }
    }

    private static final byte[] NOTHING = new byte[0];

    private static final class Target {
        final String host;
        final int port;

        Target(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }
}
