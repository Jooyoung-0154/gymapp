// 대상: filterPeople(), personPhone()
// 이름·부분 전화번호 비교와 표시용 전화번호 형식을 정리합니다.
export type SearchablePerson = { name: string; phone?: string };

/** 이름 일부와 하이픈·공백을 포함한 전체/부분 전화번호를 검색한다. */
export function filterPeople<T extends SearchablePerson>(people: T[], query: string): T[] {
  const text = query.trim().toLocaleLowerCase();
  if (!text) return people;
  const phone = text.replace(/[\s()-]/g, '');
  const isPhone = /^\d+$/.test(phone);
  return people.filter(person => person.name.toLocaleLowerCase().includes(text)
    || (isPhone && (person.phone ?? '').replace(/\D/g, '').includes(phone)));
}
export function personPhone(phone = '') { return phone.replace(/^(\d{3})(\d{4})(\d{4})$/, '$1-$2-$3'); }
