package com.skystory.tetheringshare.tunnel;

import java.io.IOException;
import java.net.Socket;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * VPN 터널로 들어온 모든 앱의 통신(TCP·UDP)을 공유하는 휴대폰의 SOCKS5 서버로 보낸다.
 * 프록시 설정을 무시하는 게임·메신저도 인터넷을 쓸 수 있게 한다.
 */
final class TunnelEngine implements TcpFlow.Owner {

    private static final int MAX_WORKER_THREADS = 1_000;
    /** 하는 일이 단순해 작은 스택으로 충분하다. 연결이 많을 때 메모리를 아낀다. */
    private static final int WORKER_STACK_BYTES = 256 * 1024;
    private static final int MAX_UDP_FLOWS = 200;
    private static final long UDP_IDLE_LIMIT_MS = 90_000L;
    private static final long TIMER_INTERVAL_MS = 100L;
    private static final long READER_STOP_TIMEOUT_MS = 500L;

    private static final class UdpFlow {
        SocksUdpChannel channel;
        volatile long lastUsedAtMs;
    }

    private final PacketDevice packetDevice;
    private final ProxyGateway proxyGateway;
    private final ReceiveTraffic receiveTraffic;
    private final int deviceMtu;

    private final ThreadPoolExecutor workerExecutor = new ThreadPoolExecutor(
            0, MAX_WORKER_THREADS, 20, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(),
            task -> new Thread(null, task, "tunnel-worker", WORKER_STACK_BYTES));
    private final ConcurrentMap<Long, TcpFlow> tcpFlows = new ConcurrentHashMap<>();
    private final ConcurrentMap<Integer, UdpFlow> udpFlows = new ConcurrentHashMap<>();
    private final AtomicInteger nextPacketId = new AtomicInteger();
    private final DnsRelay dnsRelay;

    private Thread readerThread;
    private Thread timerThread;
    private volatile boolean isStopped;

    TunnelEngine(PacketDevice packetDevice, int deviceMtu, ProxyGateway proxyGateway, ReceiveTraffic receiveTraffic) {
        this.packetDevice = packetDevice;
        this.deviceMtu = deviceMtu;
        this.proxyGateway = proxyGateway;
        this.receiveTraffic = receiveTraffic;
        this.dnsRelay = new DnsRelay(proxyGateway, workerExecutor, this::sendUdpToApp);
    }

    void start() {
        readerThread = new Thread(this::readPackets, "tunnel-reader");
        timerThread = new Thread(this::runTimers, "tunnel-timer");
        readerThread.start();
        timerThread.start();
    }

    void stop() {
        if (isStopped) {
            return;
        }
        isStopped = true;
        packetDevice.stopReading();
        timerThread.interrupt();
        try {
            readerThread.join(READER_STOP_TIMEOUT_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        resetConnections();
        packetDevice.close();
        workerExecutor.shutdownNow();
    }

    /** 열린 연결을 모두 끊는다. Wi-Fi가 바뀌면 이전 연결은 되살릴 수 없어, 앱이 바로 다시 연결하게 한다. */
    void resetConnections() {
        for (TcpFlow tcpFlow : tcpFlows.values()) {
            tcpFlow.abort();
        }
        for (UdpFlow udpFlow : udpFlows.values()) {
            udpFlow.channel.close();
        }
        udpFlows.clear();
        dnsRelay.close();
    }

    int countOpenFlows() {
        return tcpFlows.size() + udpFlows.size();
    }

    private void readPackets() {
        byte[] packetBuffer = new byte[Math.max(deviceMtu, 64 * 1024)];
        while (!isStopped) {
            try {
                int packetLength = packetDevice.read(packetBuffer);
                if (packetLength < 0) {
                    return;
                }
                handlePacket(packetBuffer, packetLength);
            } catch (IOException deviceClosed) {
                return;
            } catch (RuntimeException malformedPacket) {
                // 이상한 패킷 하나 때문에 다른 연결까지 멈추면 안 된다.
            }
        }
    }

    private void handlePacket(byte[] packet, int receivedLength) {
        if (receivedLength < Ipv4Packets.IP_HEADER_BYTES || Ipv4Packets.readUint8(packet, 0) >> 4 != 4) {
            return;
        }
        int ipHeaderLength = (packet[0] & 0x0F) * 4;
        int packetLength = Ipv4Packets.readUint16(packet, 2);
        boolean isFragment = (Ipv4Packets.readUint16(packet, 6) & 0x3FFF) != 0;
        if (ipHeaderLength < Ipv4Packets.IP_HEADER_BYTES || packetLength > receivedLength || isFragment) {
            return;
        }
        int protocol = Ipv4Packets.readUint8(packet, 9);
        if (protocol == Ipv4Packets.PROTOCOL_TCP
                && packetLength >= ipHeaderLength + Ipv4Packets.TCP_HEADER_BYTES) {
            handleTcp(packet, ipHeaderLength, packetLength);
        } else if (protocol == Ipv4Packets.PROTOCOL_UDP
                && packetLength >= ipHeaderLength + Ipv4Packets.UDP_HEADER_BYTES) {
            handleUdp(packet, ipHeaderLength);
        }
    }

    // ------------------------------------------------------------- TCP

    private void handleTcp(byte[] packet, int tcpOffset, int packetLength) {
        int serverAddress = Ipv4Packets.readInt32(packet, 16);
        long flowKey = (long) serverAddress << 32
                | (long) Ipv4Packets.readUint16(packet, tcpOffset + 2) << 16
                | Ipv4Packets.readUint16(packet, tcpOffset);
        int flags = Ipv4Packets.readUint8(packet, tcpOffset + 13);

        TcpFlow tcpFlow = tcpFlows.get(flowKey);
        if (tcpFlow != null) {
            tcpFlow.handlePacket(packet, tcpOffset, packetLength);
            return;
        }
        boolean isNewConnection = (flags & (Ipv4Packets.FLAG_SYN | Ipv4Packets.FLAG_ACK)) == Ipv4Packets.FLAG_SYN;
        if (isNewConnection) {
            TcpFlow newFlow = new TcpFlow(this, packetDevice, workerExecutor, receiveTraffic,
                    flowKey, deviceMtu, packet, tcpOffset);
            tcpFlows.put(flowKey, newFlow);
            try {
                workerExecutor.execute(newFlow::run);
            } catch (RejectedExecutionException tooManyConnections) {
                newFlow.abort();
            }
        } else if ((flags & Ipv4Packets.FLAG_RST) == 0) {
            sendReset(packet, tcpOffset, packetLength);
        }
    }

    /** 이미 정리한 연결로 온 패킷에는 끊겼다고 답해 앱이 기다리지 않게 한다. */
    private void sendReset(byte[] packet, int tcpOffset, int packetLength) {
        int flags = Ipv4Packets.readUint8(packet, tcpOffset + 13);
        int dataLength = packetLength - tcpOffset - (Ipv4Packets.readUint8(packet, tcpOffset + 12) >> 4) * 4;
        int consumedLength = dataLength + ((flags & Ipv4Packets.FLAG_FIN) != 0 ? 1 : 0);

        int replyOffset = Ipv4Packets.IP_HEADER_BYTES;
        byte[] reply = new byte[replyOffset + Ipv4Packets.TCP_HEADER_BYTES];
        Ipv4Packets.writeUint16(reply, replyOffset, Ipv4Packets.readUint16(packet, tcpOffset + 2));
        Ipv4Packets.writeUint16(reply, replyOffset + 2, Ipv4Packets.readUint16(packet, tcpOffset));
        Ipv4Packets.writeInt32(reply, replyOffset + 4, Ipv4Packets.readInt32(packet, tcpOffset + 8));
        Ipv4Packets.writeInt32(reply, replyOffset + 8,
                Ipv4Packets.readInt32(packet, tcpOffset + 4) + consumedLength);
        reply[replyOffset + 12] = 5 << 4;
        reply[replyOffset + 13] = Ipv4Packets.FLAG_RST | Ipv4Packets.FLAG_ACK;
        Ipv4Packets.writeIpHeader(reply, reply.length, Ipv4Packets.PROTOCOL_TCP,
                Ipv4Packets.readInt32(packet, 16), Ipv4Packets.readInt32(packet, 12));
        Ipv4Packets.writeTransportChecksum(reply, reply.length, Ipv4Packets.PROTOCOL_TCP, replyOffset + 16);
        packetDevice.write(reply, reply.length);
    }

    @Override
    public Socket connectToServer(int serverAddress, int serverPort) throws IOException {
        // 공유하는 휴대폰 자체(설정 안내 페이지 등)는 인터넷을 거치지 않고 바로 연결한다.
        int gatewayAddress = Ipv4Packets.readInt32(proxyGateway.getAddress().getAddress(), 0);
        return serverAddress == gatewayAddress
                ? proxyGateway.connect(serverPort)
                : SocksClient.connectTcp(proxyGateway, serverAddress, serverPort);
    }

    @Override
    public void onFlowClosed(TcpFlow closedFlow) {
        tcpFlows.remove(closedFlow.flowKey, closedFlow);
    }

    // ------------------------------------------------------------- UDP

    private void handleUdp(byte[] packet, int udpOffset) {
        int appAddress = Ipv4Packets.readInt32(packet, 12);
        int serverAddress = Ipv4Packets.readInt32(packet, 16);
        int appPort = Ipv4Packets.readUint16(packet, udpOffset);
        int serverPort = Ipv4Packets.readUint16(packet, udpOffset + 2);
        int payloadOffset = udpOffset + Ipv4Packets.UDP_HEADER_BYTES;
        int payloadLength = Ipv4Packets.readUint16(packet, udpOffset + 4) - Ipv4Packets.UDP_HEADER_BYTES;
        boolean isMulticastOrBroadcast = serverAddress >>> 28 >= 14;
        if (isMulticastOrBroadcast || payloadLength < 0
                || payloadOffset + payloadLength > Ipv4Packets.readUint16(packet, 2)) {
            return;
        }
        receiveTraffic.addUploaded(payloadLength);

        if (serverPort == DnsRelay.DNS_PORT) {
            try {
                dnsRelay.forwardQuery(appAddress, appPort, serverAddress, packet, payloadOffset, payloadLength);
            } catch (RejectedExecutionException tooManyConnections) {
                // 잠시 뒤 앱이 다시 조회한다.
            }
            return;
        }
        UdpFlow udpFlow = findOrOpenUdpFlow(appAddress, appPort);
        if (udpFlow != null) {
            udpFlow.lastUsedAtMs = System.currentTimeMillis();
            udpFlow.channel.send(serverAddress, serverPort, packet, payloadOffset, payloadLength);
        }
    }

    private UdpFlow findOrOpenUdpFlow(int appAddress, int appPort) {
        UdpFlow existingFlow = udpFlows.get(appPort);
        if (existingFlow != null && !existingFlow.channel.isClosed()) {
            return existingFlow;
        }
        if (udpFlows.size() >= MAX_UDP_FLOWS) {
            closeOldestUdpFlow();
        }
        UdpFlow newFlow = new UdpFlow();
        newFlow.lastUsedAtMs = System.currentTimeMillis();
        newFlow.channel = new SocksUdpChannel(proxyGateway,
                (sourceAddress, sourcePort, buffer, payloadOffset, payloadLength) -> {
                    newFlow.lastUsedAtMs = System.currentTimeMillis();
                    sendUdpToApp(sourceAddress, sourcePort, appAddress, appPort,
                            buffer, payloadOffset, payloadLength);
                });
        try {
            workerExecutor.execute(newFlow.channel);
        } catch (RejectedExecutionException tooManyConnections) {
            return null;
        }
        udpFlows.put(appPort, newFlow);
        return newFlow;
    }

    private void closeOldestUdpFlow() {
        Map.Entry<Integer, UdpFlow> oldestEntry = null;
        for (Map.Entry<Integer, UdpFlow> flowEntry : udpFlows.entrySet()) {
            if (oldestEntry == null || flowEntry.getValue().lastUsedAtMs < oldestEntry.getValue().lastUsedAtMs) {
                oldestEntry = flowEntry;
            }
        }
        if (oldestEntry != null) {
            oldestEntry.getValue().channel.close();
            udpFlows.remove(oldestEntry.getKey());
        }
    }

    private void sendUdpToApp(int serverAddress, int serverPort, int appAddress, int appPort,
                              byte[] buffer, int payloadOffset, int payloadLength) {
        receiveTraffic.addDownloaded(payloadLength);
        Ipv4Packets.sendUdp(packetDevice, deviceMtu, nextPacketId.incrementAndGet() & 0xFFFF,
                serverAddress, serverPort, appAddress, appPort, buffer, payloadOffset, payloadLength);
    }

    // ------------------------------------------------------------- 정리

    private void runTimers() {
        while (!isStopped) {
            try {
                Thread.sleep(TIMER_INTERVAL_MS);
            } catch (InterruptedException stopped) {
                return;
            }
            long monotonicNowMs = System.nanoTime() / 1_000_000L;
            for (TcpFlow tcpFlow : tcpFlows.values()) {
                tcpFlow.checkTimers(monotonicNowMs);
            }
            long nowMs = System.currentTimeMillis();
            Iterator<UdpFlow> udpIterator = udpFlows.values().iterator();
            while (udpIterator.hasNext()) {
                UdpFlow udpFlow = udpIterator.next();
                if (udpFlow.channel.isClosed() || nowMs - udpFlow.lastUsedAtMs > UDP_IDLE_LIMIT_MS) {
                    udpFlow.channel.close();
                    udpIterator.remove();
                }
            }
            dnsRelay.removeExpired(nowMs);
        }
    }
}
