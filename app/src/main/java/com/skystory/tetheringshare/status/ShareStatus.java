package com.skystory.tetheringshare.status;

/** 화면, 알림, 위젯이 함께 쓰는 현재 공유 상태. */
public final class ShareStatus {

    public enum Phase { STOPPED, STARTING, RUNNING, FAILED }

    public final Phase phase;
    /** 공유 중일 때만 값이 있다. 예: 192.168.49.1 */
    public final String proxyHost;
    public final int connectedDeviceCount;
    public final boolean isInternetAvailable;
    /** 실패 이유 또는 진행 상황. 없으면 빈 문자열 */
    public final String message;

    private ShareStatus(Phase phase, String proxyHost, int connectedDeviceCount,
                        boolean isInternetAvailable, String message) {
        this.phase = phase;
        this.proxyHost = proxyHost;
        this.connectedDeviceCount = connectedDeviceCount;
        this.isInternetAvailable = isInternetAvailable;
        this.message = message;
    }

    public static ShareStatus stopped() {
        return new ShareStatus(Phase.STOPPED, null, 0, false, "");
    }

    public static ShareStatus starting(String message) {
        return new ShareStatus(Phase.STARTING, null, 0, false, message);
    }

    public static ShareStatus running(String proxyHost, int connectedDeviceCount, boolean isInternetAvailable) {
        return new ShareStatus(Phase.RUNNING, proxyHost, connectedDeviceCount, isInternetAvailable, "");
    }

    public static ShareStatus failed(String reason) {
        return new ShareStatus(Phase.FAILED, null, 0, false, reason);
    }

    public boolean isActive() {
        return phase == Phase.STARTING || phase == Phase.RUNNING;
    }
}
