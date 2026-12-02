import {useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Pressable,Switch,Text,View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError,makeCommandKey,type NotificationPreferences,type NotificationSettings} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';
const labels:Record<keyof NotificationSettings,string>={booking:'PT 예약·수업',membership:'이용권 만료',journal:'수업 일지 등록',reward:'출석 보상',pause:'휴회 처리 결과',trainer:'담당 트레이너 변경'};
// 대상: NotificationPreferencesPanel()
// 종류별 푸시 수신 설정을 조회하고 버전·명령키로 저장합니다. 알림함 기록은 항상 유지됩니다.
export function NotificationPreferencesPanel(){
 const {expireSession}=useAuth();const [value,setValue]=useState<NotificationPreferences|null>(null),[busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState(''),[revision,setRevision]=useState(0);const pending=useRef(false),keys=useRef(new Map<string,string>());
 useEffect(()=>{let alive=true;setValue(null);setError('');void authApi.notificationPreferences().then(v=>{if(alive)setValue(v);}).catch(e=>{if(alive){if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'설정을 불러오지 못했어요.');}});return()=>{alive=false;};},[revision,expireSession]);
 async function save(){if(!value||pending.current)return;pending.current=true;setBusy(true);setError('');setMessage('');const identity=JSON.stringify(value),key=keys.current.get(identity)??makeCommandKey();keys.current.set(identity,key);try{setValue(await authApi.saveNotificationPreferences(value,key));keys.current.delete(identity);setMessage('알림 설정을 저장했습니다.');}catch(e){if(e instanceof ApiError&&e.status>=400&&e.status<500)keys.current.delete(identity);if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'설정을 저장하지 못했어요.');}finally{pending.current=false;setBusy(false);}}
 return <View style={{gap:16}}><Text style={ui.caption}>푸시를 꺼도 알림함 기록은 유지돼요. 현재는 수신 설정을 저장하며 휴대폰 푸시 전송은 아직 연결 전입니다.</Text>
 {!value&&!error&&<ActivityIndicator color={colors.primary}/>}
 {value&&(Object.keys(labels) as (keyof NotificationSettings)[]).map(key=><View key={key} style={ui.row}><Text style={[ui.body,ui.fill]}>{labels[key]}</Text><Switch accessibilityLabel={labels[key]+' 푸시 알림'} value={value.settings[key]} disabled={busy} onValueChange={enabled=>{setValue(v=>v?{...v,settings:{...v.settings,[key]:enabled}}:v);setMessage('');}}/></View>)}
 {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message&&<Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
 <Pressable accessibilityRole="button" disabled={!value||busy} onPress={()=>void save()} style={[ui.button,(!value||busy)&&ui.disabled]}><Text style={ui.buttonText}>{busy?'저장 중…':'설정 저장'}</Text></Pressable>
 <Pressable accessibilityRole="button" disabled={busy} onPress={()=>setRevision(v=>v+1)} style={ui.secondary}><Text style={ui.secondaryText}>설정 다시 불러오기</Text></Pressable></View>;
}
