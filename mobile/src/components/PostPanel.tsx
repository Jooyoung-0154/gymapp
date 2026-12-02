import {useEffect,useRef,useState} from 'react';
import {ActivityIndicator,Linking,Modal,Pressable,StyleSheet,Switch,Text,TextInput,View} from 'react-native';
import {PostImagePanel} from './PostImagePanel';
import {useNavigate} from '../navigation/router';
import {authApi} from '../api/client';
import {ApiError,makeCommandKey,type GymPost} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';
const empty={type:'NOTICE' as const,title:'',body:'',pinned:false,videoLinks:[] as string[]};
// 대상: PostPanel()
// 공지사항 본문을 목록에서 바로 보여 주고 작성·수정 저장 시 바로 게시하며 삭제를 연결합니다.
export function PostPanel({admin=false,standalone=false}:{admin?:boolean;standalone?:boolean}){
 const navigate=useNavigate(),{expireSession}=useAuth();
 const [items,setItems]=useState<GymPost[]>([]),[selected,setSelected]=useState<GymPost|null>(null),[editing,setEditing]=useState(false);
 const [form,setForm]=useState(empty),[deleting,setDeleting]=useState<GymPost|null>(null);
 const [revision,setRevision]=useState(0),[cursor,setCursor]=useState(''),[next,setNext]=useState('');
 const [loading,setLoading]=useState(false),[busy,setBusy]=useState(false),[error,setError]=useState(''),[notice,setNotice]=useState('');
 const mounted=useRef(true),pending=useRef(false),keys=useRef(new Map<string,string>());
 function fail(e:unknown){if(!mounted.current)return;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'공지사항을 처리하지 못했어요.');}
 useEffect(()=>{
  let alive=true;const controller=new AbortController();setLoading(true);setError('');
  void authApi.posts(admin,'','NOTICE',cursor,controller.signal).then(result=>{if(alive){setItems(result.items);setNext(result.nextCursor);}}).catch(e=>{if(alive)fail(e);}).finally(()=>{if(alive)setLoading(false);});
  return()=>{alive=false;controller.abort();};
 },[admin,cursor,revision]);
 useEffect(()=>{mounted.current=true;return()=>{mounted.current=false;};},[]);
 function create(){setSelected(null);setForm(empty);setEditing(true);setNotice('');setError('');}
 async function edit(item:GymPost){
  if(pending.current||busy)return;pending.current=true;setBusy(true);setError('');setNotice('');
  try{const post=await authApi.post(admin,item.id);if(mounted.current){setSelected(post);setForm({...post,type:'NOTICE'});setEditing(true);}}
  catch(e){fail(e);}finally{pending.current=false;if(mounted.current)setBusy(false);}
 }
 function updatePost(post:GymPost){setItems(list=>list.map(item=>item.id===post.id?post:item));setSelected(current=>current?.id===post.id?post:current);}
 // 대상: command()
 // [처리 흐름] 통신 오류 시 같은 본문·버전의 명령키를 유지하여 저장·삭제 결과를 재확인합니다.
 async function command(id:string|null,body:object,kind:'save'|'delete'){
  if(pending.current)return;pending.current=true;setBusy(true);setError('');setNotice('');
  const identity=JSON.stringify({id,body,kind}),key=keys.current.get(identity)??makeCommandKey();keys.current.set(identity,key);
  try{
   if(kind==='delete'){
    if(!deleting)return;
    await authApi.deletePost(deleting.id,deleting.version,key);if(!mounted.current)return;
    setItems(list=>list.filter(item=>item.id!==deleting.id));setDeleting(null);setNotice('공지사항을 삭제했습니다.');
   }else{
    const post=await authApi.savePost(id,body,key);if(!mounted.current)return;
    updatePost(post);setEditing(false);setSelected(null);setNotice('공지사항을 저장했습니다.');
   }
   keys.current.delete(identity);setRevision(value=>value+1);
  }catch(e){if(e instanceof ApiError&&e.status>=400&&e.status<500)keys.current.delete(identity);fail(e);}
  finally{pending.current=false;if(mounted.current)setBusy(false);}
 }
 function attachments(post:GymPost){return <>
  <PostImagePanel post={post} admin={false} disabled={busy} onChange={updatePost} onBusyChange={setBusy}/>
  {post.videoLinks.map((url,index)=><Pressable accessibilityRole="link" key={url+index} onPress={()=>void Linking.openURL(url).catch(fail)} style={ui.secondary}><Text style={ui.secondaryText}>영상 보기 {index+1}</Text><Text style={ui.caption}>{url}</Text></Pressable>)}
 </>;}
 return <View style={{gap:16}}>
  {(admin||standalone)&&<View style={styles.header}>
   <Text accessibilityRole="header" style={ui.title}>공지사항</Text>
   {admin&&<View style={styles.create}><OutlineButton label="공지사항 작성" disabled={busy||editing} onPress={create}/></View>}
  </View>}
  {standalone&&<Pressable accessibilityRole="button" onPress={()=>navigate('/')} style={ui.secondary}><Text style={ui.secondaryText}>돌아가기</Text></Pressable>}
  {!!error&&!deleting&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}{!!notice&&<Text accessibilityLiveRegion="polite" style={ui.body}>{notice}</Text>}
  {editing?<>
   <TextInput accessibilityLabel="공지사항 제목" placeholder="제목" maxLength={200} value={form.title} editable={!busy} onChangeText={title=>setForm(value=>({...value,title}))} style={[ui.secondary,ui.body,{padding:12}]}/>
   <TextInput accessibilityLabel="공지사항 본문" placeholder="내용" multiline maxLength={20000} value={form.body} editable={!busy} onChangeText={body=>setForm(value=>({...value,body}))} style={[ui.secondary,ui.body,{padding:12,minHeight:220,textAlignVertical:'top'}]}/>
   {selected?<PostImagePanel post={selected} admin disabled={busy} onChange={updatePost} onBusyChange={setBusy}/>:<Text style={ui.caption}>글을 먼저 저장하면 수정 화면에서 이미지를 첨부할 수 있어요.</Text>}
   <View style={ui.row}><Text style={ui.body}>공지 상단 고정</Text><Switch accessibilityLabel="공지 상단 고정" disabled={busy} value={form.pinned} onValueChange={pinned=>setForm(value=>({...value,pinned}))}/></View>
   <View style={styles.actions}><OutlineButton label="저장" disabled={busy||!form.title.trim()||!form.body.trim()} onPress={()=>void command(selected?.id??null,{...form,publish:true,version:selected?.version},'save')}/><OutlineButton label="취소" tone="red" disabled={busy} onPress={()=>{setEditing(false);setSelected(null);setError('');}}/></View>
  </>:<>
   {loading&&<ActivityIndicator color={colors.primary}/>}
   {items.map(item=><View key={item.id} style={[ui.card,styles.noticeCard]}>
    <Text style={[ui.title,styles.noticeTitle]}>{item.title}</Text>
    <View style={styles.noticeDivider}/>
    <Text selectable style={[ui.body,styles.noticeBody]}>{item.body}</Text>
    {attachments(item)}
    <View style={styles.footer}>
     <Text style={ui.caption}>{item.date}</Text>
     {admin&&<View style={styles.cardActions}><OutlineButton label="수정" accessibilityLabel={item.title+' 수정'} disabled={busy} onPress={()=>void edit(item)}/><OutlineButton label="삭제" accessibilityLabel={item.title+' 삭제'} tone="red" disabled={busy} onPress={()=>{setDeleting(item);setError('');setNotice('');}}/></View>}
    </View>
   </View>)}
   {!loading&&!error&&!items.length&&<Text style={ui.body}>등록된 공지사항이 없어요.</Text>}
   {!!next&&!loading&&<Pressable accessibilityRole="button" disabled={busy} onPress={()=>setCursor(next)} style={ui.secondary}><Text style={ui.secondaryText}>다음 페이지</Text></Pressable>}
   {!!cursor&&<Pressable accessibilityRole="button" disabled={busy} onPress={()=>setCursor('')} style={ui.secondary}><Text style={ui.secondaryText}>첫 페이지</Text></Pressable>}
  </>}
  {/* [처리 흐름] 취소하면 창 자체를 바로 제거해 닫히는 동안 제목이 빈 값으로 바뀌지 않게 합니다. */}
  {deleting&&<Modal transparent visible animationType="none" onRequestClose={()=>{if(!busy)setDeleting(null);}}>
   <View style={styles.scrim}><View accessibilityViewIsModal style={styles.dialog}>
    <Text accessibilityRole="header" style={ui.title}>공지사항 삭제</Text><Text style={ui.body}>“{deleting.title}” 공지사항을 삭제할까요?</Text>
    {!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
    <View style={styles.actions}><OutlineButton label="취소" disabled={busy} onPress={()=>setDeleting(null)}/><OutlineButton label={busy?'삭제 중…':'삭제'} tone="red" disabled={busy} onPress={()=>{if(deleting)void command(deleting.id,{publication:'DELETE',version:deleting.version,confirmed:true},'delete');}}/></View>
   </View></View>
  </Modal>}
 </View>;
}
// 대상: OutlineButton()
// [기능] 파란 수정/저장·빨간 삭제/취소 버튼에 같은 크기·사각 테두리·hover 배경을 적용합니다.
function OutlineButton({label,tone='blue',disabled=false,onPress,accessibilityLabel}:{label:string;tone?:'blue'|'red';disabled?:boolean;onPress:()=>void;accessibilityLabel?:string}){
 const [hovered,setHovered]=useState(false);const red=tone==='red';
 return <Pressable accessibilityRole="button" accessibilityLabel={accessibilityLabel} disabled={disabled} onPress={onPress} onHoverIn={()=>setHovered(true)} onHoverOut={()=>setHovered(false)} style={({pressed})=>[styles.action,red?styles.red:styles.blue,!disabled&&(hovered||pressed)&&(red?styles.redHover:styles.blueHover),disabled&&ui.disabled]}><Text style={[ui.secondaryText,styles.actionText,red?styles.redText:styles.blueText]}>{label}</Text></Pressable>;
}
// 대상: styles
// [정의] 제목과 오른쪽 작성 버튼, 카드 오른쪽 아래 동작을 화면 폭에 맞춰 배치합니다.
const styles=StyleSheet.create({
 noticeCard:{borderWidth:2,borderColor:'#A58A78'},
 noticeTitle:{fontSize:19,lineHeight:28},noticeBody:{marginLeft:14},
 noticeDivider:{height:1,backgroundColor:'#D8C8BB'},
 header:{flexDirection:'row',alignItems:'center',justifyContent:'space-between',flexWrap:'wrap',gap:12},
 create:{marginLeft:'auto'},
 footer:{flexDirection:'row',alignItems:'flex-end',justifyContent:'space-between',flexWrap:'wrap',gap:10},
 cardActions:{marginLeft:'auto',flexDirection:'row',gap:10},actions:{flexDirection:'row',justifyContent:'flex-end',flexWrap:'wrap',gap:10},
 action:{minWidth:64,minHeight:32,paddingHorizontal:12,paddingVertical:4,borderWidth:1,borderRadius:4,alignItems:'center',justifyContent:'center',backgroundColor:'#FFFFFF'},
 actionText:{fontSize:12,lineHeight:20},
 blue:{borderColor:'#2463B5'},blueText:{color:'#2463B5'},blueHover:{backgroundColor:'#E8F1FF'},
 red:{borderColor:'#C62828'},redText:{color:'#C62828'},redHover:{backgroundColor:'#FDECEC'},
 scrim:{flex:1,backgroundColor:colors.scrim,alignItems:'center',justifyContent:'center',padding:24},
 dialog:{width:'100%',maxWidth:420,borderRadius:12,backgroundColor:colors.card,padding:24,gap:18},
});
