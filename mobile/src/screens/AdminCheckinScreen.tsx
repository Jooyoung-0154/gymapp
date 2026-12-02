import {useEffect, useRef, useState, type ComponentRef} from 'react';
import {ActivityIndicator, Pressable, ScrollView, Text, TextInput, View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError, makeCommandKey, type CheckinResult} from '../api/authApi';
import {createQrCheckinSession, type QrScanOutcome} from '../utils/qrCheckinSession';
import {EntryQrScanner} from '../components/EntryQrScanner';
import {adminOperationsStyles as ui} from '../components/adminOperationsStyles';
import {colors} from '../theme/warmWellness';
import {useAuth} from '../state/AuthContext';

// 대상: Phase
// [정의] 결과 불명 상태에서는 원래 출석 요청의 결과를 먼저 확인합니다.
type Phase = 'ready' | 'pending' | 'success' | 'rejected' | 'uncertain';
// 대상: AdminCheckinScreen()
// 운영자 세션에 연결된 카메라·QR 리더기로 실제 회원 출석을 인증합니다.
export function AdminCheckinScreen() {
  const {expireSession} = useAuth();
  const [deviceId, setDeviceId] = useState(''), [token, setToken] = useState('');
  const [mode, setMode] = useState<'camera' | 'reader'>('camera');
  const [registering, setRegistering] = useState(false), [phase, setPhase] = useState<Phase>('ready');
  const [error, setError] = useState('');
  const [result, setResult] = useState<CheckinResult | null>(null);
  const input = useRef<ComponentRef<typeof TextInput>>(null);
  const session = useRef<ReturnType<typeof createQrCheckinSession<CheckinResult>> | null>(null);
  const accepting = useRef(true), starting = useRef(false), submitting = useRef(false), mounted = useRef(true);
  const busy = registering || phase === 'pending';
  useEffect(() => {mounted.current = true; return () => {mounted.current = false;};}, []);
  useEffect(() => {if (deviceId && mode === 'reader' && phase === 'ready') input.current?.focus();}, [deviceId, mode, phase]);
  // [처리 흐름] 회원 이름을 포함한 결과는 5초 뒤 지우고 다음 회원의 새 QR을 받습니다.
  useEffect(() => {
    if (phase !== 'success') return;
    const timer = setTimeout(() => {setResult(null); setPhase('ready'); accepting.current = true;}, 5000);
    return () => clearTimeout(timer);
  }, [phase]);

  async function start() {
    if (starting.current) return;
    starting.current = true; setRegistering(true); setError('');
    try {
      const device = await authApi.registerScanner();
      if (!mounted.current) return;
      session.current = createQrCheckinSession(device.deviceId,
        request => authApi.checkin(request.deviceId, request.qrToken, request.key), makeCommandKey,
        cause => !(cause instanceof ApiError) || cause.status === 0 || cause.status >= 500);
      setDeviceId(device.deviceId);
    } catch (cause) {
      if (!mounted.current) return;
      if (cause instanceof ApiError && cause.status === 401) expireSession();
      setError(cause instanceof Error ? cause.message : '스캐너를 준비하지 못했어요.');
    } finally {starting.current = false; if (mounted.current) setRegistering(false);}
  }
  // 대상: scan()
  // [기능] 카메라와 키보드 입력을 같은 처리 경로로 연결하고 서버 응답으로만 성공을 확정합니다.
  async function scan(value: string, retry = false) {
    if (!session.current || submitting.current || (!retry && !accepting.current)) return;
    submitting.current = true; accepting.current = false; setPhase('pending'); setError(''); setResult(null);
    const outcome: QrScanOutcome<CheckinResult> = await (retry ? session.current.retry() : session.current.scan(value));
    submitting.current = false;
    if (!mounted.current) return;
    if (outcome.kind === 'accepted') {setResult(outcome.value); setToken(''); setPhase('success'); return;}
    if (outcome.kind === 'uncertain' || outcome.kind === 'blocked') {
      setPhase('uncertain'); setToken(''); setError('출석 처리 결과를 확인하지 못했어요. 아래 버튼으로 같은 요청의 결과를 다시 확인해 주세요.'); return;
    }
    if (outcome.kind === 'rejected') {
      const cause = outcome.error;
      if (cause instanceof ApiError && cause.status === 401) {expireSession(); return;}
      setPhase('rejected'); setToken(''); setError(cause instanceof Error ? cause.message : '출석 인증을 완료하지 못했어요. 새 QR을 확인해 주세요.'); return;
    }
    if (outcome.kind === 'invalid') {setPhase('rejected'); setError('Test Gym App의 입장 QR이 아니에요. 회원의 개인 QR을 보여 주세요.'); return;}
    setPhase('ready'); accepting.current = true;
  }
  function next() {setError(''); setToken(''); setPhase('ready'); accepting.current = true;}

  return <ScrollView style={ui.page} contentContainerStyle={ui.content} keyboardShouldPersistTaps="handled">
    <Text accessibilityRole="header" style={ui.title}>QR 출석 인증</Text>
    <Text style={ui.body}>회원은 홈에서 입장용 개인 QR을 열고, 운영자는 이 화면에서 카메라나 QR 리더기로 읽어 주세요.</Text>
    {!deviceId ? <View style={ui.card}>
      <Text style={ui.label}>이 기기를 출석 인증 스캐너로 사용합니다.</Text>
      <Pressable accessibilityRole="button" disabled={busy} onPress={() => void start()} style={[ui.button, busy && ui.disabled]}><Text style={ui.buttonText}>{registering ? '준비 중…' : '출석 인증 시작'}</Text></Pressable>
    </View> : <>
      <View style={ui.row}>{([{key: 'camera', label: '카메라 스캔'}, {key: 'reader', label: 'QR 리더기·코드 입력'}] as const).map(item => <Pressable key={item.key} accessibilityRole="tab" accessibilityState={{selected: mode === item.key, disabled: busy || phase === 'uncertain'}} disabled={busy || phase === 'uncertain'} onPress={() => setMode(item.key)} style={[ui.button, {flex: 1, minWidth: 160, borderWidth: 1, borderColor: colors.primary, backgroundColor: mode === item.key ? colors.primary : colors.card}, (busy || phase === 'uncertain') && ui.disabled]}><Text style={[ui.buttonText, mode !== item.key && {color: colors.primary}]}>{item.label}</Text></Pressable>)}</View>
      <View style={ui.card}>
        <Text style={ui.label}>출석 인증 준비 완료</Text>
        {mode === 'camera' ? <EntryQrScanner disabled={phase !== 'ready'} status={phase === 'success' && result ? `${result.memberName || '회원'}님 · ${result.duplicate ? '이미 출석 확인됨' : '출석 인증 완료'}` : phase === 'rejected' ? '인증할 수 없어요. 아래 안내를 확인해 주세요.' : phase === 'uncertain' ? '처리 결과를 다시 확인해 주세요.' : undefined} onScan={value => void scan(value)} /> : <>
          <TextInput ref={input} accessibilityLabel="입장 QR 코드 입력" value={token} onChangeText={setToken} placeholder="QR 리더기로 스캔하거나 코드 붙여넣기" editable={phase === 'ready'} autoCapitalize="none" autoCorrect={false} selectTextOnFocus onSubmitEditing={() => void scan(token)} style={ui.input} />
          <Pressable accessibilityRole="button" disabled={phase !== 'ready'} onPress={() => void scan(token)} style={[ui.button, phase !== 'ready' && ui.disabled]}><Text style={ui.buttonText}>출석 인증</Text></Pressable>
        </>}
      </View>
    </>}
    {phase === 'pending' && <View style={ui.row}><ActivityIndicator color={colors.primary} /><Text accessibilityLiveRegion="polite" style={ui.body}>출석을 확인하고 있어요…</Text></View>}
    {!!error && <Text accessibilityRole="alert" style={ui.error}>{error}</Text>}
    {phase === 'uncertain' && <Pressable accessibilityRole="button" disabled={busy} onPress={() => void scan('', true)} style={ui.button}><Text style={ui.buttonText}>처리 결과 다시 확인</Text></Pressable>}
    {phase === 'rejected' && <Pressable accessibilityRole="button" onPress={next} style={ui.button}><Text style={ui.buttonText}>새 QR 스캔하기</Text></Pressable>}
    {result && <View style={ui.success}>
      <Text accessibilityLiveRegion="polite" style={ui.successText}>{result.memberName || '회원'}님 · {result.duplicate ? '이미 출석이 확인됐어요' : '출석 인증 완료'}</Text>
      <Text style={ui.body}>{result.attendanceDate} · {result.admissionKind === 'PT_ONLY' ? 'PT 전용 입장' : '시설 이용권 입장'}</Text>
      <Text style={ui.body}>5초 뒤 결과를 지우고 다음 회원을 기다립니다.</Text>
    </View>}
    <Text style={ui.body}>만료·사용 완료된 QR, 정지 회원, 휴회 기간과 운영시간 밖의 입장은 인증되지 않습니다.</Text>
  </ScrollView>;
}
