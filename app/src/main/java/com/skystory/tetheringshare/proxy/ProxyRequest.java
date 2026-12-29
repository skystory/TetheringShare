package com.skystory.tetheringshare.proxy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 클라이언트가 보낸 HTTP 요청의 첫 줄과 헤더. */
final class ProxyRequest {

    enum Kind {
        /** HTTPS 등: CONNECT host:port */
        TUNNEL,
        /** 일반 HTTP: GET http://host/path */
        FORWARD,
        /** 프록시 주소로 직접 접속: GET /path */
        DIRECT
    }

    private static final int MAX_HEAD_BYTES = 64 * 1024;
    private static final int DEFAULT_HTTP_PORT = 80;
    private static final int DEFAULT_HTTPS_PORT = 443;
    private static final String HTTP_SCHEME = "http://";

    final Kind kind;
    final String method;
    final String targetHost;
    final int targetPort;
    final String path;

    private final String httpVersion;
    private final List<String> headerLines;

    private ProxyRequest(Kind kind, String method, HostAndPort target, String path,
                         String httpVersion, List<String> headerLines) {
        this.kind = kind;
        this.method = method;
        this.targetHost = target == null ? null : target.host;
        this.targetPort = target == null ? 0 : target.port;
        this.path = path;
        this.httpVersion = httpVersion;
        this.headerLines = headerLines;
    }

    /** @return 요청 없이 연결이 끝났으면 null */
    static ProxyRequest read(InputStream clientInput) throws IOException {
        String requestHead = readHead(clientInput);
        if (requestHead == null) {
            return null;
        }

        String[] headLines = requestHead.split("\r?\n");
        String[] requestLineParts = headLines[0].trim().split(" +");
        if (requestLineParts.length != 3 || !requestLineParts[2].startsWith("HTTP/1.")) {
            throw new ProtocolException("HTTP 요청 형식이 아님");
        }

        List<String> headerLines = new ArrayList<>();
        for (int lineIndex = 1; lineIndex < headLines.length; lineIndex++) {
            if (!headLines[lineIndex].isEmpty()) {
                headerLines.add(headLines[lineIndex]);
            }
        }
        return parse(requestLineParts[0], requestLineParts[1], requestLineParts[2], headerLines);
    }

    private static ProxyRequest parse(String method, String requestTarget, String httpVersion,
                                      List<String> headerLines) throws ProtocolException {
        if (method.equalsIgnoreCase("CONNECT")) {
            HostAndPort target = HostAndPort.parse(requestTarget, DEFAULT_HTTPS_PORT);
            return new ProxyRequest(Kind.TUNNEL, method, target, null, httpVersion, headerLines);
        }
        if (requestTarget.regionMatches(true, 0, HTTP_SCHEME, 0, HTTP_SCHEME.length())) {
            String addressAndPath = requestTarget.substring(HTTP_SCHEME.length());
            int pathStart = findPathStart(addressAndPath);
            HostAndPort target = HostAndPort.parse(addressAndPath.substring(0, pathStart), DEFAULT_HTTP_PORT);
            String path = addressAndPath.substring(pathStart);
            if (!path.startsWith("/")) {
                path = "/" + path;
            }
            return new ProxyRequest(Kind.FORWARD, method, target, path, httpVersion, headerLines);
        }
        if (requestTarget.startsWith("/")) {
            return new ProxyRequest(Kind.DIRECT, method, null, requestTarget, httpVersion, headerLines);
        }
        throw new ProtocolException("지원하지 않는 요청 주소");
    }

    /** @return 헤더가 없으면 null */
    String findHeader(String headerName) {
        for (String headerLine : headerLines) {
            String[] nameAndValue = headerLine.split(":", 2);
            if (nameAndValue.length == 2 && nameAndValue[0].trim().equalsIgnoreCase(headerName)) {
                return nameAndValue[1].trim();
            }
        }
        return null;
    }

    /** 원본 서버로 보낼 요청 헤더를 만든다. 프록시 전용 헤더는 빼고, 요청 한 번마다 연결을 끝내게 한다. */
    byte[] toOriginRequestHead() {
        boolean isUpgradeRequest = false;
        StringBuilder originHead = new StringBuilder();
        originHead.append(method).append(' ').append(path).append(' ').append(httpVersion).append("\r\n");

        for (String headerLine : headerLines) {
            String headerName = headerLine.split(":", 2)[0].trim().toLowerCase(Locale.ROOT);
            if (headerName.equals("upgrade")) {
                isUpgradeRequest = true;
            }
            boolean isConnectionHeader = headerName.equals("connection") || headerName.equals("keep-alive");
            if (!isConnectionHeader && !headerName.startsWith("proxy-")) {
                originHead.append(headerLine).append("\r\n");
            }
        }
        originHead.append("Connection: ").append(isUpgradeRequest ? "Upgrade" : "close").append("\r\n\r\n");
        return originHead.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static int findPathStart(String addressAndPath) {
        for (int charIndex = 0; charIndex < addressAndPath.length(); charIndex++) {
            char currentChar = addressAndPath.charAt(charIndex);
            if (currentChar == '/' || currentChar == '?') {
                return charIndex;
            }
        }
        return addressAndPath.length();
    }

    private static String readHead(InputStream clientInput) throws IOException {
        ByteArrayOutputStream headBytes = new ByteArrayOutputStream(1024);
        int consecutiveLineBreaks = 0;
        int nextByte;
        while ((nextByte = clientInput.read()) != -1) {
            headBytes.write(nextByte);
            if (nextByte == '\n') {
                consecutiveLineBreaks++;
            } else if (nextByte != '\r') {
                consecutiveLineBreaks = 0;
            }
            if (consecutiveLineBreaks == 2) {
                return headBytes.toString("ISO-8859-1");
            }
            if (headBytes.size() > MAX_HEAD_BYTES) {
                throw new ProtocolException("요청 헤더가 너무 김");
            }
        }
        return null;
    }

    private static final class HostAndPort {

        final String host;
        final int port;

        private HostAndPort(String host, int port) {
            this.host = host;
            this.port = port;
        }

        static HostAndPort parse(String address, int defaultPort) throws ProtocolException {
            String addressWithoutUser = address.substring(address.lastIndexOf('@') + 1);
            String host;
            String portText;

            if (addressWithoutUser.startsWith("[")) {
                int bracketEnd = addressWithoutUser.indexOf(']');
                if (bracketEnd < 0) {
                    throw new ProtocolException("잘못된 IPv6 주소");
                }
                host = addressWithoutUser.substring(1, bracketEnd);
                portText = addressWithoutUser.substring(bracketEnd + 1).replaceFirst("^:", "");
            } else {
                int portSeparator = addressWithoutUser.lastIndexOf(':');
                host = portSeparator < 0 ? addressWithoutUser : addressWithoutUser.substring(0, portSeparator);
                portText = portSeparator < 0 ? "" : addressWithoutUser.substring(portSeparator + 1);
            }

            if (host.isEmpty()) {
                throw new ProtocolException("서버 주소가 없음");
            }
            return new HostAndPort(host, parsePort(portText, defaultPort));
        }

        private static int parsePort(String portText, int defaultPort) throws ProtocolException {
            if (portText.isEmpty()) {
                return defaultPort;
            }
            try {
                int port = Integer.parseInt(portText);
                if (port >= 1 && port <= 65535) {
                    return port;
                }
            } catch (NumberFormatException ignored) {
                // 아래에서 같은 오류로 처리한다.
            }
            throw new ProtocolException("잘못된 포트 번호");
        }
    }
}
