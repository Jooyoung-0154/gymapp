package kr.gym;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
// 대상: NotificationService
// 본인 알림함·읽음·푸시 설정을 관리하고 확정 업무와 같은 트랜잭션으로 알림을 저장합니다.
@Service
class NotificationService {
 final JdbcTemplate db;final SecurityTools crypto;
 NotificationService(JdbcTemplate db,SecurityTools crypto){this.db=db;this.crypto=crypto;}
 static final Map<String,List<String>> GROUPS=Map.of("booking",List.of("PT_BOOKED","PT_CHANGED","PT_CANCELLED","PT_REMINDER","CHANGE_PROPOSAL","CHANGE_RESPONSE","LESSON_UNRECORDED"),"membership",List.of("FACILITY_EXPIRY","PT_EXPIRY"),"journal",List.of("JOURNAL"),"reward",List.of("REWARD"),"pause",List.of("PAUSE_RESULT"),"trainer",List.of("TRAINER_CHANGED"));
 void access(AuthService.Actor a){if(a==null||a.roles().isEmpty())throw new ApiError(403,"ACCESS_DENIED","로그인이 필요해요.");}
 Map<String,Object> inbox(AuthService.Actor a,String before){access(a);String cursor=before.isBlank()?"9223372036854775807":AuthService.id(before);var rows=db.queryForList("SELECT n.*,t.push_title FROM gym.notifications n JOIN gym.notification_types t ON t.code=n.type_code WHERE recipient_account_id=?::bigint AND visible_at<=now() AND purge_after>now() AND id<?::bigint ORDER BY id DESC LIMIT 51",a.id(),cursor);
  var page=rows.stream().limit(50).map(r->Map.of("id",r.get("id").toString(),"title",r.get("push_title"),"body",crypto.decrypt((byte[])r.get("body_ciphertext")),"type",r.get("type_code"),"date",((java.sql.Timestamp)r.get("visible_at")).toInstant().toString(),"read",r.get("read_at")!=null)).toList();
  return Map.of("items",page,"nextCursor",rows.size()>50?page.getLast().get("id"):"","unread",db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND read_at IS NULL AND visible_at<=now() AND purge_after>now()",Long.class,a.id()));
 }
 AuthService.Reply read(AuthService.Actor a,String id){access(a);int count=db.update("UPDATE gym.notifications SET read_at=COALESCE(read_at,now()) WHERE id=?::bigint AND recipient_account_id=?::bigint AND visible_at<=now() AND purge_after>now()",AuthService.id(id),a.id());if(count==0)throw new ApiError(404,"NOTIFICATION_NOT_FOUND","본인 알림을 찾을 수 없어요.");return AuthService.Reply.ok(Map.of("id",id,"read",true));}
 Map<String,Object> preferences(AuthService.Actor a){access(a);var values=new LinkedHashMap<String,Boolean>();var rows=db.queryForList("SELECT type_code,push_enabled FROM gym.notification_preferences WHERE account_id=?::bigint",a.id());GROUPS.forEach((group,codes)->values.put(group,rows.stream().filter(r->codes.contains(r.get("type_code"))).allMatch(r->Boolean.TRUE.equals(r.get("push_enabled")))));var versions=db.queryForList("SELECT version FROM gym.notification_preference_versions WHERE account_id=?::bigint",a.id());return Map.of("settings",values,"version",versions.isEmpty()?0:versions.getFirst().get("version"));}
 // 대상: savePreferences()
 // [처리 흐름] 계정 잠금과 버전 비교로 다른 기기의 설정을 조용히 덮어쓰지 않습니다.
 AuthService.Reply savePreferences(AuthService.Actor a,Map<String,Object> body){access(a);db.queryForList("SELECT id FROM gym.accounts WHERE id=?::bigint FOR UPDATE",a.id());var current=preferences(a);if(!(body.get("version") instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()!=((Number)current.get("version")).intValue())throw new ApiError(409,"PREFERENCES_CHANGED","다른 기기에서 설정이 변경됐어요. 다시 불러와 주세요.");if(!(body.get("settings") instanceof Map<?,?> settings)||settings.size()!=GROUPS.size()||!GROUPS.keySet().stream().allMatch(k->settings.get(k) instanceof Boolean))throw ApiError.invalid("알림 설정을 확인해 주세요.");GROUPS.forEach((group,codes)->{for(String code:codes)db.update("INSERT INTO gym.notification_preferences(account_id,type_code,push_enabled) VALUES(?::bigint,?,?) ON CONFLICT(account_id,type_code) DO UPDATE SET push_enabled=EXCLUDED.push_enabled,updated_at=now()",a.id(),code,settings.get(group));});db.update("INSERT INTO gym.notification_preference_versions(account_id,version) VALUES(?::bigint,1) ON CONFLICT(account_id) DO UPDATE SET version=notification_preference_versions.version+1",a.id());return AuthService.Reply.ok(preferences(a));}
 // 대상: member()
 // [기능] 푸시 설정과 무관하게 알림함 기록을 남깁니다. 원문은 암호화하고 사건·수신자 키로 중복을 막습니다.
 void member(String member,String type,String event,String message){emit("SELECT account_id FROM gym.members WHERE id=?::bigint",member,type,event,message);}
 void booking(String booking,String type,String event,String message){emit("SELECT m.account_id FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id WHERE b.id=?::bigint UNION SELECT t.account_id FROM gym.pt_bookings b JOIN gym.trainers t ON t.id=b.trainer_id WHERE b.id=?::bigint",booking,type,event,message);}
 void emit(String recipients,String id,String type,String event,String message){byte[] encrypted=crypto.encrypt(message);String sql="INSERT INTO gym.notifications(recipient_account_id,type_code,dedupe_key,body_ciphertext,key_ref,visible_at,purge_after) SELECT a.id,?,?||':'||a.id,?,'local-dev',now(),now()+interval '90 days' FROM gym.accounts a WHERE a.status='ACTIVE' AND a.id IN ("+recipients+") ON CONFLICT(dedupe_key) DO NOTHING";if(recipients.contains("UNION"))db.update(sql,type,event,encrypted,id,id);else db.update(sql,type,event,encrypted,id);}
}
