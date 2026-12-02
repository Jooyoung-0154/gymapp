import {dashboardMembershipPath,dashboardPtPath} from '../utils/adminDashboardNavigation';
import {useCallback,useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Pressable,ScrollView,StyleSheet,Text,View} from 'react-native';
import {authApi} from '../api/client';
import {ApiError,type AdminDashboard,type DashboardPerson} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {useNavigate} from '../navigation/router';
import {useForeground} from '../hooks/useForeground';
import {colors,fonts} from '../theme/warmWellness';

const phone=(value:string)=>value.replace(/^(\d{3})(\d{4})(\d{4})$/,'$1-$2-$3');
const time=(value:string)=>new Date(value).toLocaleTimeString('ko-KR',{timeZone:'Asia/Seoul',hour:'2-digit',minute:'2-digit',hour12:false});
const lessonStatus={UPCOMING:'예정',IN_PROGRESS:'진행 중',ENDED:'종료'};
// 대상: AdminDashboardScreen()
// 관리자가 로그인한 뒤 금일 현황과 처리할 업무를 한눈에 확인합니다.
export function AdminDashboardScreen(){
 const navigate=useNavigate(),{expireSession}=useAuth(),foreground=useForeground();
 const [data,setData]=useState<AdminDashboard|null>(null),[loading,setLoading]=useState(false),[error,setError]=useState(''),[hover,setHover]=useState('');
 const mounted=useRef(false),run=useRef(0),controller=useRef<AbortController|null>(null);
 // [정의] 브라우저 전체 폭 대신 실제 내용 영역을 측정합니다. 각 줄은 flex로 나눠 3개만 남는 줄바꿈을 막습니다.
 const [contentWidth,setContentWidth]=useState(0);
 const columns=contentWidth>=900?4:2;
 const widePanels=contentWidth>=900;
 // 대상: load
 // [처리 흐름] 화면 진입/앱 복귀와 새로고침만 조회하며 이전 응답·화면 이탈 후 갱신을 차단합니다.
 const load=useCallback(async()=>{
  controller.current?.abort();const pending=new AbortController();controller.current=pending;const current=++run.current;
  setLoading(true);setError('');
  try{const result=await authApi.adminDashboard(pending.signal);if(mounted.current&&current===run.current&&!pending.signal.aborted)setData(result);}
  catch(e){if(!mounted.current||current!==run.current||pending.signal.aborted)return;if(e instanceof ApiError&&(e.status===401||e.status===403))setData(null);if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof ApiError&&e.status===403?'대시보드 조회 권한이 없습니다.':'대시보드를 불러오지 못했습니다.');}
  finally{if(mounted.current&&current===run.current)setLoading(false);}
 },[expireSession]);
 useEffect(()=>{mounted.current=true;return()=>{mounted.current=false;controller.current?.abort();++run.current;};},[]);
 useEffect(()=>{if(foreground)void load();return()=>{controller.current?.abort();++run.current;};},[foreground,load]);
 // 대상: action()
 // [기능] 등록·승인 업무는 기존 관리 화면으로 연결하고 대시보드에서 자료를 변경하지 않습니다.
 function action(label:string,path:string,key:string){return <Pressable accessibilityRole="link" onHoverIn={()=>setHover(key)} onHoverOut={()=>setHover('')} onPress={()=>navigate(path)} style={({pressed})=>[s.action,(hover===key||pressed)&&s.actionHover]}><Text style={s.actionText}>{label}</Text></Pressable>;}
 function identity(person:DashboardPerson){return <View style={{gap:3,flexShrink:1}}><Text style={s.name}>{person.name||'닉네임 설정 전'}</Text><Text style={s.phone}>{phone(person.phone)}</Text></View>;}
 const metrics=data?[
  {key:'attendance',title:'금일 출석',value:data.counts.attendance,unit:'명',path:'/admin/members',link:'회원 관리'},
  {key:'lessons',title:'금일 PT 수업',value:data.counts.lessons,unit:'건',path:'/admin/pt',link:'PT·시간표'},
  {key:'approvals',title:'가입 승인 대기',value:data.counts.approvals,unit:'명',path:'/admin/approvals',link:'가입 승인'},
  {key:'pauses',title:'휴회 승인 대기',value:data.counts.pauses,unit:'건',path:'/admin/pauses',link:'휴회 관리'},
 ]:[];
 return <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={{padding:24,paddingBottom:40,alignItems:'center'}}>
  <View onLayout={event=>{const next=event.nativeEvent.layout.width;setContentWidth(previous=>Math.abs(previous-next)>0.5?next:previous);}} style={{width:'100%',maxWidth:1232,gap:18}}>
   <View style={s.heading}><View style={{gap:5}}><Text accessibilityRole="header" style={s.title}>대시보드</Text>{data&&<Text style={s.caption}>{data.today} · {time(data.asOf)} 기준</Text>}</View><Pressable accessibilityRole="button" accessibilityLabel="대시보드 새로고침" disabled={loading} onPress={()=>void load()} style={[s.refresh,loading&&{opacity:0.45}]}><Text style={{fontSize:25,color:'#2463B5'}}>⟳</Text></Pressable></View>
   {!!error&&<View style={s.error}><Text accessibilityRole="alert" style={s.errorText}>{error}</Text><Pressable accessibilityRole="button" disabled={loading} onPress={()=>void load()} style={s.action}><Text style={s.actionText}>재시도</Text></Pressable></View>}
   {loading&&<ActivityIndicator color={colors.primary} accessibilityLabel="대시보드 조회 중"/>}
   {data&&<>
    <View style={s.summary}>{Array.from({length:Math.ceil(metrics.length/columns)},(_,row)=><View key={row} style={[s.summaryRow,row>0&&{borderTopWidth:1,borderTopColor:'#D7C4B1'}]}>{metrics.slice(row*columns,(row+1)*columns).map((metric,index)=><View key={metric.key} style={[s.tile,{borderRightWidth:index<columns-1?1:0}]}><Text style={s.metricTitle}>{metric.title}</Text><Text style={s.value}>{metric.value}<Text style={s.unit}> {metric.unit}</Text></Text>{action(metric.link,metric.path,metric.key)}</View>)}</View>)}</View>
    <View style={{flexDirection:widePanels?'row':'column',gap:18,alignItems:'stretch'}}>
     <View style={[s.panel,widePanels?{flex:1,minWidth:0}:{width:'100%'}]}><View style={s.panelHeading}><Text accessibilityRole="header" style={s.panelTitle}>만료 예정 시설 이용권</Text><Text style={s.count}>{data.counts.expiring}명</Text></View>
      {!data.expiringMembers.length&&<Text style={s.empty}>만료 예정 시설 이용권이 없습니다.</Text>}
      {data.expiringMembers.map(person=><View key={person.accountId} style={s.personRow}><View style={{gap:7}}>{identity(person)}<Text style={s.expiry}>{person.expiresOn}까지</Text></View>{action('이용권 등록',dashboardMembershipPath(person.accountId),'expiry-'+person.accountId)}</View>)}
      
     </View>
     <View style={[s.panel,widePanels?{flex:1,minWidth:0}:{width:'100%'},{backgroundColor:'#F4EBDD'}]}><View style={s.panelHeading}><Text accessibilityRole="header" style={s.panelTitle}>잔여 PT 확인</Text><Text style={s.count}>{data.counts.lowPt}명</Text></View>
      {!data.lowPtMembers.length&&<Text style={s.empty}>잔여 PT 확인 대상이 없습니다.</Text>}
      {data.lowPtMembers.map(person=><View key={person.accountId} style={s.personRow}><View style={{gap:7}}>{identity(person)}<Text style={s.balance}>잔여 {person.remaining}회 <Text style={s.caption}>· 예약 가능 {person.available}회</Text></Text></View>{action('PT 등록',dashboardPtPath(person.phone),'pt-'+person.accountId)}</View>)}
      
     </View>
    </View>
    <View style={s.panel}><View style={s.panelHeading}><Text accessibilityRole="header" style={s.panelTitle}>금일 PT 일정</Text><Text style={s.count}>{data.counts.lessons}건</Text></View>
     {!data.lessons.length&&<Text style={s.empty}>금일 PT 수업이 없습니다.</Text>}
     {data.lessons.map(lesson=><View key={lesson.id} style={[s.personRow,{gap:14}]}><View style={{gap:7,flex:1}}><View style={{flexDirection:'row',flexWrap:'wrap',gap:10,alignItems:'center'}}><Text style={s.lessonTime}>{time(lesson.startsAt)}–{time(lesson.endsAt)}</Text><Text style={[s.status,lesson.status==='IN_PROGRESS'&&{backgroundColor:'#DCEBDD',color:'#315E37'}]}>{lessonStatus[lesson.status]}</Text></View><Text style={s.name}>{lesson.name||'닉네임 설정 전'} <Text style={s.caption}>· {lesson.trainerName||'이름 미설정'} 트레이너</Text></Text></View>{action('PT 관리',dashboardPtPath(lesson.phone),'lesson-'+lesson.id)}</View>)}
     
    </View>
   </>}
  </View>
 </ScrollView>;
}
const s=StyleSheet.create({
 heading:{flexDirection:'row',justifyContent:'space-between',alignItems:'center',gap:12},title:{fontFamily:fonts.bold,fontSize:26,lineHeight:38,color:colors.ink},caption:{fontFamily:fonts.regular,fontSize:12,lineHeight:20,color:colors.readableMuted},refresh:{width:44,height:44,alignItems:'center',justifyContent:'center',borderWidth:1,borderColor:'#A5BAD2',borderRadius:6,backgroundColor:colors.card},grid:{flexDirection:'row',flexWrap:'wrap',gap:14},summary:{borderRadius:12,borderWidth:1.5,borderColor:'#BEA38B',backgroundColor:'#F3E5D5',overflow:'hidden'},summaryRow:{flexDirection:'row'},tile:{flex:1,minWidth:0,padding:12,gap:6,borderColor:'#D7C4B1'},metricTitle:{fontFamily:fonts.medium,fontSize:14,color:colors.ink},value:{fontFamily:fonts.number,fontSize:30,lineHeight:38,color:colors.ink},unit:{fontFamily:fonts.medium,fontSize:14,color:colors.readableMuted},action:{alignSelf:'flex-start',paddingHorizontal:10,paddingVertical:6,minHeight:32,borderWidth:1,borderColor:'#2463B5',borderRadius:5,backgroundColor:'#FFFFFF',justifyContent:'center'},actionHover:{backgroundColor:'#E5EFFB'},actionText:{fontFamily:fonts.medium,fontSize:12,color:'#2463B5'},panel:{padding:16,gap:10,borderWidth:1.5,borderColor:'#BEA38B',backgroundColor:colors.card,borderRadius:12},panelHeading:{flexDirection:'row',flexWrap:'wrap',alignItems:'center',gap:10},panelTitle:{fontFamily:fonts.bold,fontSize:18,lineHeight:26,color:colors.ink},count:{fontFamily:fonts.number,fontSize:14,color:colors.primary},personRow:{flexDirection:'row',flexWrap:'wrap',justifyContent:'space-between',alignItems:'center',gap:12,paddingVertical:10,borderTopWidth:1,borderTopColor:'#D7C4B1'},name:{fontFamily:fonts.bold,fontSize:15,lineHeight:23,color:colors.ink},phone:{fontFamily:fonts.medium,fontSize:12,color:colors.ink},expiry:{fontFamily:fonts.medium,fontSize:13,color:colors.primary},balance:{fontFamily:fonts.bold,fontSize:15,color:colors.ink},empty:{paddingVertical:12,fontFamily:fonts.regular,fontSize:14,lineHeight:23,color:colors.readableMuted},lessonTime:{fontFamily:fonts.number,fontSize:16,color:colors.ink},status:{paddingHorizontal:9,paddingVertical:3,fontFamily:fonts.medium,fontSize:11,borderRadius:5,backgroundColor:'#EFE5DA',color:colors.readableMuted},error:{padding:16,gap:10,borderWidth:1,borderColor:'#C17B68',borderRadius:10,backgroundColor:colors.card},errorText:{fontFamily:fonts.medium,fontSize:13,lineHeight:21,color:'#A13E2E'},
});
