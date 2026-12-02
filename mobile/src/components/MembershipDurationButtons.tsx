import { Pressable, Text, View } from 'react-native';
import { membershipExpiry, type MembershipDuration } from '../utils/adminNavigation';
import { memberStyles as ui } from './memberStyles';
import { InfoTip } from './InfoTip';

// 대상: MembershipDurationButtons()
// 현재 만료일에 선택한 기간을 누적하고 처음에는 시작일을 포함해 계산합니다.
export function MembershipDurationButtons({startsOn, expiresOn, disabled, onSelect}: {startsOn: string; expiresOn: string; disabled: boolean; onSelect: (expiresOn: string) => void}) {
  return <View style={{gap:10,zIndex:2}}>
    <View style={[ui.row,{justifyContent:'flex-start',gap:6}]}><Text style={ui.caption}>기간 빠른 선택</Text><InfoTip text="시작일을 먼저 입력해 주세요. 만료일이 없으면 시작일을 포함해 계산하고, 만료일이 있으면 그 다음 날부터 선택한 기간을 누적해요. 만료일을 비우면 시작일부터 다시 계산할 수 있어요." /></View>
    <View style={{flexDirection:'row',gap:6}}>{([{value:30,label:'+1달',detail:'(30일)'},{value:90,label:'+3달',detail:'(90일)'},{value:180,label:'+6달',detail:'(180일)'},{value:'year',label:'+1년',detail:''}] as {value: MembershipDuration; label: string; detail: string}[]).map(item=>{
      const expiry=membershipExpiry(startsOn,item.value,expiresOn),unavailable=disabled||!expiry;
      return <Pressable key={item.value} accessibilityRole="button" accessibilityLabel={`${item.label} ${item.detail} 기간 추가`} disabled={unavailable} onPress={()=>{if(expiry)onSelect(expiry);}} style={[ui.secondary,{flex:1,minWidth:0,borderRadius:6,minHeight:46,paddingHorizontal:4,paddingVertical:6,gap:0},unavailable&&ui.disabled]}><Text style={[ui.secondaryText,{fontSize:12,lineHeight:18}]}>{item.label}</Text>{!!item.detail&&<Text style={[ui.caption,{fontSize:10,lineHeight:14}]}>{item.detail}</Text>}</Pressable>;
    })}</View>
  </View>;
}
