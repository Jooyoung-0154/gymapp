import { useEffect, useState } from 'react';
import { authApi } from '../api/client';
import { ApiError, type StreakSummary } from '../api/authApi';
import { useAuth } from '../state/AuthContext';

// 대상: useStreak()
// 화면이 활성화된 동안 실제 출석 보상을 조회하고 통신 오류를 구분합니다.
export function useStreak(visible = true) {
  const { expireSession } = useAuth();
  const [data, setData] = useState<StreakSummary | null>(null);
  const [error, setError] = useState('');
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    if (!visible) return;
    let active = true;
    setData(null); setError('');
    const load = () => authApi.streak().then(value => { if (active) setData(value); }).catch(e => {
      if (!active) return;
      if (e instanceof ApiError && e.status === 401) expireSession();
      else { setData(null); setError(e instanceof Error ? e.message : '보상을 불러오지 못했어요.'); }
    });
    void load();
    const timer = setInterval(() => { void load(); }, 60000);
    return () => { active = false; clearInterval(timer); };
  }, [visible, revision, expireSession]);
  return { data: data?.status === 'ready' ? data : null, error: error || (data?.status === 'pending' ? '과거 출석·운영 기록 확인이 필요해요.' : ''), retry: () => setRevision(n => n + 1) };
}
