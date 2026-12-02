-- 대상: gym.account_sessions
-- 비밀번호 로그인으로 발급한 운영자 세션을 저장할 수 있도록 MFA 인증 시각 제약을 제거합니다.
DO $$
DECLARE item record;
BEGIN
  FOR item IN SELECT conname FROM pg_constraint
    WHERE conrelid='gym.account_sessions'::regclass AND contype='c'
      AND pg_get_constraintdef(oid) LIKE '%mfa_verified_at%'
  LOOP
    EXECUTE format('ALTER TABLE gym.account_sessions DROP CONSTRAINT %I', item.conname);
  END LOOP;
END $$;
