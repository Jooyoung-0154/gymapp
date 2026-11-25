import { useEffect, useState } from 'react';
import { ApiError } from '../api/authApi';
import { useAuth } from '../state/AuthContext';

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
