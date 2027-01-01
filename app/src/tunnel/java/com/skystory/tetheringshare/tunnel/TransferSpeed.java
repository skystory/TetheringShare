package com.skystory.tetheringshare.tunnel;

/** 누적 사용량을 주기적으로 받아 초당 속도를 계산한다. */
public final class TransferSpeed {

    private long previousDownloadedBytes;
    private long previousUploadedBytes;
    private long previousMeasuredAtMs;

    private long downloadBytesPerSecond;
    private long uploadBytesPerSecond;

    public void measure(long downloadedBytes, long uploadedBytes, long nowMs) {
        long elapsedMs = nowMs - previousMeasuredAtMs;
        boolean canCompare = previousMeasuredAtMs > 0 && elapsedMs > 0
                && downloadedBytes >= previousDownloadedBytes && uploadedBytes >= previousUploadedBytes;
        downloadBytesPerSecond = canCompare ? (downloadedBytes - previousDownloadedBytes) * 1_000L / elapsedMs : 0;
        uploadBytesPerSecond = canCompare ? (uploadedBytes - previousUploadedBytes) * 1_000L / elapsedMs : 0;
        previousDownloadedBytes = downloadedBytes;
        previousUploadedBytes = uploadedBytes;
        previousMeasuredAtMs = nowMs;
    }

    public long getDownloadBytesPerSecond() {
        return downloadBytesPerSecond;
    }

    public long getUploadBytesPerSecond() {
        return uploadBytesPerSecond;
    }
}
