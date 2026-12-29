package com.skystory.tetheringshare.settings;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 허용 기기 목록. 켜 두면 승인한 기기만 인터넷을 쓸 수 있다. */
public class DeviceAccessStore {

    private static final String PREFERENCES_NAME = "device_access";
    private static final String KEY_ENABLED = "whitelist_enabled";
    private static final String KEY_APPROVED = "approved_names";

    private final SharedPreferences preferences;

    public DeviceAccessStore(Context context) {
        preferences = context == null ? null
                : context.getApplicationContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    public boolean isWhitelistEnabled() {
        return preferences.getBoolean(KEY_ENABLED, false);
    }

    public void setWhitelistEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    /** 화이트리스트가 꺼져 있으면 모든 기기가 허용된다. */
    public boolean isAllowed(String deviceName) {
        return !isWhitelistEnabled() || readApprovedNames().contains(deviceName);
    }

    public boolean isApproved(String deviceName) {
        return readApprovedNames().contains(deviceName);
    }

    public void setApproved(String deviceName, boolean approved) {
        Set<String> approvedNames = new HashSet<>(readApprovedNames());
        if (approved) {
            approvedNames.add(deviceName);
        } else {
            approvedNames.remove(deviceName);
        }
        preferences.edit().putStringSet(KEY_APPROVED, approvedNames).apply();
    }

    private Set<String> readApprovedNames() {
        return preferences.getStringSet(KEY_APPROVED, Collections.emptySet());
    }
}
