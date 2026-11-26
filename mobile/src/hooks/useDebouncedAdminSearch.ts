// [목적] 입력이 멈춘 0.5초 뒤 검색하며 이전 요청을 취소하고 늦은 응답을 버립니다.
import { useEffect, useState } from 'react';
import { ApiError } from '../api/authApi';
import { useAuth } from '../state/AuthContext';

// [정의] 관리자 공통 검색 대기 시간은 500ms이며 검색어가 비면 요청하지 않습니다.
export const ADMIN_SEARCH_DELAY_MS = 500;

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
    // [처리 흐름] 입력 변경·화면 종료 시 대기와 통신을 취소해 이전 결과를 버립니다.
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
