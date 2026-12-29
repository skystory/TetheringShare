package com.skystory.tetheringshare.guide;

import com.skystory.tetheringshare.proxy.LocalResponse;
import com.skystory.tetheringshare.proxy.LocalSite;

import java.io.File;

/** 접속한 기기에 설정 방법을 알려주는 앱 내부 웹사이트. 인터넷 없이도 열린다. */
public final class SetupGuideSite implements LocalSite {

    public interface InternetState {
        boolean isAvailable();
    }

    private static final String HTML_TYPE = "text/html; charset=utf-8";
    private static final String JSON_TYPE = "application/json; charset=utf-8";
    private static final String PAC_TYPE = "application/x-ns-proxy-autoconfig";
    private static final String IOS_PROFILE_TYPE = "application/x-apple-aspen-config";

    private static final String APK_TYPE = "application/vnd.android.package-archive";
    private static final String APK_FILE_NAME = "TetheringShareVPN.apk";

    private final String setupGuidePage;
    private final String proxyAutoConfig;
    private final String iosProfile;
    private final String guideUrl;
    private final File appInstallFile;
    private final InternetState internetState;

    public SetupGuideSite(String pageTemplate, String networkName, String passphrase,
                          String proxyHost, int proxyPort,
                          File appInstallFile, InternetState internetState) {
        this.guideUrl = buildGuideUrl(proxyHost, proxyPort);
        this.setupGuidePage = pageTemplate
                .replace("{{NETWORK_NAME}}", XmlText.escape(networkName))
                .replace("{{PROXY_HOST}}", proxyHost)
                .replace("{{PROXY_PORT}}", String.valueOf(proxyPort));
        this.proxyAutoConfig = "function FindProxyForURL(url, host) { return \"PROXY "
                + proxyHost + ":" + proxyPort + "\"; }\n";
        this.iosProfile = IosProfile.build(networkName, passphrase, proxyHost, proxyPort);
        this.appInstallFile = appInstallFile;
        this.internetState = internetState;
    }

    public static String buildGuideUrl(String proxyHost, int proxyPort) {
        return "http://" + proxyHost + ":" + proxyPort;
    }

    @Override
    public LocalResponse respond(String requestPath, boolean requestedThroughProxy) {
        String pathWithoutQuery = requestPath.split("\\?", 2)[0];
        switch (pathWithoutQuery) {
            case "/":
                return LocalResponse.ok(HTML_TYPE, setupGuidePage);
            case "/status":
                return LocalResponse.ok(JSON_TYPE, "{\"proxyConfigured\":" + requestedThroughProxy
                        + ",\"internetAvailable\":" + internetState.isAvailable() + "}");
            case "/proxy.pac":
                return LocalResponse.ok(PAC_TYPE, proxyAutoConfig);
            case "/iphone.mobileconfig":
                return LocalResponse.ok(IOS_PROFILE_TYPE, iosProfile);
            case "/" + APK_FILE_NAME:
                return LocalResponse.download(APK_TYPE, APK_FILE_NAME, appInstallFile);
            case "/blocked":
                return LocalResponse.ok(HTML_TYPE,
                        "<!DOCTYPE html><html lang=\"ko\"><head><meta charset=\"utf-8\">"
                        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                        + "<title>승인 대기</title><style>body{font-family:system-ui,sans-serif;"
                        + "padding:40px 24px;text-align:center;color:#171b2e}h1{font-size:20px}</style></head>"
                        + "<body><h1>승인 대기 중</h1><p>이 기기는 아직 허용되지 않았습니다.<br>"
                        + "공유하는 휴대폰의 기기 목록에서 허용해 주세요.</p></body></html>");
            case "/favicon.ico":
                return LocalResponse.error("404 Not Found", "");
            default:
                return LocalResponse.redirect(guideUrl + "/");
        }
    }
}
