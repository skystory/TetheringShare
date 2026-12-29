package com.skystory.tetheringshare;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** assets 폴더의 텍스트 파일을 읽는다. */
final class AssetTextReader {

    private AssetTextReader() {
    }

    static String read(Context context, String assetFileName) throws IOException {
        try (InputStream assetInput = context.getAssets().open(assetFileName)) {
            ByteArrayOutputStream assetContent = new ByteArrayOutputStream();
            byte[] readBuffer = new byte[8 * 1024];
            int readBytes;
            while ((readBytes = assetInput.read(readBuffer)) != -1) {
                assetContent.write(readBuffer, 0, readBytes);
            }
            return assetContent.toString("UTF-8");
        }
    }
}
