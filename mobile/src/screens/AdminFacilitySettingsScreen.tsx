import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import { authApi } from '../api/client';
import type { FacilitySettings, OpeningHours } from '../api/authApi';
import { ApiError } from '../api/authApi';
import { useAuth } from '../state/AuthContext';
import { adminOperationsStyles as ui } from '../components/adminOperationsStyles';
import { colors } from '../theme/warmWellness';
import { AdminDeletionPanel } from '../components/AdminDeletionPanel';
import { PostPanel } from '../components/PostPanel';
import { InfoTip } from '../components/InfoTip';
import { bulkFacilityHours, validFacilityHours, commonFacilityHours } from '../utils/facilityHours';
const days = ['월요일','화요일','수요일','목요일','금요일','토요일','일요일'];
function completeHours(hours: OpeningHours[]): OpeningHours[] {
  return days.map((_, index) => hours.find(item => item.weekday === index + 1) ?? { weekday: index + 1, closed: false, opensAt: '', closesAt: '', overnight: false });
}
// 대상: AdminFacilitySettingsScreen()
// 입장 판정에 필요한 요일별 운영시간과 혼잡도 인원 기준을 설정합니다. 임의의 영업시간·인원을 기본값으로 저장하지 않습니다.
export function AdminFacilitySettingsScreen() {
  const { expireSession } = useAuth();
  const [name, setName] = useState('');
  const [normal, setNormal] = useState('');
  const [crowded, setCrowded] = useState('');
  const [opensAt, setOpensAt] = useState(''), [closesAt, setClosesAt] = useState(''), [allDay, setAllDay] = useState(false);
  const [hours, setHours] = useState(completeHours([]));
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const pending = useRef(false);
  const mounted = useRef(true);
  function apply(settings: FacilitySettings) {
    setName(settings.name);setNormal(settings.normalFrom?.toString()??'');setCrowded(settings.crowdedFrom?.toString()??'');
    const complete=completeHours(settings.hours), common=complete.find(day=>!day.closed&&day.opensAt&&day.closesAt);
    setHours(complete);setOpensAt(common?.opensAt??'');setClosesAt(common?.closesAt??'');setAllDay(!!common?.overnight&&common.opensAt===common.closesAt);
  }
  async function load() {
    if (pending.current) return; pending.current = true; setLoading(true); setError('');
    try { const settings = await authApi.facilitySettings(); if (mounted.current) apply(settings); }
    catch (e) { if (e instanceof ApiError && e.status === 401) expireSession(); if (mounted.current) setError((e as Error).message); }
    finally { pending.current = false; if (mounted.current) setLoading(false); }
  }
  useEffect(() => { mounted.current = true; void load(); return () => { mounted.current = false; }; }, []);
  function update(day: number, value: Partial<OpeningHours>) { setHours(current => current.map(item => item.weekday === day ? { ...item, ...value } : item)); }
  async function save() {
    if (pending.current) return;
    const normalFrom = Number(normal), crowdedFrom = Number(crowded);
    if (!name.trim() || !Number.isInteger(normalFrom) || !Number.isInteger(crowdedFrom) || normalFrom <= 0 || crowdedFrom <= normalFrom) { setError('시설 이름과 양의 정수 인원을 입력해 주세요. 혼잡 인원은 보통 인원보다 커야 합니다.'); return; }
    const common=commonFacilityHours(opensAt,closesAt,allDay);
    if(hours.some(day=>!day.closed)&&!validFacilityHours(common.opensAt,common.closesAt,common.overnight)) {setError('공통 운영시간을 HH:MM 형식으로 입력해 주세요. 하루 종일 운영하면 24시간 운영을 체크해 주세요.');return;}
    const savedHours=bulkFacilityHours(hours,common);
    pending.current = true; setBusy(true); setError(''); setNotice('');
    try { const saved = await authApi.saveFacilitySettings({ name: name.trim(), normalFrom, crowdedFrom, hours: savedHours }); if (mounted.current) { apply(saved); setNotice('운영 설정을 저장했습니다. 오늘부터 입장 판정과 혼잡도 표시에 적용됩니다.'); } }
    catch (e) { if (e instanceof ApiError && e.status === 401) expireSession(); if (mounted.current) setError((e as Error).message); }
    finally { pending.current = false; if (mounted.current) setBusy(false); }
  }
  return <ScrollView style={ui.page} contentContainerStyle={ui.content} keyboardShouldPersistTaps="handled">
    <View style={[ui.row,{justifyContent: 'flex-start',gap:6,zIndex:4}]}><Text accessibilityRole="header" style={ui.title}>운영 설정</Text><InfoTip text="한국시간 기준으로 공통 운영시간과 휴무일을 설정해요. 저장하면 근무 요일 모두에 같은 운영시간이 적용돼요. 운영시간이 없으면 QR 입장이 차단되고 인원 기준이 없으면 혼잡도는 기준 미설정으로 표시돼요." /></View>
    {loading ? <ActivityIndicator color={colors.primary} /> : <>
      <View style={ui.card}>
        <Text style={ui.label}>시설 이름</Text><TextInput accessibilityLabel="시설 이름" value={name} onChangeText={setName} maxLength={80} editable={!busy} style={ui.input} />
        <View style={ui.row}><View style={ui.field}><Text style={ui.label}>보통 시작 인원</Text><TextInput accessibilityLabel="보통 시작 인원" value={normal} onChangeText={setNormal} keyboardType="number-pad" maxLength={6} editable={!busy} style={ui.input} /></View><View style={ui.field}><Text style={ui.label}>혼잡 시작 인원</Text><TextInput accessibilityLabel="혼잡 시작 인원" value={crowded} onChangeText={setCrowded} keyboardType="number-pad" maxLength={6} editable={!busy} style={ui.input} /></View></View>
        <View style={[ui.row,{justifyContent: 'flex-start',gap:6,zIndex:3}]}><Text style={ui.label}>혼잡도 기준</Text><InfoTip text="보통 기준 미만은 여유, 보통 기준 이상은 보통, 혼잡 기준 이상은 혼잡으로 표시돼요." /></View>
      </View>
      <View style={ui.card}>
        <View style={[ui.row,{justifyContent:'flex-start',gap:6}]}><Text style={ui.label}>일괄 운영시간 설정</Text><InfoTip text="하루 종일 운영하면 24시간 운영을 체크해 주세요."/></View>
        <Pressable accessibilityRole="checkbox" accessibilityLabel="24시간 운영" accessibilityState={{checked:allDay,disabled:busy}} disabled={busy} onPress={()=>setAllDay(value=>!value)} style={{flexDirection:'row',alignItems:'center',alignSelf:'flex-start',gap:8,minHeight:44,paddingHorizontal:12,borderRadius:10,borderWidth:1,borderColor:allDay?colors.primary:'#A58C79',backgroundColor:allDay?colors.congestion:colors.card}}><Text style={ui.label}>{allDay?'☑':'☐'} 24시간 운영</Text></Pressable>
        {!allDay && <View style={ui.row}><View style={ui.field}><Text style={ui.label}>시작 시각</Text><TextInput accessibilityLabel="공통 영업 시작" placeholder="HH:MM" value={opensAt} onChangeText={setOpensAt} maxLength={5} editable={!busy} style={ui.input}/></View><View style={ui.field}><Text style={ui.label}>종료 시각</Text><TextInput accessibilityLabel="공통 영업 종료" placeholder="HH:MM" value={closesAt} onChangeText={setClosesAt} maxLength={5} editable={!busy} style={ui.input}/></View></View>}
      </View>
      <View style={[ui.card,{zIndex:2}]}>
        <View style={[ui.row,{justifyContent:'flex-start',gap:6}]}><Text style={ui.label}>휴무일 선택</Text><InfoTip text="쉬는 요일을 체크해 주세요. 해당 휴무일에 회원이 홈 화면을 열면 휴무 안내창을 보여줘요." /></View>
        <View style={{flexDirection:'row',flexWrap:'wrap',gap:10}}>{hours.map(day=><Pressable key={day.weekday} accessibilityRole="checkbox" accessibilityLabel={`${days[day.weekday-1]} 휴무`} accessibilityState={{checked:day.closed,disabled:busy}} disabled={busy} onPress={()=>update(day.weekday,{closed:!day.closed})} style={{minWidth:66,minHeight:48,paddingHorizontal:12,borderRadius:12,borderWidth:1,borderColor:day.closed?colors.primary:'#A58C79',backgroundColor:day.closed?colors.congestion:colors.card,justifyContent:'center',alignItems:'center'}}><Text style={[ui.label,{color:day.weekday===6?'#245FC0':day.weekday===7?'#C13333':colors.ink}]}>{day.closed?'☑':'☐'} {days[day.weekday-1].slice(0,1)}</Text></Pressable>)}</View>
      </View>
      <Pressable accessibilityRole="button" disabled={busy} onPress={() => void save()} style={[ui.button, busy && ui.disabled]}><Text style={ui.buttonText}>{busy ? '저장 중…' : '운영 설정 저장'}</Text></Pressable>
    </>}
    {!!error && <><Text accessibilityRole="alert" style={ui.error}>{error}</Text><Pressable accessibilityRole="button" disabled={busy || loading} onPress={() => void load()} style={ui.button}><Text style={ui.buttonText}>설정 다시 불러오기</Text></Pressable></>}
    {!!notice && <Text accessibilityLiveRegion="polite" style={ui.body}>{notice}</Text>}
    <AdminDeletionPanel/>
    <View style={{borderTopWidth:1,borderTopColor:colors.border,paddingTop:24,marginTop:12}}><PostPanel admin /></View>
  </ScrollView>;
}
