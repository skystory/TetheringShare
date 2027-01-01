package com.skystory.tetheringshare.tunnel;

import android.content.Context;
import android.text.format.Formatter;

/** 알림에 보여줄 속도와 사용량 문장. 예: ↓ 1.2 MB/s  ↑ 30 kB/s · 사용 350 MB */
public final class TransferText {

    private TransferText() {
    }

    public static String describe(Context context, TransferSpeed transferSpeed, long usedBytes) {
        return "↓ " + Formatter.formatShortFileSize(context, transferSpeed.getDownloadBytesPerSecond())
                + "/s  ↑ " + Formatter.formatShortFileSize(context, transferSpeed.getUploadBytesPerSecond())
                + "/s · 사용 " + Formatter.formatShortFileSize(context, usedBytes);
    }
}
