import {useAdmin} from '../state/AdminContext';
import {useEffect,useRef,useState,type ComponentProps} from 'react';
import {ActivityIndicator,Modal,Pressable,ScrollView,Text,TextInput,View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError,makeCommandKey,type PauseRequest} from '../api/authApi';
import {memberStyles as ui} from '../components/memberStyles';
import {pauseLabels} from '../components/MemberPausePanel';
import {colors} from '../theme/warmWellness';
// 대상: AdminPauseScreen()
// 휴회 연간 현황·개별 승인·사유 있는 거절·조건부 일괄 승인을 제공합니다.
export function AdminPauseScreen(){
  const {updatePauseCount}=useAdmin();
  const [items,setItems]=useState<PauseRequest[]>([]),[loading,setLoading]=useState(true),[busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState('');
  const [rejection,setRejection]=useState<PauseRequest|null>(null),[rejectReason,setRejectReason]=useState('');
  const [deleting,setDeleting]=useState<PauseRequest[]|null>(null);
  const [batch,setBatch]=useState<PauseRequest[]|null>(null);const pending=useRef(false),keys=useRef(new Map<string,string>());
  async function refresh(){setLoading(true);try{const result=await authApi.adminPauses();setItems(result.requests);updatePauseCount(result.requests);setError('');}catch(e){setError(e instanceof Error?e.message:'목록을 불러오지 못했어요.');}finally{setLoading(false);}}
  useEffect(()=>{void refresh();},[]);
  async function decide(item:PauseRequest,decision:'APPROVE'|'REJECT',reason=''){
    if(pending.current)return;pending.current=true;setBusy(true);setError('');setMessage('');
    try{const result=await authApi.decidePause(item.id,item.version,decision,reason);if(decision==='REJECT'){setRejection(null);setRejectReason('');}setMessage(decision==='APPROVE'?`${result.extendedDays}일 휴회를 승인했습니다. 겹친 예약 ${result.cancelledBookings}건은 무차감 취소했습니다.`:'휴회 신청을 거절했습니다.');await refresh();}catch(e){setError(e instanceof Error?e.message:'처리하지 못했어요.');}finally{pending.current=false;setBusy(false);}
  }
  async function approveBatch(){
    if(pending.current||!batch?.length)return;pending.current=true;setBusy(true);setError('');setMessage('');
    const targets=batch.map(item=>({id:item.id,version:item.version})),identity=JSON.stringify(targets),key=keys.current.get(identity)??makeCommandKey();keys.current.set(identity,key);
    try{const result=await authApi.approvePauses(targets,key);keys.current.delete(identity);setBatch(null);setMessage(`${result.approvedCount}건을 일괄 승인했습니다. 겹친 예약 ${result.cancelledBookings}건은 무차감 취소했습니다.`);await refresh();}
    catch(e){if(e instanceof ApiError&&e.status!==0)keys.current.delete(identity);setError(e instanceof Error?e.message:'일괄 승인하지 못했어요.');}finally{pending.current=false;setBusy(false);}
  }
  // 대상: deleteProcessed()
  // [기능] 관리자 목록에서만 삭제하며 승인된 이용권 연장과 회원의 휴회 사용 이력은 유지합니다.
  async function deleteProcessed(){
    if(pending.current||!deleting?.length)return;pending.current=true;setBusy(true);setError('');setMessage('');
    const targets=deleting.map(item=>({id:item.id,version:item.version})),identity='delete:'+JSON.stringify(targets),key=keys.current.get(identity)??makeCommandKey();keys.current.set(identity,key);
    try{const result=await authApi.deleteProcessedPauses(targets,key);keys.current.delete(identity);setDeleting(null);setMessage(`처리 완료 신청 ${result.deletedCount}건을 관리자 목록에서 삭제했습니다.`);await refresh();}
    catch(e){if(e instanceof ApiError&&e.status!==0)keys.current.delete(identity);setError(e instanceof Error?e.message:'삭제하지 못했어요.');}finally{pending.current=false;setBusy(false);}
  }
  // 대상: requestedPeriod()
  // [기능] 신청 기간을 강조하고 누적 현황은 배경 없는 작은 보조 문구로 표시합니다.
  function requestedPeriod(item:PauseRequest){return <View style={{padding:16,gap:4,borderRadius:10,backgroundColor:colors.congestion}}><Text style={ui.body}>{item.from} ~ {item.until}</Text><Text style={ui.body}>신청 {item.days}일</Text></View>;}
  function usage(item:PauseRequest){return item.annualUsage?.map(year=><View key={year.year} style={{gap:3}}>{(item.annualUsage?.length??0)>1&&<Text style={ui.caption}>{year.year}년</Text>}<View style={{flexDirection:'row',flexWrap:'wrap',columnGap:16,rowGap:3}}><Text style={ui.caption}>승인 대기일 {year.pendingDays}일</Text><Text style={ui.caption}>누적 사용일 {year.usedDays}/30일</Text><Text style={ui.caption}>누적 신청일 {year.totalDays}/30일</Text></View></View>);}
  const completed=items.filter(item=>item.status!=='REQUESTED');
  const visible=items.filter(item=>item.status==='REQUESTED');
  const eligible=items.filter(item=>item.status==='REQUESTED'&&item.bulkEligible).slice(0,100);
  return <><ScrollView contentContainerStyle={{padding:24,gap:18}} keyboardShouldPersistTaps="handled">
    <Text accessibilityRole="header" style={[ui.title,{fontSize:22}]}>휴회 관리</Text>
    <View style={{gap:8}}><View style={{flexDirection:'row',alignItems:'center',justifyContent:'space-between',gap:12,flexWrap:'wrap'}}>
      <View style={{flexDirection:'row',alignItems:'center',gap:10,flexWrap:'wrap'}}>
        <HoverButton accessibilityRole="button" disabled={busy||loading||!eligible.length} hoverColor="#1A4C90" onPress={()=>{setBatch(eligible);setError('');}} style={[ui.button,{backgroundColor:'#2463B5',borderRadius:4,minHeight:44,paddingVertical:10},(busy||loading||!eligible.length)&&ui.disabled]}><Text style={ui.buttonText}>일괄 승인</Text></HoverButton>
        <HoverButton accessibilityRole="button" accessibilityLabel="처리된 휴회 신청 삭제" disabled={busy||loading||!completed.length} hoverColor="#FDECEC" onPress={()=>{setDeleting(completed.slice(0,100));setError('');setMessage('');}} style={[ui.secondary,{backgroundColor:'#FFFFFF',borderColor:'#C62828',borderRadius:4,minHeight:44,paddingVertical:10},(busy||loading||!completed.length)&&ui.disabled]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>처리 완료</Text></HoverButton>
      </View>
      <HoverButton accessibilityRole="button" accessibilityLabel="휴회 목록 새로고침" disabled={busy||loading} onPress={()=>void refresh()} style={{width:32,height:32,alignItems:'center',justifyContent:'center',opacity:busy||loading?0.35:1}}><Text style={{fontSize:24,lineHeight:28,color:colors.readableMuted}}>⟳</Text></HoverButton>
    </View><Text style={[ui.caption,{color:colors.readableMuted}]}>{`연간 신청 합계 30일 미만 · 일괄 승인 대상 ${eligible.length}건`}</Text></View>
    {loading&&<ActivityIndicator color={colors.primary}/>}{!!error&&!batch&&!rejection&&!deleting&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message&&<Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}{!loading&&!visible.length&&<Text style={ui.body}>승인 대기 중인 휴회 신청이 없습니다.</Text>}
    {visible.map(item=><View key={item.id} style={ui.card}><View style={ui.row}><Text style={[ui.title,{fontSize:18,lineHeight:28,flexShrink:1}]}>{item.name||'닉네임 설정 전'} · {item.phone}</Text><Text style={ui.badge}>{pauseLabels[item.status]}</Text></View>{requestedPeriod(item)}{usage(item)}{item.status==='REJECTED'&&!!item.reason&&<Text style={ui.body}>거절 사유: {item.reason}</Text>}{item.status==='REQUESTED'&&<View style={{flexDirection:'row',gap:10}}><HoverButton accessibilityRole="button" disabled={busy} hoverColor="#E8F1FF" onPress={()=>void decide(item,'APPROVE')} style={[ui.secondary,{minWidth:76,minHeight:44,borderRadius:4,paddingVertical:10,backgroundColor:'#FFFFFF',borderColor:'#2463B5'}]}><Text style={[ui.secondaryText,{color:'#2463B5'}]}>승인</Text></HoverButton><HoverButton accessibilityRole="button" disabled={busy} hoverColor="#FDECEC" onPress={()=>{setRejection(item);setRejectReason('');setError('');}} style={[ui.secondary,{minWidth:76,minHeight:44,borderRadius:4,paddingVertical:10,backgroundColor:'#FFFFFF',borderColor:'#C62828'}]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>거절</Text></HoverButton></View>}</View>)}
  </ScrollView><Modal transparent visible={!!rejection} animationType="fade" onRequestClose={()=>{if(!busy)setRejection(null);}}><View style={{flex:1,backgroundColor:colors.scrim,alignItems:'center',justifyContent:'center',padding:24}}><View accessibilityViewIsModal style={[ui.card,{width:440,maxWidth:'100%',gap:16}]}><Text style={[ui.title,{fontSize:18}]}>휴회 신청 거절</Text><Text style={ui.body}>{rejection?.name} · {rejection?.from} ~ {rejection?.until}</Text><Text style={ui.caption}>입력한 사유는 회원의 휴회 내역에 표시됩니다.</Text><TextInput accessibilityLabel="휴회 거절 사유" placeholder="거절 사유를 입력해 주세요 (선택)" value={rejectReason} onChangeText={setRejectReason} editable={!busy} multiline maxLength={500} style={[ui.body,{minHeight:120,borderWidth:1,borderColor:colors.border,borderRadius:6,padding:12,backgroundColor:'#FFFFFF',textAlignVertical:'top'}]}/>{!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}<View style={{flexDirection:'row',gap:10}}><HoverButton accessibilityRole="button" disabled={busy} hoverColor="#FDECEC" onPress={()=>{if(rejection)void decide(rejection,'REJECT',rejectReason);}} style={[ui.secondary,{minWidth:76,minHeight:44,borderRadius:4,backgroundColor:'#FFFFFF',borderColor:'#C62828'}]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>{busy?'처리 중…':'거절'}</Text></HoverButton><HoverButton accessibilityRole="button" disabled={busy} onPress={()=>setRejection(null)} style={[ui.secondary,{minWidth:76,minHeight:44,borderRadius:4}]}><Text style={ui.secondaryText}>취소</Text></HoverButton></View></View></View></Modal><Modal transparent visible={!!batch} animationType="fade" onRequestClose={()=>{if(!busy)setBatch(null);}}><View style={{flex:1,backgroundColor:colors.scrim,alignItems:'center',justifyContent:'center',padding:24}}><View accessibilityViewIsModal style={[ui.card,{width:460,maxWidth:'100%',maxHeight:'90%',gap:16}]}><Text style={[ui.title,{fontSize:18}]}>휴회 {batch?.length??0}건을 일괄 승인할까요?</Text><Text style={ui.body}>시설 이용권 연장과 겹친 PT 예약의 무차감 취소가 함께 적용됩니다.</Text><ScrollView style={{maxHeight:300}} contentContainerStyle={{gap:14}}>{batch?.map(item=><View key={item.id} style={{gap:6}}><Text style={[ui.title,{fontSize:18,lineHeight:28}]}>{item.name||'닉네임 설정 전'} · {item.phone}</Text>{requestedPeriod(item)}{usage(item)}</View>)}</ScrollView>{!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}<HoverButton accessibilityRole="button" disabled={busy} hoverColor="#1A4C90" onPress={()=>void approveBatch()} style={[ui.button,{backgroundColor:'#2463B5',borderRadius:4},busy&&ui.disabled]}><Text style={ui.buttonText}>{busy?'승인 중…':'일괄 승인'}</Text></HoverButton><HoverButton accessibilityRole="button" disabled={busy} onPress={()=>setBatch(null)} style={ui.secondary}><Text style={ui.secondaryText}>취소</Text></HoverButton></View></View></Modal>{deleting&&<Modal transparent visible animationType="none" onRequestClose={()=>{if(!busy)setDeleting(null);}}><View style={{flex:1,backgroundColor:colors.scrim,alignItems:'center',justifyContent:'center',padding:24}}><View accessibilityViewIsModal style={[ui.card,{width:460,maxWidth:'100%',maxHeight:'90%',gap:16}]}>
    <Text style={[ui.title,{fontSize:18}]}>처리 완료 신청 {deleting.length}건을 삭제할까요?</Text>
    <Text style={ui.body}>관리자 목록에서 삭제합니다. 회원의 휴회 내역과 사용일수, 이용권 연장은 유지됩니다.</Text>
    <ScrollView style={{maxHeight:260}} contentContainerStyle={{gap:10}}>{deleting.map(item=><Text key={item.id} style={ui.body}>{item.name||'닉네임 설정 전'} · {item.from} ~ {item.until}</Text>)}</ScrollView>
    {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
    <View style={{flexDirection:'row',gap:10}}><HoverButton accessibilityRole="button" disabled={busy} hoverColor="#FDECEC" onPress={()=>void deleteProcessed()} style={[ui.secondary,{backgroundColor:'#FFFFFF',borderColor:'#C62828',borderRadius:4}]}><Text style={[ui.secondaryText,{color:'#C62828'}]}>{busy?'삭제 중…':'삭제'}</Text></HoverButton><HoverButton accessibilityRole="button" disabled={busy} onPress={()=>setDeleting(null)} style={[ui.secondary,{borderRadius:4}]}><Text style={ui.secondaryText}>취소</Text></HoverButton></View>
  </View></View></Modal>}</>;
}
function HoverButton({hoverColor='#F0EAE3',style,disabled,onHoverIn,onHoverOut,...props}:ComponentProps<typeof Pressable>&{hoverColor?:string}){
  const [hovered,setHovered]=useState(false);
  return <Pressable {...props} disabled={disabled} onHoverIn={event=>{setHovered(true);onHoverIn?.(event);}} onHoverOut={event=>{setHovered(false);onHoverOut?.(event);}} style={state=>[typeof style==='function'?style(state):style,!disabled&&(hovered||state.pressed)&&{backgroundColor:hoverColor}]}/>;
}
