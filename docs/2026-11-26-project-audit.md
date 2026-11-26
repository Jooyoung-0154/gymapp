# 2026-11-26 프로젝트 점검·정리

## 완료 내용

- 프런트·서버 소스, DB 적용 경로, 실행·검증 도구의 현재 참조를 점검했습니다.
- 앱에서 사용하지 않는 attendancePreview.ts, 예시 예약 생성 엔진·고정 기준 시각·가짜 예약 ID·쓰지 않는 예약 응답 상태를 제거했습니다.
- 사용하지 않는 고정 회원 개인정보·PT 정보·혼잡도·출석 요약과 미사용 import를 제거했습니다. 소식·알림함에 현재 표시하는 예시 데이터는 후속 연동 전까지 보존했습니다.
- Maven에서 이미 제외하던 구형 HTML 운영 데스크의 static/index.html, app.js, app.css와 해당 화면만 검사하던 tools/test-desk-api.mjs, tools/test-member-status.mjs를 삭제했습니다. 현재 프런트는 React Native의 mobile입니다.
- 실제 예약·취소 경계·수업 길이에 쓰는 공통 함수 검증은 남기고, 삭제한 예시 예약 엔진의 시험을 실제 사용 함수 검증으로 교체했습니다.
- 권한, 입력 유효성, CSRF, 암호화, 중복 요청, 예약·휴회 한도·개인정보 삭제 등 기능에 필요한 검사와 회귀 테스트는 보존했습니다.

## 검증 산출물 정리

과거 화면 출력 폴더 **19개**, 내부 파일과 과거 로그·이미지·임시 목록을 합쳐 **628개 파일, 478,485,612바이트(약 456.3MiB)**를 제거했습니다. 제거 실패·건너뛴 대상은 없습니다. 위 소스·구형 테스트 삭제 용량은 이 수치에 포함하지 않습니다.

삭제한 출력 폴더: admin-native-export, admin-platform-android, admin-platform-ios, attendance-api-export, calendar-refeedback, feedback-export, feedback-native, github-upload, member-screens-export, mobile-attendance-native, mobile-auth-export, mobile-export, mobile-tabs-native, npm-logs, pt-all, qr-platform-export, qr-platform-final, refeedback-export, streak-all.

경로가 프로젝트 .validation 안에 있는지, 연결 경로나 Git 기록이 섞이지 않았는지 확인한 뒤 삭제했습니다.

보존 대상:

- .validation/dev-postgres: 현재 개발 DB와 접속 설정.
- .validation/app: 앱 접속·암호화·초기 운영자 설정.
- .validation/tooling, m2, bin: JDK·Maven·의존성·기존 진단 실행 도구.
- .validation/pglast*: 기존 선택 SQL 정적 검사 도구의 의존성.
- .validation/publish-gymapp: Git 기록이 포함된 게시용 체크아웃.
- 기존 ZIP 백업, 이번 점검 로그와 정리 목록.
- mobile/dist, server/target: 현재 실행·빌드에 사용하는 산출물. 실행 중 서버를 중지하지 않았습니다.

## 테스트 실행 방식 보완

기존 인증 통합 테스트는 실제 개발 DB에 시험 계정을 커밋할 수 있었습니다. 단순한 시험별 롤백은 별도 스레드에서 실행하는 동시 등록·활성화 시험의 조건을 깨뜨렸습니다.

tools/test-server.ps1이 개발 DB의 **구조만** 임의 이름의 폐기용 DB로 복사하고, 제한된 앱 계정으로 검증한 뒤 DB와 임시 출력물을 제거하도록 변경했습니다. 회원 데이터는 복사하지 않습니다. run-server.ps1 -Test도 같은 경로를 사용합니다. 인증 테스트는 이 임시 DB 이름이 아니면 데이터 생성 전에 중단합니다.

자동 초기 계정 생성·주기적 집계는 Maven 테스트 설정에서 비활성화했습니다. 테스트 전용 application.properties로 실제 서버 설정 전체를 가리는 방식은 사용하지 않습니다.

첫 실행 후 임시 DB 잔여 수 0개와 출력 폴더 제거를 확인했습니다. 최종 전체 실행도 정상 종료했습니다.

## 발견·수정 사항

가입 거절 코드와 SQL 파일은 존재했지만 실제 개발 DB의 계정·회원 상태 제약에는 REJECTED가 없었습니다. 이 때문에 가입 거절 검증이 503으로 실패했습니다. 기존 db/011_registration_rejection.sql만 적용해 두 상태 제약을 보완했습니다. 기존 회원 데이터는 보존했습니다. 같은 구조의 임시 DB에서 승인 거절·버전 충돌 검증을 포함한 인증 시험이 통과했습니다.

## 주석 규칙

사용자 확인에 따라 다음 형식으로 보완했습니다. 공급자·라이브러리 코드는 수정하지 않았습니다.

| 표기 | 설명 대상 |
|---|---|
| [목적] | 파일 또는 기능이 담당하는 역할 |
| [정의] | 상태·응답 타입·시간 단위 등 값의 의미 |
| [기능] | 주요 함수의 입력 검사와 수행 결과 |
| [처리 흐름] | 잠금·버전·재시도·원복·검색 취소가 필요한 이유 |

예약·휴회·트레이너 배정·시간표·일지와 검색 훅·예약 공유 상태 등 주요 흐름에 설명을 추가했습니다. 소스 전체의 파일 역할 주석 유무도 확인했습니다. 호출부마다 같은 주석을 반복하거나 라이브러리 파일에 일괄 주석을 넣지 않았습니다.

## 최종 검증

| 검사 | 결과 |
|---|---|
| 프런트 TypeScript 검사 | 통과 |
| 미사용 지역 변수·매개변수 검사 | 통과 |
| 프런트 Node 시험 전체 | **54개 통과**, 실패·생략 없음 |
| Expo 웹 내보내기 | 통과, mobile/dist 갱신 |
| 서버 전체 검증(run-server.ps1 -Test) | **104개 통과**, 실패·생략 없음 |
| DB 기동·PID 처리 모의 검증 | **13개 통과** |
| 새 PowerShell 실행 도구 문법 | 통과 |

실행 명령과 로그:

- `npm --prefix mobile run typecheck`
- `mobile/node_modules/.bin/tsc.cmd -p mobile/tsconfig.json --noEmit --noUnusedLocals --noUnusedParameters`
- `node --experimental-strip-types --test mobile/scripts/*.test.mjs` → `.validation/audit-frontend.log`
- `npm --prefix mobile run export:web` → `.validation/audit-web-build.log`
- `./tools/run-server.ps1 -Test` → `.validation/audit-backend.log`
- `./tools/test-dev-db-startup.ps1` → `.validation/audit-db-startup.log`

이번 점검에서 새 Android/iOS 배포 빌드·실기기 조작·실제 리더기·부하 검증은 수행하지 않았습니다. 선택 SQL 정적 검사도 이번에 재실행하지 않았습니다. 기본 Python은 3.14이고 보존한 pglast 바이너리는 3.12용이므로 해당 선택 도구의 실행 환경은 별도 정비가 필요합니다. 서버 검증은 실제 PostgreSQL을 사용했습니다.

## 바로 다음 확인

백엔드를 VS Code에서 **Shift+F5 → F5**로 다시 실행하고 8081을 새로고침한 뒤, **운영자 담당 트레이너 연결 → 해당 트레이너 로그인 → 본인 완료 수업 일지 저장 → 회원 마이페이지 조회** 흐름을 실제 화면에서 확인합니다.

그 이후 남은 기능에는 소식·알림 실제 연동, 알림 설정 영구 저장, 회원 비밀번호 변경·자진 탈퇴 등이 있습니다. 이번 정리는 이 기능들의 구현 완료를 의미하지 않습니다.
