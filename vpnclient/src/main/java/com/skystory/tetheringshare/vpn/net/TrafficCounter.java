package com.skystory.tetheringshare.vpn.net;

import java.util.concurrent.atomic.AtomicLong;

/** 주고받은 데이터 양을 누적한다. 상위 집계가 있으면 함께 더한다. */
public final class TrafficCounter {

    private final TrafficCounter totalCounter;
    private final AtomicLong uploadedBytes = new AtomicLong();
    private final AtomicLong downloadedBytes = new AtomicLong();
    private volatile long lastTransferAtMs;

    public TrafficCounter() {
        this(null);
    }

    TrafficCounter(TrafficCounter totalCounter) {
        this.totalCounter = totalCounter;
    }

    void addUploaded(long byteCount) {
        uploadedBytes.addAndGet(byteCount);
        lastTransferAtMs = System.currentTimeMillis();
        if (totalCounter != null) {
            totalCounter.addUploaded(byteCount);
        }
    }

    void addDownloaded(long byteCount) {
        downloadedBytes.addAndGet(byteCount);
        lastTransferAtMs = System.currentTimeMillis();
        if (totalCounter != null) {
            totalCounter.addDownloaded(byteCount);
        }
    }

    public long getUploadedBytes() {
        return uploadedBytes.get();
    }

    public long getDownloadedBytes() {
        return downloadedBytes.get();
    }

    long getLastTransferAtMs() {
        return lastTransferAtMs;
    }
}
