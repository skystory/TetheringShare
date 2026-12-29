package com.skystory.tetheringshare.update;

/** 새 릴리스 정보. */
public final class UpdateInfo {

    public final int versionCode;
    public final String versionName;
    public final String apkDownloadUrl;

    public UpdateInfo(int versionCode, String versionName, String apkDownloadUrl) {
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.apkDownloadUrl = apkDownloadUrl;
    }
}
