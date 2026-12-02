import type {PreviewBooking} from './bookingPreview';
// 대상: saveAndRefreshBooking()
// 예약 저장과 후속 조회의 결과를 분리하여 조회 실패 때문에 저장 명령을 재전송하지 않습니다.
export async function saveAndRefreshBooking(options:{save:()=>Promise<{booking:PreviewBooking}>;apply:(booking:PreviewBooking)=>void;refresh:()=>Promise<boolean>}):Promise<{ok:true;booking:PreviewBooking;refreshed:boolean}>{
 const result=await options.save();options.apply(result.booking);
 let refreshed=false;try{refreshed=await options.refresh();}catch{refreshed=false;}
 return {ok:true,booking:result.booking,refreshed};
}
