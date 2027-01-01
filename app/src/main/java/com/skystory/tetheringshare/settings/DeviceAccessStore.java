package com.skystory.tetheringshare.settings;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 허용 기기 목록. 켜 두면 승인한 기기만 인터넷을 쓸 수 있다.
 * 받는 앱의 고유 번호로 승인한 기기는 계속 기억하고, IP 주소로 승인한 기기는 이번 공유가 끝나면 잊는다.
 */
public class DeviceAccessStore {

    public static final String DEVICE_ID_PREFIX = "id:";
    public static final String IP_ADDRESS_PREFIX = "ip:";

    private static final String PREFERENCES_NAME = "device_access";
    private static final String KEY_ENABLED = "whitelist_enabled";
    private static final String KEY_APPROVED_IDS = "approved_device_ids";
    /** 1.12까지 이름으로 저장하던 목록. 다른 기기까지 허용될 수 있어 더는 쓰지 않는다. */
    private static final String KEY_OLD_APPROVED_NAMES = "approved_names";

    /** 공유 서비스와 화면이 함께 본다. */
    private static final Set<String> APPROVED_IP_KEYS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private final SharedPreferences preferences;

    public DeviceAccessStore(Context context) {
        preferences = context == null ? null
                : context.getApplicationContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        if (preferences != null && preferences.contains(KEY_OLD_APPROVED_NAMES)) {
            preferences.edit().remove(KEY_OLD_APPROVED_NAMES).apply();
        }
    }

    /** 공유를 새로 시작하면 같은 IP를 다른 기기가 받을 수 있으므로 IP 승인은 지운다. */
    public static void forgetIpApprovals() {
        APPROVED_IP_KEYS.clear();
    }

    public boolean isWhitelistEnabled() {
        return preferences.getBoolean(KEY_ENABLED, false);
    }

    public void setWhitelistEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    /** 화이트리스트가 꺼져 있으면 모든 기기가 허용된다. */
    public boolean isAllowed(String accessKey) {
        return !isWhitelistEnabled() || isApproved(accessKey);
    }

    public boolean isApproved(String accessKey) {
        return accessKey.startsWith(DEVICE_ID_PREFIX)
                ? readApprovedIds().contains(accessKey)
                : APPROVED_IP_KEYS.contains(accessKey);
    }

    public void setApproved(String accessKey, boolean approved) {
        Set<String> changedKeys = accessKey.startsWith(DEVICE_ID_PREFIX)
                ? new HashSet<>(readApprovedIds())
                : APPROVED_IP_KEYS;
        if (approved) {
            changedKeys.add(accessKey);
        } else {
            changedKeys.remove(accessKey);
        }
        if (changedKeys != APPROVED_IP_KEYS) {
            preferences.edit().putStringSet(KEY_APPROVED_IDS, changedKeys).apply();
        }
    }

    private Set<String> readApprovedIds() {
        return preferences.getStringSet(KEY_APPROVED_IDS, Collections.<String>emptySet());
    }
}
