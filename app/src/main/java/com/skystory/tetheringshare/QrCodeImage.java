package com.skystory.tetheringshare;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.Map;

/** 글자를 QR 코드 이미지로 만든다. */
final class QrCodeImage {

    private static final int QUIET_ZONE_MODULES = 2;

    private QrCodeImage() {
    }

    static Bitmap create(String qrContent, int imageSizePx) {
        Map<EncodeHintType, Object> encodeHints = new EnumMap<>(EncodeHintType.class);
        encodeHints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        encodeHints.put(EncodeHintType.MARGIN, QUIET_ZONE_MODULES);

        BitMatrix qrMatrix;
        try {
            qrMatrix = new QRCodeWriter().encode(qrContent, BarcodeFormat.QR_CODE, imageSizePx, imageSizePx, encodeHints);
        } catch (WriterException encodeFailure) {
            throw new IllegalArgumentException("QR 코드를 만들 수 없음", encodeFailure);
        }

        int[] pixelColors = new int[imageSizePx * imageSizePx];
        for (int rowIndex = 0; rowIndex < imageSizePx; rowIndex++) {
            for (int columnIndex = 0; columnIndex < imageSizePx; columnIndex++) {
                pixelColors[rowIndex * imageSizePx + columnIndex] =
                        qrMatrix.get(columnIndex, rowIndex) ? Color.BLACK : Color.WHITE;
            }
        }
        return Bitmap.createBitmap(pixelColors, imageSizePx, imageSizePx, Bitmap.Config.ARGB_8888);
    }

    /** 카메라로 찍으면 바로 Wi-Fi에 연결되는 QR 내용을 만든다. */
    static String buildWifiContent(String networkName, String passphrase) {
        return "WIFI:T:WPA;S:" + escapeWifiField(networkName) + ";P:" + escapeWifiField(passphrase) + ";;";
    }

    private static String escapeWifiField(String fieldValue) {
        return fieldValue.replaceAll("([\\\\;,:\"])", "\\\\$1");
    }
}
