package com.skystory.tetheringshare.proxy;

/** 초당 바이트 수를 제한하는 토큰 버킷. 여러 연결이 한 기기의 버킷을 공유한다. */
public final class RateLimiter {

    private static final int LARGEST_TRANSFER_BYTES = 64 * 1024;

    private final long bytesPerSecond;
    private final long maxTokens;

    private double availableTokens;
    private long lastRefillNanos;

    public RateLimiter(long bytesPerSecond) {
        this.bytesPerSecond = bytesPerSecond;
        // 1초 치를 한꺼번에 쓸 수 있게 하되, 한 번에 보내는 최대 크기보다는 커야 기다림이 끝난다.
        this.maxTokens = Math.max(bytesPerSecond, LARGEST_TRANSFER_BYTES);
        this.availableTokens = bytesPerSecond;
        this.lastRefillNanos = System.nanoTime();
    }

    /** 요청한 바이트만큼 토큰이 모일 때까지 기다린다. */
    public void acquire(int byteCount) {
        synchronized (this) {
            refill();
            while (availableTokens < byteCount) {
                long shortfall = (long) (byteCount - availableTokens);
                long waitMillis = Math.max(1, shortfall * 1000L / bytesPerSecond);
                try {
                    Thread.sleep(waitMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                refill();
            }
            availableTokens -= byteCount;
        }
    }

    private void refill() {
        long now = System.nanoTime();
        double added = (now - lastRefillNanos) / 1_000_000_000.0 * bytesPerSecond;
        availableTokens = Math.min(maxTokens, availableTokens + added);
        lastRefillNanos = now;
    }
}
