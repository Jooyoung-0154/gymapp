import {useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Pressable,ScrollView,Switch,Text,TextInput,View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError,makeCommandKey,type TrainerLesson} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {useNavigate} from '../navigation/router';
import {endTime} from '../utils/bookingPreview';
import {memberStyles as ui} from '../components/memberStyles';
import {colors} from '../theme/warmWellness';
// 대상: TrainerWorkspaceScreen()
// 트레이너가 직접 진행한 완료 수업의 일지를 웹·앱에서 작성합니다.
export function TrainerWorkspaceScreen(){
  const {account,logout,expireSession}=useAuth();const navigate=useNavigate();
  const [items,setItems]=useState<TrainerLesson[]>([]),[selected,setSelected]=useState<TrainerLesson|null>(null),[body,setBody]=useState(''),[attended,setAttended]=useState(false);
  const [busy,setBusy]=useState(false),[loading,setLoading]=useState(true),[error,setError]=useState(''),[message,setMessage]=useState('');
  const pending=useRef(false),keys=useRef(new Map<string,string>());
  // 대상: refresh()
  // [기능] 로그인한 트레이너의 종료 수업을 읽습니다. 작성 권한은 서버가 재검사합니다.
  async function refresh(){
    setLoading(true);
    try{setItems((await authApi.trainerLessons()).lessons);setError('');}
    catch(e){
      setItems([]);setSelected(null);
      if(e instanceof ApiError&&e.status===401)expireSession();
      else setError(e instanceof Error?e.message:'수업을 불러오지 못했어요.');
    }finally{setLoading(false);}
  }
  useEffect(()=>{void refresh();},[]);
  function edit(item:TrainerLesson){setSelected(item);setBody(item.journal);setAttended(item.attended);setError('');setMessage('');}
  // 대상: save()
  // [기능] 진행 확인·본문·버전을 전송하며 응답 유실 재시도에는 같은 명령키를 유지합니다.
  async function save(){
    if(pending.current||!selected||!attended||!body.trim())return;pending.current=true;setBusy(true);setError('');setMessage('');
    const identity=JSON.stringify({id:selected.id,version:selected.version,body}),key=keys.current.get(identity)??makeCommandKey();keys.current.set(identity,key);
    try{await authApi.saveTrainerJournal(selected.id,body,selected.version,attended,key);keys.current.delete(identity);setSelected(null);setMessage('수업 일지를 저장했습니다. 회원이 마이페이지에서 확인할 수 있어요.');await refresh();}
    catch(e){
      // [처리 흐름] 통신·서버 오류는 저장 여부가 불명확하므로 같은 명령키로 재확인합니다.
      if(e instanceof ApiError&&e.status>=400&&e.status<500)keys.current.delete(identity);
      if(e instanceof ApiError&&e.status===401){setItems([]);setSelected(null);expireSession();}
      else setError(e instanceof Error?e.message:'일지를 저장하지 못했어요.');
    }finally{pending.current=false;setBusy(false);}
  }
  async function signOut(){if(pending.current)return;pending.current=true;setBusy(true);try{await logout();navigate('/',{replace:true});}catch(e){setError(e instanceof Error?e.message:'로그아웃하지 못했어요.');}finally{pending.current=false;setBusy(false);}}
  return <ScrollView contentContainerStyle={{padding:24,gap:20,paddingBottom:40}} keyboardShouldPersistTaps="handled">
    <View style={[ui.row,{flexWrap:'wrap'}]}><View><Text accessibilityRole="header" style={[ui.title,{fontSize:22,lineHeight:32}]}>관리자 페이지 · PT 수업 일지</Text><Text style={ui.caption}>{account?.name} 트레이너</Text></View><View style={{flexDirection:'row',gap:8}}>{account?.roles.includes('OPERATOR')&&<Pressable disabled={busy} onPress={()=>navigate('/admin/members')} style={ui.secondary}><Text style={ui.secondaryText}>운영 관리</Text></Pressable>}<Pressable accessibilityRole="button" disabled={busy} onPress={()=>void signOut()} style={ui.secondary}><Text style={ui.secondaryText}>로그아웃</Text></Pressable></View></View>
    <View style={{flexDirection:'row',gap:8}}><Pressable accessibilityRole="button" onPress={()=>navigate('/notifications')} style={ui.secondary}><Text style={ui.secondaryText}>알림함</Text></Pressable><Pressable accessibilityRole="button" onPress={()=>navigate('/notification-settings')} style={ui.secondary}><Text style={ui.secondaryText}>알림 설정</Text></Pressable></View>
    <Pressable accessibilityRole="button" onPress={()=>navigate('/posts')} style={ui.secondary}><Text style={ui.secondaryText}>공지사항 보기</Text></Pressable>
    <Text style={ui.body}>본인이 담당해 완료한 PT 수업의 일지를 작성할 수 있어요.</Text>
    <Pressable accessibilityRole="button" disabled={busy||loading} onPress={()=>{setSelected(null);void refresh();}} style={[ui.secondary,{alignSelf:'flex-start'}]}><Text style={ui.secondaryText}>목록 새로고침</Text></Pressable>
    {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message&&<Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}{loading&&<ActivityIndicator color={colors.primary}/>}
    {selected?<View style={ui.card}><Text style={ui.title}>{selected.memberName} · {selected.date} {selected.time}–{endTime(selected.time,selected.durationMinutes)}</Text><TextInput accessibilityLabel="PT 수업 일지" value={body} onChangeText={setBody} editable={!busy} multiline maxLength={5000} placeholder="진행한 운동과 수업 내용을 작성해 주세요." style={[ui.body,{minHeight:220,textAlignVertical:'top',borderWidth:1,borderColor:colors.border,borderRadius:10,padding:14,backgroundColor:'#FFFFFF'}]}/><View style={[ui.row,{justifyContent:'flex-start',gap:10}]}><Switch accessibilityLabel="이 수업을 직접 진행했어요" value={attended} onValueChange={setAttended} disabled={busy}/><Text style={ui.body}>이 수업을 직접 진행했어요</Text></View><View style={{flexDirection:'row',gap:10}}><Pressable accessibilityRole="button" disabled={busy||!attended||!body.trim()} onPress={()=>void save()} style={[ui.button,(busy||!attended||!body.trim())&&ui.disabled]}><Text style={ui.buttonText}>{busy?'저장 중…':'일지 저장'}</Text></Pressable><Pressable accessibilityRole="button" disabled={busy} onPress={()=>setSelected(null)} style={ui.secondary}><Text style={ui.secondaryText}>목록으로</Text></Pressable></View></View>:items.map(item=><View key={item.id} style={ui.card}><View style={[ui.row,{flexWrap:'wrap'}]}><Text style={ui.title}>{item.memberName}</Text><Text style={ui.badge}>{item.version?'작성 완료':'작성 대기'}</Text></View><Text style={ui.body}>{item.date} {item.time}–{endTime(item.time,item.durationMinutes)}</Text>{!!item.journal&&<Text style={ui.body}>{item.journal}</Text>}{item.editable?<Pressable accessibilityRole="button" disabled={busy} onPress={()=>edit(item)} style={ui.secondary}><Text style={ui.secondaryText}>{item.version?'일지 수정':'일지 작성'}</Text></Pressable>:<Text style={ui.caption}>이 수업은 일지를 작성·수정할 수 없어요.</Text>}</View>)}
    {!loading&&!items.length&&!error&&<Text style={ui.body}>완료된 본인 PT 수업이 없습니다.</Text>}
  </ScrollView>;
}
