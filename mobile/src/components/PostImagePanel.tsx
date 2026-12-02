import {useRef,useState} from 'react';
import {ActivityIndicator,Image,Pressable,Text,View} from 'react-native';
import * as ImagePicker from 'expo-image-picker';
import {authApi,apiBaseUrl} from '../api/client';
import {ApiError,makeCommandKey,type GymPost} from '../api/authApi';
import {useAuth} from '../state/AuthContext';
import {memberStyles as ui} from './memberStyles';
import {colors} from '../theme/warmWellness';
// 대상: PostImagePanel()
// 관리자 사진 선택·첨부 삭제와 권한 검사 URL을 사용하는 이미지 표시를 담당합니다.
export function PostImagePanel({post,admin,disabled,onChange,onBusyChange}:{post:GymPost;admin:boolean;disabled:boolean;onChange:(post:GymPost)=>void;onBusyChange:(busy:boolean)=>void}){
 const {expireSession}=useAuth();const [busy,setBusy]=useState(false),[error,setError]=useState(''),[failed,setFailed]=useState<string[]>([]);
 const pending=useRef(false),retry=useRef<{image:string|null;base64?:string;version:number;key:string}|null>(null);
 // 대상: change()
 // [처리 흐름] 응답 유실 시 사진과 버전을 유지해 같은 요청만 재확인하고 새 첨부는 잠시 막습니다.
 async function change(image:string|null,repeat=false){
  if(pending.current||disabled)return;pending.current=true;setBusy(true);onBusyChange(true);setError('');
  try{
   let operation=retry.current;
   if(!repeat){
    let base64:string|undefined;
    if(image===null){const picked=await ImagePicker.launchImageLibraryAsync({mediaTypes:['images'],base64:true,quality:1,allowsEditing:false,allowsMultipleSelection:false});if(picked.canceled)return;const asset=picked.assets[0];if(asset.mimeType&&!(['image/jpeg','image/png','image/webp'].includes(asset.mimeType.toLowerCase())))throw new Error('JPEG·PNG·WebP 이미지만 선택해 주세요.');if((asset.fileSize??0)>5242880)throw new Error('이미지는 한 장당 5MB까지 첨부할 수 있어요.');base64=asset.base64??undefined;if(!base64||base64.length>6990508)throw new Error('5MB 이하의 JPEG·PNG·WebP 이미지를 선택해 주세요.');}
    operation={image,base64,version:post.version,key:makeCommandKey()};retry.current=operation;
   }
   if(!operation)return;
   const result=await authApi.changePostImage(post.id,operation.image,operation.version,operation.base64,operation.key);retry.current=null;setFailed([]);onChange(result);
  }catch(e){if(e instanceof ApiError&&e.status>=400&&e.status<500)retry.current=null;if(e instanceof ApiError&&e.status===401)expireSession();else setError(e instanceof Error?e.message:'이미지를 처리하지 못했어요.');}
  finally{pending.current=false;setBusy(false);onBusyChange(false);}
 }
 return <View style={{gap:12}}>
  {(post.images??[]).map(image=><View key={image.id} style={ui.card}>
   {failed.includes(image.id)?<Text style={ui.body}>이미지를 불러오지 못했어요. 게시 상태나 연결을 확인해 주세요.</Text>:<Image accessibilityLabel={`첨부 이미지 ${image.position}`} source={{uri:apiBaseUrl+'/api/v1/posts/'+post.id+'/images/'+image.id,cache:'reload'}} style={{width:'100%',height:260}} resizeMode="contain" onError={()=>setFailed(list=>list.includes(image.id)?list:[...list,image.id])}/>}
   {admin&&<Pressable accessibilityRole="button" disabled={disabled||busy||!!retry.current} onPress={()=>void change(image.id)} style={ui.secondary}><Text style={ui.secondaryText}>이미지 {image.position} 삭제</Text></Pressable>}
  </View>)}
  {admin&&<><Text style={ui.caption}>JPEG·PNG·WebP · 한 장당 5MB · 최대 5장 ({post.images?.length??0}/5)</Text>
   {retry.current?<Pressable accessibilityRole="button" disabled={disabled||busy} onPress={()=>void change(null,true)} style={ui.button}><Text style={ui.buttonText}>첨부 처리 결과 다시 확인</Text></Pressable>:<Pressable accessibilityRole="button" disabled={disabled||busy||(post.images?.length??0)>=5} onPress={()=>void change(null)} style={[ui.secondary,(disabled||busy||(post.images?.length??0)>=5)&&ui.disabled]}><Text style={ui.secondaryText}>이미지 첨부</Text></Pressable>}
  </>}
  {busy&&<ActivityIndicator color={colors.primary}/>}{!!error&&<Text accessibilityRole="alert" style={ui.link}>{error}</Text>}
 </View>;
}
