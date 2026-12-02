package kr.gym;

// 대상: ApiError
// 업무 처리 중 발생한 실패를 HTTP 상태·오류 코드·사용자 안내 문구로 전달하는 예외입니다.
class ApiError extends RuntimeException {
    final int status;
    final String code;
    ApiError(int status, String code, String message) { super(message); this.status=status; this.code=code; }
    static ApiError invalid(String message) { return new ApiError(422,"INVALID_INPUT",message); }
    // 대상: login()
    // 로그인 실패를 공통 안내 문구와 LOGIN_FAILED 코드로 전달합니다.
    static ApiError login() { return new ApiError(401,"LOGIN_FAILED","로그인 정보를 확인해 주세요."); }
}
