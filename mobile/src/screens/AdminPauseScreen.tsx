import {useEffect,useState} from 'react';
import {ActivityIndicator,Pressable,ScrollView,Text,TextInput,View} from 'react-native';
import {authApi} from '../api/client';
import type {PauseRequest} from '../api/authApi';
import {memberStyles as ui} from '../components/memberStyles';
import {pauseLabels} from '../components/MemberPausePanel';
import {colors} from '../theme/warmWellness';
export function AdminPauseScreen(){
  const [items,setItems]=useState<PauseRequest[]>([]),[loading,setLoading]=useState(true),[busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState('');
  const [reasons,setReasons]=useState<Record<string,string>>({});
  async function refresh(){try{setItems((await authApi.adminPauses()).requests);setError('');}catch(e){setError(e instanceof Error?e.message:'목록을 불러오지 못했어요.');}finally{setLoading(false);}}
  useEffect(()=>{void refresh();},[]);
  async function decide(item:PauseRequest,decision:'APPROVE'|'REJECT'){
    if(busy)return;setBusy(true);setError('');setMessage('');
    try{const result=await authApi.decidePause(item.id,item.version,decision,reasons[item.id]??'');setMessage(decision==='APPROVE'?`${result.extendedDays}일 휴회를 승인했습니다. 겹친 예약 ${result.cancelledBookings}건은 무차감 취소했습니다.`:'휴회 신청을 거절했습니다.');await refresh();}catch(e){setError(e instanceof Error?e.message:'처리하지 못했어요.');}finally{setBusy(false);}
  }
  return <ScrollView contentContainerStyle={{padding:24,gap:18}} keyboardShouldPersistTaps="handled"><Text accessibilityRole="header" style={[ui.title,{fontSize:22}]}>휴회 관리</Text><Text style={ui.body}>연 최대 30일 · 회원 신청 승인·거절</Text><Pressable accessibilityRole="button" disabled={busy} onPress={()=>void refresh()} style={ui.secondary}><Text style={ui.secondaryText}>새로고침</Text></Pressable>{loading&&<ActivityIndicator color={colors.primary}/>}{!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message&&<Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}{!loading&&!items.length&&<Text style={ui.body}>휴회 신청이 없습니다.</Text>}{items.map(item=><View key={item.id} style={ui.card}><View style={ui.row}><Text style={ui.title}>{item.name||'닉네임 설정 전'} · {item.phone}</Text><Text style={ui.badge}>{pauseLabels[item.status]}</Text></View><Text style={ui.body}>{item.from} ~ {item.until} · {item.days}일</Text>{!!item.reason&&<Text style={ui.caption}>{item.reason}</Text>}{item.status==='REQUESTED'&&<><TextInput accessibilityLabel={`${item.name} 휴회 처리 사유`} placeholder="처리 사유 (선택)" value={reasons[item.id]??''} onChangeText={value=>setReasons(previous=>({...previous,[item.id]:value}))} maxLength={500} editable={!busy} style={[ui.secondary,ui.body,{paddingHorizontal:14}]}/><View style={{flexDirection:'row',gap:10}}><Pressable accessibilityRole="button" disabled={busy} onPress={()=>void decide(item,'APPROVE')} style={ui.button}><Text style={ui.buttonText}>승인</Text></Pressable><Pressable accessibilityRole="button" disabled={busy} onPress={()=>void decide(item,'REJECT')} style={ui.secondary}><Text style={ui.secondaryText}>거절</Text></Pressable></View></>}</View>)}</ScrollView>;
}
