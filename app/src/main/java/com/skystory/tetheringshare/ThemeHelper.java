package com.skystory.tetheringshare;

import android.content.Context;
import android.content.res.Configuration;

import com.skystory.tetheringshare.settings.ShareSettings;

/**
 * 시스템 다크모드와 무관하게 앱 테마를 강제로 선택하기 위한 헬퍼.
 * 모드: 0 = 시스템 기본, 1 = 밝게(라이트), 2 = 어둡게(다크).
 */
final class ThemeHelper {

    static final int THEME_MODE_SYSTEM = 0;
    static final int THEME_MODE_LIGHT = 1;
    static final int THEME_MODE_DARK = 2;

    private ThemeHelper() {
    }

    /** 액티비티의 attachBaseContext 에서 호출해 테마가 반영된 컨텍스트를 돌려준다. */
    static Context applyTheme(Context baseContext) {
        int themeMode = new ShareSettings(baseContext).getThemeMode();
        if (themeMode == THEME_MODE_SYSTEM) {
            return baseContext;
        }

        Configuration themedConfiguration =
                new Configuration(baseContext.getResources().getConfiguration());
        int nightFlag = (themeMode == THEME_MODE_DARK)
                ? Configuration.UI_MODE_NIGHT_YES
                : Configuration.UI_MODE_NIGHT_NO;
        themedConfiguration.uiMode =
                (themedConfiguration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightFlag;

        return baseContext.createConfigurationContext(themedConfiguration);
    }
}
