// 대상: adminHomeRedirect(), dashboardMembershipPath(), dashboardPtPath()
// 대시보드 진입과 기존 관리 화면으로 넘기는 검색/회원 식별자를 공통으로 관리합니다.
// 대상: adminHomeRedirect()
// [기능] 운영자는 기본적으로 운영 현황으로 이동하며 명시적인 회원앱 보기만 유지합니다.
export function adminHomeRedirect(operator:boolean,search:string):string|null {
 return operator&&new URLSearchParams(search).get('view')!=='member'?'/admin':null;
}
export const dashboardMembershipPath=(accountId:string)=>'/admin/memberships?member='+encodeURIComponent(accountId);
export const dashboardPtPath=(phone:string)=>'/admin/pt?q='+encodeURIComponent(phone);
