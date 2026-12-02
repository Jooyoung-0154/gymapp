import { Text, View } from 'react-native';
import { membershipTotalDays } from '../utils/adminNavigation';
import { memberStyles as ui } from './memberStyles';
import { colors } from '../theme/warmWellness';

// 대상: MembershipTotalDays()
// 시작일·만료일을 모두 포함한 총 등록일수를 표시합니다.
export function MembershipTotalDays({startsOn,expiresOn}: {startsOn: string; expiresOn: string}) {
  const total=membershipTotalDays(startsOn,expiresOn);
  return <View accessibilityLiveRegion="polite" style={{padding:14,borderRadius:10,backgroundColor:colors.congestion,gap:4}}>
    <Text style={ui.caption}>총 등록일수</Text>
    <Text style={[ui.number,{fontSize:28,lineHeight:36}]}>{total??'—'}<Text style={[ui.body,{color:colors.primary}]}> 일</Text></Text>
  </View>;
}
