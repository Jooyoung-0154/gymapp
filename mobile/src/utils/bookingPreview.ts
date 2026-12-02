// 대상: PreviewBooking, availableCredits(), canChange(), cancellationKind()
// 실제 예약 응답의 공통 타입·날짜 표시·예약 가능 횟수·24시간 취소 경계를 계산합니다. 예약 저장·최종 검증은 서버가 담당합니다.
// 대상: PreviewBooking
// [정의] PreviewBooking은 PT 예약 한 건을 표현하는 응답 데이터 타입입니다.
// [구성] id는 예약 ID, date는 예약 날짜, time은 시작 시간, status는 예약 상태, journal은 생략 가능한 수업 일지입니다.
// [목적] PreviewBooking.status는 scheduled·completed·cancelled·late_cancelled 중 하나입니다.
export type PreviewBooking = {
  id: string; date: string; time: string; durationMinutes?: number;
  status: 'scheduled' | 'completed' | 'cancelled' | 'late_cancelled';
  journal?: string; charged?: boolean; version?: number; slotId?: string; trainerName?: string;
};
// 대상: BookingState
// [정의] BookingState는 앱이 공유하는 예약 조회 상태 타입입니다.
// [정의] bookings는 예약 배열, remaining은 잔여 PT 횟수, held는 현재 예약 횟수, available은 추가 예약 가능 횟수입니다.
// [처리 흐름] API가 계산한 횟수를 우선 사용하고 값이 없는 경우에만 예약 목록으로 보완합니다.
export type BookingState = { bookings: PreviewBooking[]; remaining: number; held?: number; available?: number; serverTime?: string };
// 대상: BookingCommand
// [정의] BookingCommand는 예약을 변경할 명령을 정의하는 유니온 타입입니다.
// [구성] create 명령은 date·time, move 명령은 id·date·time, cancel 명령은 id를 가집니다.
// [목적] BookingCommand.type 값에 따라 필요한 필드가 달라져 잘못된 명령 조합을 타입 검사로 제한합니다.
export type BookingCommand = { type: 'create'; date: string; time: string } | { type: 'move'; id: string; date: string; time: string } | { type: 'cancel'; id: string };
// 대상: BookingResult
// [정의] BookingResult는 예약 명령의 성공 또는 실패 결과 타입입니다.
// [정의] ok가 true이면 서버가 저장한 booking, false이면 message를 가집니다.
// [목적] 호출 화면은 BookingResult.ok로 성공 여부를 확인한 후 해당 결과의 필드에 접근합니다.
export type BookingResult = { ok: true; booking: PreviewBooking; refreshed?: boolean } | { ok: false; message: string };
// 대상: heldCredits()
// [기능] heldCredits 함수: 예정 예약과 늦은 취소가 잡고 있는 횟수를 셉니다.
export function heldCredits(state: BookingState): number { return state.held ?? state.bookings.filter(b => b.status === 'scheduled' || b.status === 'late_cancelled').length; }
// 대상: availableCredits()
// [기능] availableCredits 함수: 실제 잔여 횟수에서 예약으로 묶인 횟수를 빼 추가 예약 가능 횟수를 계산합니다.
export function availableCredits(state: BookingState): number { return state.available ?? state.remaining - heldCredits(state); }
// 대상: startsAt()
// [기능] startsAt 함수: 예약 날짜와 시간을 한국 표준시로 해석해 비교용 밀리초로 변환합니다.
export function startsAt(booking: Pick<PreviewBooking, 'date' | 'time'>): number { return Date.parse(`${booking.date}T${booking.time}:00+09:00`); }
// 대상: endTime()
// [기능] endTime 함수: 서버가 알려 준 수업 길이(기본 60분)를 사용해 종료 시각 문자열을 만듭니다.
export function endTime(time: string, durationMinutes = 60): string { const minutes = Number(time.slice(0, 2)) * 60 + Number(time.slice(3)) + durationMinutes; return `${String(Math.floor(minutes / 60) % 24).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`; }
// 대상: dateLabel()
// [기능] dateLabel 함수: 날짜를 월.일(요일) 표시로 변환합니다.
export function dateLabel(date: string): string {
  const [year, month, day] = date.split('-').map(Number);
  const weekday = ['일', '월', '화', '수', '목', '금', '토'][new Date(Date.UTC(year, month - 1, day)).getUTCDay()];
  return `${month}.${String(day).padStart(2, '0')}(${weekday})`;
}
// 대상: canChange()
// [기능] canChange 함수: 예약 상태가 예정이며 시작까지 24시간 이상 남았는지 확인합니다.
export function canChange(booking: PreviewBooking, now = new Date().toISOString()): boolean { return booking.status === 'scheduled' && startsAt(booking) - Date.parse(now) >= 24 * 60 * 60 * 1000; }
// 대상: cancellationKind()
// [기능] cancellationKind 함수: 취소 불가·기한 내 취소·늦은 취소를 기준 시각으로 구분합니다.
export function cancellationKind(booking: PreviewBooking, now = new Date().toISOString()): 'on_time' | 'late' | 'unavailable' {
  if (booking.status !== 'scheduled' || startsAt(booking) <= Date.parse(now)) return 'unavailable';
  return canChange(booking, now) ? 'on_time' : 'late';
}
