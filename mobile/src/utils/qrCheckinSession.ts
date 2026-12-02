// 대상: QrCheckinRequest
// [정의] QR 원문·명령키는 메모리에만 보관하며 저장소·주소·로그로 내보내지 않습니다.
export type QrCheckinRequest = {deviceId: string; qrToken: string; key: string};
export type QrScanOutcome<T> =
  | {kind: 'ignored' | 'invalid' | 'blocked'}
  | {kind: 'accepted'; value: T}
  | {kind: 'rejected'; error: unknown}
  | {kind: 'uncertain'};

// 대상: createQrCheckinSession()
// 한 입장 스캐너의 중복 인식과 응답 유실 재시도를 관리합니다.
// 대상: createQrCheckinSession()
// [기능] 카메라·키보드 리더기의 요청을 직렬화하고 결과 불명 시 같은 명령만 재전송합니다.
export function createQrCheckinSession<T extends {accepted: boolean}>(
  deviceId: string,
  send: (request: QrCheckinRequest) => Promise<T>,
  makeKey: () => string,
  retryable: (error: unknown) => boolean,
) {
  let pending = false;
  let operation: QrCheckinRequest | null = null;
  let lastProcessed = '';

  // 대상: scan()
  // 동시에 들어온 프레임을 건너뛰고 이전 요청의 결과가 불확실하면 원래 QR로만 다시 시도합니다.
  async function scan(raw: string): Promise<QrScanOutcome<T>> {
    if (pending) return {kind: 'ignored'};
    const token = raw.trim();
    if (!/^gymqr:[A-Za-z0-9_-]{43}$/.test(token)) return {kind: 'invalid'};
    if (operation && operation.qrToken !== token) return {kind: 'blocked'};
    if (!operation && lastProcessed === token) return {kind: 'ignored'};
    operation ??= {deviceId, qrToken: token, key: makeKey()};
    pending = true;
    try {
      const value = await send(operation);
      // 대상: if (!value.accepted)
      // 서버가 입장 성공을 확인하기 전까지 원래 QR과 요청 키를 유지합니다.
      if (!value.accepted) return {kind: 'uncertain'};
      lastProcessed = token;
      operation = null;
      return {kind: 'accepted', value};
    } catch (error) {
      if (retryable(error)) return {kind: 'uncertain'};
      lastProcessed = token;
      operation = null;
      return {kind: 'rejected', error};
    } finally { pending = false; }
  }
  return {
    scan,
    // 대상: retry()
    // 원래 QR·기기·요청 키로 저장 결과를 다시 확인합니다.
    retry: () => operation ? scan(operation.qrToken) : Promise.resolve<QrScanOutcome<T>>({kind: 'ignored'}),
  };
}
