package com.skystory.tetheringshare;

import android.content.Context;

import com.skystory.tetheringshare.status.ShareStatus;

/** 공유 상태를 화면, 알림, 위젯에 보여줄 문장으로 바꾼다. */
public final class StatusText {

    private StatusText() {
    }

    public static String describe(Context context, ShareStatus shareStatus) {
        switch (shareStatus.phase) {
            case RUNNING:
                return shareStatus.isInternetAvailable
                        ? context.getString(R.string.status_running, shareStatus.connectedDeviceCount)
                        : context.getString(R.string.status_no_internet);
            case STARTING:
            case FAILED:
                return shareStatus.message;
            default:
                return context.getString(R.string.status_stopped);
        }
    }
}
