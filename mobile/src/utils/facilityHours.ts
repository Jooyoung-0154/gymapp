// 대상: bulkFacilityHours(), validFacilityHours(), commonFacilityHours()
// 공통 운영시간을 근무 요일에 적용하고 24시간·자정 이후 종료를 계산합니다.
import type { OpeningHours } from '../api/authApi';

export function bulkFacilityHours(hours: OpeningHours[], common: Pick<OpeningHours, 'opensAt' | 'closesAt' | 'overnight'>): OpeningHours[] {
  return hours.map(day => day.closed ? {...day, opensAt: '', closesAt: '', overnight: false} : {...day, ...common});
}
export function validFacilityHours(opensAt: string, closesAt: string, overnight: boolean): boolean {
  const valid = /^([01]\d|2[0-3]):[0-5]\d$/;
  if(!valid.test(opensAt) || !valid.test(closesAt)) return false;
  const minutes = (value: string) => Number(value.slice(0,2))*60 + Number(value.slice(3));
  const duration = minutes(closesAt)-minutes(opensAt)+(overnight ? 1440 : 0);
  return duration>0 && duration<=1440;
}

export function commonFacilityHours(opensAt: string, closesAt: string, allDay: boolean): Pick<OpeningHours, 'opensAt' | 'closesAt' | 'overnight'> {
  return allDay ? {opensAt: '00:00', closesAt: '00:00', overnight: true} : {opensAt, closesAt, overnight: closesAt < opensAt};
}
