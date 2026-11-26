작성 기준: <date start="2026-11-26" /> · Test Gym App · Spring Boot + PostgreSQL + React Native/Expo

이 문서는 현재 프로젝트의 실제 소스를 기준으로 작성한 학습 자료다. 앞부분에서는 원리·역할·메시지 흐름을 설명하고, 뒤에는 핵심 코드 해설과 실제 전체 소스 7개, 검증 코드 2개를 담았다. 코드는 작성 시점의 사본이며 프로젝트 파일을 수정해도 이 페이지가 자동으로 갱신되지는 않는다.

<table-of-contents />

## 1. 이번에 실제로 만든 것

기존에는 알림 화면이 활성화돼 있으면 60초마다 서버에 목록을 요청했다. 현재는 별도의 SSE 연결을 열어 두고, 서버에서 ‘알림이 바뀌었다’는 신호를 받았을 때 기존 알림 목록 API를 호출한다.

이번에 만든 것은 앱 내부 알림함의 실시간 갱신 경로다. SSE로 휴대폰의 잠금 화면 알림을 띄우는 기능을 만든 것은 아니다. 앱이 백그라운드로 가면 연결을 해제하고, 다시 활성화되면 연결과 목록 조회를 복구한다. 연결을 사용하는 현재 화면은 회원 마이페이지와 트레이너의 별도 알림함이다.

| 구성 요소 | 실제 구현 | 맡는 역할 |
|---|---|---|
| 연결 API | NotificationController.java | 로그인한 사용자의 SSE 응답을 연다 |
| 연결·전송 관리자 | NotificationStreams.java | 사용자별 연결, DB 사건 수신, 세션 검사, heartbeat, 종료 관리 |
| 기존 알림 저장·조회 | NotificationService.java | 암호화된 알림 저장, 본인 목록·읽음·설정 처리 |
| DB 변경 감지 | 016_notification_sse.sql | 알림 추가·읽음 변경 시 DB 알림 신호를 발생시킨다 |
| 화면 연결 훅 | useNotifications.ts | 화면 활성 상태와 SSE 연결·조회·재연결을 연결한다 |
| 스트림 해석기 | notificationStream.ts | 조각으로 도착한 텍스트를 SSE 사건으로 조립한다 |
| API 주소 결정 | client.ts | 웹·에뮬레이터·별도 환경변수에 맞는 서버 주소를 결정한다 |

신규 외부 알림 서비스와 신규 npm 라이브러리는 추가하지 않았다. Spring MVC의 SseEmitter, 기존 Expo SDK의 expo/fetch, PostgreSQL의 LISTEN/NOTIFY를 사용했다. PostgreSQL JDBC의 PGConnection API를 코드에서 참조하므로 server/pom.xml의 PostgreSQL 의존성은 runtime 전용 범위에서 기본 컴파일 범위로 바꿨다.

## 2. ‘메시지를 주고받는다’는 말을 정확히 이해하기

SSE 연결에서 사건 메시지는 서버에서 앱으로 흐른다. 앱에서 예약·읽음 처리 요청을 보낼 때는 별도의 일반 HTTP API를 사용한다. 최초 연결 요청은 앱이 보내지만, 연결 이후 사건을 전달하는 방향은 서버 → 앱이다.

이 프로젝트에는 서로 다른 두 알림 통로가 있다.

| 구간 | 기술 | 전달되는 내용 |
|---|---|---|
| PostgreSQL → Spring Boot | LISTEN/NOTIFY | 알림이 바뀐 수신자 계정 ID |
| Spring Boot → 앱 | SSE | connected / changed / auth-expired 사건 이름과 빈 JSON |
| 앱 → Spring Boot | 기존 HTTP GET/POST | 알림 목록 조회·읽음 처리·설정 저장 요청 |
| Spring Boot → 앱의 GET 응답 | JSON | 실제 알림 제목·본문·읽음 상태·안 읽은 개수 |

DB 내부 사건 통로와 사용자 기기로 나가는 SSE 연결은 서로 다른 연결이다. 회원 1,000명이 접속했다고 LISTEN 전용 DB 연결이 1,000개 생기는 구조는 아니다. LISTEN 연결은 서버 인스턴스당 하나이고, 사용자별 SSE 연결은 별도로 관리한다.

```mermaid
sequenceDiagram
    participant A as 회원 앱
    participant S as Spring Boot
    participant D as PostgreSQL
    participant O as 운영자
    A->>S: GET /api/v1/me/notifications/stream + 로그인 쿠키
    S-->>A: connected (응답 연결 유지)
    A->>S: GET /api/v1/me/notifications
    S->>D: 본인 알림 조회
    D-->>S: 알림 목록
    S-->>A: JSON 목록
    O->>S: 담당 변경 등 업무 요청
    S->>D: 업무 변경 + 알림 저장
    Note over D: 트랜잭션 COMMIT
    D-->>S: NOTIFY gym_inbox_changed, 수신자 ID
    Note over S: 수신자 연결 필터 + 세션 재검사
    S-->>A: changed
    A->>S: GET /api/v1/me/notifications
    S->>D: 최신 본인 알림 조회
    D-->>S: 최신 목록
    S-->>A: JSON 목록
    Note over A: React 상태 갱신 → 화면 반영
```

## 3. API별 역할

| 메서드·경로 | 요청 | 응답·용도 |
|---|---|---|
| GET /api/v1/me/notifications/stream | 세션 쿠키, Accept: text/event-stream | 연결을 유지하며 SSE 사건 전송 |
| GET /api/v1/me/notifications | 선택 사항 before=마지막 알림 ID | 최대 50건, nextCursor, unread |
| POST /api/v1/me/notifications/{id}/read | {}, CSRF 헤더, Idempotency-Key | 본인 알림 읽음 처리 |
| GET /api/v1/me/notification-preferences | 세션 쿠키 | 종류별 설정과 version |
| POST /api/v1/me/notification-preferences | settings, version, CSRF 헤더, Idempotency-Key | 설정 저장·새 버전 반환 |

새 SSE 경로는 변경 사실을 알려주는 경로다. 실제 목록·읽음·설정 API는 기존 것을 유지했다. API 응답 JSON에는 최상위 data가 있고, 프런트 공통 요청 함수가 data를 꺼내서 사용한다.

SSE 연결 요청을 설명용 HTTP 형식으로 쓰면 다음과 같다. 실제 쿠키 값은 브라우저/앱의 쿠키 저장소에서 전달하며 문서에 넣지 않는다.

```http
GET /api/v1/me/notifications/stream HTTP/1.1
Accept: text/event-stream
Cookie: GYM_SESSION=<로그인 세션 쿠키>
```

```http
HTTP/1.1 200 OK
Content-Type: text/event-stream
Cache-Control: no-store
X-Accel-Buffering: no
```

Cache-Control은 캐시 저장을 막기 위한 헤더이고 X-Accel-Buffering은 이를 지원하는 프록시에 버퍼링 해제를 요청한다. 이 헤더만으로 모든 운영 프록시 설정까지 자동 해결되는 것은 아니다.

## 4. 연결을 여는 과정

1. useNotifications(active=true)가 활성화되면 화면에 필요한 초기 목록 조회를 요청한다.
2. 화면이 보이고 앱이 활성 상태일 때 follow()가 스트림 연결을 시작한다.
3. consumeNotificationStream()은 expo/fetch를 전달받아 credentials: include로 요청한다.
4. 서버 보안 필터는 GYM_SESSION 쿠키로 세션을 인증한다. 클라이언트가 계정 ID를 지정해 남의 알림을 구독하는 방식이 아니다.
5. NotificationController는 인증 결과 Actor를 NotificationStreams.open()에 전달한다.
6. 서버는 DB LISTEN 준비 상태와 연결 수 제한을 확인하고 Client를 등록한다.
7. Client에는 로그인 주체, SseEmitter, 연결 ID와 전송 상태 플래그가 저장된다.
8. 서버가 connected 사건을 보내면 앱은 최신 목록 조회를 요청한다. 초기 조회와 겹치면 조회 큐에서 처리한다.

연결 등록 핵심 코드의 실제 발췌다.

```java
var client = new Client(actor);
clients.put(client.id, client);
client.emitter.send(SseEmitter.event().name("connected").data("{}"));
```

위 발췌는 흐름을 보기 위한 부분이다. 실제 파일에는 연결 수 제한과 완료·오류·타임아웃 정리도 들어 있다.

## 5. 새 알림이 전달되는 과정 — 담당 변경 예시

1. 운영자가 담당 변경 API를 호출한다.
2. 서버가 담당 변경과 해당 회원 알림을 기존 업무 트랜잭션 안에서 저장한다.
3. NotificationService는 notifications 테이블에 알림 본문을 암호화해 넣는다. dedupe_key는 같은 사건·수신자의 중복 저장을 막는다.
4. notifications_sse_changed 트리거가 실행되고 notify_inbox_changed()가 pg_notify를 호출한다.
5. 트랜잭션이 COMMIT된 뒤 LISTEN 중인 서버에 수신자 계정 ID가 도착한다. ROLLBACK되면 전달되지 않는다.
6. 서버는 clients에서 해당 계정에 속한 연결만 고르고, 전송 직전에 세션이 유효한지 검사한다.
7. 해당 연결에 changed 사건을 보낸다. 다른 회원의 연결에는 보내지 않는다.
8. 앱이 changed를 읽고 기존 목록 API를 다시 호출한다.
9. 목록 API는 로그인한 본인의 알림만 조회하고 본문을 복호화해 반환한다.
10. setData로 React 상태가 바뀌면 화면에 새 알림이 표시된다. 브라우저 전체 새로고침은 하지 않는다.

DB가 보내는 신호의 핵심 코드다.

```sql
PERFORM pg_notify('gym_inbox_changed', NEW.recipient_account_id::text);
```

여기서 gym_inbox_changed는 DB 채널 이름이고, NEW.recipient_account_id는 변경된 행의 수신자 계정 ID다. DB NOTIFY 통로에는 이름·전화번호·알림 본문을 넣지 않는다. 이 통로는 DB 접근 권한자에게 보일 수 있으므로 민감한 메시지 전달 경로로 사용하지 않는다.

서버는 다음처럼 채널을 구독한다.

```java
statement.execute("LISTEN gym_inbox_changed");
var pg = connection.unwrap(PGConnection.class);
var signals = pg.getNotifications(1000);
```

1000은 최대 대기 시간인 밀리초다. 이것이 회원 앱에서 1초마다 알림 목록을 조회한다는 뜻은 아니다. 서버의 전용 JDBC 연결이 PostgreSQL 통지 수신을 기다리는 부분이고, 알림 목록 SELECT를 반복하는 루프가 아니다. 사건이 오면 대기 시간 종료를 기다리지 않고 처리할 수 있다.

## 6. 실제 SSE 메시지 모양

아래는 사건 프레임을 이해하기 위한 텍스트 예시다. SSE는 각 사건을 빈 줄로 구분한다.

```text
event: connected
data: {}

event: changed
data: {}

:heartbeat

event: auth-expired
data: {}

```

| 사건 | 뜻 | 앱의 반응 |
|---|---|---|
| connected | 새 연결이 열렸다 | 최신 목록 재조회 |
| changed | 알림 추가 또는 읽음 상태가 바뀌었다 | 최신 목록 재조회 |
| heartbeat 주석 | 연결 확인용 신호 | 수신 대기 시간 갱신, 목록 조회 없음 |
| auth-expired | 연결의 세션이 더 이상 유효하지 않다 | 연결 중단·로그인 상태 해제 |

현재 data는 빈 JSON인 {}다. 스트림에 실제 알림 본문을 담아 보내지 않는다. ‘바뀌었다’는 신호와 ‘실제 데이터를 읽는 API’를 나눠 기존의 본인 조회·페이지 처리 규칙을 재사용했다. 따라서 메시지 한 번에 목록 조회 HTTP 요청이 추가될 수 있다.

현재 프런트 파서는 사건 이름을 사용하며 data의 JSON 본문을 해석하지 않는다. 추후 data에 본문을 넣는 설계로 바꾸려면 파서·타입·화면 갱신 처리를 함께 바꿔야 한다.

## 7. 프런트에서 메시지를 읽는 방법

브라우저의 기본 EventSource 객체를 생성하는 대신 expo/fetch의 응답 body를 스트리밍으로 읽는다. 웹과 React Native/Expo에서 연결·인증·취소·오류 처리를 같은 코드로 다루기 위해 이 방식을 사용했다.

```typescript
const response = await transport(url, {
  credentials: 'include',
  headers: {Accept: 'text/event-stream'},
  signal: controller.signal,
});
reader = response.body.getReader();
```

네트워크에서 읽은 조각 하나가 SSE 사건 하나라는 보장은 없다. 예를 들어 event: changed가 여러 조각으로 나뉘어 도착할 수 있고 한글 UTF-8도 중간에서 끊길 수 있다. 그래서 TextDecoder의 stream 옵션과 buffer를 사용해 텍스트를 누적한 뒤 줄바꿈과 빈 줄을 기준으로 사건을 완성한다.

```typescript
const chunk = await reader.read();
buffer += decoder.decode(chunk.value, {stream: true});
```

완성된 사건은 useNotifications의 콜백으로 전달된다.

```typescript
if (event === 'auth-expired') {
  controller.abort();
  expireSession();
} else if (event === 'connected' || event === 'changed') {
  failures = 0;
  void queue.request();
}
```

이 코드 블록은 실제 코드의 조건과 동작을 읽기 좋게 줄바꿈한 발췌다. 전체 원문은 하단 소스에 있다.

## 8. 연속 알림·중복·누락을 다루는 방법

알림 저장 중복과 화면 조회 중복은 서로 다른 문제다.

| 문제 | 현재 처리 |
|---|---|
| 같은 업무 요청이 재시도된다 | 기존 Idempotency-Key 처리와 알림 dedupe_key로 중복 저장 방지 |
| 알림 조회 중 changed가 또 도착한다 | dirty 플래그를 세워 진행 중 조회가 끝난 뒤 후속 조회 |
| 한꺼번에 여러 changed가 도착한다 | 같은 시점의 요청을 합쳐 불필요한 병렬 조회를 줄임 |
| 서버가 느린 사용자에게 보내는 중 새 사건이 온다 | sending/changed 플래그로 전송을 합치고 필요하면 한 번 더 전송 |
| 연결이 끊긴 동안 알림이 생성된다 | 알림은 DB에 유지하고 재연결 후 최신 목록을 다시 조회 |
| 새 사건을 받은 뒤 목록 조회 자체가 실패한다 | 오류를 표시하며 수동 새로고침 또는 다음 사건·재연결 시 다시 조회 |

현재는 SSE 사건 ID와 Last-Event-ID로 과거 사건을 재전송하는 방식이 아니다. 재연결 시 DB의 최신 상태를 조회하는 방식이다. 첫 페이지는 최신 50건이고 이전 알림은 nextCursor로 더 읽는다. unread는 본인의 전체 유효 알림 중 안 읽은 개수다.

PostgreSQL NOTIFY 자체는 영구 메시지 보관함이 아니다. DB의 notifications 테이블이 기록을 보존하고, NOTIFY와 SSE는 현재 연결된 쪽에 변경을 알려주는 역할을 한다.

## 9. 읽음 처리는 어느 방향으로 흐르는가

1. 사용자가 알림을 누르면 앱이 POST /api/v1/me/notifications/{id}/read를 보낸다.
2. 서버는 본인 소유·표시 가능 기간을 확인하고 read_at을 갱신한다.
3. read_at UPDATE도 같은 DB 트리거를 발생시킨다.
4. 서버는 해당 계정의 연결들에 changed를 보낸다.
5. 현재 화면은 API 성공 후 로컬 읽음 상태를 갱신하고, SSE를 구독 중인 같은 계정의 다른 화면도 최신 목록을 조회할 수 있다.

사용자의 읽음 요청이 SSE 연결을 거꾸로 타고 서버로 올라가는 것은 아니다. POST 요청과 SSE 응답 스트림은 별개다.

## 10. 연결 수명·재연결·세션 검사

| 설정 | 현재 값·의미 |
|---|---|
| 기존 목록 조회 타이머 | 60초 setInterval 제거 |
| heartbeat | 기본 15초, 주석 전송·세션 유효성 검사 |
| 정상 SSE 연결 최대 수명 | 30분 후 종료·클라이언트 재연결 |
| 수신 정체 감지 | 45초 동안 아무 조각도 받지 못하면 연결 취소·재연결 |
| 재연결 대기 | 연속 실패 시 2 → 4 → 8 → 16 → 30초, 최대 30초 |
| 초기화 | connected/changed를 받으면 실패 횟수 0으로 재설정 |
| 계정별 연결 제한 | 서버 인스턴스에서 계정당 최대 8개 |
| 전체 연결 제한 | 서버 인스턴스에서 최대 1000개 |
| DB LISTEN 연결 | 서버 인스턴스당 전용 연결 하나 |
| LISTEN 장애 | 사용자 연결 종료 후 DB 연결 2초 간격 재시도 |

화면 숨김·탭 비활성화·앱 백그라운드에서는 AbortController로 스트림과 재연결 대기를 취소한다. 화면 복귀 시 다시 연결한다. 목록 조회 응답의 순번을 확인해 오래된 결과가 새 상태를 덮어쓰는 것도 막는다.

서버는 heartbeat와 changed 전송 전에 account_sessions와 accounts를 조회해 계정 활성 여부, 세션 회수, 보안 버전, 만료 시각과 유휴 만료를 검사한다. 이 검사는 last_seen_at을 갱신하지 않는다. heartbeat만으로 로그인 유효 기간을 계속 연장하는 동작을 피하기 위해서다.

즉 ‘반복 작업이 완전히 없어졌다’는 뜻은 아니다. 앱의 정기 목록 조회가 없어졌고, 연결 관리·세션 검사·JDBC 통지 대기는 남아 있다. 관련 자원 부담은 존재하지만 SSE 규약 자체에 별도 사용료가 붙는 것은 아니다.

서버 종료 시에는 ContextClosedEvent에서 연결을 먼저 정리한다. 검증 중 SSE가 Tomcat 정상 종료를 지연시키는 점을 발견해 보완한 부분이다.

## 11. 기존 폴링과 코드 비교

변경 전 핵심 코드:

```typescript
useEffect(() => {
  setData(null);
  if (!active) return;
  void refresh();
  const timer = setInterval(() => void refresh(), 60000);
  return () => {
    run.current++;
    clearInterval(timer);
  };
}, [active, refresh]);
```

변경 후 핵심 구조의 발췌:

```typescript
await consumeNotificationStream(
  apiBaseUrl + '/api/v1/me/notifications/stream',
  controller.signal,
  event => {
    if (controller.signal.aborted) return;
    if (event === 'auth-expired') {
      controller.abort();
      expireSession();
    } else if (event === 'connected' || event === 'changed') {
      failures = 0;
      void queue.request();
    }
  },
  streamFetch,
);
```

| 항목 | 이전 | 현재 |
|---|---|---|
| 갱신 계기 | 60초 타이머 | 초기 진입·SSE 연결/변경 사건·수동 새로고침 |
| 새 정보가 없을 때 | 정기 목록 조회 | heartbeat·연결 관리, 정기 목록 조회는 없음 |
| 서버 코드 | 저장·조회 API | 기존 API + SSE 연결·전송 관리자 |
| DB 코드 | notifications 저장 | 기존 저장 + INSERT/read_at 변경 트리거 |
| 연결 실패 후 | 다음 타이머 조회 | 재연결 대기 후 연결·최신 목록 조회 |
| 앱 종료 상태 | 내부 알림 조회 불가 | 동일, 외부 푸시는 별도 기능 |

## 12. 실제로 연결된 알림과 아직 연결되지 않은 것

| 실제 업무 | 수신자 |
|---|---|
| PT 예약 확정·변경·취소 | 해당 회원과 수업 트레이너 |
| 수업 일지 첫 등록 | 해당 회원, 일지 수정은 새 등록 알림을 추가하지 않음 |
| 휴회 승인·거절 | 해당 회원 |
| 담당 트레이너 연결·변경 | 해당 회원 |

알림함·종류별 설정 저장은 구현돼 있다. 푸시 설정을 꺼도 내부 알림함과 SSE 갱신은 유지된다. 현재 수신 설정은 향후 외부 푸시 전송용 설정이며 휴대폰 푸시는 아직 연결하지 않았다.

예약 임박·이용권 만료 시각에 알림을 생성하는 자동 작업, 출석 보상 알림 생성, 외부 모바일 푸시, 운영 환경 부하·프록시 검증은 후속 범위다. SSE를 도입했다고 이러한 업무 사건이 자동 생성되는 것은 아니다.

## 13. 직접 확인하는 방법과 검증 기록

1. 개발 DB를 실행하고 VS Code에서 백엔드를 Shift+F5 → F5로 다시 시작한다. DB 변경 016은 개발 DB에 이미 적용했다.
2. 프런트 8081 화면을 새로고침하고 회원 마이페이지의 알림함을 연다.
3. 별도 브라우저나 기기에서 운영자로 로그인해 해당 회원의 담당 변경·휴회 처리 등 실제 알림을 만드는 업무를 수행한다.
4. 회원 화면에서 새로고침 버튼을 누르지 않고 알림이 추가되는지 본다.
5. 개발자 도구 Network에서 notifications/stream이 열린 채 유지되는지 확인한다. 일반 JSON 요청처럼 바로 끝나지 않는 것이 정상이다.
6. 화면을 숨겼다가 돌아와 연결과 최신 목록이 복구되는지 확인한다.

SSE 전환 작업에서 기록한 검증 결과는 서버 전체 118개, 프런트 전체 66개 통과다. 웹·실행 JAR 빌드와 Android/iOS JS 내보내기를 확인했다. 이는 당시 구현 검증 기록이며 이 문서 작성만을 위해 검사를 다시 실행한 것은 아니다.

실제 HTTP 검증에서는 미로그인 401, COMMIT 전 전달 없음·COMMIT 뒤 전달, 다른 회원 미전달, 읽음 변경 전달, 재연결 후 기록 조회, ROLLBACK 미전달, 세션 회수 시 종료를 확인했다. 브라우저에서는 격리된 테스트 서버/DB로 담당 변경 후 화면 조작 없이 새 알림이 나타나는 것을 확인했다. 테스트 서버·DB는 정리했고 실제 개발 회원 데이터를 복사하지 않았다.

휴대폰 실기기의 연결 수명과 운영 네트워크·부하 환경까지 확인한 것은 아니다. Android/iOS JS 내보내기 성공을 실기기 실행 확인으로 해석하지 않는다.

## 14. 읽는 순서와 공식 참고 문서

코드를 처음 읽는다면 NotificationController → useNotifications → notificationStream → NotificationStreams → SQL 트리거 → NotificationService 순서가 이해하기 쉽다. 업무가 발생했을 때의 순서는 SQL 트리거 → NotificationStreams → 프런트 사건 처리 → 기존 목록 API다.

- [Spring MVC 비동기 요청과 SseEmitter](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html)
- [pgJDBC LISTEN/NOTIFY](https://jdbc.postgresql.org/documentation/server-prepare/)
- [PostgreSQL 15 NOTIFY](https://www.postgresql.org/docs/15/sql-notify.html)
- [Expo fetch 스트리밍](https://docs.expo.dev/versions/latest/sdk/expo/)

## 15. 동봉 코드 — 실제 전체 소스

아래 7개 파일은 작성 시점의 프로젝트 원문 전체다. 다음의 검증 코드 2개도 함께 포함했다. 설정 파일의 실제 DB 비밀번호·암호화 키·로그인 쿠키는 포함하지 않았다. @Value의 ${...}는 값 자체가 아니라 실행 설정을 읽는 자리표시자다.


<toggle heading="h3">db/016_notification_sse.sql

원문 SHA-256: `ac895df1bd0496c5fa30f547a36699e08ec87a0589dd95dc64d93ecd2e361313`

```sql
-- [목적] 알림 저장·읽음 변경의 커밋 뒤에만 SSE 서버를 깨웁니다. 본문·세션 토큰은 전송하지 않습니다.
BEGIN;
CREATE OR REPLACE FUNCTION gym.notify_inbox_changed() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
 PERFORM pg_notify('gym_inbox_changed', NEW.recipient_account_id::text);
 RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS notifications_sse_changed ON gym.notifications;
CREATE TRIGGER notifications_sse_changed AFTER INSERT OR UPDATE OF read_at ON gym.notifications
FOR EACH ROW EXECUTE FUNCTION gym.notify_inbox_changed();
COMMIT;
```
</toggle>

<toggle heading="h3">server/src/main/java/kr/gym/NotificationController.java

원문 SHA-256: `fb39acb239363b55f13c5ea7baeefd692834618d8d4a3730600717604416356c`

```java
// [목적] 본인 알림 조회·읽음·설정 API를 인증 및 명령키 처리에 연결합니다.
package kr.gym;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/me")
class NotificationController {
 final NotificationService notifications;final AuthService auth;final NotificationStreams streams;
 NotificationController(NotificationService n,AuthService a,NotificationStreams streams){notifications=n;auth=a;this.streams=streams;}
 AuthService.Actor actor(Authentication a){return (AuthService.Actor)a.getPrincipal();}
 // [기능] 쿠키로 인증한 본인 SSE 연결을 열고 중간 프록시의 버퍼링·캐시를 방지합니다.
 @GetMapping(value="/notifications/stream",produces="text/event-stream")
 org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.SseEmitter> stream(Authentication a) throws java.io.IOException {
  return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("X-Accel-Buffering","no").body(streams.open(actor(a)));
 }
 @GetMapping("/notifications") Map<String,Object> inbox(Authentication a,@RequestParam(defaultValue="") String before){return Map.of("data",notifications.inbox(actor(a),before));}
 @GetMapping("/notification-preferences") Map<String,Object> preferences(Authentication a){return Map.of("data",notifications.preferences(actor(a)));}
 @PostMapping({"/notifications/{id}/read","/notification-preferences"}) Map<String,Object> command(Authentication a,@PathVariable(required=false) String id,@RequestBody Map<String,Object> body,@RequestHeader("Idempotency-Key") String key){var who=actor(a);var reply=auth.operation("account:"+who.id(),id==null?"/me/notification-preferences":"/me/notifications/"+id+"/read",key,body,()->id==null?notifications.savePreferences(who,body):notifications.read(who,id));if(reply.status()>=400)throw new ApiError(reply.status(),reply.data().get("errorCode").toString(),reply.data().get("errorMessage").toString());return Map.of("data",reply.data());}
 @ExceptionHandler(ApiError.class) org.springframework.http.ResponseEntity<?> error(ApiError e){return org.springframework.http.ResponseEntity.status(e.status).body(Map.of("error",Map.of("code",e.code,"message",e.getMessage())));}
}
```
</toggle>

<toggle heading="h3">server/src/main/java/kr/gym/NotificationStreams.java

원문 SHA-256: `fd9556ef552408794816ea8925a8b2d131832c1ec9719b6baffc861ffca76245`

```java
// [목적] DB 커밋 신호를 로그인한 수신자의 SSE 연결에만 전달하고 끊긴 연결을 정리합니다.
package kr.gym;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.*;
import org.postgresql.PGConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
class NotificationStreams {
    // [정의] 서버당 LISTEN 연결 하나를 사용합니다. 각 회원 연결에는 알림 본문 대신 변경 신호만 보냅니다.
    private final JdbcTemplate db;
    private final String url,user,password;
    private final ConcurrentHashMap<String,Client> clients=new ConcurrentHashMap<>();
    private final ExecutorService writers=Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean running=true,ready=false;
    private volatile Connection listening;
    private Thread listener;
    private static final class Client {
        final AuthService.Actor actor;final SseEmitter emitter=new SseEmitter(30*60*1000L);
        final AtomicBoolean sending=new AtomicBoolean(),changed=new AtomicBoolean();
        final String id=UUID.randomUUID().toString();
        Client(AuthService.Actor actor){this.actor=actor;}
    }
    NotificationStreams(JdbcTemplate db,@Value("${spring.datasource.url}") String url,@Value("${spring.datasource.username}") String user,@Value("${spring.datasource.password}") String password){this.db=db;this.url=url;this.user=user;this.password=password;}
    @PostConstruct void start(){listener=Thread.ofVirtual().name("notification-listen").start(this::listen);}
    // [처리 흐름] NOTIFY는 트랜잭션 커밋 이후 도착합니다. 롤백된 업무는 화면에 알리지 않습니다.
    private void listen(){
        while(running){
            try(Connection connection=DriverManager.getConnection(url,user,password)){
                listening=connection;
                try(var statement=connection.createStatement()){statement.execute("LISTEN gym_inbox_changed");}
                ready=true;
                var pg=connection.unwrap(PGConnection.class);
                while(running){var signals=pg.getNotifications(1000);if(signals!=null)for(var signal:signals)changed(signal.getParameter());}
            }catch(SQLException failure){
                ready=false;clients.values().forEach(this::close);
                if(running)try{Thread.sleep(2000);}catch(InterruptedException stopped){Thread.currentThread().interrupt();break;}
            }finally{ready=false;listening=null;}
        }
    }
    SseEmitter open(AuthService.Actor actor) throws IOException {
        if(!ready)throw new ApiError(503,"STREAM_UNAVAILABLE","실시간 알림 연결을 다시 시도하고 있어요.");
        var client=new Client(actor);
        synchronized(clients){
            if(clients.size()>=1000||clients.values().stream().filter(c->c.actor.id().equals(actor.id())).count()>=8)throw new ApiError(429,"STREAM_LIMIT","열린 알림 화면이 많아요. 다른 화면을 닫아 주세요.");
            clients.put(client.id,client);
        }
        client.emitter.onCompletion(()->clients.remove(client.id));
        client.emitter.onTimeout(()->close(client));
        client.emitter.onError(error->clients.remove(client.id));
        try{client.emitter.send(SseEmitter.event().name("connected").data("{}"));}
        catch(IOException failure){clients.remove(client.id);throw failure;}
        return client.emitter;
    }
    void changed(String account){clients.values().stream().filter(c->c.actor.id().equals(account)).forEach(c->send(c,true));}
    // [기능] heartbeat는 목록 조회가 아닙니다. 연결 확인과 세션 재검사만 수행하고 만료된 연결은 종료합니다.
    @Scheduled(fixedDelayString="${gym.notifications.heartbeat-ms:15000}")
    void heartbeat(){clients.values().forEach(c->send(c,false));}
    private boolean valid(Client client){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.account_sessions s JOIN gym.accounts a ON a.id=s.account_id WHERE s.id=?::bigint AND s.account_id=?::bigint AND a.status='ACTIVE' AND s.revoked_at IS NULL AND s.security_version=a.security_version AND s.expires_at>now() AND s.last_seen_at>now()-CASE WHEN s.privilege='OPERATOR' THEN interval '30 minutes' ELSE interval '7 days' END)",Boolean.class,client.actor.sessionId(),client.actor.id()));
    }
    // [처리 흐름] 느린 연결이 다른 회원 전송을 막지 않게 분리합니다. 연속 변경은 합치되 전송 중 새 변경은 다시 보냅니다.
    private void send(Client client,boolean change){
        if(change)client.changed.set(true);
        if(!clients.containsKey(client.id)||!client.sending.compareAndSet(false,true))return;
        writers.execute(()->{
            try{
                do{
                    boolean updated=client.changed.getAndSet(false);
                    if(!valid(client)){client.emitter.send(SseEmitter.event().name("auth-expired").data("{}"));close(client);return;}
                    if(updated)client.emitter.send(SseEmitter.event().name("changed").data("{}"));
                    else client.emitter.send(SseEmitter.event().comment("heartbeat"));
                }while(client.changed.get()&&clients.containsKey(client.id));
            }catch(IOException|IllegalStateException disconnected){clients.remove(client.id);}
            catch(RuntimeException unavailable){close(client);}
            finally{client.sending.set(false);if(client.changed.get()&&clients.containsKey(client.id))send(client,true);}
        });
    }
    private void close(Client client){clients.remove(client.id);client.emitter.complete();}
    @PreDestroy @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    void stop(){if(!running)return;running=false;ready=false;clients.values().forEach(this::close);if(listener!=null)listener.interrupt();try{if(listening!=null)listening.close();}catch(SQLException ignored){}writers.shutdownNow();}
}
```
</toggle>

<toggle heading="h3">server/src/main/java/kr/gym/NotificationService.java

원문 SHA-256: `d40afff4f20efbbda5b614efb468881ed00aa857c8a4cd7528519d5ff009c1be`

```java
// [목적] 본인 알림함·읽음·푸시 설정을 관리하고 확정 업무와 같은 트랜잭션으로 알림을 저장합니다.
package kr.gym;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
@Service
class NotificationService {
 final JdbcTemplate db;final SecurityTools crypto;
 NotificationService(JdbcTemplate db,SecurityTools crypto){this.db=db;this.crypto=crypto;}
 static final Map<String,List<String>> GROUPS=Map.of("booking",List.of("PT_BOOKED","PT_CHANGED","PT_CANCELLED","PT_REMINDER","CHANGE_PROPOSAL","CHANGE_RESPONSE","LESSON_UNRECORDED"),"membership",List.of("FACILITY_EXPIRY","PT_EXPIRY"),"journal",List.of("JOURNAL"),"reward",List.of("REWARD"),"pause",List.of("PAUSE_RESULT"),"trainer",List.of("TRAINER_CHANGED"));
 void access(AuthService.Actor a){if(a==null||a.roles().isEmpty())throw new ApiError(403,"ACCESS_DENIED","로그인이 필요해요.");}
 Map<String,Object> inbox(AuthService.Actor a,String before){access(a);String cursor=before.isBlank()?"9223372036854775807":AuthService.id(before);var rows=db.queryForList("SELECT n.*,t.push_title FROM gym.notifications n JOIN gym.notification_types t ON t.code=n.type_code WHERE recipient_account_id=?::bigint AND visible_at<=now() AND purge_after>now() AND id<?::bigint ORDER BY id DESC LIMIT 51",a.id(),cursor);
  var page=rows.stream().limit(50).map(r->Map.of("id",r.get("id").toString(),"title",r.get("push_title"),"body",crypto.decrypt((byte[])r.get("body_ciphertext")),"type",r.get("type_code"),"date",((java.sql.Timestamp)r.get("visible_at")).toInstant().toString(),"read",r.get("read_at")!=null)).toList();
  return Map.of("items",page,"nextCursor",rows.size()>50?page.getLast().get("id"):"","unread",db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND read_at IS NULL AND visible_at<=now() AND purge_after>now()",Long.class,a.id()));
 }
 AuthService.Reply read(AuthService.Actor a,String id){access(a);int count=db.update("UPDATE gym.notifications SET read_at=COALESCE(read_at,now()) WHERE id=?::bigint AND recipient_account_id=?::bigint AND visible_at<=now() AND purge_after>now()",AuthService.id(id),a.id());if(count==0)throw new ApiError(404,"NOTIFICATION_NOT_FOUND","본인 알림을 찾을 수 없어요.");return AuthService.Reply.ok(Map.of("id",id,"read",true));}
 Map<String,Object> preferences(AuthService.Actor a){access(a);var values=new LinkedHashMap<String,Boolean>();var rows=db.queryForList("SELECT type_code,push_enabled FROM gym.notification_preferences WHERE account_id=?::bigint",a.id());GROUPS.forEach((group,codes)->values.put(group,rows.stream().filter(r->codes.contains(r.get("type_code"))).allMatch(r->Boolean.TRUE.equals(r.get("push_enabled")))));var versions=db.queryForList("SELECT version FROM gym.notification_preference_versions WHERE account_id=?::bigint",a.id());return Map.of("settings",values,"version",versions.isEmpty()?0:versions.getFirst().get("version"));}
 // [처리 흐름] 계정 잠금과 버전 비교로 다른 기기의 설정을 조용히 덮어쓰지 않습니다.
 AuthService.Reply savePreferences(AuthService.Actor a,Map<String,Object> body){access(a);db.queryForList("SELECT id FROM gym.accounts WHERE id=?::bigint FOR UPDATE",a.id());var current=preferences(a);if(!(body.get("version") instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()!=((Number)current.get("version")).intValue())throw new ApiError(409,"PREFERENCES_CHANGED","다른 기기에서 설정이 변경됐어요. 다시 불러와 주세요.");if(!(body.get("settings") instanceof Map<?,?> settings)||settings.size()!=GROUPS.size()||!GROUPS.keySet().stream().allMatch(k->settings.get(k) instanceof Boolean))throw ApiError.invalid("알림 설정을 확인해 주세요.");GROUPS.forEach((group,codes)->{for(String code:codes)db.update("INSERT INTO gym.notification_preferences(account_id,type_code,push_enabled) VALUES(?::bigint,?,?) ON CONFLICT(account_id,type_code) DO UPDATE SET push_enabled=EXCLUDED.push_enabled,updated_at=now()",a.id(),code,settings.get(group));});db.update("INSERT INTO gym.notification_preference_versions(account_id,version) VALUES(?::bigint,1) ON CONFLICT(account_id) DO UPDATE SET version=notification_preference_versions.version+1",a.id());return AuthService.Reply.ok(preferences(a));}
 // [기능] 푸시 설정과 무관하게 알림함 기록을 남깁니다. 원문은 암호화하고 사건·수신자 키로 중복을 막습니다.
 void member(String member,String type,String event,String message){emit("SELECT account_id FROM gym.members WHERE id=?::bigint",member,type,event,message);}
 void booking(String booking,String type,String event,String message){emit("SELECT m.account_id FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id WHERE b.id=?::bigint UNION SELECT t.account_id FROM gym.pt_bookings b JOIN gym.trainers t ON t.id=b.trainer_id WHERE b.id=?::bigint",booking,type,event,message);}
 void emit(String recipients,String id,String type,String event,String message){byte[] encrypted=crypto.encrypt(message);String sql="INSERT INTO gym.notifications(recipient_account_id,type_code,dedupe_key,body_ciphertext,key_ref,visible_at,purge_after) SELECT a.id,?,?||':'||a.id,?,'local-dev',now(),now()+interval '90 days' FROM gym.accounts a WHERE a.status='ACTIVE' AND a.id IN ("+recipients+") ON CONFLICT(dedupe_key) DO NOTHING";if(recipients.contains("UNION"))db.update(sql,type,event,encrypted,id,id);else db.update(sql,type,event,encrypted,id);}
}
```
</toggle>

<toggle heading="h3">mobile/src/hooks/useNotifications.ts

원문 SHA-256: `bd1f8c2e8d5aea7f97257b125c055bd53e8b09e3ee6fd053230d45b91d95adce`

```typescript
// [목적] 본인 알림함·미읽음 수와 읽음 상태를 서버와 동기화합니다.
import {useCallback,useEffect,useRef,useState} from 'react';
import {AppState,Platform} from 'react-native';
import {fetch as streamFetch} from 'expo/fetch';
import {authApi,apiBaseUrl} from '../api/client';
import {consumeNotificationStream,createInvalidationQueue,reconnectDelay} from '../utils/notificationStream';
import {ApiError,type Inbox} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
export function useNotifications(active=true){
 const {account,expireSession}=useAuth();const [data,setData]=useState<Inbox|null>(null),[error,setError]=useState(''),[loading,setLoading]=useState(true);const run=useRef(0);
 const refresh=useCallback(async()=>{const current=++run.current;setLoading(true);try{const value=await authApi.notifications();if(current===run.current){setData(value);setError('');}}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'알림을 불러오지 못했어요.');}finally{if(current===run.current)setLoading(false);}},[account?.accountId,expireSession]);
 // [처리 흐름] connected/changed 때만 목록을 조회합니다. 재연결 시 전체 최신 목록을 읽어 놓친 신호를 복구합니다.
 useEffect(()=>{
  setData(null);if(!active)return;
  const queue=createInvalidationQueue(refresh);let subscription:AbortController|null=null;
  let appActive=!AppState.currentState||AppState.currentState==='active';
  async function follow(controller:AbortController){
   let failures=0;
   while(!controller.signal.aborted){
    try{await consumeNotificationStream(apiBaseUrl+'/api/v1/me/notifications/stream',controller.signal,event=>{
     if(controller.signal.aborted)return;
     if(event==='auth-expired'){controller.abort();expireSession();}
     else if(event==='connected'||event==='changed'){failures=0;void queue.request();}
    },streamFetch);
    }catch(e){
     if(controller.signal.aborted)return;
     if(typeof e==='object'&&e!==null&&'status' in e&&e.status===401){controller.abort();expireSession();return;}
     setError('실시간 알림에 다시 연결하고 있어요.');
    }
    if(!controller.signal.aborted)await reconnectDelay(Math.min(30000,2000*2**Math.min(failures++,4)),controller.signal);
   }
  }
  function reconcile(){
   const visible=appActive&&(Platform.OS!=='web'||typeof document==='undefined'||document.visibilityState==='visible');
   if(!visible){subscription?.abort();subscription=null;run.current++;return;}
   if(subscription)return;
   subscription=new AbortController();void queue.request();void follow(subscription);
  }
  const listener=AppState.addEventListener('change',state=>{appActive=state==='active';reconcile();});
  if(Platform.OS==='web'&&typeof document!=='undefined')document.addEventListener('visibilitychange',reconcile);
  reconcile();
  return()=>{subscription?.abort();queue.stop();run.current++;listener.remove();if(Platform.OS==='web'&&typeof document!=='undefined')document.removeEventListener('visibilitychange',reconcile);};
 },[active,refresh,expireSession]);
 async function read(id:string){const current=run.current;try{await authApi.readNotification(id);if(current!==run.current)return;setData(value=>value?{...value,unread:Math.max(0,value.unread-(value.items.find(n=>n.id===id)?.read?0:1)),items:value.items.map(n=>n.id===id?{...n,read:true}:n)}:value);}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'읽음 상태를 저장하지 못했어요.');}}
 async function more(){if(!data?.nextCursor||loading)return;const current=run.current;setLoading(true);try{const value=await authApi.notifications(data.nextCursor);if(current===run.current)setData(old=>old?{...value,items:[...new Map([...old.items,...value.items].map(n=>[n.id,n])).values()]}:value);}catch(e){if(current!==run.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'알림을 불러오지 못했어요.');}finally{if(current===run.current)setLoading(false);}}
 return {data,error,loading,refresh,read,more};
}
```
</toggle>

<toggle heading="h3">mobile/src/utils/notificationStream.ts

원문 SHA-256: `7c00d3d197121cffe05277c1d813ecc1416a7fa02c44c0e49bd34886aa4516d6`

```typescript
// [목적] 웹·네이티브 공통 SSE 전송을 읽고 분할된 UTF-8/줄바꿈을 완전한 사건으로 조립합니다.
export async function consumeNotificationStream(url:string,signal:AbortSignal,onEvent:(event:string)=>void,transport:typeof fetch=fetch):Promise<void>{
 if(signal.aborted)return;
 const controller=new AbortController();
 const abort=()=>controller.abort();signal.addEventListener('abort',abort,{once:true});
 let watchdog:ReturnType<typeof setTimeout>|undefined;
 const touch=()=>{clearTimeout(watchdog);watchdog=setTimeout(abort,45000);};
 let reader:ReadableStreamDefaultReader<Uint8Array>|undefined;
 try{
  touch();
  const response=await transport(url,{credentials:'include',headers:{Accept:'text/event-stream'},signal:controller.signal});
  if(!response.ok)throw Object.assign(new Error('실시간 알림 연결을 확인해 주세요.'),{status:response.status});
  if(!response.headers.get('content-type')?.includes('text/event-stream')||!response.body)throw new Error('알림 스트림을 열지 못했어요.');
  reader=response.body.getReader();const decoder=new TextDecoder();let buffer='',event='message',hasData=false,frameSize=0;
  // [정의] SSE의 빈 줄이 사건의 끝입니다. heartbeat 주석은 목록 조회를 발생시키지 않습니다.
  while(!signal.aborted){
   const chunk=await reader.read();if(chunk.done)throw new Error('실시간 알림 연결이 종료됐어요.');touch();buffer+=decoder.decode(chunk.value,{stream:true});
   if(buffer.length>65536)throw new Error('알림 스트림 크기를 초과했어요.');
   while(!signal.aborted){
    const separator=/\r\n|\r|\n/.exec(buffer);if(!separator||(separator[0]==='\r'&&separator.index===buffer.length-1))break;
    const line=buffer.slice(0,separator.index);buffer=buffer.slice(separator.index+separator[0].length);frameSize+=line.length;
    if(frameSize>65536)throw new Error('알림 스트림 크기를 초과했어요.');
    if(!line){if(hasData)onEvent(event);event='message';hasData=false;frameSize=0;}
    else if(line.startsWith('event:'))event=line.slice(6).replace(/^ /,'');
    else if(line.startsWith('data:'))hasData=true;
   }
  }
 }finally{clearTimeout(watchdog);signal.removeEventListener('abort',abort);controller.abort();await reader?.cancel().catch(()=>{});}
}
// [기능] 조회 중 도착한 새 사건은 다음 조회에 반영합니다. 같은 순간의 여러 사건은 합칩니다.
export function createInvalidationQueue(refresh:()=>Promise<void>){
 let stopped=false,busy=false,dirty=false;
 async function request(){dirty=true;if(busy||stopped)return;busy=true;try{while(dirty&&!stopped){dirty=false;await refresh();}}finally{busy=false;}}
 return {request,stop(){stopped=true;dirty=false;}};
}
// [기능] 연결 실패에만 재연결 대기 시간을 사용하며, 화면 이탈 시 대기도 즉시 취소합니다.
export function reconnectDelay(milliseconds:number,signal:AbortSignal){return new Promise<void>(resolve=>{
 if(signal.aborted){resolve();return;}
 const done=()=>{clearTimeout(timer);signal.removeEventListener('abort',done);resolve();};
 const timer=setTimeout(done,milliseconds);signal.addEventListener('abort',done,{once:true});
});}
```
</toggle>

<toggle heading="h3">mobile/src/api/client.ts

원문 SHA-256: `38f64e11e399c4154cd7eef132b84c7166b7310e850a40162e29a18dd96ccf5a`

```typescript
// [목적] client.ts 파일: 실행 환경별 API 서버 주소를 결정합니다. EXPO_PUBLIC_API_URL이 있으면 기본 주소보다 우선합니다. 실물 휴대폰은 PC의 접근 가능한 주소를 지정해야 합니다.
import { Platform } from 'react-native';
import { createAuthApi } from './authApi';

// Web must use the same host spelling as Expo (localhost or 127.0.0.1).
export const apiBaseUrl = process.env.EXPO_PUBLIC_API_URL
  ?? (Platform.OS === 'web' && typeof window !== 'undefined'
    ? window.location.protocol + '//' + window.location.hostname + ':8080'
    : Platform.OS === 'android' ? 'http://10.0.2.2:8080' : 'http://localhost:8080');
export const authApi = createAuthApi(apiBaseUrl);
```
</toggle>

## 16. 동봉 코드 — 검증 소스

임시 DB·테스트 계정에서 실행하는 검증 코드다. 테스트 문자열과 테스트용 비밀번호는 실제 사용자 자격증명이 아니다. 서버 검사는 `./tools/test-server.ps1`로 폐기용 DB에서 실행한다.


<toggle heading="h3">server/src/test/java/kr/gym/NotificationStreamTest.java

원문 SHA-256: `d2a9cdc4b72180568f3df49d0a76d6378463f13c780574c8c3642b3f943f32fe`

```java
// [목적] 실제 HTTP SSE·DB 트리거로 커밋/롤백·본인 범위·읽음 전파·세션 회수를 검증합니다.
package kr.gym;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="gym.bootstrap=false")
class NotificationStreamTest {
 @LocalServerPort int port;
 @Autowired JdbcTemplate db;@Autowired SecurityTools crypto;@Autowired NotificationService notifications;
 @Autowired NotificationStreams streams;@Autowired TransactionTemplate tx;
 ExecutorService readers;
 HttpClient http;String account,member,token,session,otherToken,otherMember;
 final List<Channel> opened=new ArrayList<>();
 String[] fixture(){
  String a=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST SSE"),crypto.hashPassword("TestOnly!Password123")).toString();
  db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'MEMBER',?::bigint)",a,a);
  String m=db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now()) RETURNING id",Long.class,a,a).toString();
  String t=crypto.randomToken();String s=db.queryForObject("INSERT INTO gym.account_sessions(account_id,token_hash,privilege,security_version,last_seen_at,expires_at) VALUES(?::bigint,?,'STANDARD',1,now(),now()+interval '30 days') RETURNING id",Long.class,a,crypto.fingerprint("session:"+t)).toString();
  return new String[]{a,m,t,s};
 }
 @BeforeEach void setup(){
  assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
  readers=Executors.newVirtualThreadPerTaskExecutor();
  http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();var one=fixture();account=one[0];member=one[1];token=one[2];session=one[3];var two=fixture();otherToken=two[2];otherMember=two[1];
 }
 @AfterEach void cleanup() throws Exception {for(var c:opened)c.close();http.shutdownNow();readers.shutdownNow();}
 URI uri(){return URI.create("http://127.0.0.1:"+port+"/api/v1/me/notifications/stream");}
 final class Channel implements AutoCloseable {
  final InputStream input;final BufferedReader reader;
  Channel(InputStream input){this.input=input;reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));}
  String next() throws IOException {String event="";for(String line;(line=reader.readLine())!=null;){if(line.startsWith("event:"))event=line.substring(6).trim();if(line.isEmpty()&&!event.isEmpty())return event;}return "closed";}
  Future<String> waiting(){return readers.submit(this::next);}
  public void close() throws IOException {input.close();}
 }
 Channel connect(String cookie) throws Exception {
  var response=http.send(HttpRequest.newBuilder(uri()).header("Cookie","GYM_SESSION="+cookie).header("Accept","text/event-stream").build(),HttpResponse.BodyHandlers.ofInputStream());
  assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("content-type").orElse("")).startsWith("text/event-stream");
  var channel=new Channel(response.body());opened.add(channel);assertThat(channel.waiting().get(3,TimeUnit.SECONDS)).isEqualTo("connected");return channel;
 }
 @Test void unauthenticatedConnectionIsRejected() throws Exception {
  var response=http.send(HttpRequest.newBuilder(uri()).build(),HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(401);
 }
 @Test void committedChangesAndReadReachOnlyRecipientAndReconnectCanLoadUnread() throws Exception {
  var one=connect(token);var two=connect(otherToken);var first=one.waiting();var unrelated=two.waiting();
  tx.executeWithoutResult(status->{notifications.member(member,"JOURNAL","sse-commit-"+member,"TEST");assertThatThrownBy(()->first.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);});
  assertThat(first.get(3,TimeUnit.SECONDS)).isEqualTo("changed");assertThatThrownBy(()->unrelated.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
  String id=db.queryForObject("SELECT id FROM gym.notifications WHERE recipient_account_id=?::bigint",Long.class,account).toString();var read=one.waiting();notifications.read(new AuthService.Actor(account,session,List.of("MEMBER")),id);assertThat(read.get(3,TimeUnit.SECONDS)).isEqualTo("changed");
  one.close();notifications.member(member,"JOURNAL","sse-offline-"+member,"TEST offline");connect(token);
  assertThat(notifications.inbox(new AuthService.Actor(account,session,List.of("MEMBER")),"").get("unread")).isEqualTo(1L);
  notifications.member(otherMember,"JOURNAL","sse-other-"+otherMember,"TEST");assertThat(unrelated.get(3,TimeUnit.SECONDS)).isEqualTo("changed");
 }
 @Test void rollbackDoesNotPublishAndRevokedSessionIsDisconnected() throws Exception {
  var one=connect(token);var pending=one.waiting();
  tx.executeWithoutResult(status->{notifications.member(member,"JOURNAL","sse-rollback-"+member,"TEST");status.setRollbackOnly();});
  assertThatThrownBy(()->pending.get(300,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
  db.update("UPDATE gym.account_sessions SET revoked_at=now() WHERE id=?::bigint",session);streams.heartbeat();
  assertThat(pending.get(3,TimeUnit.SECONDS)).isEqualTo("auth-expired");
  assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint",Long.class,account)).isZero();
 }
}
```
</toggle>

<toggle heading="h3">mobile/scripts/notification-stream.test.mjs

원문 SHA-256: `89dfba7dba9eeb3e9f902dc25cd231428afef52937369a33bcef7ccce864385d`

```javascript
// [목적] 분할 전송·한글·연결 오류·인증 실패가 알림 누락이나 잘못된 읽기로 이어지지 않도록 검증합니다.
import test from 'node:test';
import assert from 'node:assert/strict';
import {consumeNotificationStream,createInvalidationQueue,reconnectDelay} from '../src/utils/notificationStream.ts';
const enc=new TextEncoder();
const response=(chunks)=>new Response(new ReadableStream({start(c){chunks.forEach(x=>c.enqueue(x));c.close();}}),{headers:{'Content-Type':'text/event-stream;charset=UTF-8'}});
test('fragmented UTF8 and CRLF dispatch complete events only and comments are ignored',async()=>{
 const bytes=enc.encode(': heartbeat\r\nevent: connected\r\ndata: 한글\r\n\r\nevent: changed\ndata: {}\n\n');
 const seen=[];let request;
 await assert.rejects(()=>consumeNotificationStream('http://test/stream',new AbortController().signal,(event)=>seen.push(event),async(url,options)=>{request=options;return response([...bytes].map(b=>new Uint8Array([b])));}),/연결/);
 assert.deepEqual(seen,['connected','changed']);assert.equal(request.credentials,'include');assert.equal(request.headers.Accept,'text/event-stream');
});
test('unauthenticated streams report status before reading any event',async()=>{
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>new Response('{}',{status:401})),e=>e.status===401);
});
test('unexpected content and oversized unfinished frames are rejected',async()=>{
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>new Response('<html>')),/스트림/);
 await assert.rejects(()=>consumeNotificationStream('http://test',new AbortController().signal,()=>assert.fail(),async()=>response([enc.encode('x'.repeat(65537))])),/크기/);
});
test('aborted subscriptions never dispatch buffered events',async()=>{
 const abort=new AbortController();abort.abort();const seen=[];
 await consumeNotificationStream('http://test',abort.signal,e=>seen.push(e),async()=>response([enc.encode('event: changed\ndata: {}\n\n')]));assert.deepEqual(seen,[]);
});

test('events during an unfinished refresh cause one follow-up without overlapping requests',async()=>{
 let calls=0,done;const queue=createInvalidationQueue(async()=>{calls++;if(calls===1)await new Promise(resolve=>{done=resolve;});});
 const first=queue.request();await queue.request();await queue.request();assert.equal(calls,1);done();await first;assert.equal(calls,2);queue.stop();await queue.request();assert.equal(calls,2);
});
test('closing a screen cancels a pending reconnect wait',async()=>{
 const controller=new AbortController();const waiting=reconnectDelay(30000,controller.signal);controller.abort();await waiting;
});
```
</toggle>

## 17. 주변 파일에서 연결한 부분

다음은 주변 파일의 관련 부분만 발췌한 것으로, 해당 파일 전체를 뜻하지 않는다.

### WebSecurity.java — 최초 인증과 비동기 종료

최초 알림 경로 요청에는 authenticated()가 적용된다. ASYNC 허용은 이미 시작한 비동기 요청의 종료 디스패치용이며, 최초 요청의 인증을 생략하는 설정이 아니다.

```java
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers("/api/v1/me/notifications","/api/v1/me/notifications/**","/api/v1/me/notification-preferences","/api/v1/me","/api/v1/me/membership","/api/v1/me/nickname","/api/v1/auth/logout").authenticated()
```

### authApi.ts — 기존 알림 JSON API 재사용

```typescript
    notifications: (before='') => request<Inbox>('/me/notifications?'+new URLSearchParams({before})),
    readNotification: (id:string) => request('/me/notifications/'+encodeURIComponent(id)+'/read',{}),
    notificationPreferences: () => request<NotificationPreferences>('/me/notification-preferences'),
    saveNotificationPreferences: (value:NotificationPreferences,key:string) => request<NotificationPreferences>('/me/notification-preferences',value,key),
```

### BookingService / PauseService / TrainerJournalService / PtAdminService — 알림 생성 연결

아래 호출들이 기존 업무 처리 안에서 알림을 저장한다. SSE가 직접 예약이나 휴회를 처리하는 것이 아니다.

`server/src/main/java/kr/gym/BookingService.java`

```java
new NotificationService(db,crypto).booking(bookingId,old==null?"PT_BOOKED":"PT_CHANGED","booking:"+bookingId+":"+key,notificationTime(start)+" PT 예약이 "+(old==null?"확정":"변경")+"됐어요.");
new NotificationService(db,crypto).booking(id,"PT_CANCELLED","cancel:"+id+":"+key,notificationTime(instant(old.get("starts_at")))+" PT 예약이 취소됐어요.");
```

`server/src/main/java/kr/gym/TrainerJournalService.java`

```java
if(current==0)new NotificationService(db,crypto).member(booking.get("member_id").toString(),"JOURNAL","journal:"+journal,"완료한 PT 수업의 새 일지가 등록됐어요. 마이페이지의 PT 완료 일지에서 확인해 주세요.");
```

`server/src/main/java/kr/gym/PauseService.java`

```java
if(decision.equals("REJECT")){new NotificationService(db,crypto).member(member,"PAUSE_RESULT","pause:"+id,"휴회 신청이 거절됐어요. 마이페이지 휴회 내역에서 사유를 확인해 주세요.");db.update("UPDATE gym.pause_requests SET status='REJECTED',decided_by=?::bigint,decided_at=now(),decision_reason=?,version=version+1 WHERE id=?::bigint",actor.id(),reason.isEmpty()?"운영자 거절":reason,id);return AuthService.Reply.ok(Map.of("id",id,"status","REJECTED"));}
new NotificationService(db,crypto).member(member,"PAUSE_RESULT","pause:"+id,"휴회 신청이 승인됐어요. 시설 이용권 연장 기간을 확인해 주세요.");
```

`server/src/main/java/kr/gym/PtAdminService.java`

```java
new NotificationService(db,crypto).member(member,"TRAINER_CHANGED","assignment:"+id,"담당 트레이너가 연결·변경됐어요. 마이페이지에서 확인해 주세요.");
```
