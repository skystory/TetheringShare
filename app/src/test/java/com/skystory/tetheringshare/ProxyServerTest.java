package com.skystory.tetheringshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.skystory.tetheringshare.guide.SetupGuideSite;
import com.skystory.tetheringshare.proxy.ProxyServer;
import com.skystory.tetheringshare.settings.DeviceAccessStore;
import com.skystory.tetheringshare.proxy.ConnectedDevice;
import com.skystory.tetheringshare.proxy.ConnectedDevices;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/** 실제 소켓으로 프록시 전달과 안내 페이지 응답을 확인한다. */
public class ProxyServerTest {

    private static final int TIMEOUT_MS = 5_000;

    private final ConnectedDevices connectedDevices = new ConnectedDevices(0);
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private ServerSocket originServer;
    private ProxyServer proxyServer;

    @Before
    public void startServers() throws Exception {
        InetAddress loopbackAddress = InetAddress.getByName("127.0.0.1");
        originServer = new ServerSocket(0, 10, loopbackAddress);
        File installFile = temporaryFolder.newFile("app.apk");
        Files.write(installFile.toPath(), "apk-content".getBytes(StandardCharsets.UTF_8));
        SetupGuideSite setupGuideSite = new SetupGuideSite(
                "<b>{{NETWORK_NAME}}</b> {{PROXY_HOST}}:{{PROXY_PORT}}",
                "@echo off\nset GUIDE={{GUIDE_URL}}\r\n",
                "DIRECT-TS-<집>", "pass&word1", "127.0.0.1", 8282,
                installFile, () -> true);
        proxyServer = new ProxyServer(loopbackAddress, 0, (targetHost, targetPort) -> {
            if (!targetHost.equals("origin.test")) {
                throw new IOException("알 수 없는 서버");
            }
            return new Socket(loopbackAddress, originServer.getLocalPort());
        }, setupGuideSite, connectedDevices, allowAllDevices());
        proxyServer.start();
    }

    @After
    public void stopServers() throws Exception {
        proxyServer.stop();
        originServer.close();
    }

    @Test(timeout = TIMEOUT_MS)
    public void directVisitShowsGuidePage() throws Exception {
        String response = sendRequest("GET / HTTP/1.1\r\nHost: 127.0.0.1:8282\r\n\r\n");
        assertTrue(response.startsWith("HTTP/1.1 200 OK"));
        assertTrue(response.contains("<b>DIRECT-TS-&lt;집&gt;</b> 127.0.0.1:8282"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void statusTellsWhetherProxyIsConfigured() throws Exception {
        String directResponse = sendRequest("GET /status HTTP/1.1\r\n\r\n");
        assertTrue(directResponse.contains("\"proxyConfigured\":false"));

        String proxiedResponse = sendRequest("GET http://proxy-check.invalid/status HTTP/1.1\r\n\r\n");
        assertTrue(proxiedResponse.contains("\"proxyConfigured\":true"));
        assertTrue(proxiedResponse.contains("Access-Control-Allow-Origin: *"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void proxyScriptFallsBackToDirectConnection() throws Exception {
        String response = sendRequest("GET /proxy.pac HTTP/1.1\r\n\r\n");
        assertTrue(response.contains("\"PROXY 127.0.0.1:8282; DIRECT\""));
    }

    @Test(timeout = TIMEOUT_MS)
    public void windowsScriptIsDownloadedWithWindowsLineEndings() throws Exception {
        String response = sendRequest("GET /TetheringShare-PC.bat HTTP/1.1\r\n\r\n");
        assertTrue(response.contains("filename=\"TetheringShare-PC.bat\""));
        assertTrue(response.endsWith("@echo off\r\nset GUIDE=http://127.0.0.1:8282\r\n"));
    }

    /** 이름이 같은 다른 기기까지 허용되지 않도록 고유 번호나 IP로 구분한다. */
    @Test(timeout = TIMEOUT_MS)
    public void devicesAreApprovedByIdInsteadOfName() throws Exception {
        sendRequest("GET /status HTTP/1.1\r\nX-Tethering-Device: phone\r\n\r\n");
        assertEquals("ip:127.0.0.1", findOnlyDevice().getAccessKey());
        sendRequest("GET /status HTTP/1.1\r\nX-Tethering-Device-Id: wrong-id\r\n\r\n");
        assertEquals("ip:127.0.0.1", findOnlyDevice().getAccessKey());
        sendRequest("GET /status HTTP/1.1\r\n"
                + "X-Tethering-Device-Id: 123e4567-e89b-12d3-a456-426614174000\r\n\r\n");
        assertEquals("id:123e4567-e89b-12d3-a456-426614174000", findOnlyDevice().getAccessKey());
        assertTrue("받는 앱을 쓰는 기기는 설정을 마친 것으로 보여야 한다",
                sendRequest("GET /status HTTP/1.1\r\n\r\n").contains("\"proxyConfigured\":true"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void iosProfileContainsEscapedWifiAndProxy() throws Exception {
        String response = sendRequest("GET /iphone.mobileconfig HTTP/1.1\r\n\r\n");
        assertTrue(response.contains("<string>pass&amp;word1</string>"));
        assertTrue(response.contains("<key>ProxyServerPort</key><integer>8282</integer>"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void httpRequestIsForwardedWithoutProxyHeaders() throws Exception {
        AtomicReference<String> receivedHead = new AtomicReference<>();
        startOrigin(originSocket -> {
            receivedHead.set(readUntil(originSocket.getInputStream(), "\r\n\r\nhello"));
            originSocket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\norigin-body".getBytes());
        });

        String response = sendRequest("POST http://origin.test/path?q=1 HTTP/1.1\r\nHost: origin.test\r\n"
                + "Proxy-Connection: keep-alive\r\nContent-Length: 5\r\n\r\nhello");

        assertTrue(response.endsWith("origin-body"));
        assertTrue(receivedHead.get().startsWith("POST /path?q=1 HTTP/1.1\r\n"));
        assertTrue(receivedHead.get().contains("Connection: close\r\n"));
        assertFalse(receivedHead.get().contains("Proxy-Connection"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void connectTunnelRelaysLargeDataBothWays() throws Exception {
        byte[] sentData = new byte[3 * 1024 * 1024];
        Arrays.fill(sentData, (byte) 7);
        startOrigin(originSocket -> {
            byte[] receivedData = readAll(originSocket.getInputStream());
            originSocket.getOutputStream().write(receivedData);
        });

        try (Socket clientSocket = connectToProxy()) {
            clientSocket.getOutputStream().write("CONNECT origin.test:443 HTTP/1.1\r\n\r\n".getBytes());
            String tunnelReply = readUntil(clientSocket.getInputStream(), "\r\n\r\n");
            assertTrue(tunnelReply.startsWith("HTTP/1.1 200"));

            clientSocket.getOutputStream().write(sentData);
            clientSocket.shutdownOutput();
            assertTrue(Arrays.equals(sentData, readAll(clientSocket.getInputStream())));
        }
        assertEquals(sentData.length, connectedDevices.getTotalTraffic().getUploadedBytes());
        assertEquals(sentData.length, connectedDevices.getTotalTraffic().getDownloadedBytes());
    }

    @Test(timeout = TIMEOUT_MS)
    public void invalidRequestsAreRejected() throws Exception {
        assertTrue(sendRequest("CONNECT unknown.test:443 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 502"));
        assertTrue(sendRequest("CONNECT 127.0.0.1:8282 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 403"));
        assertTrue(sendRequest("NOT-HTTP\r\n\r\n").startsWith("HTTP/1.1 400"));
        assertTrue(sendRequest("CONNECT origin.test:99999 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 400"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void appInstallFileIsDownloadable() throws Exception {
        String response = sendRequest("GET /TetheringShareVPN.apk HTTP/1.1\r\n\r\n");
        assertTrue(response.contains("Content-Type: application/vnd.android.package-archive"));
        assertTrue(response.contains("Content-Length: 11\r\n"));
        assertTrue(response.endsWith("apk-content"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void connectedDeviceNameBecomesMoreAccurate() throws Exception {
        sendRequest("GET / HTTP/1.1\r\nUser-Agent: Mozilla/5.0 (Linux; Android 10; K) Chrome/140 Mobile\r\n\r\n");
        assertEquals("안드로이드 기기", findOnlyDevice().getName());
        assertFalse(findOnlyDevice().isProxyConfigured());

        sendRequest("GET http://proxy-check.invalid/status HTTP/1.1\r\n"
                + "User-Agent: Dalvik/2.1.0 (Linux; U; Android 14; SM-S918N Build/UP1A.231005.007)\r\n\r\n");
        assertEquals("SM-S918N", findOnlyDevice().getName());
        assertTrue(findOnlyDevice().isProxyConfigured());

        sendRequest("GET /status HTTP/1.1\r\nX-Tethering-Device: %EB%82%B4+%ED%8F%B0\r\n\r\n");
        sendRequest("GET / HTTP/1.1\r\nUser-Agent: Mozilla/5.0 (Linux; Android 10; K)\r\n\r\n");
        assertEquals("내 폰", findOnlyDevice().getName());
        assertTrue(connectedDevices.listMostRecent(0).isEmpty());
    }

    private ConnectedDevice findOnlyDevice() {
        assertEquals(1, connectedDevices.listMostRecent(5).size());
        return connectedDevices.listMostRecent(5).get(0);
    }

    private static DeviceAccessStore allowAllDevices() {
        return new DeviceAccessStore(null) {
            @Override
            public boolean isWhitelistEnabled() {
                return false;
            }

            @Override
            public boolean isAllowed(String deviceName) {
                return true;
            }
        };
    }

    private interface OriginBehavior {
        void handle(Socket originSocket) throws IOException;
    }

    private void startOrigin(OriginBehavior originBehavior) {
        new Thread(() -> {
            try (Socket originSocket = originServer.accept()) {
                originBehavior.handle(originSocket);
            } catch (IOException ignored) {
                // 검증은 클라이언트 쪽 응답으로 한다.
            }
        }).start();
    }

    private Socket connectToProxy() throws IOException {
        return new Socket(InetAddress.getByName("127.0.0.1"), proxyServer.getLocalPort());
    }

    private String sendRequest(String requestText) throws IOException {
        try (Socket clientSocket = connectToProxy()) {
            clientSocket.getOutputStream().write(requestText.getBytes(StandardCharsets.UTF_8));
            return new String(readAll(clientSocket.getInputStream()), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream receivedData = new ByteArrayOutputStream();
        byte[] readBuffer = new byte[16 * 1024];
        int readBytes;
        while ((readBytes = input.read(readBuffer)) != -1) {
            receivedData.write(readBuffer, 0, readBytes);
        }
        return receivedData.toByteArray();
    }

    private static String readUntil(InputStream input, String endMarker) throws IOException {
        StringBuilder receivedText = new StringBuilder();
        while (receivedText.indexOf(endMarker) < 0) {
            int nextByte = input.read();
            if (nextByte == -1) {
                break;
            }
            receivedText.append((char) nextByte);
        }
        return receivedText.toString();
    }
}
