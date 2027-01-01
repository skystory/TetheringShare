package com.skystory.tetheringshare.proxy;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;

/** 클라이언트와 원본 서버 사이에서 데이터를 양방향으로 전달한다. */
final class SocketRelay {

    private static final int BUFFER_BYTES = 32 * 1024;
    private static final int IDLE_CHECK_INTERVAL_MS = 30_000;
    /** 메신저·푸시 알림은 10분 넘게 조용하다가도 쓰인다. */
    private static final long OPEN_IDLE_LIMIT_MS = 30 * 60_000L;
    private static final long HALF_CLOSED_IDLE_LIMIT_MS = 60_000L;

    private final Socket clientSocket;
    private final InputStream clientInput;
    private final Socket originSocket;
    private final TrafficCounter trafficCounter;
    private final RateLimiter rateLimiter;

    private final CountDownLatch uploadFinished = new CountDownLatch(1);

    private volatile long lastActivityAtMs = nowMs();
    private volatile boolean isHalfClosed;

    SocketRelay(Socket clientSocket, InputStream clientInput, Socket originSocket,
                TrafficCounter trafficCounter, RateLimiter rateLimiter) {
        this.clientSocket = clientSocket;
        this.clientInput = clientInput;
        this.originSocket = originSocket;
        this.trafficCounter = trafficCounter;
        this.rateLimiter = rateLimiter;
    }

    /** 다운로드는 현재 스레드, 업로드는 별도 스레드에서 처리한다. 둘 다 끝나면 반환한다. */
    void run(Executor uploadExecutor) throws IOException {
        clientSocket.setSoTimeout(IDLE_CHECK_INTERVAL_MS);
        originSocket.setSoTimeout(IDLE_CHECK_INTERVAL_MS);

        uploadExecutor.execute(this::copyUpload);
        copyDownload();
        try {
            uploadFinished.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("프록시 종료");
        }
    }

    private void copyUpload() {
        try {
            copy(clientInput, originSocket.getOutputStream(), true);
            finishDirection(originSocket);
        } catch (IOException connectionClosed) {
            closeBoth();
        } finally {
            uploadFinished.countDown();
        }
    }

    private void copyDownload() {
        try {
            copy(originSocket.getInputStream(), clientSocket.getOutputStream(), false);
            finishDirection(clientSocket);
        } catch (IOException connectionClosed) {
            reportBrokenDownload();
            closeBoth();
        }
    }

    private void copy(InputStream source, OutputStream destination, boolean isUpload) throws IOException {
        byte[] transferBuffer = new byte[BUFFER_BYTES];
        while (true) {
            int receivedBytes;
            try {
                receivedBytes = source.read(transferBuffer);
            } catch (SocketTimeoutException noDataYet) {
                if (isIdleTooLong()) {
                    throw noDataYet;
                }
                continue;
            }
            if (receivedBytes == -1) {
                return;
            }
            if (rateLimiter != null) {
                rateLimiter.acquire(receivedBytes);
            }
            destination.write(transferBuffer, 0, receivedBytes);
            destination.flush();
            lastActivityAtMs = nowMs();

            if (isUpload) {
                trafficCounter.addUploaded(receivedBytes);
            } else {
                trafficCounter.addDownloaded(receivedBytes);
            }
        }
    }

    /** 한쪽 전송이 끝나면 상대에게 끝을 알리고, 양쪽이 모두 끝나면 소켓을 닫는다. */
    private synchronized void finishDirection(Socket receivingSocket) throws IOException {
        if (isHalfClosed) {
            closeBoth();
            return;
        }
        isHalfClosed = true;
        receivingSocket.shutdownOutput();
    }

    /** 도중에 끊긴 것을 정상 종료로 알리면 잘린 파일을 다 받은 것으로 알게 된다. 강제 종료(RST)로 알린다. */
    private void reportBrokenDownload() {
        try {
            clientSocket.setSoLinger(true, 0);
        } catch (IOException alreadyClosed) {
            // 클라이언트가 먼저 끊었다.
        }
    }

    private boolean isIdleTooLong() {
        long idleLimitMs = isHalfClosed ? HALF_CLOSED_IDLE_LIMIT_MS : OPEN_IDLE_LIMIT_MS;
        return nowMs() - lastActivityAtMs > idleLimitMs;
    }

    private void closeBoth() {
        closeQuietly(clientSocket);
        closeQuietly(originSocket);
    }

    static void closeQuietly(Closeable resource) {
        try {
            resource.close();
        } catch (IOException ignored) {
            // 이미 닫힌 연결이다.
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
}
