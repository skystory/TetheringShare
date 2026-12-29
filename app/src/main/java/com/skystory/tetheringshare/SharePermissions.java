package com.skystory.tetheringshare;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** 핫스팟을 만드는 데 필요한 권한. 안드로이드 버전에 따라 이름이 다르다. */
public final class SharePermissions {

    private SharePermissions() {
    }

    static String[] listToRequest() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return new String[]{Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    public static boolean canCreateHotspot(Context context) {
        String requiredPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.NEARBY_WIFI_DEVICES
                : Manifest.permission.ACCESS_FINE_LOCATION;
        return context.checkSelfPermission(requiredPermission) == PackageManager.PERMISSION_GRANTED;
    }
}
