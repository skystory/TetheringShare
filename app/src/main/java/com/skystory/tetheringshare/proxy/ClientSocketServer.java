package com.skystory.tetheringshare.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 접속을 받아 연결마다 별도 스레드에서 처리하고, 중지하면 열린 연결을 모두 닫는 서버. */
abstract class ClientSocketServer {

    private static final int PENDING_CONNECTION_LIMIT = 128;
    private static final int MAX_WORKER_THREADS = 1_200;
    /** 연결이 많을 때 메모리를 아낀다. */
    private static final int WORKER_STACK_BYTES = 256 * 1024;

    private final InetAddress listenAddress;
    private final int listenPort;

    private final Set<Socket> openSockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final ThreadPoolExecutor workerPool = new ThreadPoolExecutor(
            0, MAX_WORKER_THREADS, 30, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(),
            task -> new Thread(null, task, "share-worker", WORKER_STACK_BYTES));

    private ServerSocket serverSocket;
    private volatile boolean isStopped;

    ClientSocketServer(InetAddress listenAddress, int listenPort) {
        this.listenAddress = listenAddress;
        this.listenPort = listenPort;
    }

    /** 접속한 클라이언트 하나를 처리한다. 반환하면 연결이 닫힌다. */
    abstract void serveClient(Socket clientSocket) throws IOException;

    public final void start() throws IOException {
        ServerSocket newServerSocket = new ServerSocket();
        try {
            newServerSocket.setReuseAddress(true);
            newServerSocket.bind(new InetSocketAddress(listenAddress, listenPort), PENDING_CONNECTION_LIMIT);
        } catch (IOException bindFailure) {
            newServerSocket.close();
            throw bindFailure;
        }
        serverSocket = newServerSocket;
        new Thread(() -> acceptClients(newServerSocket), getClass().getSimpleName()).start();
    }

    public final void stop() {
        isStopped = true;
        if (serverSocket != null) {
            SocketRelay.closeQuietly(serverSocket);
        }
        for (Socket openSocket : openSockets) {
            SocketRelay.closeQuietly(openSocket);
        }
        workerPool.shutdownNow();
    }

    public final int getLocalPort() {
        return serverSocket.getLocalPort();
    }

    /** 먼저 보낼 데이터가 있으면 보낸 뒤, 양쪽 연결이 끝날 때까지 데이터를 전달한다. */
    final void relay(Socket clientSocket, InputStream clientInput, Socket originSocket,
                     byte[] firstBytesToClient, byte[] firstBytesToOrigin,
                     TrafficCounter trafficCounter, RateLimiter rateLimiter) throws IOException {
        openSockets.add(originSocket);
        try {
            requireRunning();
            originSocket.setTcpNoDelay(true);
            clientSocket.getOutputStream().write(firstBytesToClient);
            originSocket.getOutputStream().write(firstBytesToOrigin);
            new SocketRelay(clientSocket, clientInput, originSocket, trafficCounter, rateLimiter).run(workerPool);
        } finally {
            SocketRelay.closeQuietly(originSocket);
            openSockets.remove(originSocket);
        }
    }

    /** 중지하는 순간에 열린 연결은 중지 처리에서 빠지므로 여기서 걸러낸다. */
    private void requireRunning() throws IOException {
        if (isStopped) {
            throw new IOException("서버가 중지됨");
        }
    }

    private void acceptClients(ServerSocket acceptingSocket) {
        while (!acceptingSocket.isClosed()) {
            try {
                Socket clientSocket = acceptingSocket.accept();
                try {
                    workerPool.execute(() -> handleClient(clientSocket));
                } catch (RejectedExecutionException tooManyConnections) {
                    SocketRelay.closeQuietly(clientSocket);
                }
            } catch (IOException acceptFailure) {
                if (!acceptingSocket.isClosed()) {
                    pauseBeforeRetry();
                }
            }
        }
    }

    private void handleClient(Socket clientSocket) {
        openSockets.add(clientSocket);
        try {
            requireRunning();
            clientSocket.setTcpNoDelay(true);
            clientSocket.setKeepAlive(true);
            serveClient(clientSocket);
        } catch (IOException | RejectedExecutionException connectionFailure) {
            // 상대가 연결을 끊었거나 처리 한도를 넘은 경우로, 소켓만 정리하면 된다.
        } finally {
            closeClientGracefully(clientSocket);
            openSockets.remove(clientSocket);
        }
    }

    /**
     * 응답을 다 보낸 뒤 연결을 정상(FIN)으로 닫는다. 그냥 close() 하면 일부 OS(Windows)에서
     * 아직 읽지 않은 데이터가 있을 때 RST 를 보내 상대의 읽기가 "Connection reset" 으로 끊긴다.
     * 먼저 보낼 방향을 닫고(shutdownOutput), 상대가 보낸 나머지를 잠깐 비운 뒤 닫는다.
     */
    private static void closeClientGracefully(Socket clientSocket) {
        try {
            if (!clientSocket.isClosed()) {
                try {
                    clientSocket.shutdownOutput();
                } catch (IOException alreadyClosed) {
                    // 이미 닫혔거나 상대가 끊은 경우
                }
                try {
                    clientSocket.setSoTimeout(500);
                    InputStream remaining = clientSocket.getInputStream();
                    byte[] drainBuffer = new byte[4096];
                    long drainDeadlineMs = System.currentTimeMillis() + 500;
                    while (System.currentTimeMillis() < drainDeadlineMs && remaining.read(drainBuffer) != -1) {
                        // 상대의 FIN 이 올 때까지 남은 바이트를 비운다
                    }
                } catch (IOException drainFinished) {
                    // 타임아웃/연결 종료: 그대로 닫으면 된다
                }
            }
        } catch (RuntimeException ignored) {
            // 소켓 상태 접근 실패는 무시하고 닫는다
        } finally {
            SocketRelay.closeQuietly(clientSocket);
        }
    }

    private static void pauseBeforeRetry() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
