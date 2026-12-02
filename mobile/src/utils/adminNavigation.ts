// 대상: adminSections, adminTabs, adminTabSelected(), adminBackTarget()
// 관리자 경로·회원 필터·입력 날짜·이용권 기간 계산을 공통으로 관리합니다.
// [정의] 관리자 상단 메뉴와 경로를 함께 관리합니다. 새 기능은 여기에 메뉴를 추가합니다.
import type { MemberSummary } from '../api/authApi';
export const adminSections = [
  { key: 'members', segment: 'members', path: '/admin/members', label: '회원 관리', description: '회원 목록과 가입 상태를 확인하세요.' },
  { key: 'approvals', segment: 'approvals', path: '/admin/approvals', label: '가입 승인', description: '가입 신청자의 휴대전화번호를 확인하고 승인 여부를 결정하세요.' },
  { key: 'memberships', segment: 'memberships', path: '/admin/memberships', label: '시설 이용권', description: '승인된 회원에게 시설 이용 기간을 등록하세요.' },
  { key: 'pt', segment: 'pt', path: '/admin/pt', label: 'PT 이용권·시간표', description: 'PT 이용권과 담당 트레이너, 공개 시간을 등록하세요.' },
  { key: 'pauses', segment: 'pauses', path: '/admin/pauses', label: '휴회 관리', description: '회원 휴회 신청을 승인하거나 거절하세요.' },
  { key: 'checkin', segment: 'checkin', path: '/admin/checkin', label: '입장 확인', description: '회원 QR을 읽고 입장을 확인하세요.' },
  { key: 'posts', segment: 'posts', path: '/admin/posts', label: '공지사항', description: '공지사항을 작성하고 게시하세요.' },
  { key: 'settings', segment: 'settings', path: '/admin/settings', label: '운영 설정', description: '운영시간과 혼잡도 인원을 설정하세요.' },
] as const;
// 대상: adminTabs
// [정의] 경로 정보는 유지하고 상단에는 독립 업무만 표시합니다. 가입 승인은 회원 관리, 공지는 운영 설정에서 엽니다.
export const adminTabs = adminSections.filter(section => !(['approvals', 'posts', 'checkin'] as string[]).includes(section.key));
// 대상: adminTabSelected()
// [기능] 하위 화면에서도 소속된 상단 탭을 선택 상태로 표시합니다.
export function adminTabSelected(pathname: string, key: string, path: string) {
  const current = pathname.replace(/\/$/, '');
  return current === path || (key === 'members' && current === '/admin/approvals') || (key === 'settings' && current === '/admin/posts');
}
export type AdminSection = typeof adminSections[number]['key'];
export type AdminMemberSection = 'members' | 'approvals' | 'memberships';
// 대상: adminBackTarget()
// [기능] 앱의 이용권 입력 화면에서 뒤로가면 회원 목록으로, 관리자 목록에서 뒤로가면 회원앱으로 이동합니다.
export function adminBackTarget(pathname: string, search: string) {
  return pathname.replace(/\/$/, '') === '/admin/memberships' && new URLSearchParams(search).has('member') ? '/admin/memberships' : '/';
}
// 대상: formatAdminDateInput()
// [기능] 앱의 숫자 키보드 입력과 붙여넣은 날짜를 YYYY-MM-DD 형식으로 정리합니다.
export function formatAdminDateInput(value: string) {
  const digits = value.replace(/\D/g, '').slice(0, 8);
  if (digits.length > 6) return digits.slice(0, 4) + '-' + digits.slice(4, 6) + '-' + digits.slice(6);
  if (digits.length > 4) return digits.slice(0, 4) + '-' + digits.slice(4);
  return digits;
}
// 대상: selectAdminMembers()
// [기능] 메뉴별 대상과 검색어를 적용합니다. 전화번호는 하이픈·공백 없이도 검색할 수 있습니다.
export function selectAdminMembers(members: MemberSummary[], section: AdminMemberSection, query: string) {
  const text = query.trim().toLowerCase();
  const phone = text.replace(/[\s-]/g, '');
  return members.filter(member => {
    if (section === 'approvals' && (member.status !== 'PENDING' || member.accountStatus !== 'PENDING')) return false;
    if (section === 'memberships' && (member.status !== 'ACTIVE' || member.accountStatus !== 'ACTIVE')) return false;
    return !text || member.name.toLowerCase().includes(text) || (!!phone && member.phone.includes(phone));
  });
}
// 대상: membershipDateError()
// [기능] 실재하는 날짜인지 검사합니다. 최종 유효성·기간 중복 검사는 서버가 수행합니다.
export function membershipDateError(startsOn: string, expiresOn: string): string {
  const validDate = (value: string) => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
    const date = new Date(value + 'T00:00:00Z');
    return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value && value >= '1900-01-01' && value <= '2100-12-31';
  };
  if (!validDate(startsOn) || !validDate(expiresOn)) return '시작일과 만료일을 YYYY-MM-DD 형식의 올바른 날짜로 입력해 주세요.';
  return expiresOn < startsOn ? '만료일은 시작일과 같거나 이후여야 합니다.' : '';
}

export type MembershipDuration = 30 | 90 | 180 | 'year';
export function membershipExpiry(startsOn: string, duration: MembershipDuration, expiresOn = ''): string | null {
  if(membershipDateError(startsOn, startsOn) || (expiresOn && membershipDateError(startsOn,expiresOn))) return null;
  const date=new Date(`${expiresOn || startsOn}T00:00:00Z`);
  if(expiresOn) date.setUTCDate(date.getUTCDate()+1);
  if(duration==='year') {date.setUTCFullYear(date.getUTCFullYear()+1);date.setUTCDate(date.getUTCDate()-1);}
  else date.setUTCDate(date.getUTCDate()+duration-1);
  const result=date.toISOString().slice(0,10);
  return membershipDateError(startsOn,result) ? null : result;
}

export function membershipTotalDays(startsOn: string, expiresOn: string): number | null {
  if(membershipDateError(startsOn,expiresOn)) return null;
  return Math.round((Date.parse(`${expiresOn}T00:00:00Z`)-Date.parse(`${startsOn}T00:00:00Z`))/86400000)+1;
}
