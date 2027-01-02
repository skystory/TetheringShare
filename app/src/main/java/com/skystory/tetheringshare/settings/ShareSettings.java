package com.skystory.tetheringshare.settings;

import android.content.Context;
import android.content.SharedPreferences;

import com.skystory.tetheringshare.tunnel.SharingProtocol;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/** Wi-Fi 이름과 비밀번호 등 사용자가 정한 공유 설정. 값을 고정해야 기기마다 한 번만 설정하면 된다. */
public final class ShareSettings {

    public static final int PROXY_PORT = SharingProtocol.HTTP_PROXY_PORT;
    public static final int SOCKS_PORT = SharingProtocol.SOCKS_PROXY_PORT;

    /** 안드로이드가 Wi-Fi Direct 이름에 강제하는 앞부분이라 바꿀 수 없다. */
    public static final String NETWORK_NAME_PREFIX = "DIRECT-";

    /** "DIRECT-" 바로 뒤 두 글자는 영문이나 숫자여야 하고, 그다음은 자유롭게 정할 수 있다. */
    private static final String NETWORK_LABEL_PATTERN = "[A-Za-z0-9]{2}.*";
    /** 아직 두 글자를 다 입력하지 않은 상태까지 허용한다. */
    private static final String TYPING_LABEL_PATTERN = "[A-Za-z0-9]{0,2}|" + NETWORK_LABEL_PATTERN;

    public enum LabelProblem { NONE, BAD_START, TOO_LONG }

    private static final int MAX_NETWORK_NAME_BYTES = 32;
    private static final int MIN_PASSPHRASE_LENGTH = 8;
    private static final int MAX_PASSPHRASE_LENGTH = 63;
    private static final int GENERATED_PASSPHRASE_LENGTH = 10;
    private static final String READABLE_CHARACTERS = "abcdefghjkmnpqrstuvwxyz23456789";

    private static final String PREFERENCES_NAME = "share_settings";
    private static final String KEY_NETWORK_LABEL = "network_label";
    private static final String KEY_PASSPHRASE = "passphrase";
    private static final String KEY_FREQUENCY_BAND = "frequency_band";
    private static final String KEY_CELLULAR_ONLY = "cellular_only";
    private static final String KEY_AUTO_START = "auto_start";
    private static final String KEY_IDLE_STOP_MINUTES = "idle_stop_minutes";
    private static final String KEY_SPEED_LIMIT_KBPS = "speed_limit_kbps";
    /** 테마 값은 설정 화면의 목록 순서와 같다. 0은 시스템 기본이다. */
    public static final int THEME_MODE_LIGHT = 1;
    public static final int THEME_MODE_DARK = 2;

    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_BATTERY_ASKED = "battery_asked";
    private static final String KEY_IDLE_EXIT_MINUTES = "idle_exit_minutes";
    private static final String DEFAULT_NETWORK_LABEL = "TetheringShare";

    private final SharedPreferences preferences;

    public ShareSettings(Context context) {
        preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        if (!preferences.contains(KEY_PASSPHRASE)) {
            preferences.edit().putString(KEY_PASSPHRASE, generatePassphrase()).apply();
        }
    }

    public String getNetworkLabel() {
        String savedNetworkLabel = preferences.getString(KEY_NETWORK_LABEL, DEFAULT_NETWORK_LABEL);
        return isValidNetworkLabel(savedNetworkLabel) ? savedNetworkLabel : DEFAULT_NETWORK_LABEL;
    }

    public String getNetworkName() {
        return NETWORK_NAME_PREFIX + getNetworkLabel();
    }

    public String getPassphrase() {
        return preferences.getString(KEY_PASSPHRASE, "");
    }

    /** @return WifiP2pConfig.GROUP_OWNER_BAND_* 값 */
    public int getFrequencyBand() {
        return preferences.getInt(KEY_FREQUENCY_BAND, 0);
    }

    public boolean isCellularOnly() {
        return preferences.getBoolean(KEY_CELLULAR_ONLY, true);
    }

    /** 앱을 열면 자동으로 공유를 시작할지 여부. */
    public boolean isAutoStartEnabled() {
        return preferences.getBoolean(KEY_AUTO_START, false);
    }

    /** 연결된 기기가 없을 때 자동으로 공유를 멈추기까지의 분. 0이면 끄지 않음. */
    public int getIdleStopMinutes() {
        return preferences.getInt(KEY_IDLE_STOP_MINUTES, 0);
    }

    /** 기기 한 대당 최대 속도(KB/s). 0이면 제한 없음. */
    public int getIdleExitMinutes() {
        return preferences.getInt(KEY_IDLE_EXIT_MINUTES, 0);
    }

    public int getSpeedLimitKbps() {
        return preferences.getInt(KEY_SPEED_LIMIT_KBPS, 0);
    }

    public int getThemeMode() {
        return preferences.getInt(KEY_THEME_MODE, 0);
    }

    public boolean wasBatteryExemptionAsked() {
        return preferences.getBoolean(KEY_BATTERY_ASKED, false);
    }

    public void markBatteryExemptionAsked() {
        preferences.edit().putBoolean(KEY_BATTERY_ASKED, true).apply();
    }

    public void saveThemeMode(int themeMode) {
        preferences.edit().putInt(KEY_THEME_MODE, themeMode).apply();
    }

    public void save(String networkLabel, String passphrase, int frequencyBand,
                     boolean cellularOnly, boolean autoStart, int idleStopMinutes,
                     int idleExitMinutes, int speedLimitKbps) {
        preferences.edit()
                .putString(KEY_NETWORK_LABEL, networkLabel)
                .putString(KEY_PASSPHRASE, passphrase)
                .putInt(KEY_FREQUENCY_BAND, frequencyBand)
                .putBoolean(KEY_CELLULAR_ONLY, cellularOnly)
                .putBoolean(KEY_AUTO_START, autoStart)
                .putInt(KEY_IDLE_STOP_MINUTES, idleStopMinutes)
                .putInt(KEY_IDLE_EXIT_MINUTES, idleExitMinutes)
                .putInt(KEY_SPEED_LIMIT_KBPS, speedLimitKbps)
                .apply();
    }

    /** 저장해도 되는 완성된 이름인지 확인한다. */
    public static boolean isValidNetworkLabel(String networkLabel) {
        return networkLabel.matches(NETWORK_LABEL_PATTERN)
                && findProblemWhileTyping(networkLabel) == LabelProblem.NONE;
    }

    /** 입력 중인 이름에 허용되지 않는 글자가 있는지 확인한다. */
    public static LabelProblem findProblemWhileTyping(String typedLabel) {
        if (!typedLabel.matches(TYPING_LABEL_PATTERN)) {
            return LabelProblem.BAD_START;
        }
        int networkNameBytes = (NETWORK_NAME_PREFIX + typedLabel).getBytes(StandardCharsets.UTF_8).length;
        return networkNameBytes > MAX_NETWORK_NAME_BYTES ? LabelProblem.TOO_LONG : LabelProblem.NONE;
    }

    public static boolean isValidPassphrase(String passphrase) {
        boolean isLengthValid = passphrase.length() >= MIN_PASSPHRASE_LENGTH
                && passphrase.length() <= MAX_PASSPHRASE_LENGTH;
        return isLengthValid && passphrase.matches("[\\x21-\\x7e]+");
    }

    private static String generatePassphrase() {
        SecureRandom secureRandom = new SecureRandom();
        StringBuilder passphrase = new StringBuilder();
        for (int charIndex = 0; charIndex < GENERATED_PASSPHRASE_LENGTH; charIndex++) {
            passphrase.append(READABLE_CHARACTERS.charAt(secureRandom.nextInt(READABLE_CHARACTERS.length())));
        }
        return passphrase.toString();
    }
}
