import {useEffect, useRef, useState} from 'react';
import {Pressable, Text, View} from 'react-native';
import jsQR from 'jsqr';
import {useForeground} from '../hooks/useForeground';
import {adminOperationsStyles as ui} from './adminOperationsStyles';
import type {EntryQrScannerProps} from './EntryQrScanner.types';

// 대상: EntryQrScanner()
// 브라우저 카메라 영상을 기기 안에서 해독하며 촬영 영상을 저장·업로드하지 않습니다.
export function EntryQrScanner({disabled, status, onScan}: EntryQrScannerProps) {
  const [started, setStarted] = useState(false), [ready, setReady] = useState(false);
  const [facing, setFacing] = useState<'environment' | 'user'>('environment');
  const [error, setError] = useState('');
  const video = useRef<HTMLVideoElement>(null);
  const current = useRef({disabled, onScan});
  current.current = {disabled, onScan};
  const foreground = useForeground();

  useEffect(() => {
    if (!started || !foreground) return;
    let disposed = false;
    let stream: MediaStream | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d', {willReadFrequently: true});
    const element = video.current;
    setReady(false);
    function fail(cause: unknown) {
      if (disposed) return;
      const name = cause instanceof Error ? cause.name : '';
      setError(name === 'NotAllowedError' ? '카메라 권한을 허용해 주세요. 차단했다면 주소창의 사이트 권한에서 카메라를 허용할 수 있어요.'
        : name === 'NotFoundError' ? '연결된 카메라가 없어요. 카메라를 연결하거나 QR 리더기·코드 입력을 이용해 주세요.'
        : name === 'NotReadableError' ? '다른 프로그램에서 카메라를 사용 중일 수 있어요. 카메라 사용을 종료한 뒤 다시 시도해 주세요.'
        : '카메라를 열지 못했어요. 카메라 연결과 브라우저 권한을 확인해 주세요.');
      setStarted(false);
    }
    // 대상: readFrame()
    // [처리 흐름] 최신 콜백·정지 상태를 참조해 인식 직후 중복 프레임의 추가 요청을 막습니다.
    function readFrame() {
      if (disposed || !element || !context) return;
      try {
        if (!current.current.disabled && element.readyState >= 2 && element.videoWidth && element.videoHeight) {
          const scale = Math.min(1, 960 / element.videoWidth);
          canvas.width = Math.round(element.videoWidth * scale);
          canvas.height = Math.round(element.videoHeight * scale);
          context.drawImage(element, 0, 0, canvas.width, canvas.height);
          const frame = context.getImageData(0, 0, canvas.width, canvas.height);
          const code = jsQR(frame.data, frame.width, frame.height, {inversionAttempts: 'attemptBoth'});
          if (code) current.current.onScan(code.data);
        }
        timer = setTimeout(readFrame, 180);
      } catch (cause) {fail(cause);}
    }
    if (!context || !element) {fail(new Error('Camera preview unavailable')); return;}
    void navigator.mediaDevices.getUserMedia({audio: false, video: {facingMode: {ideal: facing}, width: {ideal: 1280}, height: {ideal: 720}}})
      .then(async opened => {
        // [처리 흐름] 권한 대기 중 화면을 닫아도 늦게 열린 스트림은 즉시 해제합니다.
        if (disposed) {opened.getTracks().forEach(track => track.stop()); return;}
        stream = opened;
        element.srcObject = opened;
        await element.play();
        if (disposed) return;
        setReady(true); readFrame();
      }).catch(fail);
    return () => {
      disposed = true;
      clearTimeout(timer);
      stream?.getTracks().forEach(track => track.stop());
      element.srcObject = null;
      canvas.width = 0; canvas.height = 0;
    };
  }, [started, foreground, facing]);

  function start() {
    if (disabled) return;
    setError('');
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      setError('브라우저 카메라는 HTTPS 주소 또는 이 PC의 localhost에서 사용할 수 있어요. 휴대폰에서는 앱 또는 HTTPS 주소를 이용해 주세요.'); return;
    }
    setStarted(true);
  }
  return <View style={{gap: 12}}>
    {started && foreground ? <>
      <View style={{height: 320, borderRadius: 14, overflow: 'hidden', backgroundColor: '#1B1714', justifyContent: 'center', alignItems: 'center'}}>
        <video ref={video} autoPlay muted playsInline aria-label="회원 QR 스캔 카메라" style={{width: '100%', height: '100%', objectFit: 'cover'}} />
        <View pointerEvents="none" style={{position: 'absolute', width: 220, height: 220, borderWidth: 3, borderColor: '#FFFFFF', borderRadius: 16}} />
        {disabled && <View pointerEvents="none" style={{position: 'absolute', left: 0, right: 0, bottom: 0, padding: 18, backgroundColor: 'rgba(0,0,0,0.8)'}}><Text accessibilityLiveRegion="polite" style={{color: '#FFFFFF', fontSize: 18, lineHeight: 28, textAlign: 'center', fontWeight: '700'}}>{status || '출석 처리 결과를 확인하고 있어요.'}</Text></View>}
      </View>
      <Text style={ui.body}>{disabled ? status || '출석 처리 결과를 확인하고 있어요.' : ready ? '회원의 개인 QR을 사각형 안에 맞춰 주세요.' : '카메라 권한을 허용하면 스캔을 시작합니다.'}</Text>
      <View style={ui.row}>
        <Pressable accessibilityRole="button" disabled={disabled} onPress={() => setFacing(value => value === 'environment' ? 'user' : 'environment')} style={[ui.button, {flex: 1}, disabled && ui.disabled]}><Text style={ui.buttonText}>카메라 전환</Text></Pressable>
        <Pressable accessibilityRole="button" onPress={() => setStarted(false)} style={[ui.button, {flex: 1}]}><Text style={ui.buttonText}>카메라 끄기</Text></Pressable>
      </View>
    </> : <>
      <Text style={ui.body}>{!foreground && started ? '화면으로 돌아오면 카메라를 다시 켭니다.' : '카메라로 회원의 입장 QR을 읽어 출석을 인증합니다.'}</Text>
      <Pressable accessibilityRole="button" disabled={disabled} onPress={start} style={[ui.button, disabled && ui.disabled]}><Text style={ui.buttonText}>카메라 켜기</Text></Pressable>
    </>}
    {!!error && <Text accessibilityRole="alert" style={ui.error}>{error}</Text>}
    <Text style={ui.body}>촬영 영상은 기기 안에서만 사용하며 저장하거나 전송하지 않습니다.</Text>
  </View>;
}
