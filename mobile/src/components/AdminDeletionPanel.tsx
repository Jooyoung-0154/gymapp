import {useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Pressable,Text,View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError,type AdminDeletionPage,type AdminDeletionRequest} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {DetailSheet} from './DetailSheet';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';

const stages:Record<AdminDeletionRequest['stage'],string>={RECEIVED:'탈퇴 접수',SETTLEMENT:'정산 대기',REVIEW:'검토 대기',FAILED:'처리 오류',LIVE_PURGED:'원본 삭제 완료',PURGING:'원본 처리 중',VERIFY_REQUIRED:'완료 근거 확인 필요',COMPLETED:'전체 파기 완료'};
const reasons:Record<string,string>={
 SETTLEMENT_REQUIRED:'남은 이용권·예약·휴회 처리를 데스크에서 확인해야 해요.',
 RETENTION_REVIEW_REQUIRED:'계약 기록의 보존 여부 검토가 필요해요.',
 RETENTION_RULE_UNAVAILABLE:'적용할 보존 기준을 다시 확인해야 해요.',
 STAFF_HISTORY_REVIEW_REQUIRED:'직원 관련 이력이 있어 별도 검토가 필요해요.',
 SCHEMA_REVIEW_REQUIRED:'자료 구성이 변경돼 파기 범위를 다시 확인해야 해요.',
 ACCESS_NOT_BLOCKED:'회원 이용 중단 상태를 다시 확인해야 해요.',
 LIVE_PURGE_FAILED:'원본 삭제 중 오류가 발생했어요. 담당자 확인이 필요해요.',
 BACKUP_AND_KEY_EVIDENCE_REQUIRED:'원본 자료는 정리됐으며 백업·암호화 키의 처리 확인이 남아 있어요.',
};
const responsible={DESK:'데스크',WORKER:'파기 작업 담당',BACKUP:'백업 확인 담당',LOCAL:'로컬 확인 담당',ADMIN:'관리자'};
const resources={ATTENDANCE:'출석·보상',JOURNALS:'수업 일지',CONTRACTS:'이용권·예약',PROFILE:'프로필·기록',AUTH_AND_NOTIFICATIONS:'인증·알림'};
function time(value:string|null){if(!value)return '—';const date=new Date(value);return Number.isNaN(date.getTime())?'확인 필요':date.toLocaleString('ko-KR',{timeZone:'Asia/Seoul',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false});}
function explanation(item:AdminDeletionRequest){
 if(item.stage==='VERIFY_REQUIRED')return '완료 상태로 기록돼 있지만 필요한 처리 근거가 부족해요.';
 if(item.stage==='COMPLETED'&&item.completionScope==='LOCAL_PRACTICE_NO_BACKUPS')return '별도 백업이 없다고 확인한 로컬 실습 범위예요. 보존 기한이 남은 최소 계약 자료와 공통 암호화 키는 유지해요.';
 if(item.stage==='COMPLETED')return '원본 삭제와 백업·키 처리 근거가 확인됐어요.';
 return reasons[item.reason]??(item.stage==='PURGING'?'원본 자료를 처리하고 있어요.':item.stage==='REVIEW'?'보류 내용을 관리자가 확인해야 해요.':'탈퇴가 접수되어 처리 대기 중이에요.');
}

// 대상: AdminDeletionPanel()
// 운영 설정 안에서 탈퇴 접수·보류·원본 처리와 전체 파기 완료를 구분해 조회합니다.
export function AdminDeletionPanel(){
 const {expireSession}=useAuth();
 const [expanded,setExpanded]=useState(false),[openOnly,setOpenOnly]=useState(true);
 const [data,setData]=useState<AdminDeletionPage|null>(null),[loading,setLoading]=useState(false),[error,setError]=useState('');
 const [detailOpen,setDetailOpen]=useState(false),[detail,setDetail]=useState<AdminDeletionRequest|null>(null),[detailLoading,setDetailLoading]=useState(false),[detailError,setDetailError]=useState('');
 const listRun=useRef(0),detailRun=useRef(0),listController=useRef<AbortController|null>(null),detailController=useRef<AbortController|null>(null);
 async function load(before='',append=false){
  listController.current?.abort();const controller=new AbortController();listController.current=controller;const current=++listRun.current;
  setLoading(true);setError('');if(!append)setData(null);
  try{const result=await authApi.adminDeletionRequests(before,openOnly,controller.signal);if(current===listRun.current&&!controller.signal.aborted)setData(previous=>append&&previous?{...result,items:[...new Map([...previous.items,...result.items].map(item=>[item.id,item])).values()]}:result);}
  catch(e){if(current!==listRun.current||controller.signal.aborted)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'탈퇴 처리 현황을 불러오지 못했어요.');}
  finally{if(current===listRun.current)setLoading(false);}
 }
 useEffect(()=>{if(expanded)void load();return()=>{listController.current?.abort();++listRun.current;};},[expanded,openOnly,expireSession]);
 useEffect(()=>()=>{detailController.current?.abort();++detailRun.current;},[]);
 async function showDetail(id:string){
  detailController.current?.abort();const controller=new AbortController();detailController.current=controller;const current=++detailRun.current;
  setDetailOpen(true);setDetail(null);setDetailLoading(true);setDetailError('');
  try{const result=await authApi.adminDeletionRequest(id,controller.signal);if(current===detailRun.current&&!controller.signal.aborted)setDetail(result);}
  catch(e){if(current!==detailRun.current||controller.signal.aborted)return;if(e instanceof ApiError&&e.status===401)expireSession();else setDetailError(e instanceof Error?e.message:'상세 현황을 불러오지 못했어요.');}
  finally{if(current===detailRun.current)setDetailLoading(false);}
 }
 function closeDetail(){detailController.current?.abort();++detailRun.current;setDetailOpen(false);}
 function toggle(){setExpanded(value=>!value);closeDetail();}
 const button=[ui.secondary,{borderRadius:4,minHeight:38,paddingVertical:6,paddingHorizontal:12}];
 function badge(item:AdminDeletionRequest){return <Text style={[ui.badge,item.stage==='FAILED'&&{backgroundColor:'#FDECEC',color:'#C62828'}]}>{item.stage==='COMPLETED'&&item.completionScope==='LOCAL_PRACTICE_NO_BACKUPS'?'로컬 실습 범위 확인 완료':stages[item.stage]}</Text>;}
 return <View style={{borderTopWidth:1,borderTopColor:colors.border,paddingTop:24,marginTop:12,gap:14}}>
  <Pressable accessibilityRole="button" accessibilityState={{expanded}} onPress={toggle} style={[ui.row,{flexWrap:'wrap',minHeight:44}]}><Text accessibilityRole="header" style={[ui.title,{fontSize:18}]}>탈퇴·파기 처리 현황</Text><Text style={ui.secondaryText}>{expanded?'접기':'보기'}</Text></Pressable>
  {expanded&&<>
   <View style={[ui.row,{flexWrap:'wrap'}]}>
    <View style={{flexDirection:'row',flexWrap:'wrap',gap:8}}>{[{value:true,label:'미완료'},{value:false,label:'전체'}].map(filter=><Pressable key={filter.label} accessibilityRole="button" accessibilityState={{selected:openOnly===filter.value}} onPress={()=>setOpenOnly(filter.value)} style={[button,openOnly===filter.value&&{borderColor:'#2463B5',backgroundColor:'#E8F1FF'}]}><Text style={ui.secondaryText}>{filter.label}</Text></Pressable>)}</View>
    <Pressable accessibilityRole="button" accessibilityLabel="탈퇴 처리 현황 새로고침" disabled={loading} onPress={()=>void load()} style={{width:36,height:36,alignItems:'center',justifyContent:'center'}}><Text style={{fontSize:24,color:colors.readableMuted}}>⟳</Text></Pressable>
   </View>
   {data&&<Text style={ui.caption}>전체 {data.summary.total}건 · 미완료 {data.summary.pending}건 · 처리 확인 완료 {data.summary.completed}건</Text>}
   {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
   {loading&&<ActivityIndicator accessibilityLabel="탈퇴 처리 현황 조회 중" color={colors.primary}/>}
   {!loading&&data&&!data.items.length&&<Text style={ui.body}>{openOnly?'미완료 탈퇴 접수가 없어요.':'접수된 탈퇴 요청이 없어요.'}</Text>}
   {data?.items.map(item=><View key={item.id} style={[ui.card,{borderWidth:1,borderColor:'#A58A78',borderRadius:10,gap:10}]}>
    <View style={[ui.row,{flexWrap:'wrap'}]}><Text style={ui.title}>탈퇴 접수 #{item.id}</Text>{badge(item)}</View>
    <Text style={ui.caption}>접수 {time(item.requestedAt)}</Text>
    <Text style={ui.body}>{explanation(item)}</Text>
    {item.overdue&&<Text style={[ui.caption,{color:'#C62828'}]}>처리 목표 시각 경과 · 담당 확인 필요</Text>}
    <Pressable accessibilityRole="button" accessibilityLabel={`탈퇴 접수 ${item.id} 상세 보기`} onPress={()=>void showDetail(item.id)} style={[button,{alignSelf:'flex-end',borderColor:'#2463B5'}]}><Text style={[ui.secondaryText,{color:'#2463B5'}]}>상세 보기</Text></Pressable>
   </View>)}
   {!!data?.nextCursor&&<Pressable accessibilityRole="button" disabled={loading} onPress={()=>void load(data.nextCursor,true)} style={button}><Text style={ui.secondaryText}>더 보기</Text></Pressable>}
  </>}
  {detailOpen&&<DetailSheet visible title="탈퇴·파기 상세" onClose={closeDetail}>
   {detailLoading&&<ActivityIndicator accessibilityLabel="탈퇴 상세 조회 중" color={colors.primary}/>}
   {!!detailError&&<Text accessibilityRole="alert" style={ui.link}>{detailError}</Text>}
   {detail&&<>
    <View style={[ui.row,{flexWrap:'wrap'}]}><Text style={ui.title}>접수 #{detail.id}</Text>{badge(detail)}</View>
    <Text style={ui.body}>{explanation(detail)}</Text>
    <View style={ui.card}><Text style={ui.caption}>접수 {time(detail.requestedAt)}</Text><Text style={ui.caption}>목표 {time(detail.targetCompleteAt)}</Text><Text style={ui.body}>확인 담당: {responsible[detail.responsible]}</Text>
     {!!detail.serviceDeletedAt&&<Text style={ui.body}>원본 정리 {time(detail.serviceDeletedAt)}</Text>}
     {!!detail.completedAt&&<Text style={ui.body}>{detail.completionScope==='LOCAL_PRACTICE_NO_BACKUPS'?'로컬 확인':'전체 완료'} {time(detail.localVerifiedAt??detail.completedAt)}</Text>}
     {detail.attempts>0&&<Text style={ui.caption}>원본 처리 시도 {detail.attempts}회</Text>}
    </View>
    {detail.retention.status==='RETAINED'&&<View style={ui.info}><Text style={ui.title}>최소 계약 근거 분리보존</Text><Text style={ui.caption}>보존 기한 {time(detail.retention.until)}</Text></View>}
    {detail.resources.length>0?<View style={{gap:10}}>{detail.resources.map(resource=><View key={resource.kind} style={{gap:3}}><Text style={ui.title}>{resources[resource.kind]}</Text><Text style={ui.caption}>원본 {resource.liveDone?'정리됨':'확인 대기'} · 백업 {resource.backupDone?(detail.completionScope==='LOCAL_PRACTICE_NO_BACKUPS'?'로컬 백업 없음 확인':'처리 근거 있음'):'확인 대기'}</Text></View>)}</View>:<Text style={ui.caption}>아직 원본 처리 기록이 없어요.</Text>}
    {detail.stage!=='COMPLETED'&&<Text style={ui.caption}>탈퇴 접수·원본 삭제와 전체 개인정보 파기 완료는 구분돼요.</Text>}
   </>}
  </DetailSheet>}
 </View>;
}
