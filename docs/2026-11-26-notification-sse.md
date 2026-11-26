# 알림 SSE 전환 · 2026-11-26

## 사용·확인

개발 DB에 016 SQL 적용 완료. VS Code 백엔드 Shift+F5 → F5, 프런트 8081 새로고침 후 마이페이지 알림함에서 확인한다. 다른 브라우저/기기로 운영자가 담당을 변경하거나 휴회를 처리하면 알림이 추가된다. 같은 브라우저의 탭끼리는 로그인 쿠키가 공유되므로 다른 역할 검증에는 별도 브라우저가 필요하다.

## 기존 방식과 차이

기존은 `setInterval(() => void refresh(), 60000)`로 화면 활성 상태에서 60초마다 목록 API를 호출했다. 현재는 이 타이머를 제거했다. SSE에서 connected 또는 changed가 도착하면 기존 GET 목록 API를 호출한다. 수동 새로고침은 유지한다.

```ts
if (event === 'connected' || event === 'changed') {
  failures = 0;
  void queue.request();
}
```

새 GET `/api/v1/me/notifications/stream`이 `text/event-stream` 연결을 연다. 로그인 쿠키를 사용하고 서버는 Spring MVC SseEmitter로 connected/changed/auth-expired를 보낸다. 브라우저 전용 EventSource 대신 기존 Expo SDK의 `expo/fetch`로 웹·네이티브에서 스트림을 읽는다. 신규 npm 패키지는 없다.

```java
client.emitter.send(SseEmitter.event().name("changed").data("{}"));
```

알림 INSERT 또는 read_at UPDATE → PostgreSQL 트리거 NOTIFY → 서버 LISTEN → 해당 수신자의 SSE 변경 신호 → 기존 본인 알림 API 조회 순서다. 트랜잭션이 커밋돼야 신호가 나오며 롤백된 사건은 전송하지 않는다. 서버 여러 대도 같은 DB 사건을 수신한다. 스트림에는 본문·이름·세션 토큰을 넣지 않는다.

## 연결 수명과 인증

- 알림 화면이 활성화돼 있을 때 연결, 화면 이탈·숨김·앱 백그라운드에서 해제, 복귀 시 연결·목록 재조회.
- 15초마다 heartbeat 주석을 보내 끊어진 연결을 감지한다. heartbeat는 목록을 다시 조회하지 않는다. 다만 서버는 heartbeat/변경 전송 시 DB에서 세션 회수·계정 상태·보안 버전·만료를 검사한다. 세션 마지막 사용 시각을 갱신하지 않는다.
- 정상 연결 수명 30분. 종료·오류 시 2~30초 지수 지연 재연결, 새 연결에서 최신 목록 재조회. 401/auth-expired는 로그인 복귀. 45초간 수신이 없으면 연결을 다시 연다.
- 조회 중 추가 사건이 오면 후속 조회하여 변경을 놓치지 않는다. 겹친 여러 사건은 합친다.
- 서버당 전용 LISTEN DB 연결 하나, 연결 제한 계정당 8개·서버 전체 1000개. 느린 연결 전송은 분리하고 동시 대기 작업을 합친다. LISTEN 실패는 SSE 종료·재연결로 복구한다.
- 서버 종료 시작 시 연결을 먼저 닫아 Tomcat의 정상 종료를 막지 않도록 처리한다.

## 검증 결과·한계

- 실제 별도 HTTP 서버와 임시 DB에서 미로그인 401, 커밋 전 전송 없음·커밋 뒤 전달, 다른 회원 미전달, 읽음 변경 전파, 재연결 후 누락 기록 조회, 롤백 미전송, 세션 회수 시 종료 검증.
- 서버 전체 118개 통과. 첫 실행에서 SSE 때문에 종료가 지연되는 문제를 찾아 ContextClosedEvent에서 먼저 정리하도록 수정. 최종 전체 재실행 23.5초, 강제 종료 대기 없이 성공.
- 프런트 전체 66개 통과. UTF-8/CRLF 조각, heartbeat 무시, 인증/비정상 응답, 과대 프레임, 취소, 사건 중첩 조회, 재연결 대기 취소 검증.
- 타입·미사용 검사, 웹 빌드·실행 JAR, Android/iOS JS 내보내기 통과. 휴대폰 실기기 검증은 별도.
- 격리된 18080 브라우저에서 회원 알림함을 유지한 채 가상 운영자 담당 변경 API 실행 → 담당 알림이 화면 조작 없이 자동 추가 → 읽음 처리 확인. 실제 개발 회원 데이터는 복사하지 않았다. 종료 후 테스트 서버·임시 DB 제거.
- 앱 종료 상태의 모바일 푸시, 예약 예정·시설 만료·보상 알림 자동 생성은 기존 후속 범위다. 새 알림만 DB에 넣는 것으로 과거 기록을 소급 생성하지 않는다. 대규모 부하·운영 프록시 환경 검증은 아직 하지 않았다.

## 수정 파일

- server/src/main/java/kr/gym/NotificationStreams.java: DB 수신·본인 SSE 연결·세션 검사·heartbeat·정리
- server/src/main/java/kr/gym/NotificationController.java: SSE 연결 API
- server/src/main/java/kr/gym/WebSecurity.java: 최초 인증 후 비동기 종료 디스패치 처리
- mobile/src/hooks/useNotifications.ts: 60초 폴링 제거·SSE 사건 조회·화면 수명·재연결
- mobile/src/utils/notificationStream.ts: Expo fetch 스트림 조립·조회 합치기·취소 가능한 대기
- db/016_notification_sse.sql: 커밋 기반 알림 변경 신호 트리거

근거: [Spring MVC SSE](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html), [pgJDBC LISTEN/NOTIFY](https://jdbc.postgresql.org/documentation/server-prepare/), [PostgreSQL NOTIFY](https://www.postgresql.org/docs/15/sql-notify.html), [Expo fetch 스트리밍](https://docs.expo.dev/versions/latest/sdk/expo/).

바로 다음 단계: 예약 예정·시설 이용권 만료 시점의 자동 알림 생성 연결.
