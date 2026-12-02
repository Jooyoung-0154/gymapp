import { useEffect, useRef, useState } from 'react';
import { AppState, Modal, Pressable, Text, View } from 'react-native';
import { authApi } from '../api/client';
import type { FacilityStatus } from '../api/authApi';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';
import { dateLabel } from '../utils/bookingPreview';

// 대상: FacilityHolidayNotice()
// 서버의 휴무 상태를 확인하고 회원별·날짜별 한 번의 홈 안내창을 표시합니다.
export function FacilityHolidayNotice({active, accountId}: {active: boolean; accountId?: string}) {
  const [notice, setNotice] = useState<FacilityStatus|null>(null);
  const dismissed = useRef(new Set<string>());
  useEffect(() => {
    setNotice(null);
    if(!active || !accountId)return;
    let current=true,latest=0;
    async function refresh() {
      const request=++latest;
      try {
        const status=await authApi.facilityStatus();
        if(current && request===latest)setNotice(status.closed&&!dismissed.current.has(`${accountId}:${status.date}`)?status:null);
      } catch {if(current && request===latest)setNotice(null);}
    }
    void refresh();
    const timer=setInterval(()=>void refresh(),60000);
    const subscription=AppState.addEventListener('change',state=>{if(state==='active')void refresh();});
    return ()=>{current=false;clearInterval(timer);subscription.remove();};
  },[active,accountId]);
  function dismiss() {if(notice&&accountId)dismissed.current.add(`${accountId}:${notice.date}`);setNotice(null);}
  return <Modal transparent animationType="fade" visible={active&&!!notice} onRequestClose={dismiss}>
    <View style={{flex:1,backgroundColor:colors.scrim,alignItems:'center',justifyContent:'center',padding:24}}>
      <View accessibilityViewIsModal style={[ui.card,{width:320,maxWidth:'100%',gap:16,borderWidth:1,borderColor:colors.border}]}>
        <Text accessibilityRole="alert" style={[ui.title,{fontSize:18,lineHeight:28}]}>오늘은 휴무일입니다</Text>
        <Text style={ui.body}>{notice?.name}</Text>
        <Text style={ui.body}>{notice ? dateLabel(notice.date) : ''} · {notice?.kind==='REGULAR'?'정기 휴무':'휴무'}</Text>
        <Pressable accessibilityRole="button" onPress={dismiss} style={ui.button}><Text style={ui.buttonText}>확인</Text></Pressable>
      </View>
    </View>
  </Modal>;
}
