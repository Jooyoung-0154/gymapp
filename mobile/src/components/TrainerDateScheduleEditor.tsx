import { useEffect, useState } from 'react';
import { ActivityIndicator, Pressable, Switch, Text, View } from 'react-native';
import { authApi } from '../api/client';
import type { TrainerDateOverride, TrainerScheduleDay } from '../api/authApi';
import { calendarCells, monthKey, shiftMonth, type CalendarMonth } from '../utils/attendanceCalendar';
import { calendarToday } from '../utils/calendarToday';
import { normalizeScheduleDay, scheduleForDate } from '../utils/trainerSchedule';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';
import { TrainerDayFields } from './TrainerDayFields';
import { InfoTip } from './InfoTip';

// 대상: TrainerDateScheduleEditor()
// 달력에서 선택한 날짜의 시간표 예외를 저장하거나 주간 설정으로 복원합니다.
export function TrainerDateScheduleEditor({trainerId, days, weeklySaved, onBusyChange, disabled}: {trainerId: string; days: TrainerScheduleDay[]; weeklySaved: boolean; disabled: boolean; onBusyChange: (busy: boolean) => void}) {
  const today = calendarToday();
  const current: CalendarMonth = {year: Number(today.slice(0,4)), month: Number(today.slice(5,7))};
  const [month, setMonth] = useState(current), [selected, setSelected] = useState(today);
  const [overrides, setOverrides] = useState<TrainerDateOverride[]>([]);
  const [loaded, setLoaded] = useState(''), [revision, setRevision] = useState(0);
  const [error, setError] = useState(''), [message, setMessage] = useState(''), [busy, setBusy] = useState(false);
  const [edit, setEdit] = useState<TrainerScheduleDay>();
  const [width, setWidth] = useState(0);
  const blocked = busy || disabled;
  const key = `${trainerId}:${monthKey(month)}`;
  useEffect(() => {setMonth(current);setSelected(today);}, [trainerId]);
  useEffect(() => {
    let active = true;setLoaded('');setError('');setOverrides([]);
    void authApi.trainerScheduleDates(trainerId, monthKey(month)).then(result => {
      if(active) {setOverrides(result.overrides);setLoaded(key);}
    }).catch(e => {if(active)setError(e instanceof Error ? e.message : '날짜별 설정을 불러오지 못했어요.');});
    return () => {active=false;};
  }, [trainerId, month.year, month.month, revision]);
  useEffect(() => {
    if(loaded !== key) {setEdit(undefined);return;}
    const override = overrides.find(item => item.date === selected);
    const day = override?.day ?? scheduleForDate(days, selected);
    setEdit(day ? normalizeScheduleDay(day) : undefined);
  }, [selected, days, overrides, loaded, key]);
  function move(offset: number) {
    const next = shiftMonth(month, offset);setMonth(next);setSelected(monthKey(next) === today.slice(0,7) ? today : `${monthKey(next)}-01`);setMessage('');
  }
  async function save(reset = false) {
    if(blocked || !edit || !weeklySaved || loaded !== key) return;
    setBusy(true);onBusyChange(true);setError('');setMessage('');
    try {
      if(reset) await authApi.resetTrainerScheduleDate(trainerId, selected);
      else await authApi.saveTrainerScheduleDate(trainerId, selected, edit);
      setMessage(reset ? '이 날짜를 기본 시간표로 되돌렸습니다.' : `${selected} 세부 설정을 저장했습니다.`);setRevision(value => value+1);
    } catch(e) {setError(e instanceof Error ? e.message : '날짜별 설정을 저장하지 못했어요.');}
    finally {setBusy(false);onBusyChange(false);}
  }
  const ready = loaded === key;
  return <View style={{gap: 20, paddingTop: 24, borderTopWidth: 2, borderTopColor: '#C7AD94'}}>
    <View style={[ui.row, {zIndex: 3, justifyContent: 'flex-start', gap: 6}]}><Text style={ui.title}>세부 수정</Text><InfoTip text="날짜를 선택해 그날만 다르게 설정해요. 저장된 날짜별 설정은 기본 시간표보다 우선하며 기존 예약은 유지돼요. 기본 시간표를 먼저 저장해 주세요. 현재 달·다음 달을 설정할 수 있어요." /></View>
    <View onLayout={event => setWidth(event.nativeEvent.layout.width)} style={{flexDirection: width >= 680 ? 'row' : 'column', gap: 24, alignItems: 'stretch'}}>
      <View style={{width: width >= 680 ? 320 : '100%', gap: 14}}>
        <View style={ui.row}><Pressable accessibilityRole="button" accessibilityLabel="이전 달" disabled={blocked || monthKey(month) <= monthKey(current)} onPress={() => move(-1)} style={[ui.secondary, (blocked || monthKey(month) <= monthKey(current)) && ui.disabled]}><Text style={ui.secondaryText}>‹</Text></Pressable><Text style={ui.title}>{month.year}년 {month.month}월</Text><Pressable accessibilityRole="button" accessibilityLabel="다음 달" disabled={blocked || monthKey(month) >= monthKey(shiftMonth(current,1))} onPress={() => move(1)} style={[ui.secondary, (blocked || monthKey(month) >= monthKey(shiftMonth(current,1))) && ui.disabled]}><Text style={ui.secondaryText}>›</Text></Pressable></View>
        <View style={{flexDirection: 'row'}}>{['일','월','화','수','목','금','토'].map((name,index) => <Text key={name} style={[ui.caption, {width: '14.285714%', textAlign: 'center', color: index===0 ? '#C13333' : index===6 ? '#245FC0' : colors.ink}]}>{name}</Text>)}</View>
        <View style={{flexDirection: 'row', flexWrap: 'wrap'}}>{calendarCells(month).map((cell,index) => {
          if(!cell.date) return <View key={cell.key} style={{width: '14.285714%', minHeight: 62}} />;
          const date=cell.date, override=ready ? overrides.find(item => item.date === date) : undefined;
          const day=override?.day ?? scheduleForDate(days,date), past=date<today;
          return <Pressable key={cell.key} accessibilityRole="button" accessibilityLabel={`${date}${override ? ' 개별 수정' : ''}${day?.off ? ' 휴무' : ''}`} accessibilityState={{selected: selected===date, disabled: blocked||past||!ready}} disabled={blocked||past||!ready} onPress={() => {setSelected(date);setMessage('');}} style={{width: '14.285714%', minHeight: 62, alignItems: 'center', gap: 3, paddingVertical: 5, borderRadius: 10, borderWidth: selected===date ? 2 : 0, borderColor: colors.primary, opacity: past ? 0.35 : 1, backgroundColor: selected===date ? colors.congestion : 'transparent'}}>
            <View style={{width: 27, height: 27, borderRadius: 14, alignItems: 'center', justifyContent: 'center', backgroundColor: date===today ? '#E63636' : 'transparent'}}><Text style={[ui.body,{color: date===today ? '#FFFFFF' : index%7===0 ? '#C13333' : index%7===6 ? '#245FC0' : colors.ink}]}>{cell.day}</Text></View>
            <Text style={[ui.small,{fontSize: 9, lineHeight: 12, color: override ? colors.primary : colors.readableMuted}]}>{override ? '수정' : day?.off ? '휴무' : ''}</Text>
          </Pressable>;
        })}</View>
        <View style={{flexDirection: 'row', gap: 16, flexWrap: 'wrap'}}><View style={[ui.row,{gap: 5}]}><View style={{width: 12,height: 12,borderRadius: 6,backgroundColor: '#E63636'}}/><Text style={ui.small}>오늘</Text></View><Text style={ui.small}>수정 · 날짜별 설정</Text></View>
        {!ready && !error && <ActivityIndicator color={colors.primary} />}
      </View>
      <View style={{flex: width >= 680 ? 1 : undefined, gap: 18, padding: 18, borderRadius: 16, backgroundColor: '#F6EBDD', borderWidth: 1, borderColor: '#C7AD94'}}>
        <Text style={ui.title}>{selected} {ready && overrides.some(item => item.date===selected) ? '개별 설정' : '기본 시간표'}</Text>
        {ready && edit && <>
          <View style={[ui.row,{justifyContent: 'flex-start',gap: 10}]}><Text style={ui.body}>휴무일</Text><Switch accessibilityLabel={`${selected} 휴무일`} value={edit.off} disabled={blocked} onValueChange={off => {setEdit({...edit,off});setMessage('');}} /></View>
          {!edit.off && <TrainerDayFields day={edit} label={selected} disabled={blocked} onChange={patch => {setEdit({...edit,...patch});setMessage('');}} />}
          <Pressable accessibilityRole="button" disabled={blocked || !weeklySaved} onPress={() => void save()} style={[ui.button, (blocked || !weeklySaved) && ui.disabled]}><Text style={ui.buttonText}>{busy ? '저장 중…' : '이 날짜만 저장'}</Text></Pressable>
          {overrides.some(item => item.date===selected) && <Pressable accessibilityRole="button" disabled={blocked} onPress={() => void save(true)} style={ui.secondary}><Text style={ui.secondaryText}>기본 시간표로 되돌리기</Text></Pressable>}
        </>}
      </View>
    </View>
    {!!error && <Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
    {!!error && !ready && <Pressable accessibilityRole="button" onPress={() => setRevision(value => value+1)} style={ui.secondary}><Text style={ui.secondaryText}>다시 불러오기</Text></Pressable>}
    {!!message && <Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
  </View>;
}
