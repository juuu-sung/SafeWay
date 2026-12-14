# 목적지 연속 변경·지연 응답·재탐색 실패 검증

- 실행일: 2026-10-18 (Asia/Seoul)
- 환경: 별도로 생성한 Android 15 / API 35 / arm64 에뮬레이터
- 결과: **Android 통합 검증 52개 항목 통과**, **경로 계산 검증 19개 항목 통과**, 앱·테스트 APK 빌드 성공
- 신규 시나리오: 목적지 A→B→C→D, 목적지 A→B→C→A, HTTP 503 재탐색 실패
- 이번 변경은 테스트 코드와 검증 기록이다. 앱의 위치·경로 처리 로직은 변경하지 않았다.

## 실행 근거

- [통합 테스트 원본 출력](instrumentation.log)
- [빌드 및 경로 계산 테스트 출력](build.log) (개인 폴더 경로 생략)
- [에뮬레이터 정보](environment.json)
- [실행 시점·기준 커밋·테스트 소스 및 APK SHA-256](manifest.json)
- [테스트 코드](../../app/src/androidTest/java/com/safeway/app/NavigationInstrumentation.java)

`52개`는 8개 시나리오에서 수행한 검증 조건(assertion)의 합계다. 반복 실행 횟수나 개별 테스트 메서드 수가 아니다.

## 새로 실행한 시나리오

| 시나리오 | 재현 방법 | 확인 결과 |
| --- | --- | --- |
| A→B→C→D | A의 재탐색 요청을 로컬 서버에서 보류한다. 목적지 상태를 B, C, D로 연속 변경하며 각 상태에서 재탐색을 요청한다. A의 응답을 먼저 전달하고 D의 응답은 계속 보류한다. | A의 응답이 저장 경로와 거리 정보를 덮어쓰지 않는다. 대기 중인 중간 요청이 취소되어 서버가 최종 목적지 D를 받는다. D의 응답을 전달하면 D까지의 경로와 거리 정보가 저장되고 안내가 재개된다. 12개 항목 통과. |
| A→B→C→A | 같은 절차로 목적지를 B, C, 다시 A로 변경한다. 오래된 A 응답과 새 A 응답에 서로 다른 거리 값을 사용한다. | 목적지 좌표가 다시 같아져도 오래된 A 응답은 반영되지 않는다. 최종 A 요청의 응답만 정상 반영된다. 12개 항목 통과. |
| HTTP 503 | 정상 경로가 있는 상태에서 재탐색 서버가 HTTP 503을 반환한다. 실패 안내 후 즉시 재탐색을 다시 호출한다. | 실패 안내가 표시되고 기존 좌표·거리·귀가 진행 상태가 유지된다. 추가 호출 후 500ms 동안 서버에 재요청이 도착하지 않는다. 6개 항목 통과. |

연속 변경 테스트는 첫 요청의 응답과 최종 요청의 응답을 각각 대기 신호로 제어한다. 네트워크 작업이 순차 처리되는 구조를 이용해 이전 응답의 콜백이 메인 스레드에서 처리된 뒤 저장 상태를 확인한다. 최종 응답도 별도로 전달해 정상 갱신이 가능한지 함께 확인한다.

기존 GPS 정확도 처리, 대체 경로 응답 거부, 단일 목적지 변경, 귀가 완료 후 이전 응답 차단, 정상 재탐색, 백그라운드 안내·알림·음성 전환 검증도 함께 통과했다.

## 재현 명령

전용 에뮬레이터를 사용하고, 아래 기기 식별자는 실제 테스트 기기에 맞게 변경한다. SDK의 `platform-tools`를 PATH에 추가해야 한다.

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:navigationEngineTest --offline --console=plain
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5580 shell pm grant com.safeway.app android.permission.ACCESS_FINE_LOCATION
adb -s emulator-5580 shell pm grant com.safeway.app android.permission.ACCESS_COARSE_LOCATION
adb -s emulator-5580 shell pm grant com.safeway.app android.permission.POST_NOTIFICATIONS
adb -s emulator-5580 shell appops set com.safeway.app android:mock_location allow
adb -s emulator-5580 shell svc wifi disable
adb -s emulator-5580 shell svc data disable
adb -s emulator-5580 shell am instrument -w com.safeway.app.test/com.safeway.app.NavigationInstrumentation
adb -s emulator-5580 shell appops set com.safeway.app android:mock_location default
```

검증 범위는 Android의 실제 설정 저장소, `WalkingNavigator`, HTTP 요청·응답, 서비스 동작이다. 목적지 변경과 위치 입력은 테스트 코드에서 주입했고, 경로 응답은 로컬 모의 서버에서 반환했다. 실제 카카오 API 장애나 화면에서 목적지를 검색·선택하는 UI 전체 흐름, 실제 도로 보행 정확도에 대한 검증 결과로 확대 해석하지 않는다. 재시도 제한은 실패 직후 추가 요청에 대해 확인했으며, 장시간의 모든 재시도 간격을 기다려 확인한 것은 아니다.
