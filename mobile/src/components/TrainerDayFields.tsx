import { Pressable, Text, TextInput, View } from 'react-native';
import type { TrainerScheduleDay } from '../api/authApi';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';
import { InfoTip } from './InfoTip';

// 대상: TrainerDayFields()
// 수업 시간·단위·여러 break time을 함께 편집하는 공통 입력 화면입니다.
export function TrainerDayFields({day, onChange, disabled, label}: {day: TrainerScheduleDay; onChange: (patch: Partial<TrainerScheduleDay>) => void; disabled: boolean; label: string}) {
  const breaks = day.breaks ?? [];
  function time(value: string, set: (value: string) => void, name: string) {
    return <View style={{gap: 6, width: 138}}><Text style={ui.caption}>{name}</Text><TextInput accessibilityLabel={`${label} ${name}`} value={value} onChangeText={set} placeholder="09:00" maxLength={5} editable={!disabled} autoCorrect={false} style={[ui.secondary, ui.body, {paddingHorizontal: 12}]} /></View>;
  }
  return <View style={{gap: 16}}>
    <View style={{flexDirection: 'row', flexWrap: 'wrap', gap: 14, alignItems: 'flex-end'}}>
      {time(day.startsAt, startsAt => onChange({startsAt}), '시작 시간')}
      {time(day.endsAt, endsAt => onChange({endsAt}), '종료 시간')}
      <View style={{gap: 6}}><Text style={ui.caption}>수업 단위</Text><View style={{flexDirection: 'row', gap: 8}}>{([30,60] as const).map(durationMinutes => <Pressable key={durationMinutes} accessibilityRole="button" accessibilityLabel={`${label} ${durationMinutes}분 수업`} accessibilityState={{selected: day.durationMinutes === durationMinutes}} disabled={disabled} onPress={() => onChange({durationMinutes})} style={[ui.secondary, {borderColor: day.durationMinutes === durationMinutes ? colors.primary : '#A58C79', backgroundColor: day.durationMinutes === durationMinutes ? colors.congestion : colors.card}]}><Text style={ui.secondaryText}>{durationMinutes === 60 ? '1시간' : '30분'}</Text></Pressable>)}</View></View>
    </View>
    <View style={[ui.row, {zIndex: 2, justifyContent: 'flex-start', gap: 6}]}><Text style={ui.title}>break time</Text><InfoTip text="여러 개를 추가할 수 있어요. 근무시간 안에서 서로 겹치지 않게 입력해 주세요. break time과 겹치는 수업은 생성되지 않아요." /></View>
    {breaks.map((rest, index) => <View key={index} style={{flexDirection: 'row', flexWrap: 'wrap', gap: 10, alignItems: 'flex-end'}}>
      {time(rest.startsAt, startsAt => onChange({breaks: breaks.map((item, i) => i === index ? {...item, startsAt} : item)}), `break time ${index+1} 시작`)}
      {time(rest.endsAt, endsAt => onChange({breaks: breaks.map((item, i) => i === index ? {...item, endsAt} : item)}), `break time ${index+1} 종료`)}
      <Pressable accessibilityRole="button" accessibilityLabel={`${label} break time ${index+1} 삭제`} disabled={disabled} onPress={() => onChange({breaks: breaks.filter((_,i) => i !== index)})} style={ui.secondary}><Text style={ui.secondaryText}>삭제</Text></Pressable>
    </View>)}
    <Pressable accessibilityRole="button" disabled={disabled || breaks.length >= 24} onPress={() => onChange({breaks: [...breaks, {startsAt: '', endsAt: ''}]})} style={[ui.secondary, {alignSelf: 'flex-start'}]}><Text style={ui.secondaryText}>+ break time 추가</Text></Pressable>
  </View>;
}
