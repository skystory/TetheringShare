# 테더링쉐어 (TetheringShare)

루팅 없이 휴대폰의 인터넷을 주변 기기와 나눠 쓰는 안드로이드 앱입니다.
Wi-Fi Direct로 고정된 이름의 Wi-Fi를 만들고, 앱 안의 HTTP/HTTPS 프록시로 인터넷을 전달합니다.

## 사용 방법

1. 앱(또는 홈 화면 위젯)에서 **공유 시작**을 누릅니다.
2. 상대 기기로 **1. Wi-Fi** 탭의 QR을 찍어 Wi-Fi에 연결합니다.
3. **2. 인터넷 설정** 탭의 QR을 찍으면 설정 페이지가 열립니다.
   - 아이폰: 설정 파일을 설치합니다.
   - 안드로이드: 페이지에서 이 앱을 받아 **인터넷 받기**(상단 ↓ 아이콘)를 누릅니다. 앱 없이 쓰려면 프록시를 직접 입력해도 됩니다.
4. **기기** 탭에서 연결된 기기와 사용량을 확인합니다.

## 화면 구성

- **메인:** 공유 시작/중지, 데이터 사용량, 공유 중 QR·기기 목록 탭. 상단 바에 받기(↓)와 설정(⚙) 버튼.
- **설정:** Wi-Fi 이름·비밀번호·대역, 모바일 데이터만 공유, **앱을 열면 자동으로 공유 시작**.
- **받기:** 다른 휴대폰이 공유한 인터넷을 받는 화면. 설정 페이지의 "앱으로 자동 설정" 링크로도 열립니다.

## 빌드

Android Studio에서 이 폴더를 열고 실행하거나, 아래 명령을 사용합니다. JDK 17이 필요합니다.

    gradlew.bat assembleDebug        # 디버그 서명 APK (app/build/outputs/apk/debug)
    gradlew.bat testDebugUnitTest    # 단위 테스트

빌드한 APK는 GitHub Releases에 올라갑니다(저장소에는 포함하지 않음). 이전에 설치한 다른 서명의 버전이 있으면
서명이 달라 설치가 막히니, **한 번은 기존 앱을 삭제한 뒤** 설치하세요.

안내 페이지는 지금 실행 중인 앱의 설치 파일을 그대로 나눠 줍니다. Android Studio의 실행 버튼으로 설치한 앱은
테스트 전용으로 표시되어 상대 휴대폰에 설치되지 않으니, `assembleDebug`로 만든 APK를 설치해 사용하세요.

## 코드 구조

| 위치 | 역할 |
|---|---|
| `MainActivity` | 공유 시작/중지, 사용량, QR·기기 탭, 자동 시작 |
| `SettingsActivity` | 설정값 보기·수정 |
| `ReceiveActivity` | 다른 휴대폰 인터넷 받기(VPN 자동 프록시) |
| `TetheringShareService` | 핫스팟과 프록시를 켜고 끄고, 끊기면 다시 연결 |
| `network/WifiDirectHotspot` | 고정 이름·비밀번호의 Wi-Fi Direct 그룹 생성 |
| `network/InternetConnection` | 모바일 데이터로 나가는 연결 |
| `proxy/ProxyServer` | HTTP/HTTPS 프록시 + 안내 페이지 웹서버(8282 포트) |
| `proxy/ConnectedDevices` | 연결된 기기별 이름·설정 여부·사용량 |
| `receive/InternetReceiveService` | 받는 휴대폰에서 VPN 방식으로 프록시 자동 적용 |
| `guide/SetupGuideSite` | 안내 페이지, 연결 확인, PAC, iOS 설정 파일, 앱 설치 파일 |
| `settings/ShareSettings` | 저장되는 설정값(이름·비밀번호·대역·자동 시작 등) |
| `widget/TetheringWidgetProvider` | 홈 화면 켜기/끄기 위젯 |

## 제한

- `192.168.49.*` 대역은 안드로이드 Wi-Fi Direct가 고정한 값이라 바꿀 수 없습니다.
- UDP는 전달하지 않습니다. 온라인 게임, 음성 통화 등 프록시를 쓰지 않는 앱은 연결되지 않을 수 있습니다.
- 프록시 설정 항목이 없는 IoT 장비는 이 앱으로 연결할 수 없습니다. 기본 핫스팟을 사용하세요.
- Play 프로텍트는 스토어 밖 앱에 경고를 띄웁니다. 설치 시 "무시하고 설치"를 누르면 됩니다.
