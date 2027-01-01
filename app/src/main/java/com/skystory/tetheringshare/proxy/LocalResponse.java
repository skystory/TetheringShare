package com.skystory.tetheringshare.proxy;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 앱 내부 웹서버가 돌려주는 HTTP 응답. */
public final class LocalResponse {

    private interface BodySource {
        InputStream open() throws IOException;
    }

    private static final String TEXT_TYPE = "text/plain; charset=utf-8";

    private final String statusLine;
    private final String contentType;
    private final String extraHeaders;
    private final long bodyLength;
    private final BodySource bodySource;

    private LocalResponse(String statusLine, String contentType, String extraHeaders,
                          long bodyLength, BodySource bodySource) {
        this.statusLine = statusLine;
        this.contentType = contentType;
        this.extraHeaders = extraHeaders;
        this.bodyLength = bodyLength;
        this.bodySource = bodySource;
    }

    public static LocalResponse ok(String contentType, String bodyText) {
        return text("200 OK", contentType, "", bodyText);
    }

    public static LocalResponse redirect(String location) {
        return text("302 Found", TEXT_TYPE, "Location: " + location + "\r\n", "");
    }

    public static LocalResponse error(String statusLine, String message) {
        return text(statusLine, TEXT_TYPE, "", message);
    }

    public static LocalResponse download(String contentType, String downloadFileName, File sourceFile) {
        return new LocalResponse("200 OK", contentType, buildDownloadHeader(downloadFileName),
                sourceFile.length(), () -> new FileInputStream(sourceFile));
    }

    public static LocalResponse downloadText(String contentType, String downloadFileName, String fileText) {
        return text("200 OK", contentType, buildDownloadHeader(downloadFileName), fileText);
    }

    private static String buildDownloadHeader(String downloadFileName) {
        return "Content-Disposition: attachment; filename=\"" + downloadFileName + "\"\r\n";
    }

    private static LocalResponse text(String statusLine, String contentType, String extraHeaders, String bodyText) {
        byte[] bodyBytes = toBytes(bodyText);
        return new LocalResponse(statusLine, contentType, extraHeaders,
                bodyBytes.length, () -> new ByteArrayInputStream(bodyBytes));
    }

    void writeTo(OutputStream clientOutput, boolean includeBody) throws IOException {
        String responseHead = "HTTP/1.1 " + statusLine + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bodyLength + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + extraHeaders
                + "Connection: close\r\n\r\n";
        clientOutput.write(toBytes(responseHead));
        if (includeBody) {
            copyBody(clientOutput);
        }
        clientOutput.flush();
    }

    private void copyBody(OutputStream clientOutput) throws IOException {
        try (InputStream bodyInput = bodySource.open()) {
            byte[] copyBuffer = new byte[16 * 1024];
            int readBytes;
            while ((readBytes = bodyInput.read(copyBuffer)) != -1) {
                clientOutput.write(copyBuffer, 0, readBytes);
            }
        }
    }

    private static byte[] toBytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
