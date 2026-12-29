package com.skystory.tetheringshare.stats;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * 공유를 거쳐 나간 데이터 사용량을 기기별로 누적해 저장한다.
 * 설정한 '초기화 일자'가 지나면 한 달 치가 자동으로 비워진다.
 */
public final class UsageStatsStore {

    /** 기기 한 대의 누적 사용량. */
    public static final class DeviceUsage {
        public final String name;
        public final long downloadedBytes;
        public final long uploadedBytes;

        public DeviceUsage(String name, long downloadedBytes, long uploadedBytes) {
            this.name = name;
            this.downloadedBytes = downloadedBytes;
            this.uploadedBytes = uploadedBytes;
        }

        public long getTotalBytes() {
            return downloadedBytes + uploadedBytes;
        }
    }

    /** 지난 한 기간의 요약. */
    public static final class PeriodSummary {
        public final long startMs;
        public final long endMs;
        public final long downloadedBytes;
        public final long uploadedBytes;

        PeriodSummary(long startMs, long endMs, long downloadedBytes, long uploadedBytes) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.downloadedBytes = downloadedBytes;
            this.uploadedBytes = uploadedBytes;
        }

        public long getTotalBytes() {
            return downloadedBytes + uploadedBytes;
        }
    }

    private static final String PREFERENCES_NAME = "usage_stats";
    private static final String KEY_RESET_DAY = "reset_day";
    private static final String KEY_PERIOD_START = "period_start";
    private static final String KEY_TOTAL_DOWN = "total_down";
    private static final String KEY_TOTAL_UP = "total_up";
    private static final String KEY_DEVICES = "devices";
    private static final String KEY_LIMIT_BYTES = "limit_bytes";
    private static final String KEY_WARNED_80 = "warned_80";
    private static final String KEY_WARNED_100 = "warned_100";
    private static final String KEY_HISTORY = "history";

    private static final int MAX_HISTORY_ENTRIES = 12;
    private static final double WARN_FRACTION = 0.8;

    private static final int DEFAULT_RESET_DAY = 1;
    /** 달마다 반드시 존재하는 날짜만 허용해 월말 처리 문제를 피한다. */
    public static final int MIN_RESET_DAY = 1;
    public static final int MAX_RESET_DAY = 28;

    /** 누적 갱신이 겹치지 않도록 모든 쓰기를 이 잠금으로 묶는다. */
    private static final Object WRITE_LOCK = new Object();

    private final SharedPreferences preferences;

    public UsageStatsStore(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        if (preferences.getLong(KEY_PERIOD_START, 0) == 0) {
            preferences.edit().putLong(KEY_PERIOD_START, mostRecentResetBoundary(now(), getResetDay())).apply();
        }
        maybeRollover();
    }

    public int getResetDay() {
        return preferences.getInt(KEY_RESET_DAY, DEFAULT_RESET_DAY);
    }

    public void setResetDay(int resetDay) {
        synchronized (WRITE_LOCK) {
            int safeResetDay = Math.max(MIN_RESET_DAY, Math.min(MAX_RESET_DAY, resetDay));
            preferences.edit().putInt(KEY_RESET_DAY, safeResetDay).apply();
            maybeRollover();
        }
    }

    /** 이번 기간 데이터 한도(바이트). 0이면 제한 없음. */
    public long getDataLimitBytes() {
        return preferences.getLong(KEY_LIMIT_BYTES, 0);
    }

    public void setDataLimitBytes(long limitBytes) {
        preferences.edit().putLong(KEY_LIMIT_BYTES, Math.max(0, limitBytes)).apply();
    }

    private long getTotalBytes() {
        return getTotalDownloaded() + getTotalUploaded();
    }

    /** 한도의 80%를 처음 넘었으면 true(이 기간에 한 번만). */
    public boolean consumeWarnThresholdReached() {
        synchronized (WRITE_LOCK) {
            long limit = getDataLimitBytes();
            boolean reached = limit > 0 && getTotalBytes() >= limit * WARN_FRACTION
                    && !preferences.getBoolean(KEY_WARNED_80, false);
            if (reached) {
                preferences.edit().putBoolean(KEY_WARNED_80, true).apply();
            }
            return reached;
        }
    }

    /** 한도에 처음 도달했으면 true(이 기간에 한 번만). */
    public boolean consumeLimitReached() {
        synchronized (WRITE_LOCK) {
            long limit = getDataLimitBytes();
            boolean reached = limit > 0 && getTotalBytes() >= limit
                    && !preferences.getBoolean(KEY_WARNED_100, false);
            if (reached) {
                preferences.edit().putBoolean(KEY_WARNED_100, true).apply();
            }
            return reached;
        }
    }

    public long getPeriodStart() {
        return preferences.getLong(KEY_PERIOD_START, now());
    }

    public long getTotalDownloaded() {
        return preferences.getLong(KEY_TOTAL_DOWN, 0);
    }

    public long getTotalUploaded() {
        return preferences.getLong(KEY_TOTAL_UP, 0);
    }

    /** 사용량이 많은 순으로 정렬한 기기별 누적. */
    public List<DeviceUsage> listDevices() {
        List<DeviceUsage> devices = new ArrayList<>();
        JSONObject deviceMap = readDeviceMap();
        Iterator<String> names = deviceMap.keys();
        while (names.hasNext()) {
            String name = names.next();
            long[] amount = parseAmount(deviceMap.optString(name));
            devices.add(new DeviceUsage(name, amount[0], amount[1]));
        }
        Collections.sort(devices, (first, second) -> Long.compare(second.getTotalBytes(), first.getTotalBytes()));
        return devices;
    }

    /** 최근 기간부터의 월별 요약 목록. */
    public List<PeriodSummary> listHistory() {
        List<PeriodSummary> history = new ArrayList<>();
        try {
            JSONArray stored = new JSONArray(preferences.getString(KEY_HISTORY, "[]"));
            for (int index = stored.length() - 1; index >= 0; index--) {
                JSONObject entry = stored.getJSONObject(index);
                history.add(new PeriodSummary(
                        entry.getLong("start"), entry.getLong("end"),
                        entry.getLong("down"), entry.getLong("up")));
            }
        } catch (JSONException malformed) {
            return new ArrayList<>();
        }
        return history;
    }

    /** 세션 중 모인 기기별 증가분을 한 번에 더한다. */
    public void addUsage(List<DeviceUsage> deltas) {
        synchronized (WRITE_LOCK) {
            maybeRollover();
            long totalDown = getTotalDownloaded();
            long totalUp = getTotalUploaded();
            JSONObject deviceMap = readDeviceMap();

            for (DeviceUsage delta : deltas) {
                totalDown += delta.downloadedBytes;
                totalUp += delta.uploadedBytes;
                long[] amount = parseAmount(deviceMap.optString(delta.name));
                putAmount(deviceMap, delta.name,
                        amount[0] + delta.downloadedBytes, amount[1] + delta.uploadedBytes);
            }
            preferences.edit()
                    .putLong(KEY_TOTAL_DOWN, totalDown)
                    .putLong(KEY_TOTAL_UP, totalUp)
                    .putString(KEY_DEVICES, deviceMap.toString())
                    .apply();
        }
    }

    /** 초기화 일자가 지났으면 이번 기간 누적을 모두 비운다. */
    public void maybeRollover() {
        synchronized (WRITE_LOCK) {
            long periodStart = getPeriodStart();
            long firstBoundaryAfterStart = firstResetBoundaryAfter(periodStart, getResetDay());
            if (now() < firstBoundaryAfterStart) {
                return;
            }
            archiveCurrentPeriod(periodStart, firstBoundaryAfterStart);
            preferences.edit()
                    .putLong(KEY_PERIOD_START, mostRecentResetBoundary(now(), getResetDay()))
                    .putLong(KEY_TOTAL_DOWN, 0)
                    .putLong(KEY_TOTAL_UP, 0)
                    .putBoolean(KEY_WARNED_80, false)
                    .putBoolean(KEY_WARNED_100, false)
                    .remove(KEY_DEVICES)
                    .apply();
        }
    }

    /** 사용량이 있었던 기간만 월별 기록으로 남긴다. */
    private void archiveCurrentPeriod(long periodStart, long periodEnd) {
        if (getTotalBytes() <= 0) {
            return;
        }
        try {
            JSONArray stored = new JSONArray(preferences.getString(KEY_HISTORY, "[]"));
            JSONObject entry = new JSONObject();
            entry.put("start", periodStart);
            entry.put("end", periodEnd);
            entry.put("down", getTotalDownloaded());
            entry.put("up", getTotalUploaded());
            stored.put(entry);
            while (stored.length() > MAX_HISTORY_ENTRIES) {
                stored.remove(0);
            }
            preferences.edit().putString(KEY_HISTORY, stored.toString()).apply();
        } catch (JSONException impossible) {
            // 숫자만 넣으므로 발생하지 않는다.
        }
    }

    private JSONObject readDeviceMap() {
        try {
            return new JSONObject(preferences.getString(KEY_DEVICES, "{}"));
        } catch (JSONException malformed) {
            return new JSONObject();
        }
    }

    private static long[] parseAmount(String amountText) {
        String[] parts = amountText.split(",");
        if (parts.length == 2) {
            try {
                return new long[]{Long.parseLong(parts[0]), Long.parseLong(parts[1])};
            } catch (NumberFormatException ignored) {
                // 아래에서 0으로 처리한다.
            }
        }
        return new long[]{0, 0};
    }

    private static void putAmount(JSONObject deviceMap, String name, long down, long up) {
        try {
            deviceMap.put(name, down + "," + up);
        } catch (JSONException impossible) {
            // 키가 문자열이므로 발생하지 않는다.
        }
    }

    /** now 이전(또는 같은) 가장 최근 초기화 경계 시각. */
    static long mostRecentResetBoundary(long nowMs, int resetDay) {
        Calendar boundary = atResetDay(nowMs, resetDay);
        if (boundary.getTimeInMillis() > nowMs) {
            boundary.add(Calendar.MONTH, -1);
            boundary.set(Calendar.DAY_OF_MONTH, resetDay);
        }
        return boundary.getTimeInMillis();
    }

    /** periodStart 이후 처음 오는 초기화 경계 시각. */
    static long firstResetBoundaryAfter(long periodStartMs, int resetDay) {
        Calendar boundary = Calendar.getInstance();
        boundary.setTimeInMillis(mostRecentResetBoundary(periodStartMs, resetDay));
        boundary.add(Calendar.MONTH, 1);
        boundary.set(Calendar.DAY_OF_MONTH, resetDay);
        return boundary.getTimeInMillis();
    }

    private static Calendar atResetDay(long baseMs, int resetDay) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(baseMs);
        calendar.set(Calendar.DAY_OF_MONTH, resetDay);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar;
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
