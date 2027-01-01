package com.skystory.tetheringshare.tunnel;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;

/**
 * 안드로이드 VPN 터널.
 * 읽기를 기다리는 도중에 파일을 닫아도 깨어나지 않으므로, 멈춤 신호용 파이프를 함께 기다린다.
 */
final class VpnPacketDevice implements PacketDevice {

    private static final int WAIT_FOREVER = -1;

    private final ParcelFileDescriptor tunnel;
    private final FileDescriptor tunnelDescriptor;
    private final FileDescriptor stopSignalReader;
    private final FileDescriptor stopSignalWriter;
    private final StructPollfd[] waitTargets;

    private final Object writeLock = new Object();
    private boolean isClosed;
    private volatile boolean isStopped;

    VpnPacketDevice(ParcelFileDescriptor tunnel) throws IOException {
        this.tunnel = tunnel;
        this.tunnelDescriptor = tunnel.getFileDescriptor();
        try {
            FileDescriptor[] stopSignalPipe = Os.pipe();
            stopSignalReader = stopSignalPipe[0];
            stopSignalWriter = stopSignalPipe[1];
        } catch (ErrnoException pipeFailure) {
            throw new IOException(pipeFailure);
        }
        waitTargets = new StructPollfd[]{waitForInput(tunnelDescriptor), waitForInput(stopSignalReader)};
    }

    private static StructPollfd waitForInput(FileDescriptor descriptor) {
        StructPollfd waitTarget = new StructPollfd();
        waitTarget.fd = descriptor;
        waitTarget.events = (short) OsConstants.POLLIN;
        return waitTarget;
    }

    @Override
    public int read(byte[] packetBuffer) throws IOException {
        while (!isStopped) {
            try {
                int packetLength = Os.read(tunnelDescriptor, packetBuffer, 0, packetBuffer.length);
                if (packetLength > 0) {
                    return packetLength;
                }
                waitForPacket();
            } catch (ErrnoException readFailure) {
                if (readFailure.errno == OsConstants.EAGAIN) {
                    waitForPacket();
                } else if (readFailure.errno != OsConstants.EINTR) {
                    throw new IOException(readFailure);
                }
            }
        }
        return -1;
    }

    private void waitForPacket() throws IOException {
        try {
            Os.poll(waitTargets, WAIT_FOREVER);
        } catch (ErrnoException pollFailure) {
            if (pollFailure.errno != OsConstants.EINTR) {
                throw new IOException(pollFailure);
            }
        }
        boolean isTunnelBroken = (waitTargets[0].revents & (OsConstants.POLLERR | OsConstants.POLLHUP)) != 0;
        if (isTunnelBroken) {
            throw new IOException("VPN 터널이 닫힘");
        }
    }

    @Override
    public void write(byte[] packet, int packetLength) {
        synchronized (writeLock) {
            if (isClosed) {
                return;
            }
            try {
                Os.write(tunnelDescriptor, packet, 0, packetLength);
            } catch (ErrnoException | InterruptedIOException packetLost) {
                // 잃어버린 TCP 패킷은 다시 보내고, UDP는 앱이 알아서 처리한다.
            }
        }
    }

    @Override
    public void stopReading() {
        isStopped = true;
        synchronized (writeLock) {
            if (isClosed) {
                return;
            }
            try {
                Os.write(stopSignalWriter, new byte[1], 0, 1);
            } catch (ErrnoException | InterruptedIOException signalFailure) {
                // 읽기 쪽이 이미 끝났다.
            }
        }
    }

    @Override
    public void close() {
        synchronized (writeLock) {
            if (isClosed) {
                return;
            }
            isClosed = true;
            SocksClient.closeQuietly(tunnel);
            closeQuietly(stopSignalReader);
            closeQuietly(stopSignalWriter);
        }
    }

    private static void closeQuietly(FileDescriptor descriptor) {
        try {
            Os.close(descriptor);
        } catch (ErrnoException ignored) {
            // 이미 닫혔다.
        }
    }
}
