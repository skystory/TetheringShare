package com.skystory.tetheringshare.tunnel;

import java.util.concurrent.atomic.AtomicLong;

/** 이 휴대폰이 공유받아 쓴 데이터 양. */
public final class ReceiveTraffic {

    private final AtomicLong downloadedBytes = new AtomicLong();
    private final AtomicLong uploadedBytes = new AtomicLong();

    void addDownloaded(long byteCount) {
        downloadedBytes.addAndGet(byteCount);
    }

    void addUploaded(long byteCount) {
        uploadedBytes.addAndGet(byteCount);
    }

    public long getDownloadedBytes() {
        return downloadedBytes.get();
    }

    public long getUploadedBytes() {
        return uploadedBytes.get();
    }
}
