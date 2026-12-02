import { useEffect, useState } from 'react';
import { ActivityIndicator, Pressable, Text, View } from 'react-native';
import { authApi } from '../api/client';
import type { TrainerScheduleDay } from '../api/authApi';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';
import { applyBulkSchedule, normalizeScheduleDay } from '../utils/trainerSchedule';
import { TrainerDayFields } from './TrainerDayFields';
import { TrainerDateScheduleEditor } from './TrainerDateScheduleEditor';
import { InfoTip } from './InfoTip';

const weekdays = ['월요일','화요일','수요일','목요일','금요일','토요일','일요일'];
const initial: TrainerScheduleDay = {weekday: 1,off: false,startsAt: '09:00',endsAt: '18:00',durationMinutes: 60,breaks: []};
// 대상: TrainerScheduleEditor()
// 일괄·요일별 시간표와 휴무를 저장하고 날짜별 수정 화면에 저장된 기준을 전달합니다.
export function TrainerScheduleEditor({trainerId, onBusyChange}: {trainerId: string; onBusyChange: (busy: boolean) => void}) {
  const [days, setDays] = useState<TrainerScheduleDay[]>([]), [savedDays, setSavedDays] = useState<TrainerScheduleDay[]>([]);
  const [weeklySaved, setWeeklySaved] = useState(false);
  const [mode, setMode] = useState<'individual' | 'bulk'>('bulk');
  const [common, setCommon] = useState<TrainerScheduleDay>(initial), [bulkDirty,setBulkDirty] = useState(false);
  const [loadedTrainer, setLoadedTrainer] = useState(''), [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false), [childBusy, setChildBusy] = useState(false), [error, setError] = useState(''), [message, setMessage] = useState('');
  const disabled = busy || childBusy;
  useEffect(() => {
    let current = true;setLoadedTrainer('');setDays([]);setSavedDays([]);setWeeklySaved(false);setError('');setMessage('');
    if(!trainerId)return;
    void authApi.trainerSchedule(trainerId).then(result => {
      if(current) {const normalized=result.days.map(normalizeScheduleDay);setDays(normalized);setSavedDays(normalized);setWeeklySaved(result.saved);setCommon(normalizeScheduleDay(normalized.find(day=>!day.off)??normalized[0]??initial));setBulkDirty(false);setMode('bulk');setLoadedTrainer(trainerId);}
    }).catch(e=>{if(current)setError(e instanceof Error?e.message:'시간표를 불러오지 못했어요.');});
    return ()=>{current=false;};
  },[trainerId,revision]);
  function update(weekday: number, patch: Partial<TrainerScheduleDay>) {setDays(previous=>previous.map(day=>day.weekday===weekday?{...day,...patch}:day));setMessage('');}
  // 대상: changeMode()
  // [처리 흐름] 모드 변경 시 공통 입력을 요일별 값에 반영해 편집 중인 시간을 유지합니다.
  function changeMode(next: 'individual'|'bulk') {
    if(next===mode)return;
    if(next==='bulk') {setCommon(normalizeScheduleDay(days.find(day=>!day.off)??days[0]??initial));setBulkDirty(false);}
    else if(bulkDirty)setDays(previous=>applyBulkSchedule(previous,common));
    setMode(next);setMessage('');setError('');
  }
  // 대상: save()
  // [기능] 일괄 또는 요일별 입력을 저장하며 날짜별 예외는 별도로 유지합니다.
  async function save() {
    if(disabled||loadedTrainer!==trainerId)return;
    setBusy(true);onBusyChange(true);setError('');setMessage('');
    try {const saved=mode==='bulk'?applyBulkSchedule(days,common):days;await authApi.saveTrainerSchedule(trainerId,saved);setDays(saved);setSavedDays(saved);setWeeklySaved(true);setBulkDirty(false);setMessage('기본 시간표를 저장했습니다.');}
    catch(e){setError(e instanceof Error?e.message:'시간표를 저장하지 못했어요.');}
    finally{setBusy(false);onBusyChange(false);}
  }
  return <View style={[ui.card,{gap: 24}]}>
    <View style={[ui.row,{zIndex: 5, justifyContent: 'flex-start', gap: 6}]}><Text style={[ui.title,{fontSize: 19,lineHeight: 28}]}>시간표 설정</Text><InfoTip text="현재 달·다음 달에 매주 반복 적용돼요. 00분·30분 단위, 종료 24:00까지 설정할 수 있어요. 시설 운영시간 밖은 자동 제외되고 기존 예약은 유지돼요. 30분·1시간 수업 모두 종료 후 PT 1회를 차감해요." /></View>
    {!trainerId&&<Text style={ui.body}>시간표를 설정할 트레이너를 선택해 주세요.</Text>}
    {!!trainerId&&loadedTrainer!==trainerId&&!error&&<ActivityIndicator color={colors.primary}/>}
    {!!trainerId&&loadedTrainer===trainerId&&<>
      <View style={{gap: 14,zIndex: 4}}><View style={[ui.row,{justifyContent: 'flex-start',gap: 6}]}><Text style={ui.title}>휴무일 선택</Text><InfoTip text="쉬는 요일을 체크해 주세요. 일괄 설정과 요일별 개별 설정에 함께 적용돼요. 날짜별 세부 설정으로 특정 날짜만 다르게 지정할 수도 있어요." /></View><View style={{flexDirection:'row',flexWrap:'wrap',gap:10}}>{days.map(day=><Pressable key={day.weekday} accessibilityRole="checkbox" accessibilityLabel={`${weekdays[day.weekday-1]} 휴무`} accessibilityState={{checked:day.off,disabled}} disabled={disabled} onPress={()=>update(day.weekday,{off:!day.off})} style={[ui.secondary,{minWidth:66,borderRadius:12,borderColor:day.off?colors.primary:'#A58C79',backgroundColor:day.off?colors.congestion:colors.card}]}><Text style={[ui.secondaryText,{color:day.weekday===6?'#245FC0':day.weekday===7?'#C13333':colors.ink}]}>{day.off?'☑':'☐'} {weekdays[day.weekday-1].slice(0,1)}</Text></Pressable>)}</View></View>
      <View style={{flexDirection:'row',flexWrap:'wrap',gap:10}}>{([{key:'bulk',label:'일괄 설정'},{key:'individual',label:'요일별 개별 설정'}] as const).map(item=><Pressable key={item.key} accessibilityRole="button" accessibilityState={{selected:mode===item.key}} disabled={disabled} onPress={()=>changeMode(item.key)} style={[ui.secondary,{borderColor:mode===item.key?colors.primary:'#A58C79',backgroundColor:mode===item.key?colors.congestion:colors.card}]}><Text style={ui.secondaryText}>{item.label}</Text></Pressable>)}</View>
      {mode==='bulk'?<View style={{padding:18,gap:18,borderRadius:16,borderWidth:1,borderColor:'#C7AD94',backgroundColor:'#F6EBDD',zIndex:3}}><View style={[ui.row,{justifyContent: 'flex-start',gap: 6}]}><Text style={ui.title}>공통 시간표</Text><InfoTip text="저장하면 휴무일을 제외한 모든 요일의 근무시간·수업 단위·break time을 같은 설정으로 적용해요. 날짜별 세부 설정은 유지돼요." /></View><TrainerDayFields day={common} disabled={disabled} label="일괄 설정" onChange={patch=>{setCommon(previous=>({...previous,...patch}));setBulkDirty(true);setMessage('');}} /></View>:days.filter(day=>!day.off).map((day,index)=><View key={day.weekday} style={{padding:18,gap:18,borderRadius:16,borderWidth:1,borderColor:'#C7AD94',backgroundColor:'#F6EBDD',zIndex:10-index}}><Text style={[ui.title,{color:day.weekday===6?'#245FC0':day.weekday===7?'#C13333':colors.ink}]}>{weekdays[day.weekday-1]}</Text><TrainerDayFields day={day} disabled={disabled} label={weekdays[day.weekday-1]} onChange={patch=>update(day.weekday,patch)} /></View>)}
      {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
      {!!message&&<Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
      <Pressable accessibilityRole="button" disabled={disabled} onPress={()=>void save()} style={[ui.button,disabled&&ui.disabled]}><Text style={ui.buttonText}>{busy?'저장 중…':'기본 시간표 저장'}</Text></Pressable>
      <TrainerDateScheduleEditor trainerId={trainerId} days={savedDays} weeklySaved={weeklySaved} disabled={busy} onBusyChange={value=>{setChildBusy(value);onBusyChange(value);}} />
    </>}
    {!!error&&loadedTrainer!==trainerId&&<><Text accessibilityRole="alert" style={ui.link}>{error}</Text><Pressable accessibilityRole="button" onPress={()=>setRevision(value=>value+1)} style={ui.secondary}><Text style={ui.secondaryText}>다시 불러오기</Text></Pressable></>}
  </View>;
}
