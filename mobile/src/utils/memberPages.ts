import type { MemberSummary } from '../api/authApi';

// 대상: loadMemberPages()
// 마지막 페이지까지 회원을 수집하고 잘못 반복되는 커서에서 중단합니다.
/** 처음 100명에서 잘리지 않도록 회원 ID 커서로 이전 등록까지 조회한다. */
export async function loadMemberPages(fetchPage: (before?: string) => Promise<{items: MemberSummary[]; nextCursor?: string}>) {
  const members = new Map<string, MemberSummary>();
  const seen = new Set<string>();
  let cursor: string | undefined;
  do {
    const page = await fetchPage(cursor);
    for (const member of page.items) members.set(member.accountId, member);
    cursor = page.nextCursor || undefined;
    if (cursor && seen.has(cursor)) throw new Error('회원 목록의 다음 페이지를 불러오지 못했어요. 다시 시도해 주세요.');
    if (cursor) seen.add(cursor);
  } while (cursor);
  return [...members.values()];
}
