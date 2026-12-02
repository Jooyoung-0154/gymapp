import {useState} from 'react';
import {ActivityIndicator,Pressable,Text,View} from 'react-native';
import {useNotifications} from '../hooks/useNotifications';
import {useNavigate} from '../navigation/router';
import {NotificationPreferencesPanel} from './NotificationPreferencesPanel';
import {memberStyles as ui} from './memberStyles';
// 대상: NotificationInboxPanel()
// 회원·트레이너가 같은 알림함 화면에서 본문·읽음·이전 알림을 확인합니다.
export function NotificationInboxPanel({inbox}:{inbox:ReturnType<typeof useNotifications>}){
 const [selected,setSelected]=useState<string|null>(null);
 return <View style={{gap:14}}>
 {!!inbox.error&&<Text accessibilityRole="alert" style={ui.body}>{inbox.error}</Text>}
 {(inbox.data?.items??[]).map(item=><Pressable key={item.id} accessibilityRole="button" onPress={()=>{setSelected(item.id);void inbox.read(item.id);}} style={ui.card}><View style={ui.row}><Text style={[ui.title,ui.fill]}>{item.title}</Text>{!item.read&&<Text style={ui.link}>NEW</Text>}</View><Text style={ui.caption}>{new Date(item.date).toLocaleString('ko-KR',{timeZone:'Asia/Seoul',hour12:false})}</Text>{selected===item.id&&<Text style={ui.body}>{item.body}</Text>}</Pressable>)}
 {inbox.loading&&<ActivityIndicator/>}{!inbox.loading&&!inbox.error&&!inbox.data?.items.length&&<Text style={ui.body}>도착한 알림이 없어요.</Text>}
 {!!inbox.data?.nextCursor&&<Pressable accessibilityRole="button" disabled={inbox.loading} onPress={()=>void inbox.more()} style={ui.secondary}><Text style={ui.secondaryText}>이전 알림 더 보기</Text></Pressable>}
 <Pressable accessibilityRole="button" disabled={inbox.loading} onPress={()=>void inbox.refresh()} style={ui.secondary}><Text style={ui.secondaryText}>새로고침</Text></Pressable>
 </View>;
}
export function NotificationPage({settings=false}:{settings?:boolean}){
 const navigate=useNavigate(),inbox=useNotifications(!settings);
 return <View style={{gap:16}}><Text accessibilityRole="header" style={ui.title}>{settings?'알림 설정':'알림함'}</Text><Pressable accessibilityRole="button" onPress={()=>navigate('/')} style={ui.secondary}><Text style={ui.secondaryText}>돌아가기</Text></Pressable>{settings?<NotificationPreferencesPanel/>:<NotificationInboxPanel inbox={inbox}/>}</View>;
}
