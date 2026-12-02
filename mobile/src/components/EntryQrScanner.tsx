import {useRef, useState} from 'react';
import {Linking, Pressable, StyleSheet, Text, View} from 'react-native';
import {CameraView, useCameraPermissions} from 'expo-camera';
import {useForeground} from '../hooks/useForeground';
import {adminOperationsStyles as ui} from './adminOperationsStyles';
import {colors} from '../theme/warmWellness';
import type {EntryQrScannerProps} from './EntryQrScanner.types';

// 대상: EntryQrScanner()
// 네이티브 기기의 카메라로 회원 QR을 읽고 인식한 문자열만 출석 처리에 전달합니다.
export function EntryQrScanner({disabled, status, onScan}: EntryQrScannerProps) {
  const [permission, requestPermission] = useCameraPermissions();
  const [started, setStarted] = useState(false), [requesting, setRequesting] = useState(false);
  const [facing, setFacing] = useState<'back' | 'front'>('back');
  const [error, setError] = useState('');
  const requestingRef = useRef(false);
  const foreground = useForeground();

  // 대상: start()
  // [기능] 명시적으로 버튼을 누를 때만 카메라 권한을 요청합니다. 마이크는 요청하지 않습니다.
  async function start() {
    if (disabled || requestingRef.current) return;
    requestingRef.current = true; setRequesting(true); setError('');
    try {
      const result = permission?.granted ? permission : await requestPermission();
      if (result.granted) setStarted(true);
      else setError('카메라 권한이 필요해요. 권한을 허용하거나 QR 리더기·코드 입력을 이용해 주세요.');
    } catch { setError('카메라를 열지 못했어요. 기기의 카메라 권한을 확인해 주세요.'); }
    finally { requestingRef.current = false; setRequesting(false); }
  }
  return <View style={{gap: 12}}>
    {started && foreground && permission?.granted && !error ? <>
      <View style={styles.preview}>
        <CameraView key={facing} style={StyleSheet.absoluteFill} facing={facing} mute barcodeScannerSettings={{barcodeTypes: ['qr']}}
          onBarcodeScanned={disabled ? undefined : event => onScan(event.data)}
          onMountError={() => {setStarted(false); setError('카메라를 사용할 수 없어요. 다른 카메라로 전환하거나 권한을 확인해 주세요.');}} />
        <View pointerEvents="none" style={styles.target} />
        {disabled && <View pointerEvents="none" style={styles.status}><Text accessibilityLiveRegion="polite" style={styles.statusText}>{status || '출석 처리 결과를 확인하고 있어요.'}</Text></View>}
      </View>
      <Text style={ui.body}>{disabled ? status || '출석 처리 결과를 확인하고 있어요.' : '회원의 개인 QR을 사각형 안에 맞춰 주세요.'}</Text>
      <View style={ui.row}>
        <Pressable accessibilityRole="button" disabled={disabled} onPress={() => setFacing(value => value === 'back' ? 'front' : 'back')} style={[ui.button, {flex: 1}, disabled && ui.disabled]}><Text style={ui.buttonText}>카메라 전환</Text></Pressable>
        <Pressable accessibilityRole="button" onPress={() => setStarted(false)} style={[ui.button, {flex: 1}]}><Text style={ui.buttonText}>카메라 끄기</Text></Pressable>
      </View>
    </> : <>
      <Text style={ui.body}>{!foreground && started ? '화면으로 돌아오면 카메라를 다시 켭니다.' : '카메라로 회원의 입장 QR을 읽어 출석을 인증합니다.'}</Text>
      <Pressable accessibilityRole="button" disabled={disabled || requesting} onPress={() => void start()} style={[ui.button, (disabled || requesting) && ui.disabled]}><Text style={ui.buttonText}>{requesting ? '카메라 준비 중…' : '카메라 켜기'}</Text></Pressable>
      {permission && !permission.granted && !permission.canAskAgain && <Pressable accessibilityRole="button" onPress={() => void Linking.openSettings()} style={ui.button}><Text style={ui.buttonText}>기기 권한 설정 열기</Text></Pressable>}
    </>}
    {!!error && <Text accessibilityRole="alert" style={ui.error}>{error}</Text>}
    <Text style={ui.body}>촬영 영상은 기기 안에서만 사용하며 저장하거나 전송하지 않습니다.</Text>
  </View>;
}
const styles = StyleSheet.create({
  preview: {width: '100%', height: 320, borderRadius: 14, overflow: 'hidden', backgroundColor: '#1B1714', alignItems: 'center', justifyContent: 'center'},
  target: {width: 220, height: 220, borderWidth: 3, borderColor: colors.onPrimary, borderRadius: 16},
  status: {position: 'absolute', left: 0, right: 0, bottom: 0, padding: 18, backgroundColor: 'rgba(0,0,0,0.8)'},
  statusText: {color: '#FFFFFF', fontSize: 18, lineHeight: 28, textAlign: 'center', fontWeight: '700'},
});
