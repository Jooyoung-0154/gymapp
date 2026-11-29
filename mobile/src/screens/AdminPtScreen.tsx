// [목적] 회원 검색·현재 담당 조회·트레이너 변경·PT 등록·시간표 편집을 연결합니다.
import { filterPeople, personPhone } from '../utils/personSearch';
import { useCallback, useEffect, useState } from 'react';
import { ActivityIndicator, Alert, Platform, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import { authApi } from '../api/client';
import type { PtSettings, TrainerAssignment } from '../api/authApi';
import { TrainerScheduleEditor } from '../components/TrainerScheduleEditor';
import { memberStyles as ui } from '../components/memberStyles';
import { colors, fonts } from '../theme/warmWellness';
import { useDebouncedAdminSearch } from '../hooks/useDebouncedAdminSearch';

export function AdminPtScreen() {
  const [settings, setSettings] = useState<PtSettings | null>(null);
  const [mode, setMode] = useState<'pass' | 'trainer' | 'slot'>('pass');
  const [member, setMember] = useState(''), [trainer, setTrainer] = useState(''), [account, setAccount] = useState('');
  const [credits, setCredits] = useState('');
  const [assignment,setAssignment]=useState<TrainerAssignment|null>(null),[assignmentLoading,setAssignmentLoading]=useState(false);
  const [searchVersion, setSearchVersion] = useState(0);
  const [busy, setBusy] = useState(false), [message, setMessage] = useState(''), [error, setError] = useState('');
  async function refresh() { setAssignmentLoading(!!member); try { setSettings(await authApi.ptSettings()); if(member)setAssignment(await authApi.trainerAssignment(member)); setError(''); } catch(e) { setError((e as Error).message); } finally {setAssignmentLoading(false);} }
  useEffect(() => { void refresh(); }, []);
  useEffect(()=>{
    let current=true;setTrainer('');setAssignment(null);setMessage('');setError('');
    if(!member){setAssignmentLoading(false);return;}
    setAssignmentLoading(true);
    void authApi.trainerAssignment(member).then(value=>{if(current)setAssignment(value);}).catch(e=>{if(current)setError(e instanceof Error?e.message:'담당 정보를 불러오지 못했어요.');}).finally(()=>{if(current)setAssignmentLoading(false);});
    return()=>{current=false;};
  },[member]);
  async function assign(){
    if(busy||!member||!trainer||!assignment||assignmentLoading)return;setBusy(true);setError('');setMessage('');
    try{await authApi.assignTrainer(member,trainer,assignment.assignmentId);setAssignment(await authApi.trainerAssignment(member));setMessage('담당 트레이너를 연결했습니다. 기존 예약·수업 기록은 원래 트레이너에게 유지됩니다.');}
    catch(e){setError(e instanceof Error?e.message:'담당 트레이너를 변경하지 못했어요.');}finally{setBusy(false);}
  }
  async function save() {
    if(busy)return;setBusy(true);setError('');setMessage('');
    try {
      if(mode === 'trainer') { if(!account)throw new Error('트레이너로 등록할 계정을 선택해 주세요.'); await authApi.addTrainer(account);setMessage('트레이너로 등록했어요.');setAccount('');await refresh(); }
      else if(mode === 'pass') { if(!member || !trainer)throw new Error('회원과 담당 트레이너를 선택해 주세요.'); if(assignmentLoading||!assignment)throw new Error('현재 담당 정보를 먼저 확인해 주세요.'); const registeredCredits = Number(credits); await authApi.addPtPass({accountId:member,trainerId:trainer,credits:registeredCredits}); const notice = `${registeredCredits}회 등록했습니다.`; setMessage(notice);setCredits('');setSearchVersion(version => version + 1);try{setAssignment(await authApi.trainerAssignment(member));}catch{setAssignment(null);setError('등록은 완료됐지만 담당 조회를 다시 해야 해요. 목록을 새로고침해 주세요.');}if (Platform.OS === 'web') globalThis.alert(notice); else Alert.alert('PT 등록 완료', notice); }

    } catch(e) {setError((e as Error).message);} finally {setBusy(false);}
  }
  function choices(label: string, values: Person[], selected: string, select: (value: string) => void) {
    return <PersonPicker key={label} label={label} values={values} selected={selected} onSelect={select} disabled={busy} refreshVersion={searchVersion} searchKind={label === 'PT 이용 회원' ? 'member' : label === '트레이너로 등록할 계정' ? 'account' : undefined} />;
  }
  return <ScrollView contentContainerStyle={{padding:22,gap:32,paddingBottom:32}} keyboardShouldPersistTaps="handled">
    <Text accessibilityRole="header" style={ui.title}>PT 이용권·시간표</Text>
    <View style={[ui.row,{flexWrap:'wrap',justifyContent:'flex-start',gap:8}]}>{([{key:'pass',label:'PT 이용권 등록'},{key:'trainer',label:'트레이너 등록'},{key:'slot',label:'시간표 설정'}] as const).map(item=><Pressable key={item.key} accessibilityRole="button" accessibilityState={{selected:mode===item.key}} disabled={busy} onPress={()=>{setMode(item.key);setMessage('');setError('');}} style={[ui.secondary,{borderColor:colors.readableMuted},mode===item.key&&{borderColor:colors.primary,backgroundColor:colors.congestion}]}><Text style={ui.secondaryText}>{item.label}</Text></Pressable>)}</View>
    {!settings && !error && <ActivityIndicator color={colors.primary} />}
    {mode==='trainer' && choices('트레이너로 등록할 계정',settings?.accounts??[],account,setAccount)}
    {mode==='pass' && choices('PT 이용 회원',[],member,setMember)}
    {mode!=='trainer' && choices('담당 트레이너',settings?.trainers??[],trainer,setTrainer)}
    {mode==='pass' && !!member && <View style={ui.card}><Text style={ui.title}>현재 담당 트레이너 · {assignmentLoading?'조회 중':assignment?.trainerName??'조회 필요'}</Text><Pressable accessibilityRole="button" disabled={busy||assignmentLoading||!assignment||!trainer} onPress={()=>void assign()} style={[ui.secondary,(busy||assignmentLoading||!assignment||!trainer)&&ui.disabled]}><Text style={ui.secondaryText}>담당 트레이너 연결·변경</Text></Pressable></View>}
    {mode==='pass' && <View style={ui.card}><Text style={ui.title}>PT 등록 횟수</Text><Text style={ui.caption}>PT 사용 기간은 회원에게 직접 안내해 주세요. 시스템에서는 횟수만 관리해요.</Text><TextInput accessibilityLabel="PT 등록 횟수" placeholder="등록 횟수" keyboardType="number-pad" value={credits} onChangeText={setCredits} editable={!busy} style={[ui.secondary,ui.body,{padding:12}]}/></View>}
    {mode==='slot' && <TrainerScheduleEditor trainerId={trainer} onBusyChange={setBusy} />}
    {!!error && <Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!message && <Text accessibilityLiveRegion="polite" style={ui.body}>{message}</Text>}
    {mode!=='slot' && <Pressable accessibilityRole="button" disabled={busy||!settings} onPress={()=>void save()} style={[ui.button,(busy||!settings)&&ui.disabled]}><Text style={ui.buttonText}>{busy?'처리 중…':mode==='trainer'?'트레이너 등록':mode==='pass'?'PT 이용권 등록':'시간표 저장'}</Text></Pressable>}
    <Pressable accessibilityRole="button" disabled={busy} onPress={()=>void refresh()} style={ui.secondary}><Text style={ui.secondaryText}>목록 새로고침</Text></Pressable>
  </ScrollView>;
}


type Person = { id: string; name: string; phone?: string; ptRemaining?: number };
function PersonPicker({ label, values, selected, onSelect, disabled, searchKind, refreshVersion }: { label: string; values: Person[]; selected: string; onSelect: (id: string) => void; disabled: boolean; searchKind?: 'member' | 'account'; refreshVersion: number }) {
  const [query, setQuery] = useState('');
  const search = useCallback((keyword: string, signal: AbortSignal) =>
    authApi.searchPtPeople(searchKind!, keyword, signal), [searchKind]);
  const { data, searching, error: searchError } = useDebouncedAdminSearch(searchKind ? query : '', search, refreshVersion);
  const hasMore = data?.hasMore;
  const awaitingSearch = !!searchKind && !query.trim();
  const visible = searchKind ? data?.people ?? [] : filterPeople(values, query);
  return <View style={[ui.card, {minHeight: 292, gap: 18, paddingVertical: 28, backgroundColor: '#EBDCCB', borderWidth: 1, borderColor: '#C7AD94'}]}>
    <Text style={ui.title}>{label}</Text>
    {!!searchKind && <TextInput accessibilityLabel={`${label} 이름 또는 전화번호 검색`} placeholder="이름 또는 전화번호 검색" value={query} onChangeText={setQuery} editable={!disabled} autoCapitalize="none" autoCorrect={false} clearButtonMode="while-editing" style={[ui.secondary, ui.body, { paddingHorizontal: 14 }]} />}
    {searching && <ActivityIndicator accessibilityLabel="검색 중" color={colors.primary} />}
    {!!searchError && <Text accessibilityRole="alert" style={ui.link}>{searchError}</Text>}
    {!awaitingSearch && !searching && !searchError && <Text style={ui.caption}>{visible.length}명 표시{hasMore ? ' · 결과가 많아요. 검색어를 더 입력해 주세요.' : ''}</Text>}
    {!awaitingSearch && !searching && !searchError && !visible.length && <Text style={ui.caption}>{query.trim() ? '검색 결과가 없어요. 이름이나 전화번호를 다시 확인해 주세요.' : '선택할 항목이 없어요.'}</Text>}
    {!!visible.length && <View style={{flexDirection: 'row', flexWrap: 'wrap', gap: 14}}>
    {visible.map(value => <Pressable key={value.id} accessibilityRole="button" accessibilityLabel={`${value.name || '닉네임 설정 전'} ${personPhone(value.phone)}`} accessibilityState={{ selected: selected === value.id, disabled }} disabled={disabled} onPress={() => onSelect(value.id)} style={[ui.secondary, { width: 156, minHeight: 88, borderRadius: 12, borderWidth: 2, borderColor: '#A58C79', backgroundColor: '#F6EBDD', paddingHorizontal: 10, paddingVertical: 14, gap: 8, justifyContent: 'center' }, selected === value.id && { borderColor: colors.primary, backgroundColor: colors.congestion }]}>
      <Text numberOfLines={1} style={[ui.secondaryText, {fontSize: 14, color: colors.ink, fontFamily: fonts.bold}]}>{value.name || '닉네임 설정 전'}</Text>
      {!!value.phone && <Text numberOfLines={1} style={[ui.caption, {fontSize: 12, lineHeight: 20, color: colors.ink, fontFamily: fonts.medium}]}>{personPhone(value.phone)}</Text>}
      {searchKind === 'member' && <Text style={[ui.badge, {fontFamily: fonts.bold}]}>잔여 PT {value.ptRemaining ?? 0}회</Text>}
    </Pressable>)}
    </View>}
  </View>;
}
