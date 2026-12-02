import { useEffect, useState } from 'react';
import { ApiError } from '../api/authApi';
import { useAuth } from '../state/AuthContext';

// 대상: ADMIN_SEARCH_DELAY_MS
// 정의: 마지막 입력과 검색 요청 사이의 대기 시간이며 단위는 밀리초입니다.
export const ADMIN_SEARCH_DELAY_MS = 500;

// 대상: useDebouncedAdminSearch()
// 검색어 입력이 멈춘 뒤 500ms에 검색합니다. 빈 검색어는 건너뛰고 취소된 요청의 응답을 버립니다.
export function useDebouncedAdminSearch<T>(
  query: string,
  search: (query: string, signal: AbortSignal) => Promise<T>,
  revision: unknown,
) {
  const { expireSession } = useAuth();
  const [completed, setCompleted] = useState<{
    query: string; search: typeof search; revision: unknown; data?: T; error?: string;
  }>();

  useEffect(() => {
    setCompleted(undefined);
    if (!query.trim()) return;
    const controller = new AbortController();
    const { signal } = controller;
    const timer = setTimeout(async () => {
      try {
        const data = await search(query.trim(), signal);
        if (!signal.aborted) setCompleted({ query, search, revision, data });
      } catch (error) {
        if (signal.aborted) return;
        if (error instanceof ApiError && error.status === 401) expireSession();
        setCompleted({ query, search, revision, error: error instanceof Error ? error.message : '검색하지 못했어요.' });
      }
    }, ADMIN_SEARCH_DELAY_MS);
    // 대상: useEffect의 정리 함수
    // 검색어·검색 함수·조회 기준이 바뀌거나 화면을 닫으면 타이머와 진행 중인 요청을 취소합니다.
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [query, search, revision, expireSession]);

  const hasQuery = !!query.trim();
  const current = hasQuery && completed?.query === query && completed.search === search && completed.revision === revision
    ? completed : undefined;
  return { data: current?.data, error: current?.error, searching: hasQuery && !current };
}
