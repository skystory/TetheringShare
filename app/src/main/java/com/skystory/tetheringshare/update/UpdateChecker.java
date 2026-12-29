package com.skystory.tetheringshare.update;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** GitHub 릴리스에서 최신 버전을 확인한다. */
public final class UpdateChecker {

    public interface Listener {
        /** 업데이트가 있으면 정보를, 없거나 실패하면 null을 돌려준다. */
        void onUpdateChecked(UpdateInfo availableUpdate);
    }

    private static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/skystory/TetheringShare/releases/latest";
    private static final String APK_ASSET_NAME = "TetheringShare.apk";
    private static final Pattern VERSION_NUMBER = Pattern.compile("(\\d+)");
    private static final int TIMEOUT_MS = 10_000;

    private final Context context;

    public UpdateChecker(Context context) {
        this.context = context.getApplicationContext();
    }

    public void checkInBackground(Listener listener) {
        Handler mainHandler = new Handler(Looper.getMainLooper());
        Executors.newSingleThreadExecutor().execute(() -> {
            UpdateInfo update = findUpdate();
            mainHandler.post(() -> listener.onUpdateChecked(update));
        });
    }

    private UpdateInfo findUpdate() {
        try {
            JSONObject release = new JSONObject(fetch(LATEST_RELEASE_URL));
            int latestVersionCode = parseVersionCode(release.getString("tag_name"));
            if (latestVersionCode <= getCurrentVersionCode()) {
                return null;
            }
            String apkUrl = findApkUrl(release.getJSONArray("assets"));
            if (apkUrl == null) {
                return null;
            }
            String versionName = release.optString("name", release.getString("tag_name"));
            return new UpdateInfo(latestVersionCode, versionName, apkUrl);
        } catch (Exception checkFailed) {
            // 네트워크 문제나 릴리스 없음 — 조용히 넘어간다.
            return null;
        }
    }

    private static String findApkUrl(JSONArray assets) {
        for (int index = 0; index < assets.length(); index++) {
            JSONObject asset = assets.optJSONObject(index);
            if (asset != null && APK_ASSET_NAME.equals(asset.optString("name"))) {
                return asset.optString("browser_download_url", null);
            }
        }
        return null;
    }

    private int getCurrentVersionCode() {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException impossible) {
            return Integer.MAX_VALUE;
        }
    }

    /** "v6", "1.6(6)" 등에서 첫 숫자를 버전 코드로 본다. */
    private static int parseVersionCode(String tagName) {
        Matcher matcher = VERSION_NUMBER.matcher(tagName);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private static String fetch(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    body.write(buffer, 0, read);
                }
                return body.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }
}
