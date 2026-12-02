// [기능] accountDestination은 공통 앱에서 계정 권한과 닉네임 설정 여부에 맞는 화면을 결정합니다.
import type { Account } from '../api/authApi';
// 대상: accountDestination()
// 계정 역할과 닉네임 설정 여부로 회원·트레이너·운영자의 시작 화면을 고릅니다.
export function accountDestination(account: Account | null): 'login' | 'operator' | 'trainer' | 'nickname' | 'member' {
  if (!account) return 'login';
  if (account.roles.includes('OPERATOR')) return 'operator';
  if (account.roles.includes('TRAINER')) return account.nicknameRequired && account.roles.includes('MEMBER') ? 'nickname' : 'trainer';
  if (!account.roles.includes('MEMBER')) return 'login';
  return account.nicknameRequired ? 'nickname' : 'member';
}
