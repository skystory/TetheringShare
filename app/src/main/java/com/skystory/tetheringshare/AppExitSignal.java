package com.skystory.tetheringshare;

import android.os.Handler;
import android.os.Looper;

/**
 * 서비스에서 앱(액티비티) 완전 종료를 요청하기 위한 같은 프로세스용 신호.
 * BroadcastReceiver 대신 사용해 SDK별 등록 플래그 문제를 피한다.
 */
final class AppExitSignal {

    interface Listener {
        void onExitRequested();
    }

    private static volatile Listener listener;

    private AppExitSignal() {
    }

    static void setListener(Listener newListener) {
        listener = newListener;
    }

    static void clearListener(Listener oldListener) {
        if (listener == oldListener) {
            listener = null;
        }
    }

    /** 떠 있는 화면이 있으면 그 화면이 스스로 종료하도록 알린다(메인 스레드에서 실행). */
    static void requestExit() {
        Listener current = listener;
        if (current != null) {
            new Handler(Looper.getMainLooper()).post(current::onExitRequested);
        }
    }
}
