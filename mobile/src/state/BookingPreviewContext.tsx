import {saveAndRefreshBooking} from '../utils/bookingMutation';
// [목적] 예전 화면 이름은 유지하되 실제 서버 예약과 요청 재시도 상태를 공유합니다.
// 이름은 기존 화면 호환을 유지하지만, 값과 변경은 실제 PT API를 사용한다.
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import type { BookingCommand, BookingResult, BookingState } from '../utils/bookingPreview';
import { ApiError, type PtSlot } from '../api/authApi';
import { authApi } from '../api/client';
import { useAuth } from './AuthContext';
import { calendarToday } from '../utils/calendarToday';

// [정의] API 예약·횟수와 화면의 조회·변경 상태를 탭 사이에서 공유합니다.
type BookingContext = { state: BookingState; slots: PtSlot[]; trainerName: string; registered: boolean; loading: boolean; busy: boolean; error: string; month: string; setMonth: (month: string) => void; refresh: () => Promise<boolean>; change: (command: BookingCommand) => Promise<BookingResult> };
const Context = createContext<BookingContext | null>(null);
const empty = (): BookingState => ({ bookings: [], remaining: 0, held: 0, available: 0 });
export function BookingPreviewProvider({ children }: { children: ReactNode }) {
  const { account, expireSession } = useAuth();
  const [state, setState] = useState<BookingState>(empty);
  const [slots, setSlots] = useState<PtSlot[]>([]);
  const [trainerName, setTrainerName] = useState('담당 트레이너 미지정');
  const [registered, setRegistered] = useState(false);
  const [month, setMonth] = useState(calendarToday().slice(0, 7));
  const [loading, setLoading] = useState(true), [busy, setBusy] = useState(false), [error, setError] = useState('');
  const pending = useRef(false), generation = useRef(0);
  const keys = useRef(new Map<string, { key: string; slotId?: string; version: number }>());
  const enabled = account?.roles.includes('MEMBER') ?? false;
  // [기능] 마지막 조회의 응답만 적용해 이전 달의 응답이 현재 달을 덮지 않게 합니다.
  const refresh = useCallback(async () => {
    const run = ++generation.current;
    if (!enabled) { setState(empty()); setSlots([]); setRegistered(false); setLoading(false); return true; }
    setLoading(true);
    try {
      const result = await authApi.pt(month);
      if (run !== generation.current) return false;
      setState(result); setSlots(result.slots); setTrainerName(result.trainerName); setRegistered(result.registered); setError('');return true;
    } catch (e) {
      if (run !== generation.current) return false;
      setError(e instanceof Error ? e.message : '예약 정보를 불러오지 못했어요.'); setSlots([]);
      if (e instanceof ApiError && e.status === 401) expireSession();
      return false;
    } finally { if (run === generation.current) setLoading(false); }
  }, [month, enabled, expireSession]);
  useEffect(() => { void refresh(); const timer = setInterval(() => void refresh(), 60000); return () => { ++generation.current; clearInterval(timer); }; }, [refresh]);
  // [기능] 요청 중 중복 클릭을 막고 예약·변경·취소 후 서버의 최신 상태를 다시 조회합니다.
  async function change(command: BookingCommand): Promise<BookingResult> {
    if (pending.current) return { ok: false, message: '이전 예약 요청을 확인하고 있어요.' };
    const identity = JSON.stringify(command);
    const original = command.type === 'create' ? undefined : state.bookings.find(b => b.id === command.id);
    const slot = command.type === 'cancel' ? undefined : slots.find(s => s.date === command.date && s.time === command.time);
    let request = keys.current.get(identity);
    if (!request) { request = { key: 'pt-' + Date.now() + '-' + Math.random().toString(36).slice(2) + '-' + Math.random().toString(36).slice(2), slotId: slot?.id, version: original?.version ?? 0 }; keys.current.set(identity, request); }
    pending.current = true; setBusy(true);
    try {
      if (command.type !== 'cancel' && !request.slotId) return { ok: false, message: '공개된 시간을 다시 불러와 선택해 주세요.' };
      const result=await saveAndRefreshBooking({
        save:()=>command.type==='cancel'?authApi.cancelBooking(command.id,request!.version,request!.key):command.type==='move'?authApi.moveBooking(command.id,request!.slotId!,request!.version,request!.key):authApi.book(request!.slotId!,request!.key),
        apply:booking=>{keys.current.delete(identity);setState(previous=>({...previous,bookings:[booking,...previous.bookings.filter(item=>item.id!==booking.id)].sort((a,b)=>(b.date+b.time).localeCompare(a.date+a.time))}));},
        refresh,
      });
      if(!result.refreshed)setError('예약 처리는 저장되었습니다. 최신 목록과 횟수를 다시 불러와 주십시오.');
      return result;
    } catch (e) {
      // [처리 흐름] 응답 유실 재시도에는 같은 명령키를 사용해 서버의 중복 처리를 막습니다.
      if (e instanceof ApiError && e.status>=400&&e.status<500) keys.current.delete(identity);
      if (e instanceof ApiError && e.status === 401) expireSession();
      return { ok: false, message: e instanceof Error ? e.message : '예약 처리 결과를 확인하지 못했어요. 같은 내용으로 다시 시도해 주세요.' };
    } finally { pending.current = false; setBusy(false); }
  }
  return <Context.Provider value={{ state, slots, trainerName, registered, month, setMonth, loading, busy, error, refresh, change }}>{children}</Context.Provider>;
}
export function useBookingPreview() { const value = useContext(Context); if (!value) throw new Error('Booking provider is missing'); return value; }
