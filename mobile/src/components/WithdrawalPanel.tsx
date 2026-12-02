import {useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Pressable,Text,TextInput,View} from 'react-native';
import {ApiError,makeCommandKey,type WithdrawalPreview} from '../api/authApi';
import {authApi} from '../api/client';
import {useAuth} from '../state/AuthContext';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';

// 대상: WithdrawalPanel()
// 본인 재인증·잔여 계약 정산 안내·최종 확인 후 회원 탈퇴를 접수합니다.
export function WithdrawalPanel({onBusyChange}:{onBusyChange:(busy:boolean)=>void}){
  const {requestWithdrawal,expireSession}=useAuth();
  const [data,setData]=useState<WithdrawalPreview|null>(null),[loading,setLoading]=useState(true);
  const [password,setPassword]=useState(''),[agreed,setAgreed]=useState(false),[confirming,setConfirming]=useState(false);
  const [busy,setBusy]=useState(false),[error,setError]=useState('');
  const mounted=useRef(true),pending=useRef(false),key=useRef(makeCommandKey());
  async function load(){
    setLoading(true);setError('');setData(null);setConfirming(false);key.current=makeCommandKey();
    try{const value=await authApi.withdrawalPreview();if(mounted.current)setData(value);}
    catch(e){if(mounted.current){if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'탈퇴 안내를 불러오지 못했어요.');}}
    finally{if(mounted.current)setLoading(false);}
  }
  useEffect(()=>{mounted.current=true;void load();return()=>{mounted.current=false;};},[]);
  async function submit(){
    if(pending.current||!data||!password||!agreed||!confirming)return;
    pending.current=true;setBusy(true);onBusyChange(true);setError('');
    // [처리 흐름] 결과가 불확실한 연결 오류는 같은 요청 키로 재시도합니다. 접수증은 로그인 없이 다시 조회하지 않습니다.
    try{await requestWithdrawal(password,data.version,key.current);}
    catch(e){if(mounted.current){if(e instanceof ApiError&&e.status===401)expireSession();else{if(e instanceof ApiError&&e.status!==0)key.current=makeCommandKey();setError(e instanceof Error?e.message:'탈퇴를 접수하지 못했어요.');}}}
    finally{pending.current=false;if(mounted.current){setBusy(false);onBusyChange(false);}}
  }
  const destructive=[ui.secondary,{borderRadius:6,borderColor:'#C62828',backgroundColor:colors.card}];
  return <View style={{gap:14}}>
    {loading&&<ActivityIndicator accessibilityLabel="탈퇴 영향 조회 중" color={colors.primary}/>}
    {data&&<>
      <View style={ui.info}>
        <Text style={ui.title}>탈퇴 전 확인해 주세요.</Text>
        <Text style={ui.body}>시설 이용권 잔여 {data.facilityDays}일</Text>
        <Text style={ui.body}>PT 실제 잔여 {data.ptRemaining}회 · 현재 예약 횟수 {data.ptHeld}회</Text>
        <Text style={ui.body}>진행 중인 예약 {data.bookings}건 · 승인 대기 휴회 {data.pendingPauses}건</Text>
      </View>
      <Text style={ui.body}>탈퇴하면 모든 기기에서 로그아웃되고 회원앱·QR 입장을 이용할 수 없어요.</Text>
      <Text style={ui.caption}>탈퇴는 환불이나 남은 계약 포기 동의가 아니에요. 예약·이용권은 자동 취소되지 않으며 정산은 데스크에 별도로 문의해 주세요.</Text>
      <Text style={ui.caption}>개인정보 파기 요청도 함께 접수해요. 탈퇴 접수와 개인정보 파기 완료는 구분돼요.</Text>
      {!confirming?<>
        <Text style={ui.title}>현재 비밀번호</Text>
        <TextInput accessibilityLabel="탈퇴 확인용 현재 비밀번호" value={password} onChangeText={value=>{setPassword(value);key.current=makeCommandKey();setError('');}} secureTextEntry autoComplete="current-password" autoCapitalize="none" autoCorrect={false} maxLength={256} editable={!busy} style={[ui.body,{padding:12,borderWidth:1,borderColor:colors.border,borderRadius:8,backgroundColor:colors.card}]}/>
        <Pressable accessibilityRole="checkbox" accessibilityState={{checked:agreed}} onPress={()=>setAgreed(value=>!value)} style={[ui.secondary,{flexDirection:'row',gap:8,borderRadius:8,alignItems:'flex-start'}]}><Text style={ui.body}>{agreed?'☑':'☐'}</Text><Text style={[ui.body,{flex:1}]}>이용 중단과 정산 별도 안내를 확인했어요.</Text></Pressable>
        <Pressable accessibilityRole="button" disabled={!password||!agreed} onPress={()=>{setConfirming(true);setError('');}} style={[destructive,(!password||!agreed)&&ui.disabled]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>탈퇴 신청</Text></Pressable>
      </>:<>
        <Text style={ui.title}>회원 탈퇴를 접수할까요?</Text>
        <Pressable accessibilityRole="button" disabled={busy} onPress={()=>void submit()} style={[destructive,busy&&ui.disabled]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>{busy?'접수 중…':'탈퇴 접수'}</Text></Pressable>
        <Pressable accessibilityRole="button" disabled={busy} onPress={()=>setConfirming(false)} style={ui.secondary}><Text style={ui.secondaryText}>돌아가기</Text></Pressable>
      </>}
    </>}
    {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
    {!loading&&!busy&&<Pressable accessibilityRole="button" onPress={()=>void load()} style={ui.secondary}><Text style={ui.secondaryText}>이용 현황 다시 확인</Text></Pressable>}
  </View>;
}

// 대상: WithdrawalReceiptScreen()
// [기능] 인증이 회수된 뒤에는 개인정보 없는 접수증만 표시합니다. 파기 완료로 안내하지 않습니다.
export function WithdrawalReceiptScreen(){
  const {withdrawalReceipt:receipt,clearWithdrawalReceipt}=useAuth();
  if(!receipt)return null;
  return <View style={{flex:1,justifyContent:'center',padding:24,gap:18}}>
    <Text accessibilityRole="header" style={[ui.title,{fontSize:22}]}>탈퇴가 접수됐어요.</Text>
    <View style={ui.card}><Text selectable style={ui.title}>접수번호 {receipt.requestId}</Text><Text style={ui.caption}>{new Date(receipt.requestedAt).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'})}</Text></View>
    <Text style={ui.body}>로그인과 QR 입장이 중지됐어요. 개인정보 파기 요청도 함께 접수됐으며 아직 파기 완료를 뜻하지 않아요.</Text>
    <Text style={ui.caption}>접수번호를 보관해 주세요. 남은 계약·예약·환불과 처리 상황은 이 번호로 데스크에 문의해 주세요.</Text>
    <Pressable accessibilityRole="button" onPress={clearWithdrawalReceipt} style={ui.button}><Text style={ui.buttonText}>로그인 화면으로</Text></Pressable>
  </View>;
}
