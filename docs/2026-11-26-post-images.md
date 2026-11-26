# 게시물 이미지 첨부

관리자 → 소식 관리 → 소식 작성 → 저장 → 이미지 첨부 순서로 사용합니다. 기존 글은 수정 화면에서도 첨부·삭제할 수 있습니다. 초안의 이미지는 운영자만 보며 게시하기 후 회원·트레이너에게 공개됩니다. 이미지 첨부·삭제는 즉시 저장되며 편집 중인 글 내용은 저장 버튼으로 별도 반영합니다.

JPEG·PNG·WebP 입력, 한 장당 5MiB·글당 5장입니다. 원문 크기뿐 아니라 서버 재인코딩 결과도 5MiB로 제한합니다. 가로/세로 8192px·총 1600만 화소 한도가 추가됩니다. 확장자·클라이언트 MIME을 신뢰하지 않고 시그니처와 실제 디코더로 검사합니다. WebP 해독에는 [TwelveMonkeys ImageIO](https://haraldk.github.io/TwelveMonkeys/)를 사용하며 모든 파일을 새 JPEG/PNG로 인코딩해 메타데이터와 부가 데이터를 버립니다.

보관은 외부 공개 파일 경로가 아닌 post_image_data bytea를 사용합니다. 기존 post_images의 식별자·위치·MIME·검증 시각과 연결되며 삭제 시 참조 무결성으로 바이트도 제거됩니다. DB 변경은 014_post_images.sql입니다.

조회: GET /api/v1/posts/{postId}/images/{imageId}. 인증과 게시 상태를 매번 확인합니다. 운영자는 초안도 볼 수 있습니다. 일반 회원/트레이너는 게시된 글만 조회하며 이미지 ID만 바꿔 타 게시물에 접근할 수 없습니다. Cache-Control: no-store, private 및 nosniff 헤더를 사용합니다. 이미 기기에 표시된 화면이나 사용자가 저장한 사본의 원격 삭제를 의미하지 않습니다.

첨부: POST /admin/posts/{id}/images에 version, base64를 전달합니다. 삭제: POST /admin/posts/{id}/images/{imageId}에 version을 전달합니다. 기존 공통 JSON/CSRF/명령키 요청을 재사용하며 multipart·DELETE 대신 POST 명령을 사용합니다. 이미지 경로의 JSON 본문 한도는 base64 부피를 포함해 7,100,000바이트이며 이미지 실데이터 한도는 5MiB입니다.

첨부·삭제·글 버전 증가·변경 이력은 AuthService.operation의 트랜잭션으로 처리합니다. 응답이 불명확하면 사진 데이터를 메모리에 유지하고 같은 명령으로 결과를 재확인합니다. 이미지 원문을 명령 응답 이력에 중복 보관하지 않습니다.

주요 파일: PostImages.java, PostController.java, PostService.java, PostImagePanel.tsx, PostPanel.tsx, 014_post_images.sql.

검증: 서버 전체 112개, 프런트 60개, 타입/미사용 검사·웹 빌드 통과. 서버 검증은 임시 PostgreSQL에서 첨부·삭제·바이트 제거·권한·게시 해제·버전 충돌·5장 제한·자리 재사용·명령키 재시도를 확인했습니다. PNG 실제 해독과 WebP 디코더 등록을 검증했으며 다양한 실제 JPEG/WebP 파일·휴대폰 사진 선택은 별도 수동 확인 대상입니다.

새 네이티브 모듈 추가로 Expo는 Ctrl+C 후 npm start로 다시 시작합니다. 백엔드는 Shift+F5 → F5로 재시작합니다. 직접 빌드한 개발 앱은 새 사진 선택 모듈과 권한을 포함해 재빌드해야 합니다. 마이크 권한은 추가하지 않도록 설정했습니다.

## 실제 브라우저 확인 · 2026-11-26

실제 데이터가 없는 임시 DB에서 운영자 로그인 → 소식 작성/초안 저장 → 브라우저 파일 선택창으로 생성한 PNG 첨부 → 관리자 이미지 로딩 완료(naturalWidth=32) → 게시 → 회원 로그인/마이페이지 소식 → 회원 이미지 로딩 완료 → 관리자 게시 해제 → 회원 목록에서 제외 → 기존 이미지 직접 주소 IMAGE_NOT_FOUND 차단을 확인했습니다. 임시 18080 서버와 DB는 종료·제거했습니다. 실제 휴대폰 사진 보관함 선택은 아직 확인하지 않았습니다.
