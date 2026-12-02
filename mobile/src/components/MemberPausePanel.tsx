import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, Text, View } from 'react-native';
import { authApi } from '../api/client';
import { ApiError, makeCommandKey, type PauseSummary } from '../api/authApi';
import { calendarCells, monthKey, shiftMonth } from '../utils/attendanceCalendar';
import { calendarToday } from '../utils/calendarToday';
import { membershipTotalDays } from '../utils/adminNavigation';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';
import { InfoTip } from './InfoTip';

export const pauseLabels = { REQUESTED: '승인 대기', APPROVED: '승인 완료', ACTIVE: '휴회 중', ENDED: '휴회 종료', REJECTED: '거절', CANCELLED: '신청 취소' };
// 대상: MemberPausePanel()
// 달력으로 휴회 기간을 선택하고 실제 신청·취소·처리 결과를 조회합니다.
export function MemberPausePanel() {
  const [data, setData] = useState<PauseSummary>(), [error, setError] = useState(''), [message, setMessage] = useState(''), [busy, setBusy] = useState(false);
  const now = calendarToday(), [month, setMonth] = useState({ year: Number(now.slice(0, 4)), month: Number(now.slice(5, 7)) });
  const [from, setFrom] = useState(''), [until, setUntil] = useState('');
  const alive = useRef(true), pending = useRef(false), keys = useRef(new Map<string, string>());
  async function refresh() { try { const result = await authApi.pauses(); if (alive.current) { setData(result); setError(''); } } catch (e) { if (alive.current) setError(e instanceof Error ? e.message : '휴회 내역을 불러오지 못했어요.'); } }
  useEffect(() => { alive.current = true; void refresh(); return () => { alive.current = false; }; }, []);
  const today = data?.today ?? now, count = membershipTotalDays(from, until), year = from.slice(0, 4) || today.slice(0, 4);
  function choose(date: string) { setMessage(''); setError(''); if (date === from || date === until) { setFrom(''); setUntil(''); } else if (!from) { setFrom(date); setUntil(date); } else if (date < from) { setError('시작일 이후의 종료일을 선택해 주세요. 시작일을 바꾸려면 선택한 날짜를 다시 눌러 초기화해 주세요.'); } else { setUntil(date); } }
  async function submit() {
    if (pending.current || !count || count > 30) return; pending.current = true; setBusy(true); setError(''); setMessage('');
    const identity = from + ':' + until, key = keys.current.get(identity) ?? makeCommandKey(); keys.current.set(identity, key);
    try { await authApi.requestPause(from, until, key); keys.current.delete(identity); if (alive.current) { setMessage('휴회 신청을 접수했습니다. 관리자 승인 후 적용됩니다.'); setFrom(''); setUntil(''); } await refresh(); }
    catch (e) { if (e instanceof ApiError && e.status !== 0) keys.current.delete(identity); if (alive.current) setError(e instanceof Error ? e.message : '휴회를 신청하지 못했어요.'); } finally { pending.current = false; if (alive.current) setBusy(false); }
  }
  async function cancel(id: string, version: number) { if (pending.current) return; pending.current = true; setBusy(true); try { await authApi.cancelPause(id, version); await refresh(); } catch (e) { setError(e instanceof Error ? e.message : '신청을 취소하지 못했어요.'); } finally { pending.current = false; if (alive.current) setBusy(false); } }
  return <View style={{ gap: 18 }}>
    <View style={[ui.info, { zIndex: 3 }]}><View style={[ui.row, { justifyContent: 'flex-start', gap: 6 }]}><Text style={[ui.title, { flexShrink: 1 }]}>연 최대 한 달(30일) 휴회 신청 가능</Text><InfoTip text="휴회는 운동을 잠시 쉬는 동안 이용권 사용을 멈추는 기능이에요. 관리자 승인 후 적용되며, 승인된 일수만큼 시설 이용권 만료일이 늘어나요." /></View><Text style={ui.caption}>{year}년 신청·사용 {data?.usageByYear[year] ?? 0}일 / 30일</Text></View>
    {!data && !error && <ActivityIndicator color={colors.primary} />}
    <Text style={ui.body}>{from ? '종료일을 선택하거나 변경해 주세요. 선택한 시작일·종료일을 다시 누르면 초기화돼요.' : '달력에서 시작일, 종료일 순서로 눌러 주세요.'}</Text>
    <View style={ui.row}><Pressable accessibilityRole="button" accessibilityLabel="이전 달" disabled={busy || monthKey(month) <= today.slice(0, 7)} onPress={() => setMonth(previous => shiftMonth(previous, -1))} style={[ui.secondary, monthKey(month) <= today.slice(0, 7) && ui.disabled]}><Text style={ui.secondaryText}>‹</Text></Pressable><Text style={ui.title}>{month.year}년 {month.month}월</Text><Pressable accessibilityRole="button" accessibilityLabel="다음 달" disabled={busy || month.year >= 2100 && month.month === 12} onPress={() => setMonth(previous => shiftMonth(previous, 1))} style={ui.secondary}><Text style={ui.secondaryText}>›</Text></Pressable></View>
    <View style={{ flexDirection: 'row' }}>{['일', '월', '화', '수', '목', '금', '토'].map((name, index) => <Text key={name} style={[ui.caption, { width: '14.285714%', textAlign: 'center', color: index === 0 ? '#C13333' : index === 6 ? '#245FC0' : colors.ink }]}>{name}</Text>)}</View>
    <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>{calendarCells(month).map((cell, index) => {
      if (!cell.date) return <View key={cell.key} style={{ width: '14.285714%', height: 42 }} />;
      const date = cell.date, disabled = busy || !data || date <= today, selected = !!from && date >= from && date <= until;
      const requested = data?.requests.some(item => !['REJECTED', 'CANCELLED'].includes(item.status) && date >= item.from && date <= item.until);
      return <Pressable key={cell.key} accessibilityRole="button" accessibilityLabel={`${date}${requested ? ' 기존 휴회 신청' : ''}`} accessibilityState={{ selected, disabled }} disabled={disabled} onPress={() => choose(date)} style={{ width: '14.285714%', height: 42, alignItems: 'center', justifyContent: 'center', backgroundColor: selected ? colors.congestion : 'transparent', opacity: disabled ? 0.35 : 1, borderBottomWidth: requested ? 2 : 0, borderBottomColor: colors.primary }}><View style={{ width: 30, height: 30, borderRadius: 15, backgroundColor: date === today ? '#E63636' : 'transparent', alignItems: 'center', justifyContent: 'center' }}><Text style={[ui.body, { color: date === today ? 'white' : index % 7 === 0 ? '#C13333' : index % 7 === 6 ? '#245FC0' : colors.ink }]}>{cell.day}</Text></View></Pressable>;
    })}</View>
    <View style={{ flexDirection: 'row', gap: 12, flexWrap: 'wrap' }}><View style={[ui.row, { gap: 4 }]}><View style={{ width: 12, height: 12, borderRadius: 6, backgroundColor: '#E63636' }} /><Text style={ui.small}>오늘</Text></View></View>
    {!!count && <View style={ui.card}><Text style={ui.title}>{from} ~ {until}</Text><Text style={ui.number}>{count}일</Text></View>}
    <Pressable accessibilityRole="button" disabled={busy || !data || !count || count > 30} onPress={() => void submit()} style={[ui.button, (busy || !data || !count || count > 30) && ui.disabled]}><Text style={ui.buttonText}>{busy ? '처리 중…' : '휴회 신청'}</Text></Pressable>
    {!!count && count > 30 && <Text style={ui.link}>한 번에 최대 30일까지 선택해 주세요.</Text>}
    {!!error && <Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message && <Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
    <Text style={ui.title}>나의 휴회 내역</Text>
    {data?.requests.length === 0 && <Text style={ui.caption}>신청한 휴회가 없어요.</Text>}
    {data?.requests.map(item => <View key={item.id} style={ui.card}><Text style={[ui.badge, { alignSelf: 'flex-start', paddingHorizontal: 8, paddingVertical: 2, lineHeight: 18 }]}>{pauseLabels[item.status]}</Text><Text style={ui.body}>{item.from} ~ {item.until} · {item.days}일</Text>{!!item.reason && <View style={{ gap: 4 }}><Text style={ui.title}>{item.status === 'REJECTED' ? '거절 사유' : '처리 안내'}</Text><Text style={ui.body}>{item.reason}</Text></View>}{item.status === 'REQUESTED' && <Pressable accessibilityRole="button" disabled={busy} onPress={() => void cancel(item.id, item.version)} style={ui.secondary}><Text style={ui.secondaryText}>신청 취소</Text></Pressable>}</View>)}
  </View>;
}
