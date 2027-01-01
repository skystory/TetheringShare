package com.skystory.tetheringshare.tunnel;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import java.util.UUID;

/** 공유하는 휴대폰에 알려줄 이 기기의 이름과 고유 번호. */
final class OwnDevice {

    private static final String PREFERENCES_NAME = "receive_device";
    private static final String KEY_DEVICE_ID = "device_id";

    private OwnDevice() {
    }

    static String readName(Context context) {
        String deviceName = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        return deviceName == null || deviceName.isEmpty() ? Build.MODEL : deviceName;
    }

    /** 앱을 처음 쓸 때 만든 임의의 번호. 기기 자체의 정보는 담지 않는다. */
    static String readId(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        String savedId = preferences.getString(KEY_DEVICE_ID, null);
        if (savedId == null) {
            savedId = UUID.randomUUID().toString();
            preferences.edit().putString(KEY_DEVICE_ID, savedId).apply();
        }
        return savedId;
    }
}
