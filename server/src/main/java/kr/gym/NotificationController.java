package kr.gym;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
// 대상: NotificationController
// 본인 알림 조회·읽음·설정 API를 인증 및 명령키 처리에 연결합니다.
@RestController
@RequestMapping("/api/v1/me")
class NotificationController {
 final NotificationService notifications;final AuthService auth;final NotificationStreams streams;
 NotificationController(NotificationService n,AuthService a,NotificationStreams streams){notifications=n;auth=a;this.streams=streams;}
 AuthService.Actor actor(Authentication a){return (AuthService.Actor)a.getPrincipal();}
 // 대상: stream()
 // [기능] 쿠키로 인증한 본인 SSE 연결을 열고 중간 프록시의 버퍼링·캐시를 방지합니다.
 @GetMapping(value="/notifications/stream",produces="text/event-stream")
 org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.SseEmitter> stream(Authentication a) throws java.io.IOException {
  return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("X-Accel-Buffering","no").body(streams.open(actor(a)));
 }
 @GetMapping("/notifications") Map<String,Object> inbox(Authentication a,@RequestParam(defaultValue="") String before){return Map.of("data",notifications.inbox(actor(a),before));}
 @GetMapping("/notification-preferences") Map<String,Object> preferences(Authentication a){return Map.of("data",notifications.preferences(actor(a)));}
 @PostMapping({"/notifications/{id}/read","/notification-preferences"}) Map<String,Object> command(Authentication a,@PathVariable(required=false) String id,@RequestBody Map<String,Object> body,@RequestHeader("Idempotency-Key") String key){var who=actor(a);var reply=auth.operation("account:"+who.id(),id==null?"/me/notification-preferences":"/me/notifications/"+id+"/read",key,body,()->id==null?notifications.savePreferences(who,body):notifications.read(who,id));if(reply.status()>=400)throw new ApiError(reply.status(),reply.data().get("errorCode").toString(),reply.data().get("errorMessage").toString());return Map.of("data",reply.data());}
 @ExceptionHandler(ApiError.class) org.springframework.http.ResponseEntity<?> error(ApiError e){return org.springframework.http.ResponseEntity.status(e.status).body(Map.of("error",Map.of("code",e.code,"message",e.getMessage())));}
}
