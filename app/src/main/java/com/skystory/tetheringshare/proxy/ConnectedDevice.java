package com.skystory.tetheringshare.proxy;

import com.skystory.tetheringshare.settings.DeviceAccessStore;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 프록시나 안내 페이지에 접속한 기기 하나. */
public final class ConnectedDevice {

    /** 알게 된 이름이 얼마나 정확한지. 뒤로 갈수록 정확하다. */
    private enum NameQuality { UNKNOWN, DEVICE_TYPE, MODEL, REPORTED_BY_APP }

    private static final Pattern ANDROID_MODEL_PATTERN = Pattern.compile("Android [\\d.]+; ([^;)]+?)(?: Build/|\\))");
    /** 크롬은 개인정보 보호를 위해 모든 기종을 "K"로 보낸다. */
    private static final String HIDDEN_MODEL_NAME = "K";
    private static final int MAX_NAME_LENGTH = 40;
    private static final long RECEIVE_APP_REPORT_LIMIT_MS = 45_000L;
    private static final Pattern DEVICE_ID_PATTERN = Pattern.compile("[0-9a-f-]{36}");

    public final String ipAddress;
    final TrafficCounter trafficCounter;

    private String name = "이름을 알 수 없는 기기";
    private NameQuality nameQuality = NameQuality.UNKNOWN;
    private volatile String reportedId;
    private volatile long lastReportedAtMs;
    private volatile boolean isProxyConfigured;
    private volatile long lastActiveAtMs;
    private long flushedDownloaded;
    private long flushedUploaded;

    private final RateLimiter rateLimiter;

    ConnectedDevice(String ipAddress, TrafficCounter totalTrafficCounter, long speedLimitBytesPerSecond) {
        this.ipAddress = ipAddress;
        this.trafficCounter = new TrafficCounter(totalTrafficCounter);
        this.rateLimiter = speedLimitBytesPerSecond > 0 ? new RateLimiter(speedLimitBytesPerSecond) : null;
    }

    /** 속도 제한이 없으면 null. */
    public RateLimiter getRateLimiter() {
        return rateLimiter;
    }

    /**
     * 허용 여부를 저장하는 열쇠. 이름은 같은 기기가 여럿일 수 있어 쓰지 않는다.
     * 받는 앱을 쓰는 기기는 고유 번호로, 나머지는 이번 공유 동안 유지되는 IP 주소로 구분한다.
     */
    public String getAccessKey() {
        String knownId = reportedId;
        return knownId != null ? DeviceAccessStore.DEVICE_ID_PREFIX + knownId
                : DeviceAccessStore.IP_ADDRESS_PREFIX + ipAddress;
    }

    void recordReportedId(String newReportedId) {
        if (newReportedId != null && DEVICE_ID_PATTERN.matcher(newReportedId).matches()) {
            reportedId = newReportedId;
            lastReportedAtMs = System.currentTimeMillis();
        }
    }

    /** 받는 앱은 연결된 동안 주기적으로 상태를 물어본다. */
    boolean isReceiveAppRunning() {
        return System.currentTimeMillis() - lastReportedAtMs < RECEIVE_APP_REPORT_LIMIT_MS;
    }

    synchronized void recordRequest(boolean usedProxy, String userAgent, String reportedName) {
        lastActiveAtMs = System.currentTimeMillis();
        isProxyConfigured |= usedProxy;
        if (reportedName != null && !reportedName.trim().isEmpty()) {
            improveName(reportedName.trim(), NameQuality.REPORTED_BY_APP);
        } else if (userAgent != null) {
            improveNameFromUserAgent(userAgent);
        }
    }

    private void improveNameFromUserAgent(String userAgent) {
        Matcher modelMatcher = ANDROID_MODEL_PATTERN.matcher(userAgent);
        if (modelMatcher.find() && !modelMatcher.group(1).equals(HIDDEN_MODEL_NAME)) {
            improveName(modelMatcher.group(1), NameQuality.MODEL);
        } else if (userAgent.contains("iPhone")) {
            improveName("아이폰", NameQuality.DEVICE_TYPE);
        } else if (userAgent.contains("iPad")) {
            improveName("아이패드", NameQuality.DEVICE_TYPE);
        } else if (userAgent.contains("Android")) {
            improveName("안드로이드 기기", NameQuality.DEVICE_TYPE);
        } else if (userAgent.contains("Windows NT")) {
            improveName("Windows PC", NameQuality.DEVICE_TYPE);
        }
    }

    private void improveName(String newName, NameQuality newQuality) {
        if (newQuality.compareTo(nameQuality) >= 0) {
            name = newName.length() > MAX_NAME_LENGTH ? newName.substring(0, MAX_NAME_LENGTH) : newName;
            nameQuality = newQuality;
        }
    }

    /** 지난 호출 이후 늘어난 데이터 양을 돌려주고 기준점을 옮긴다. {받은, 보낸} */
    public synchronized long[] takeTrafficDelta() {
        long downloaded = getDownloadedBytes();
        long uploaded = getUploadedBytes();
        long downloadedDelta = downloaded - flushedDownloaded;
        long uploadedDelta = uploaded - flushedUploaded;
        flushedDownloaded = downloaded;
        flushedUploaded = uploaded;
        return new long[]{downloadedDelta, uploadedDelta};
    }

    public synchronized String getName() {
        return name;
    }

    public boolean isProxyConfigured() {
        return isProxyConfigured;
    }

    /** 데이터를 주고받는 중이면 요청이 새로 오지 않아도 사용 중으로 본다. */
    public long getLastActiveAtMs() {
        return Math.max(lastActiveAtMs, trafficCounter.getLastTransferAtMs());
    }

    public long getDownloadedBytes() {
        return trafficCounter.getDownloadedBytes();
    }

    public long getUploadedBytes() {
        return trafficCounter.getUploadedBytes();
    }
}
