package com.skystory.tetheringshare.tunnel;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 네트워크 없이 패킷을 직접 넣어 보며 터널의 TCP 처리를 확인한다. */
public class TunnelEngineTest {

    private static final int TIMEOUT_MS = 10_000;
    private static final int MTU = 1_490;
    private static final int APP_ADDRESS = 0x0A6FDE01;
    private static final int SERVER_ADDRESS = 0x01020304;
    private static final int APP_PORT = 40_000;
    private static final int SERVER_PORT = 443;
    private static final int APP_SEQUENCE = 1_000;

    private final FakeTunnel fakeTunnel = new FakeTunnel();
    private final FakeProxySocket proxySocket = new FakeProxySocket();
    private final ReceiveTraffic receiveTraffic = new ReceiveTraffic();
    private TunnelEngine tunnelEngine;
    private int serverSequence;

    @Before
    public void startEngine() {
        tunnelEngine = new TunnelEngine(fakeTunnel, MTU, new ProxyGateway() {
            @Override
            public InetAddress getAddress() {
                return InetAddress.getLoopbackAddress();
            }

            @Override
            public Socket connect(int port) {
                return proxySocket;
            }

            @Override
            public DatagramSocket openUdpSocket() throws IOException {
                throw new IOException("이 시험에서는 쓰지 않음");
            }
        }, receiveTraffic);
        tunnelEngine.start();
    }

    @After
    public void stopEngine() {
        tunnelEngine.stop();
    }

    @Test(timeout = TIMEOUT_MS)
    public void uploadArrivesInOrderEvenIfPacketsAreReordered() throws Exception {
        openConnection();
        sendFromApp(APP_SEQUENCE + 6, Ipv4Packets.FLAG_ACK, "world");
        assertEquals(APP_SEQUENCE + 1, fakeTunnel.takeReply().acknowledgment);

        sendFromApp(APP_SEQUENCE + 1, Ipv4Packets.FLAG_ACK, "hello");
        assertEquals("미리 받은 부분까지 한꺼번에 확인해야 한다",
                APP_SEQUENCE + 11, fakeTunnel.takeReply().acknowledgment);

        sendFromApp(APP_SEQUENCE + 11, Ipv4Packets.FLAG_ACK | Ipv4Packets.FLAG_FIN, "");
        assertEquals(APP_SEQUENCE + 12, fakeTunnel.takeReply().acknowledgment);
        assertTrue(proxySocket.isOutputFinished.await(5, TimeUnit.SECONDS));
        assertEquals("helloworld", proxySocket.readSentByApp());
        assertEquals(10, receiveTraffic.getUploadedBytes());
    }

    @Test(timeout = TIMEOUT_MS)
    public void repeatedDataIsNotDeliveredTwice() throws Exception {
        openConnection();
        sendFromApp(APP_SEQUENCE + 1, Ipv4Packets.FLAG_ACK, "hello");
        sendFromApp(APP_SEQUENCE + 1, Ipv4Packets.FLAG_ACK, "hello!");
        fakeTunnel.takeReply();
        assertEquals(APP_SEQUENCE + 7, fakeTunnel.takeReply().acknowledgment);
        sendFromApp(APP_SEQUENCE + 7, Ipv4Packets.FLAG_ACK | Ipv4Packets.FLAG_FIN, "");
        assertTrue(proxySocket.isOutputFinished.await(5, TimeUnit.SECONDS));
        assertEquals("hello!", proxySocket.readSentByApp());
    }

    /** 답하지 않으면 오래 켜 둔 연결이 끊기거나, 창이 닫혔던 업로드가 멈춘다. */
    @Test(timeout = TIMEOUT_MS)
    public void keepAliveAndWindowProbeAreAnswered() throws Exception {
        openConnection();
        sendFromApp(APP_SEQUENCE, Ipv4Packets.FLAG_ACK, "");
        assertEquals(APP_SEQUENCE + 1, fakeTunnel.takeReply().acknowledgment);
    }

    @Test(timeout = TIMEOUT_MS)
    public void downloadIsSentAgainUntilAcknowledged() throws Exception {
        openConnection();
        proxySocket.sendToApp("download".getBytes(StandardCharsets.UTF_8));
        Reply firstData = fakeTunnel.takeReply();
        Reply repeatedData = fakeTunnel.takeReply();
        assertEquals("download", new String(firstData.payload, StandardCharsets.UTF_8));
        assertEquals(firstData.sequence, repeatedData.sequence);
        assertArrayEquals(firstData.payload, repeatedData.payload);

        serverSequence += firstData.payload.length;
        sendFromApp(APP_SEQUENCE + 1, Ipv4Packets.FLAG_ACK, "");
        proxySocket.sendToApp("next".getBytes(StandardCharsets.UTF_8));
        Reply nextData = fakeTunnel.takeReply();
        while (nextData.sequence == firstData.sequence) {
            nextData = fakeTunnel.takeReply();
        }
        assertEquals("next", new String(nextData.payload, StandardCharsets.UTF_8));
    }

    @Test(timeout = TIMEOUT_MS)
    public void unknownConnectionIsReset() throws Exception {
        sendFromApp(5, Ipv4Packets.FLAG_ACK, "late");
        assertTrue((fakeTunnel.takeReply().flags & Ipv4Packets.FLAG_RST) != 0);
    }

    @Test(timeout = TIMEOUT_MS)
    public void malformedPacketsDoNotStopTheTunnel() throws Exception {
        fakeTunnel.packetsFromApp.add(new byte[]{0x45});
        fakeTunnel.packetsFromApp.add(new byte[40]);
        byte[] brokenHeaderLength = buildAppPacket(1, Ipv4Packets.FLAG_SYN, new byte[0]);
        brokenHeaderLength[Ipv4Packets.IP_HEADER_BYTES + 12] = (byte) 0xF0;
        fakeTunnel.packetsFromApp.add(Arrays.copyOf(brokenHeaderLength, brokenHeaderLength.length));
        unknownConnectionIsResetAfterNoise();
    }

    private void unknownConnectionIsResetAfterNoise() throws Exception {
        byte[] latePacket = buildAppPacket(5, Ipv4Packets.FLAG_ACK, new byte[3]);
        Ipv4Packets.writeUint16(latePacket, Ipv4Packets.IP_HEADER_BYTES, APP_PORT + 1);
        fakeTunnel.packetsFromApp.add(latePacket);
        Reply reply = fakeTunnel.takeReply();
        while (reply.targetPort != APP_PORT + 1) {
            reply = fakeTunnel.takeReply();
        }
        assertTrue((reply.flags & Ipv4Packets.FLAG_RST) != 0);
    }

    @Test
    public void speedIsMeasuredBetweenTwoMeasurements() {
        TransferSpeed transferSpeed = new TransferSpeed();
        transferSpeed.measure(5_000, 1_000, 10_000);
        assertEquals(0, transferSpeed.getDownloadBytesPerSecond());
        transferSpeed.measure(11_000, 1_600, 13_000);
        assertEquals(2_000, transferSpeed.getDownloadBytesPerSecond());
        assertEquals(200, transferSpeed.getUploadBytesPerSecond());
        transferSpeed.measure(0, 0, 16_000);
        assertEquals("집계가 새로 시작돼도 음수가 나오면 안 된다", 0, transferSpeed.getDownloadBytesPerSecond());
    }

    @Test
    public void statusReplyIsUnderstood() {
        assertNull(SharingPhone.parseReply("HTTP/1.1 200 OK\r\n\r\n<html>공유기 설정</html>"));
        SharingPhone.Reply oldVersionReply =
                SharingPhone.parseReply("{\"proxyConfigured\":false,\"internetAvailable\":true}");
        assertNotNull(oldVersionReply);
        assertTrue(oldVersionReply.isDeviceAllowed);
        assertFalse(SharingPhone.parseReply(
                "{\"proxyConfigured\":false,\"deviceAllowed\":false,\"internetAvailable\":true}").isDeviceAllowed);
    }

    private void openConnection() throws Exception {
        sendFromApp(APP_SEQUENCE, Ipv4Packets.FLAG_SYN, "");
        Reply synAck = fakeTunnel.takeReply();
        assertEquals(Ipv4Packets.FLAG_SYN | Ipv4Packets.FLAG_ACK, synAck.flags);
        assertEquals(APP_SEQUENCE + 1, synAck.acknowledgment);
        serverSequence = synAck.sequence + 1;
        sendFromApp(APP_SEQUENCE + 1, Ipv4Packets.FLAG_ACK, "");
    }

    private void sendFromApp(int sequence, int flags, String payload) {
        fakeTunnel.packetsFromApp.add(buildAppPacket(sequence, flags, payload.getBytes(StandardCharsets.UTF_8)));
    }

    private byte[] buildAppPacket(int sequence, int flags, byte[] payload) {
        int tcpOffset = Ipv4Packets.IP_HEADER_BYTES;
        int payloadOffset = tcpOffset + Ipv4Packets.TCP_HEADER_BYTES;
        byte[] packet = new byte[payloadOffset + payload.length];
        Ipv4Packets.writeUint16(packet, tcpOffset, APP_PORT);
        Ipv4Packets.writeUint16(packet, tcpOffset + 2, SERVER_PORT);
        Ipv4Packets.writeInt32(packet, tcpOffset + 4, sequence);
        Ipv4Packets.writeInt32(packet, tcpOffset + 8, serverSequence);
        packet[tcpOffset + 12] = 5 << 4;
        packet[tcpOffset + 13] = (byte) flags;
        Ipv4Packets.writeUint16(packet, tcpOffset + 14, 65_535);
        System.arraycopy(payload, 0, packet, payloadOffset, payload.length);
        Ipv4Packets.writeIpHeader(packet, packet.length, Ipv4Packets.PROTOCOL_TCP, APP_ADDRESS, SERVER_ADDRESS);
        Ipv4Packets.writeTransportChecksum(packet, packet.length, Ipv4Packets.PROTOCOL_TCP, tcpOffset + 16);
        return packet;
    }

    /** 터널이 앱에게 보낸 TCP 패킷. */
    private static final class Reply {
        final int targetPort;
        final int sequence;
        final int acknowledgment;
        final int flags;
        final byte[] payload;

        Reply(byte[] packet) {
            int tcpOffset = Ipv4Packets.IP_HEADER_BYTES;
            int payloadOffset = tcpOffset + (Ipv4Packets.readUint8(packet, tcpOffset + 12) >> 4) * 4;
            targetPort = Ipv4Packets.readUint16(packet, tcpOffset + 2);
            sequence = Ipv4Packets.readInt32(packet, tcpOffset + 4);
            acknowledgment = Ipv4Packets.readInt32(packet, tcpOffset + 8);
            flags = Ipv4Packets.readUint8(packet, tcpOffset + 13);
            payload = Arrays.copyOfRange(packet, payloadOffset, packet.length);
        }
    }

    private static final class FakeTunnel implements PacketDevice {
        final BlockingQueue<byte[]> packetsFromApp = new LinkedBlockingQueue<>();
        private final BlockingQueue<byte[]> packetsToApp = new LinkedBlockingQueue<>();
        private volatile boolean isStopped;

        Reply takeReply() throws InterruptedException {
            byte[] packet = packetsToApp.poll(5, TimeUnit.SECONDS);
            assertNotNull("터널이 답하지 않음", packet);
            return new Reply(packet);
        }

        @Override
        public int read(byte[] packetBuffer) {
            try {
                while (!isStopped) {
                    byte[] packet = packetsFromApp.poll(20, TimeUnit.MILLISECONDS);
                    if (packet != null) {
                        System.arraycopy(packet, 0, packetBuffer, 0, packet.length);
                        return packet.length;
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return -1;
        }

        @Override
        public void write(byte[] packet, int packetLength) {
            packetsToApp.add(Arrays.copyOf(packet, packetLength));
        }

        @Override
        public void stopReading() {
            isStopped = true;
        }

        @Override
        public void close() {
            isStopped = true;
        }
    }

    /** SOCKS5 서버에 연결된 것처럼 행동하는 소켓. */
    private static final class FakeProxySocket extends Socket {
        private static final int SOCKS_REQUEST_BYTES = 13;
        private static final byte[] SOCKS_REPLY = {5, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0};

        final CountDownLatch isOutputFinished = new CountDownLatch(1);
        private final ByteArrayOutputStream sentByApp = new ByteArrayOutputStream();
        private final BlockingQueue<byte[]> dataForApp = new LinkedBlockingQueue<>();
        private final InputStream socksInput = new InputStream() {
            private ByteArrayInputStream currentChunk = new ByteArrayInputStream(SOCKS_REPLY);

            @Override
            public int read() throws IOException {
                byte[] singleByte = new byte[1];
                return read(singleByte, 0, 1) == -1 ? -1 : singleByte[0] & 0xFF;
            }

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                try {
                    while (currentChunk.available() == 0) {
                        currentChunk = new ByteArrayInputStream(dataForApp.take());
                    }
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
                return currentChunk.read(target, offset, length);
            }
        };

        void sendToApp(byte[] data) {
            dataForApp.add(data);
        }

        String readSentByApp() {
            byte[] sentBytes = sentByApp.toByteArray();
            return new String(sentBytes, SOCKS_REQUEST_BYTES, sentBytes.length - SOCKS_REQUEST_BYTES,
                    StandardCharsets.UTF_8);
        }

        @Override
        public InputStream getInputStream() {
            return socksInput;
        }

        @Override
        public OutputStream getOutputStream() {
            return sentByApp;
        }

        @Override
        public void shutdownOutput() {
            isOutputFinished.countDown();
        }

        @Override
        public void setSoTimeout(int timeoutMs) {
        }

        @Override
        public void setTcpNoDelay(boolean isEnabled) {
        }

        @Override
        public void setKeepAlive(boolean isEnabled) {
        }
    }
}
