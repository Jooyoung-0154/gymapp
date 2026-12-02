// 대상: applyBulkSchedule(), scheduleForDate()
// 일괄 설정을 요일별로 복사하고 선택 날짜에 적용할 기본 설정을 찾습니다.
import type { TrainerScheduleDay } from '../api/authApi';

export function applyWorkingHours(days: TrainerScheduleDay[], startsAt: string, endsAt: string): TrainerScheduleDay[] {
  return days.map(day => day.off ? {...day} : {...day, startsAt, endsAt});
}
export function normalizeScheduleDay(day: TrainerScheduleDay): TrainerScheduleDay {
  const breaks = day.breaks ?? (day.breakEnabled ? [{startsAt: day.breakStartsAt ?? '', endsAt: day.breakEndsAt ?? ''}] : []);
  return {weekday: day.weekday, off: day.off, startsAt: day.startsAt, endsAt: day.endsAt, durationMinutes: day.durationMinutes, breaks: breaks.map(item => ({...item}))};
}
export function applyBulkSchedule(days: TrainerScheduleDay[], common: TrainerScheduleDay): TrainerScheduleDay[] {
  return days.map(day => day.off ? normalizeScheduleDay(day) : normalizeScheduleDay({...common, weekday: day.weekday, off: false}));
}
export function scheduleForDate(days: TrainerScheduleDay[], date: string): TrainerScheduleDay | undefined {
  const weekday = new Date(`${date}T00:00:00Z`).getUTCDay() || 7;
  const day = days.find(item => item.weekday === weekday);
  return day ? normalizeScheduleDay(day) : undefined;
}
