package com.skystory.tetheringshare.vpn.net;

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
    private static final int MAX_WORKER_THREADS = 600;

    private final InetAddress listenAddress;
    private final int listenPort;

    private final Set<Socket> openSockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final ThreadPoolExecutor workerPool = new ThreadPoolExecutor(
            0, MAX_WORKER_THREADS, 30, TimeUnit.SECONDS, new SynchronousQueue<Runnable>());

    private ServerSocket serverSocket;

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
            originSocket.setTcpNoDelay(true);
            clientSocket.getOutputStream().write(firstBytesToClient);
            originSocket.getOutputStream().write(firstBytesToOrigin);
            new SocketRelay(clientSocket, clientInput, originSocket, trafficCounter, rateLimiter).run(workerPool);
        } finally {
            SocketRelay.closeQuietly(originSocket);
            openSockets.remove(originSocket);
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
            clientSocket.setTcpNoDelay(true);
            serveClient(clientSocket);
        } catch (IOException | RejectedExecutionException connectionFailure) {
            // 상대가 연결을 끊었거나 처리 한도를 넘은 경우로, 소켓만 정리하면 된다.
        } finally {
            SocketRelay.closeQuietly(clientSocket);
            openSockets.remove(clientSocket);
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
