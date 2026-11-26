# 알림 SSE 전환 설계·구현 계획

사용자 요청: 60초 폴링을 SSE로 변경하고 완료 후 전후 코드를 보여준다. 기존 알림함·읽음·설정 API를 유지한다. 별도 승인 대기 없이 현재 요청 안에서 구현한다.

설계: GET /api/v1/me/notifications/stream에 세션 쿠키로 접속한다. Spring MVC SseEmitter로 connected/changed 신호와 15초 heartbeat를 전달한다. 본문·개인정보는 스트림에 싣지 않고 기존 본인 조회 API로 가져온다. DB의 notifications INSERT/읽음 UPDATE 트리거와 PostgreSQL LISTEN/NOTIFY로 커밋 뒤에만 신호를 전달한다. 서버가 여러 개여도 같은 DB의 수신자에게 전달한다. LISTEN 전용 DB 연결은 서버당 하나이며 실패 시 SSE를 닫아 앱이 재연결·재조회하도록 한다.

클라이언트는 기존 Expo fetch 스트리밍을 사용한다. 60초 타이머를 제거하고 사건 도착·재접속 시 조회한다. 연속 사건은 순서대로 합쳐 조회하며 진행 중 도착한 사건은 후속 조회한다. 연결 실패는 2~30초 지수 지연 재시도, 401/세션 종료는 로그인 복귀한다. 화면 이탈·백그라운드에서 연결 해제, 활성화 때 재연결한다. 푸시 전송은 이번 범위가 아니다.

- [x] 스트림 파싱·인증·정상 커밋/롤백·본인 범위·읽음 전파·연결 종료 검증 작성
- [x] 016 SQL 트리거와 DB 수신기·SSE 컨트롤러·세션 재검사 구현
- [x] Expo 스트림 파서·재연결·화면 생명주기 연결, 폴링 제거
- [x] 임시 DB의 전체 서버/클라이언트 검사, 웹·네이티브 JS 내보내기 및 격리 환경의 실제 스트림 확인
- [x] 문서 갱신·수정 코드와 확인 방법 안내

근거: Spring MVC async/SseEmitter 공식 문서, PostgreSQL NOTIFY/pgJDBC LISTEN 공식 문서, Expo SDK 58 fetch 스트리밍 공식 문서. 새 외부 서비스나 npm 패키지는 필요 없다.
