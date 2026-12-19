# 안드로이드 앱(APK)

저장소의 `index.html`을 앱 안에 넣어 감싼 웹뷰 앱입니다. 빌드할 때마다 루트의 `index.html`, `logos/`, `profiles/`를 복사해 넣습니다.

앱에서만 바뀌는 점
- 위치: 폰 GPS를 직접 받고, 주행 중에는 알림을 띄운 채 화면이 꺼져도 기록을 이어 갑니다.
- 음성 안내: 폰의 TTS(한국어)를 씁니다.
- GPX 저장: 폰의 다운로드 폴더에 저장됩니다.

빌드 (CMD, Android SDK 필요)
```
cd android
set BIKE_KEYSTORE=서명키경로\bike.jks
set BIKE_KS_PASS=비밀번호
gradle assembleRelease
```
서명키를 지정하지 않으면 디버그 키로 서명됩니다. 결과물: `app/build/outputs/apk/release/app-release.apk`

이 소프트웨어는 있는 그대로(AS IS) 제공되며, 위치·거리·속도 값은 실제와 다를 수 있습니다.
