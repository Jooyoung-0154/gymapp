// 대상: EntryQrScannerProps
// 웹·네이티브 카메라 스캐너가 같은 출석 처리 함수를 호출하도록 공통 속성을 정의합니다.
export type EntryQrScannerProps = {disabled: boolean; status?: string; onScan: (token: string) => void};
