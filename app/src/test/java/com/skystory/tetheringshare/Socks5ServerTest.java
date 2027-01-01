package com.skystory.tetheringshare;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.skystory.tetheringshare.proxy.ConnectedDevices;
import com.skystory.tetheringshare.proxy.Socks5Server;
import com.skystory.tetheringshare.proxy.UpstreamConnector;
import com.skystory.tetheringshare.settings.DeviceAccessStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** 실제 소켓으로 SOCKS5 TCP/UDP 중계를 확인한다. 화이트리스트는 항상 허용으로 둔다. */
public class Socks5ServerTest {

    private static final int TIMEOUT_MS = 5_000;
    private final InetAddress loopback = InetAddress.getByName("127.0.0.1");

    private InetAddress privateAddress;
    private ServerSocket tcpEchoServer;
    private DatagramSocket udpEchoServer;
    private Socks5Server socks5Server;

    public Socks5ServerTest() throws Exception {
    }

    @Before
    public void startServers() throws Exception {
        privateAddress = findSiteLocalAddress();
        tcpEchoServer = new ServerSocket(0, 10, loopback);
        udpEchoServer = new DatagramSocket(0, privateAddress);
        startTcpEcho();
        startUdpEcho();

        ConnectedDevices connectedDevices = new ConnectedDevices(0);
        DeviceAccessStore alwaysAllow = new DeviceAccessStore(null) {
            @Override
            public boolean isWhitelistEnabled() {
                return false;
            }

            @Override
            public boolean isAllowed(String deviceName) {
                return true;
            }
        };
        UpstreamConnector directConnector = new UpstreamConnector() {
            @Override
            public Socket connect(String host, int port) throws IOException {
                return new Socket(InetAddress.getByName(host), port);
            }

            @Override
            public DatagramSocket openUdpSocket() throws IOException {
                return new DatagramSocket();
            }

            @Override
            public InetAddress[] resolveAddresses(String host) throws IOException {
                return InetAddress.getAllByName(host);
            }
        };
        socks5Server = new Socks5Server(loopback, 0, directConnector, connectedDevices, alwaysAllow);
        socks5Server.start();
    }

    @After
    public void stopServers() throws Exception {
        socks5Server.stop();
        tcpEchoServer.close();
        udpEchoServer.close();
    }

    @Test(timeout = TIMEOUT_MS)
    public void connectRelaysTcpData() throws Exception {
        try (Socket clientSocket = new Socket(loopback, socks5Server.getLocalPort())) {
            OutputStream out = clientSocket.getOutputStream();
            DataInputStream in = new DataInputStream(clientSocket.getInputStream());

            out.write(new byte[]{5, 1, 0});
            assertArrayEquals(new byte[]{5, 0}, readBytes(in, 2));

            out.write(connectRequestToLoopback(tcpEchoServer.getLocalPort()));
            byte[] reply = readBytes(in, 10);
            assertEquals(5, reply[0]);
            assertEquals(0, reply[1]);

            out.write("hello".getBytes(StandardCharsets.UTF_8));
            assertEquals("HELLO", new String(readBytes(in, 5), StandardCharsets.UTF_8));
        }
    }

    @Test(timeout = TIMEOUT_MS)
    public void udpAssociateRelaysDatagrams() throws Exception {
        try (Socket controlSocket = new Socket(loopback, socks5Server.getLocalPort())) {
            OutputStream out = controlSocket.getOutputStream();
            DataInputStream in = new DataInputStream(controlSocket.getInputStream());

            out.write(new byte[]{5, 1, 0});
            readBytes(in, 2);
            // UDP ASSOCIATE, 요청 주소 0.0.0.0:0
            out.write(new byte[]{5, 3, 0, 1, 0, 0, 0, 0, 0, 0});
            byte[] reply = readBytes(in, 10);
            assertEquals(0, reply[1]);
            int relayPort = ((reply[8] & 0xFF) << 8) | (reply[9] & 0xFF);

            try (DatagramSocket clientUdp = new DatagramSocket()) {
                byte[] wrapped = wrapUdp(udpEchoServer.getLocalPort(), "ping".getBytes(StandardCharsets.UTF_8));
                clientUdp.send(new DatagramPacket(wrapped, wrapped.length,
                        new InetSocketAddress(loopback, relayPort)));

                byte[] buffer = new byte[2048];
                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                clientUdp.setSoTimeout(TIMEOUT_MS);
                clientUdp.receive(response);
                // 헤더(3 + 1 + 4 + 2 = 10바이트) 뒤가 실제 데이터
                String echoed = new String(buffer, 10, response.getLength() - 10, StandardCharsets.UTF_8);
                assertEquals("PING", echoed);
            }
        }
    }

    /** 없는 주소나 잘린 패킷 하나 때문에 게임·통화 전체가 끊기면 안 된다. */
    @Test(timeout = TIMEOUT_MS)
    public void udpRelaySurvivesBadDatagrams() throws Exception {
        try (Socket controlSocket = new Socket(loopback, socks5Server.getLocalPort());
             DatagramSocket clientUdp = new DatagramSocket()) {
            OutputStream out = controlSocket.getOutputStream();
            DataInputStream in = new DataInputStream(controlSocket.getInputStream());
            out.write(new byte[]{5, 1, 0});
            readBytes(in, 2);
            out.write(new byte[]{5, 3, 0, 1, 0, 0, 0, 0, 0, 0});
            byte[] reply = readBytes(in, 10);
            InetSocketAddress relayAddress =
                    new InetSocketAddress(loopback, ((reply[8] & 0xFF) << 8) | (reply[9] & 0xFF));

            byte[] unknownDomain = {0, 0, 0, 3, 9, 'a', '.', 'i', 'n', 'v', 'a', 'l', 'i', 'd', 0, 53, 'q'};
            byte[] truncatedHeader = {0, 0, 0, 1};
            byte[] overlongDomain = {0, 0, 0, 3, (byte) 255, 'a'};
            byte[] normalDatagram = wrapUdp(udpEchoServer.getLocalPort(), "ping".getBytes(StandardCharsets.UTF_8));
            for (byte[] datagram : new byte[][]{unknownDomain, truncatedHeader, overlongDomain, {}, normalDatagram}) {
                clientUdp.send(new DatagramPacket(datagram, datagram.length, relayAddress));
            }

            byte[] responseBuffer = new byte[2048];
            DatagramPacket response = new DatagramPacket(responseBuffer, responseBuffer.length);
            clientUdp.setSoTimeout(TIMEOUT_MS);
            clientUdp.receive(response);
            assertEquals("PING",
                    new String(responseBuffer, 10, response.getLength() - 10, StandardCharsets.UTF_8));
        }
    }

    @Test(timeout = TIMEOUT_MS)
    public void blockedDeviceGetsNotAllowedReply() throws Exception {
        ConnectedDevices connectedDevices = new ConnectedDevices(0);
        DeviceAccessStore denyAll = new DeviceAccessStore(null) {
            @Override
            public boolean isWhitelistEnabled() {
                return true;
            }

            @Override
            public boolean isAllowed(String deviceName) {
                return false;
            }
        };
        Socks5Server strictServer = new Socks5Server(loopback, 0,
                (host, port) -> new Socket(host, port), connectedDevices, denyAll);
        strictServer.start();
        try (Socket clientSocket = new Socket(loopback, strictServer.getLocalPort())) {
            OutputStream out = clientSocket.getOutputStream();
            DataInputStream in = new DataInputStream(clientSocket.getInputStream());
            out.write(new byte[]{5, 1, 0});
            readBytes(in, 2);
            out.write(connectRequestToLoopback(tcpEchoServer.getLocalPort()));
            byte[] reply = readBytes(in, 10);
            assertEquals(2, reply[1]); // REPLY_NOT_ALLOWED
        } finally {
            strictServer.stop();
        }
    }

    private byte[] connectRequestToLoopback(int port) {
        byte[] address = loopback.getAddress();
        return new byte[]{5, 1, 0, 1, address[0], address[1], address[2], address[3],
                (byte) (port >> 8), (byte) port};
    }

    private byte[] wrapUdp(int port, byte[] payload) {
        byte[] address = privateAddress.getAddress();
        byte[] wrapped = new byte[10 + payload.length];
        wrapped[3] = 1;
        System.arraycopy(address, 0, wrapped, 4, 4);
        wrapped[8] = (byte) (port >> 8);
        wrapped[9] = (byte) port;
        System.arraycopy(payload, 0, wrapped, 10, payload.length);
        return wrapped;
    }

    private static InetAddress findSiteLocalAddress() throws IOException {
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()) {
            Enumeration<InetAddress> addresses = interfaces.nextElement().getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress address = addresses.nextElement();
                boolean usableTarget = address.getAddress().length == 4
                        && !address.isLoopbackAddress() && !address.isLinkLocalAddress()
                        && !address.isAnyLocalAddress();
                if (usableTarget) {
                    return address;
                }
            }
        }
        throw new IOException("테스트용 비루프백 IPv4 주소를 찾지 못함");
    }

    private void startTcpEcho() {
        new Thread(() -> {
            try (Socket socket = tcpEchoServer.accept()) {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                int value;
                while ((value = in.read()) != -1) {
                    out.write(Character.toUpperCase(value));
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        }).start();
    }

    private void startUdpEcho() {
        new Thread(() -> {
            byte[] buffer = new byte[2048];
            while (!udpEchoServer.isClosed()) {
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    udpEchoServer.receive(packet);
                    byte[] upper = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8)
                            .toUpperCase().getBytes(StandardCharsets.UTF_8);
                    udpEchoServer.send(new DatagramPacket(upper, upper.length,
                            packet.getAddress(), packet.getPort()));
                } catch (IOException closed) {
                    return;
                }
            }
        }).start();
    }

    private static byte[] readBytes(DataInputStream in, int count) throws IOException {
        byte[] data = new byte[count];
        in.readFully(data);
        return data;
    }
}
