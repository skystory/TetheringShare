package com.skystory.tetheringshare.tunnel;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 이름 조회(DNS)를 통로 하나로 모아 처리한다.
 * 조회마다 포트가 달라서 따로 통로를 열면 느려지므로, 조회 번호를 바꿔 달아 응답의 주인을 찾는다.
 */
final class DnsRelay {

    interface ReplySender {
        void sendToApp(int serverAddress, int serverPort, int appAddress, int appPort,
                       byte[] buffer, int payloadOffset, int payloadLength);
    }

    static final int DNS_PORT = 53;

    private static final int DNS_HEADER_BYTES = 12;
    private static final long ANSWER_TIMEOUT_MS = 20_000L;
    /** 공유하는 휴대폰이 먼저 닫으면 그 순간의 조회가 사라지므로, 그보다 일찍 스스로 닫는다. */
    private static final long CHANNEL_IDLE_LIMIT_MS = 60_000L;
    /** 이만큼 답이 하나도 없으면 통로가 고장 난 것으로 보고 새로 연다. */
    private static final long SILENCE_LIMIT_MS = 6_000L;

    private static final class PendingQuery {
        int appAddress;
        int appPort;
        int originalQueryId;
        int serverAddress;
        long expiresAtMs;
    }

    private final ProxyGateway proxyGateway;
    private final Executor workerExecutor;
    private final ReplySender replySender;
    private final Map<Integer, PendingQuery> pendingQueries = new HashMap<>();

    private SocksUdpChannel sharedChannel;
    private int nextQueryId;
    private long lastQueryAtMs;
    /** 마지막 답을 받은 뒤 처음 보낸 조회의 시각. 기다리는 답이 없으면 0 */
    private long waitingSinceMs;

    DnsRelay(ProxyGateway proxyGateway, Executor workerExecutor, ReplySender replySender) {
        this.proxyGateway = proxyGateway;
        this.workerExecutor = workerExecutor;
        this.replySender = replySender;
    }

    synchronized void forwardQuery(int appAddress, int appPort, int serverAddress,
                                   byte[] packet, int payloadOffset, int payloadLength) {
        if (payloadLength < DNS_HEADER_BYTES) {
            return;
        }
        PendingQuery pendingQuery = new PendingQuery();
        pendingQuery.appAddress = appAddress;
        pendingQuery.appPort = appPort;
        pendingQuery.originalQueryId = Ipv4Packets.readUint16(packet, payloadOffset);
        pendingQuery.serverAddress = serverAddress;
        pendingQuery.expiresAtMs = System.currentTimeMillis() + ANSWER_TIMEOUT_MS;

        lastQueryAtMs = System.currentTimeMillis();
        waitingSinceMs = waitingSinceMs == 0 ? lastQueryAtMs : waitingSinceMs;
        nextQueryId = nextQueryId + 1 & 0xFFFF;
        pendingQueries.put(nextQueryId, pendingQuery);
        Ipv4Packets.writeUint16(packet, payloadOffset, nextQueryId);

        if (sharedChannel == null || sharedChannel.isClosed()) {
            sharedChannel = new SocksUdpChannel(proxyGateway, this::returnAnswer);
            workerExecutor.execute(sharedChannel);
        }
        sharedChannel.send(serverAddress, DNS_PORT, packet, payloadOffset, payloadLength);
    }

    private void returnAnswer(int sourceAddress, int sourcePort, byte[] buffer, int payloadOffset, int payloadLength) {
        if (payloadLength < DNS_HEADER_BYTES) {
            return;
        }
        PendingQuery answeredQuery;
        synchronized (this) {
            waitingSinceMs = 0;
            answeredQuery = pendingQueries.get(Ipv4Packets.readUint16(buffer, payloadOffset));
            if (answeredQuery == null || answeredQuery.serverAddress != sourceAddress || sourcePort != DNS_PORT) {
                return;
            }
            pendingQueries.remove(Ipv4Packets.readUint16(buffer, payloadOffset));
        }
        Ipv4Packets.writeUint16(buffer, payloadOffset, answeredQuery.originalQueryId);
        replySender.sendToApp(sourceAddress, sourcePort, answeredQuery.appAddress, answeredQuery.appPort,
                buffer, payloadOffset, payloadLength);
    }

    synchronized void removeExpired(long nowMs) {
        boolean isIdle = nowMs - lastQueryAtMs > CHANNEL_IDLE_LIMIT_MS;
        boolean isSilent = waitingSinceMs > 0 && nowMs - waitingSinceMs > SILENCE_LIMIT_MS;
        if (isIdle || isSilent) {
            closeChannel();
        }
        Iterator<PendingQuery> queryIterator = pendingQueries.values().iterator();
        while (queryIterator.hasNext()) {
            if (queryIterator.next().expiresAtMs < nowMs) {
                queryIterator.remove();
            }
        }
    }

    synchronized void close() {
        closeChannel();
        pendingQueries.clear();
    }

    private void closeChannel() {
        waitingSinceMs = 0;
        if (sharedChannel != null) {
            sharedChannel.close();
            sharedChannel = null;
        }
    }
}
