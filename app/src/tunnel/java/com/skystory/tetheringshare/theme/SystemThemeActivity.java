package com.skystory.tetheringshare.theme;

import android.app.Activity;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;

/**
 * 시스템의 밝게/어둡게를 따라가는 화면. 본 앱과 테더링쉐어VPN이 함께 쓴다.
 *
 * <p>예약 시간에 화면이 꺼진 채로 모드가 바뀌면, 일부 기기(주로 삼성)는 백그라운드에 있던 앱에
 * 이전 모드를 그대로 남겨 둔다. 그래서 앱에 전달된 값을 믿지 않고 시스템의 실제 값과 비교해 직접 맞춘다.
 */
public abstract class SystemThemeActivity extends Activity {

    private boolean isNightThemeApplied;
    private boolean isRecreating;

    /** 화면보다 앱 전체에 늦게 전달되는 변경까지 놓치지 않는다. */
    private final ComponentCallbacks systemThemeWatcher = new ComponentCallbacks() {
        @Override
        public void onConfigurationChanged(Configuration changedConfiguration) {
            recreateIfThemeChanged();
        }

        @Override
        public void onLowMemory() {
            // 비울 것이 없다.
        }
    };

    /** 지금 어두운 화면을 써야 하는지. 앱 안에 테마 설정이 있으면 재정의한다. */
    protected boolean shouldUseNightTheme(Context context) {
        return isSystemInNightMode();
    }

    protected static boolean isSystemInNightMode() {
        return isNight(Resources.getSystem().getConfiguration());
    }

    @Override
    protected void attachBaseContext(Context baseContext) {
        isNightThemeApplied = shouldUseNightTheme(baseContext);
        super.attachBaseContext(withNightTheme(baseContext, isNightThemeApplied));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getApplicationContext().registerComponentCallbacks(systemThemeWatcher);
    }

    @Override
    protected void onResume() {
        super.onResume();
        recreateIfThemeChanged();
    }

    @Override
    public void onConfigurationChanged(Configuration changedConfiguration) {
        super.onConfigurationChanged(changedConfiguration);
        recreateIfThemeChanged();
    }

    @Override
    protected void onDestroy() {
        getApplicationContext().unregisterComponentCallbacks(systemThemeWatcher);
        super.onDestroy();
    }

    private void recreateIfThemeChanged() {
        boolean isClosing = isRecreating || isFinishing() || isDestroyed();
        if (!isClosing && shouldUseNightTheme(this) != isNightThemeApplied) {
            isRecreating = true;
            recreate();
        }
    }

    private static Context withNightTheme(Context baseContext, boolean isNightTheme) {
        Configuration baseConfiguration = baseContext.getResources().getConfiguration();
        if (isNight(baseConfiguration) == isNightTheme) {
            return baseContext;
        }
        Configuration themedConfiguration = new Configuration(baseConfiguration);
        int nightFlag = isNightTheme ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        themedConfiguration.uiMode = themedConfiguration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK | nightFlag;
        return baseContext.createConfigurationContext(themedConfiguration);
    }

    private static boolean isNight(Configuration configuration) {
        return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
}
