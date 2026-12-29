package com.skystory.tetheringshare.update;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.skystory.tetheringshare.R;
import com.skystory.tetheringshare.UpdateFileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;

/** 새 APK를 내려받아 설치하고, 설치 파일을 정리한다. */
public final class UpdateInstaller {

    public static final String UPDATE_FILE_NAME = "update.apk";
    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    private static final int TIMEOUT_MS = 20_000;

    private final Context context;

    public UpdateInstaller(Context context) {
        this.context = context.getApplicationContext();
    }

    /** 이전에 받아 둔 설치 파일을 지운다. 설치가 끝난 뒤 다음 실행에서 호출해 자동 삭제한다. */
    public static void deleteLeftoverApk(Context context) {
        File apkFile = new File(context.getCacheDir(), UPDATE_FILE_NAME);
        if (apkFile.exists()) {
            apkFile.delete();
        }
    }

    public void downloadAndInstall(String apkDownloadUrl) {
        Handler mainHandler = new Handler(Looper.getMainLooper());
        Toast.makeText(context, R.string.update_downloading, Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            File apkFile = download(apkDownloadUrl);
            mainHandler.post(() -> {
                if (apkFile != null) {
                    startInstall(apkFile);
                } else {
                    Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private File download(String apkDownloadUrl) {
        File apkFile = new File(context.getCacheDir(), UPDATE_FILE_NAME);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(apkDownloadUrl).openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(apkFile)) {
                byte[] buffer = new byte[16384];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
            }
            return apkFile;
        } catch (Exception downloadFailed) {
            apkFile.delete();
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void startInstall(File apkFile) {
        if (!context.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(context, R.string.update_need_permission, Toast.LENGTH_LONG).show();
            context.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Uri apkUri = UpdateFileProvider.uriFor(context, apkFile);
        Intent installIntent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(apkUri, APK_MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(installIntent);
    }
}
