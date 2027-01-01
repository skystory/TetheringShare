package com.skystory.tetheringshare.tunnel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 앱의 TCP 연결 하나. 앱에게는 인터넷 서버처럼 응답하고,
 * 주고받은 내용은 공유하는 휴대폰의 SOCKS5 연결로 옮긴다.
 *
 * <p>"앱"은 이 휴대폰에서 인터넷을 쓰는 앱, "서버"는 앱이 접속하려는 인터넷 서버를 뜻한다.
 * 순서 번호는 32비트 안에서 돌기 때문에 크기 비교 대신 차이로 계산한다.
 */
final class TcpFlow {

    interface Owner {
        Socket connectToServer(int serverAddress, int serverPort) throws IOException;

        void onFlowClosed(TcpFlow closedFlow);
    }

    /** 앱에게 알리는 수신 창 크기이기도 하다. 창 확대를 쓰지 않아 65535를 넘을 수 없다. */
    private static final int UPLOAD_BUFFER_BYTES = 65_535;
    private static final int DOWNLOAD_BUFFER_BYTES = 64 * 1024;
    private static final int DEFAULT_SEGMENT_BYTES = 536;

    private static final long FIRST_RETRY_DELAY_MS = 300L;
    private static final long MAX_RETRY_DELAY_MS = 3_000L;
    private static final int MAX_RETRY_COUNT = 15;
    private static final int DUPLICATE_ACK_LIMIT = 3;
    private static final int EARLY_RANGE_LIMIT = 32;
    private static final long HALF_CLOSED_LIMIT_MS = 5 * 60_000L;
    /** 보낼 것이 없으면 이 시간 뒤에 보내는 스레드를 돌려준다. */
    private static final long UPLOADER_LINGER_MS = 3_000L;

    private final Owner owner;
    private final PacketDevice packetDevice;
    private final Executor workerExecutor;
    private final ReceiveTraffic receiveTraffic;

    final long flowKey;
    private final int appAddress;
    private final int appPort;
    private final int serverAddress;
    private final int serverPort;
    private final int deviceMtu;
    private final int segmentBytes;
    private final boolean isWindowScaled;
    private final int appWindowShift;
    private final int initialSendSequence;

    private volatile Socket serverSocket;

    // ----- 서버 → 앱 (이 객체의 잠금 아래에서만 바꾼다)
    private final byte[] outgoingPacket;
    private byte[] downloadBuffer;
    private int downloadStart;
    private int downloadLength;
    /** 앱이 아직 받았다고 하지 않은 첫 번째 순서 번호. downloadStart 위치의 바이트에 해당한다. */
    private int unacknowledgedSequence;
    private int inFlightLength;
    private int highestSentLength;
    private int appWindow;
    private boolean isConnected;
    private boolean isHandshakeDone;
    private boolean isServerFinished;
    private boolean isFinSent;
    /** 다시 보내기로 {@link #isFinSent}가 풀려도, 한 번 보낸 사실은 남는다. */
    private boolean wasFinEverSent;
    private boolean isFinAcknowledged;
    private int duplicateAckCount;
    private boolean isRecovering;
    private int recoveryEndSequence;
    private int retryCount;
    private long lastProgressAtMs;

    // ----- 앱 → 서버
    private byte[] uploadBuffer;
    private int uploadStart;
    private int uploadLength;
    private int nextExpectedSequence;
    private long lastUploadAtMs;
    /** 순서보다 먼저 도착한 데이터의 {시작 번호, 끝 번호} */
    private final List<int[]> earlyRanges = new ArrayList<>(0);
    private int lastAnnouncedWindow = UPLOAD_BUFFER_BYTES;
    private boolean isAppFinished;
    private boolean isUploaderRunning;
    private boolean isUploadFinished;

    private volatile boolean isClosed;

    /** 앱이 보낸 연결 요청(SYN)으로 만든다. */
    TcpFlow(Owner owner, PacketDevice packetDevice, Executor workerExecutor, ReceiveTraffic receiveTraffic,
            long flowKey, int deviceMtu, byte[] synPacket, int tcpOffset) {
        this.owner = owner;
        this.packetDevice = packetDevice;
        this.workerExecutor = workerExecutor;
        this.receiveTraffic = receiveTraffic;
        this.flowKey = flowKey;
        this.deviceMtu = deviceMtu;

        appAddress = Ipv4Packets.readInt32(synPacket, 12);
        serverAddress = Ipv4Packets.readInt32(synPacket, 16);
        appPort = Ipv4Packets.readUint16(synPacket, tcpOffset);
        serverPort = Ipv4Packets.readUint16(synPacket, tcpOffset + 2);
        nextExpectedSequence = Ipv4Packets.readInt32(synPacket, tcpOffset + 4) + 1;
        appWindow = Ipv4Packets.readUint16(synPacket, tcpOffset + 14);

        int appSegmentBytes = DEFAULT_SEGMENT_BYTES;
        int foundWindowShift = -1;
        int optionsEnd = tcpOffset + (Ipv4Packets.readUint8(synPacket, tcpOffset + 12) >> 4) * 4;
        int optionOffset = tcpOffset + Ipv4Packets.TCP_HEADER_BYTES;
        while (optionOffset < optionsEnd) {
            int optionKind = synPacket[optionOffset];
            if (optionKind == 0) {
                break;
            }
            if (optionKind == 1) {
                optionOffset++;
                continue;
            }
            int optionLength = optionOffset + 1 < optionsEnd ? Ipv4Packets.readUint8(synPacket, optionOffset + 1) : 0;
            if (optionLength < 2 || optionOffset + optionLength > optionsEnd) {
                break;
            }
            if (optionKind == 2 && optionLength == 4) {
                appSegmentBytes = Ipv4Packets.readUint16(synPacket, optionOffset + 2);
            } else if (optionKind == 3 && optionLength == 3) {
                foundWindowShift = Math.min(14, Ipv4Packets.readUint8(synPacket, optionOffset + 2));
            }
            optionOffset += optionLength;
        }
        isWindowScaled = foundWindowShift >= 0;
        appWindowShift = Math.max(0, foundWindowShift);
        int deviceSegmentBytes = deviceMtu - Ipv4Packets.IP_HEADER_BYTES - Ipv4Packets.TCP_HEADER_BYTES;
        segmentBytes = Math.max(64, Math.min(appSegmentBytes, deviceSegmentBytes));

        initialSendSequence = ThreadLocalRandom.current().nextInt();
        unacknowledgedSequence = initialSendSequence + 1;
        outgoingPacket = new byte[deviceMtu];
        lastProgressAtMs = nowMs();
    }

    // ------------------------------------------------------------- 서버 → 앱

    /** 서버에 연결한 뒤, 연결이 끝날 때까지 서버가 보낸 내용을 앱에 전달한다. 작업 스레드에서 실행한다. */
    void run() {
        try {
            Socket connectedSocket = owner.connectToServer(serverAddress, serverPort);
            serverSocket = connectedSocket;
            synchronized (this) {
                if (isClosed) {
                    SocksClient.closeQuietly(connectedSocket);
                    return;
                }
                connectedSocket.setTcpNoDelay(true);
                connectedSocket.setKeepAlive(true);
                isConnected = true;
                lastProgressAtMs = nowMs();
                sendSynAck();
            }
            copyFromServer(connectedSocket.getInputStream());
        } catch (IOException | RuntimeException connectionFailure) {
            abort();
        }
    }

    private void copyFromServer(InputStream serverInput) throws IOException {
        while (true) {
            int writeOffset;
            int writableLength;
            synchronized (this) {
                while (downloadLength == DOWNLOAD_BUFFER_BYTES && !isClosed) {
                    waitForChange(0);
                }
                if (isClosed) {
                    return;
                }
                if (downloadBuffer == null) {
                    downloadBuffer = new byte[DOWNLOAD_BUFFER_BYTES];
                }
                writeOffset = (downloadStart + downloadLength) % DOWNLOAD_BUFFER_BYTES;
                writableLength = Math.min(DOWNLOAD_BUFFER_BYTES - writeOffset, DOWNLOAD_BUFFER_BYTES - downloadLength);
            }
            // 비어 있는 자리에는 이 스레드만 쓰므로 잠그지 않고 읽는다.
            int receivedLength = serverInput.read(downloadBuffer, writeOffset, writableLength);
            synchronized (this) {
                if (isClosed) {
                    return;
                }
                if (receivedLength == -1) {
                    isServerFinished = true;
                    sendWhatFits();
                    return;
                }
                if (inFlightLength == 0) {
                    lastProgressAtMs = nowMs();
                }
                downloadLength += receivedLength;
                sendWhatFits();
            }
            receiveTraffic.addDownloaded(receivedLength);
        }
    }

    /** 앱이 받을 수 있는 만큼 보낸다. */
    private void sendWhatFits() {
        while (true) {
            int unsentLength = downloadLength - inFlightLength;
            int windowRoom = appWindow - inFlightLength;
            int sendLength = Math.min(segmentBytes, Math.min(unsentLength, windowRoom));
            boolean isTooSmall = sendLength < segmentBytes && sendLength < unsentLength && inFlightLength > 0;
            if (sendLength <= 0 || isTooSmall) {
                break;
            }
            sendData(inFlightLength, sendLength, sendLength == unsentLength);
            inFlightLength += sendLength;
            highestSentLength = Math.max(highestSentLength, inFlightLength);
        }
        if (isServerFinished && !isFinSent && inFlightLength == downloadLength) {
            isFinSent = true;
            wasFinEverSent = true;
            sendSegment(unacknowledgedSequence + downloadLength, Ipv4Packets.FLAG_FIN | Ipv4Packets.FLAG_ACK, 0);
        }
    }

    private void sendData(int relativeOffset, int dataLength, boolean isLastOfBurst) {
        int headerLength = Ipv4Packets.IP_HEADER_BYTES + Ipv4Packets.TCP_HEADER_BYTES;
        int readOffset = (downloadStart + relativeOffset) % DOWNLOAD_BUFFER_BYTES;
        int firstPartLength = Math.min(dataLength, DOWNLOAD_BUFFER_BYTES - readOffset);
        System.arraycopy(downloadBuffer, readOffset, outgoingPacket, headerLength, firstPartLength);
        System.arraycopy(downloadBuffer, 0, outgoingPacket, headerLength + firstPartLength,
                dataLength - firstPartLength);
        sendSegment(unacknowledgedSequence + relativeOffset,
                Ipv4Packets.FLAG_ACK | (isLastOfBurst ? Ipv4Packets.FLAG_PSH : 0), dataLength);
    }

    private void handleAcknowledgment(int acknowledgment, int announcedWindow, boolean isPureAck) {
        int previousWindow = appWindow;
        appWindow = announcedWindow << (isWindowScaled ? appWindowShift : 0);
        retryCount = 0;
        if (!isHandshakeDone) {
            isHandshakeDone = true;
            lastProgressAtMs = nowMs();
        }

        int newlyAcknowledged = acknowledgment - unacknowledgedSequence;
        int acknowledgeable = highestSentLength + (wasFinEverSent ? 1 : 0);
        if (isFinAcknowledged || newlyAcknowledged < 0 || newlyAcknowledged > acknowledgeable) {
            return;
        }
        if (newlyAcknowledged > 0) {
            int acknowledgedData = Math.min(newlyAcknowledged, downloadLength);
            downloadStart = (downloadStart + acknowledgedData) % DOWNLOAD_BUFFER_BYTES;
            downloadLength -= acknowledgedData;
            inFlightLength = Math.max(0, inFlightLength - acknowledgedData);
            highestSentLength = Math.max(0, highestSentLength - acknowledgedData);
            unacknowledgedSequence = acknowledgment;
            if (newlyAcknowledged > acknowledgedData) {
                isFinAcknowledged = true;
                isFinSent = true;
            }
            duplicateAckCount = 0;
            lastProgressAtMs = nowMs();
            notifyAll();
            if (isRecovering) {
                if (acknowledgment - recoveryEndSequence >= 0) {
                    isRecovering = false;
                } else {
                    resendFirstSegment();
                }
            }
        } else if (isPureAck && inFlightLength > 0 && appWindow == previousWindow) {
            duplicateAckCount++;
            if (duplicateAckCount == DUPLICATE_ACK_LIMIT && !isRecovering) {
                isRecovering = true;
                recoveryEndSequence = unacknowledgedSequence + highestSentLength;
                resendFirstSegment();
            }
        }
        sendWhatFits();
    }

    private void resendFirstSegment() {
        int resendLength = Math.min(segmentBytes, inFlightLength);
        if (resendLength > 0) {
            sendData(0, resendLength, false);
        }
    }

    // ------------------------------------------------------------- 앱 → 서버

    /** 앱이 보낸 패킷을 처리한다. 막히면 모든 연결이 멈추므로 기다리는 일은 하지 않는다. */
    void handlePacket(byte[] packet, int tcpOffset, int packetLength) {
        int flags = Ipv4Packets.readUint8(packet, tcpOffset + 13);
        if ((flags & Ipv4Packets.FLAG_RST) != 0) {
            close();
            return;
        }
        boolean isFullyClosed;
        synchronized (this) {
            if (isClosed) {
                return;
            }
            if ((flags & Ipv4Packets.FLAG_SYN) != 0) {
                // 서버에 연결하는 동안 앱이 다시 보낸 연결 요청이다.
                if (isConnected && !isHandshakeDone) {
                    sendSynAck();
                }
                return;
            }
            if (!isConnected || (flags & Ipv4Packets.FLAG_ACK) == 0) {
                return;
            }
            int dataOffset = tcpOffset + (Ipv4Packets.readUint8(packet, tcpOffset + 12) >> 4) * 4;
            int dataLength = Math.max(0, packetLength - dataOffset);
            boolean isFin = (flags & Ipv4Packets.FLAG_FIN) != 0;
            handleAcknowledgment(Ipv4Packets.readInt32(packet, tcpOffset + 8),
                    Ipv4Packets.readUint16(packet, tcpOffset + 14), dataLength == 0 && !isFin);
            int sequence = Ipv4Packets.readInt32(packet, tcpOffset + 4);
            if (dataLength > 0 || isFin) {
                acceptData(sequence, packet, dataOffset, dataLength, isFin);
            } else if (sequence == nextExpectedSequence - 1) {
                // 앱이 창이 열렸는지, 연결이 살아 있는지 물어보는 패킷이다. 답하지 않으면 연결이 멈추거나 끊긴다.
                sendAck();
            }
            isFullyClosed = isFullyClosed();
        }
        if (isFullyClosed) {
            close();
        }
    }

    private void acceptData(int sequence, byte[] packet, int dataOffset, int dataLength, boolean isFin) {
        int alreadyReceived = nextExpectedSequence - sequence;
        boolean isInOrder = alreadyReceived >= 0 && alreadyReceived <= dataLength;
        if (isInOrder && !isAppFinished) {
            int newLength = dataLength - alreadyReceived;
            int acceptedLength = Math.min(newLength, UPLOAD_BUFFER_BYTES - uploadLength);
            storeUpload(0, packet, dataOffset + alreadyReceived, acceptedLength);
            advanceUpload(acceptedLength);
            joinEarlyRanges();
            if (isFin && acceptedLength == newLength) {
                nextExpectedSequence++;
                isAppFinished = true;
                lastProgressAtMs = nowMs();
            }
            startUploaderIfNeeded();
            notifyAll();
            sendAck();
        } else {
            if (alreadyReceived < 0 && !isAppFinished) {
                keepEarlyData(sequence, packet, dataOffset, dataLength);
            }
            // 창 크기까지 같은 답을 반복해야 앱이 빠진 부분을 알아채고 바로 다시 보낸다.
            sendSegment(nextSendSequence(), Ipv4Packets.FLAG_ACK, 0, 0, lastAnnouncedWindow);
        }
    }

    /** 앞부분이 아직 오지 않은 데이터를 제자리에 미리 넣어 둔다. 버리면 앱이 전부 다시 보내야 한다. */
    private void keepEarlyData(int sequence, byte[] packet, int dataOffset, int dataLength) {
        int gapLength = sequence - nextExpectedSequence;
        boolean fitsInBuffer = gapLength > 0 && gapLength + dataLength <= UPLOAD_BUFFER_BYTES - uploadLength;
        if (!fitsInBuffer || dataLength == 0) {
            return;
        }
        int[] lastRange = earlyRanges.isEmpty() ? null : earlyRanges.get(earlyRanges.size() - 1);
        boolean continuesLastRange = lastRange != null && lastRange[1] == sequence;
        if (!continuesLastRange && earlyRanges.size() >= EARLY_RANGE_LIMIT) {
            return;
        }
        storeUpload(gapLength, packet, dataOffset, dataLength);
        if (continuesLastRange) {
            lastRange[1] = sequence + dataLength;
        } else {
            earlyRanges.add(new int[]{sequence, sequence + dataLength});
        }
    }

    /** 빠졌던 부분이 채워지면 미리 받아 둔 데이터까지 이어서 받은 것으로 처리한다. */
    private void joinEarlyRanges() {
        boolean hasJoined = true;
        while (hasJoined && !earlyRanges.isEmpty()) {
            hasJoined = false;
            Iterator<int[]> rangeIterator = earlyRanges.iterator();
            while (rangeIterator.hasNext()) {
                int[] earlyRange = rangeIterator.next();
                if (earlyRange[0] - nextExpectedSequence <= 0) {
                    advanceUpload(Math.max(0, earlyRange[1] - nextExpectedSequence));
                    rangeIterator.remove();
                    hasJoined = true;
                }
            }
        }
    }

    private void advanceUpload(int addedLength) {
        lastUploadAtMs = nowMs();
        uploadLength += addedLength;
        nextExpectedSequence += addedLength;
    }

    /** @param gapLength 이어질 자리에서 얼마나 떨어진 곳에 넣을지 */
    private void storeUpload(int gapLength, byte[] packet, int dataOffset, int dataLength) {
        if (dataLength == 0) {
            return;
        }
        if (uploadBuffer == null) {
            uploadBuffer = new byte[UPLOAD_BUFFER_BYTES];
        }
        int writeOffset = (uploadStart + uploadLength + gapLength) % UPLOAD_BUFFER_BYTES;
        int firstPartLength = Math.min(dataLength, UPLOAD_BUFFER_BYTES - writeOffset);
        System.arraycopy(packet, dataOffset, uploadBuffer, writeOffset, firstPartLength);
        System.arraycopy(packet, dataOffset + firstPartLength, uploadBuffer, 0, dataLength - firstPartLength);
    }

    private void startUploaderIfNeeded() {
        if (!isUploaderRunning && (uploadLength > 0 || isAppFinished)) {
            isUploaderRunning = true;
            try {
                workerExecutor.execute(this::copyToServer);
            } catch (RejectedExecutionException tooManyConnections) {
                isClosed = true;
                sendSegment(nextSendSequence(), Ipv4Packets.FLAG_RST | Ipv4Packets.FLAG_ACK, 0);
                SocksClient.closeQuietly(serverSocket);
                owner.onFlowClosed(this);
            }
        }
    }

    private void copyToServer() {
        try {
            OutputStream serverOutput = serverSocket.getOutputStream();
            while (true) {
                int readOffset;
                int readableLength;
                synchronized (this) {
                    if (uploadLength == 0 && !isAppFinished && !isClosed) {
                        waitForChange(UPLOADER_LINGER_MS);
                    }
                    if (isClosed) {
                        return;
                    }
                    if (uploadLength == 0 && !isAppFinished) {
                        isUploaderRunning = false;
                        return;
                    }
                    if (uploadLength == 0) {
                        break;
                    }
                    readOffset = uploadStart;
                    readableLength = Math.min(uploadLength, UPLOAD_BUFFER_BYTES - uploadStart);
                }
                // 이 구간은 uploadLength를 줄이기 전까지 덮어쓰지 않으므로 잠그지 않고 보낸다.
                serverOutput.write(uploadBuffer, readOffset, readableLength);
                receiveTraffic.addUploaded(readableLength);
                synchronized (this) {
                    uploadStart = (uploadStart + readableLength) % UPLOAD_BUFFER_BYTES;
                    uploadLength -= readableLength;
                    boolean isWindowReopened = lastAnnouncedWindow < UPLOAD_BUFFER_BYTES / 2
                            && UPLOAD_BUFFER_BYTES - uploadLength >= UPLOAD_BUFFER_BYTES / 2;
                    if (isWindowReopened && !isClosed) {
                        sendAck();
                    }
                }
            }
            serverSocket.shutdownOutput();
            boolean isFullyClosed;
            synchronized (this) {
                isUploadFinished = true;
                isFullyClosed = isFullyClosed();
            }
            if (isFullyClosed) {
                close();
            }
        } catch (IOException | RuntimeException connectionFailure) {
            abort();
        }
    }

    // ------------------------------------------------------------- 패킷 만들기

    private void sendSynAck() {
        int optionsLength = isWindowScaled ? 8 : 4;
        int optionsOffset = Ipv4Packets.IP_HEADER_BYTES + Ipv4Packets.TCP_HEADER_BYTES;
        outgoingPacket[optionsOffset] = 2;
        outgoingPacket[optionsOffset + 1] = 4;
        Ipv4Packets.writeUint16(outgoingPacket, optionsOffset + 2,
                deviceMtu - Ipv4Packets.IP_HEADER_BYTES - Ipv4Packets.TCP_HEADER_BYTES);
        if (isWindowScaled) {
            // 우리 쪽 배율은 0이지만, 이 옵션이 있어야 앱 쪽의 창 확대가 켜진다.
            outgoingPacket[optionsOffset + 4] = 1;
            outgoingPacket[optionsOffset + 5] = 3;
            outgoingPacket[optionsOffset + 6] = 3;
            outgoingPacket[optionsOffset + 7] = 0;
        }
        sendSegment(initialSendSequence, Ipv4Packets.FLAG_SYN | Ipv4Packets.FLAG_ACK, optionsLength, 0);
    }

    private void sendAck() {
        sendSegment(nextSendSequence(), Ipv4Packets.FLAG_ACK, 0);
    }

    /** 지금까지 보낸 내용 바로 다음 번호. 이보다 작으면 앱이 지난 패킷으로 보고 버린다. */
    private int nextSendSequence() {
        return unacknowledgedSequence + highestSentLength + (wasFinEverSent && !isFinAcknowledged ? 1 : 0);
    }

    private void sendSegment(int sequence, int flags, int dataLength) {
        sendSegment(sequence, flags, 0, dataLength);
    }

    private void sendSegment(int sequence, int flags, int optionsLength, int dataLength) {
        sendSegment(sequence, flags, optionsLength, dataLength, UPLOAD_BUFFER_BYTES - uploadLength);
    }

    private void sendSegment(int sequence, int flags, int optionsLength, int dataLength, int announcedWindow) {
        int tcpOffset = Ipv4Packets.IP_HEADER_BYTES;
        int tcpHeaderLength = Ipv4Packets.TCP_HEADER_BYTES + optionsLength;
        int packetLength = tcpOffset + tcpHeaderLength + dataLength;
        lastAnnouncedWindow = announcedWindow;

        Ipv4Packets.writeUint16(outgoingPacket, tcpOffset, serverPort);
        Ipv4Packets.writeUint16(outgoingPacket, tcpOffset + 2, appPort);
        Ipv4Packets.writeInt32(outgoingPacket, tcpOffset + 4, sequence);
        Ipv4Packets.writeInt32(outgoingPacket, tcpOffset + 8, nextExpectedSequence);
        outgoingPacket[tcpOffset + 12] = (byte) (tcpHeaderLength / 4 << 4);
        outgoingPacket[tcpOffset + 13] = (byte) flags;
        Ipv4Packets.writeUint16(outgoingPacket, tcpOffset + 14, lastAnnouncedWindow);
        Ipv4Packets.writeUint16(outgoingPacket, tcpOffset + 16, 0);
        Ipv4Packets.writeUint16(outgoingPacket, tcpOffset + 18, 0);
        Ipv4Packets.writeIpHeader(outgoingPacket, packetLength, Ipv4Packets.PROTOCOL_TCP, serverAddress, appAddress);
        Ipv4Packets.writeTransportChecksum(outgoingPacket, packetLength, Ipv4Packets.PROTOCOL_TCP, tcpOffset + 16);
        packetDevice.write(outgoingPacket, packetLength);
    }

    // ------------------------------------------------------------- 시간 초과와 종료

    /** 주기적으로 불러 잃어버린 패킷을 다시 보내고, 끝난 연결을 정리한다. */
    void checkTimers(long nowMs) {
        boolean shouldAbort = false;
        synchronized (this) {
            if (isClosed || !isConnected) {
                return;
            }
            long quietMs = nowMs - lastProgressAtMs;
            long retryDelayMs = Math.min(MAX_RETRY_DELAY_MS, FIRST_RETRY_DELAY_MS << Math.min(retryCount, 4));
            boolean isWaitingForAck = !isHandshakeDone || inFlightLength > 0 || isFinSent && !isFinAcknowledged;
            boolean isWindowClosed = inFlightLength == 0 && downloadLength > 0;
            if ((isWaitingForAck || isWindowClosed) && quietMs >= retryDelayMs) {
                shouldAbort = ++retryCount > MAX_RETRY_COUNT;
                lastProgressAtMs = nowMs;
                resendAll();
            } else if (isFinAcknowledged || isAppFinished) {
                shouldAbort = nowMs - Math.max(lastProgressAtMs, lastUploadAtMs) > HALF_CLOSED_LIMIT_MS;
            }
        }
        if (shouldAbort) {
            abort();
        }
    }

    private void resendAll() {
        if (!isHandshakeDone) {
            sendSynAck();
            return;
        }
        isRecovering = false;
        duplicateAckCount = 0;
        inFlightLength = 0;
        isFinSent = isFinAcknowledged;
        sendWhatFits();
        if (inFlightLength == 0 && downloadLength > 0) {
            // 앱의 창이 닫혀 있다. 한 바이트를 보내 다시 열렸는지 물어본다.
            sendData(0, 1, true);
            inFlightLength = 1;
            highestSentLength = Math.max(highestSentLength, 1);
        }
    }

    private boolean isFullyClosed() {
        return isFinAcknowledged && isUploadFinished;
    }

    /** 앱에게 연결이 끊겼다고 알리고 닫는다. */
    void abort() {
        synchronized (this) {
            if (isClosed) {
                return;
            }
            int sequence = isConnected ? nextSendSequence() : 0;
            sendSegment(sequence, Ipv4Packets.FLAG_RST | Ipv4Packets.FLAG_ACK, 0);
        }
        close();
    }

    void close() {
        synchronized (this) {
            if (isClosed) {
                return;
            }
            isClosed = true;
            notifyAll();
        }
        SocksClient.closeQuietly(serverSocket);
        owner.onFlowClosed(this);
    }

    /** @param limitMs 0이면 제한 없이 기다린다. */
    private void waitForChange(long limitMs) throws IOException {
        try {
            wait(limitMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("터널 종료");
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
}
