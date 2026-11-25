# 실제 DB 통합 확인 · 2026-11-17

## 결과

프로젝트 개발 DB(127.0.0.1:55432/gym_dev)에 기존 준비 스크립트를 적용한 뒤 서버 전체 시험 44개가 실패·오류·건너뜀 없이 통과했다. 인증 9개와 QR 통합 3개는 실제 PostgreSQL 연결을 사용하며 나머지는 각 시험의 단위/MVC 범위다. 앱 타입 검사와 인증/QR 클라이언트 10개 시험도 통과했다.

## 수정

AuthFlowTest.mutationRequiresCsrfAndOperatorPasswordLogin에서 MFA 정보를 삭제해 fixture를 만들던 SQL은 앱 계정에 없는 DELETE 권한을 요구했다. MFA 없는 새 운영자 시험 계정을 생성하고 미등록 상태를 검증하도록 바꿨다. 권한 확대는 하지 않았다.

## 확인된 범위

회원 등록·승인·로그인·본인 조회·세션 회수, 이용권 등록, QR 발급·소비·성공 재전송·재사용 거절·동일 구간 중복 방문 방지·본인 월 출석 1일 반영, 비운영자 입장 처리 거절, 만료/로그아웃 QR 거절, 스캔 시 만료 이용권 재검사.

## 남은 범위

실물 리더기/카메라·모바일 실기기 확인, 동시 QR 입장 스트레스 검증, 연속 출석·보상 집계, PT 예약 연결. MockMvc와 실제 DB 통과를 실기기 통과로 간주하지 않는다. 인증 테스트가 만든 가상 TEST 계정은 개발 DB에 남으며 QR 테스트 fixture는 롤백된다.

## 근거

- .validation/server-integration-20261117.log
- server/target/surefire-reports/TEST-kr.gym.AuthFlowTest.xml
- server/target/surefire-reports/TEST-kr.gym.CheckinFlowTest.xml

로그·로컬 설정에 보안 정보가 포함될 수 있으므로 외부 공유하지 않는다.

## 실행 확인
최신 웹 export와 서버 JAR 패키징 성공. Spring Boot를 8080에서 실행하고 루트 화면 HTTP 200, 인증 CSRF API 정상 응답을 확인했다. 이 주소는 실제 DB 연결 앱이며 과거 8091/8092 정적 예시와 구분한다. 브라우저 로그인·실물 스캔은 이번 검증에 포함하지 않았다.
