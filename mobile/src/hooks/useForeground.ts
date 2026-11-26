// [목적] 앱·브라우저가 보일 때만 QR과 카메라를 활성화합니다.
import {useEffect, useState} from 'react';
import {AppState} from 'react-native';

export function useForeground() {
  const visible = () => AppState.currentState !== 'background' && AppState.currentState !== 'inactive'
    && (typeof document === 'undefined' || document.visibilityState !== 'hidden');
  const [foreground, setForeground] = useState(visible);
  useEffect(() => {
    const update = () => setForeground(visible());
    const app = AppState.addEventListener('change', update);
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', update);
    return () => {
      app.remove();
      if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', update);
    };
  }, []);
  return foreground;
}
