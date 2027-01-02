package com.skystory.tetheringshare;

import android.content.Context;

import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.theme.SystemThemeActivity;

/** 설정의 테마(시스템 기본·밝게·어둡게)를 따르는 화면. 본 앱의 모든 화면이 물려받는다. */
abstract class ThemedActivity extends SystemThemeActivity {

    @Override
    protected boolean shouldUseNightTheme(Context context) {
        switch (new ShareSettings(context).getThemeMode()) {
            case ShareSettings.THEME_MODE_LIGHT:
                return false;
            case ShareSettings.THEME_MODE_DARK:
                return true;
            default:
                return isSystemInNightMode();
        }
    }
}
