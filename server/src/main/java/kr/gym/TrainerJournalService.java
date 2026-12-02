package kr.gym;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
// 대상: TrainerJournalService
// 로그인한 트레이너 본인의 완료 수업만 일지 작성·수정하도록 검증하고 암호화합니다.
class TrainerJournalService {
    final JdbcTemplate db;final SecurityTools crypto;
    TrainerJournalService(JdbcTemplate db,SecurityTools crypto){this.db=db;this.crypto=crypto;}
    // 대상: trainer()
    // [기능] 요청 본문이 아닌 로그인 계정에서 활성 트레이너 ID를 구해 타인 ID 위조를 막습니다.
    private String trainer(AuthService.Actor actor){
        if(actor==null||!actor.roles().contains("TRAINER"))throw new ApiError(403,"ACCESS_DENIED","트레이너 계정으로 로그인해 주세요.");
        var rows=db.queryForList("SELECT t.id FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE a.id=?::bigint AND t.status='ACTIVE' AND a.status='ACTIVE'",actor.id());
        if(rows.isEmpty())throw new ApiError(403,"TRAINER_INACTIVE","활성 트레이너 계정이 아니에요.");return rows.getFirst().get("id").toString();
    }
    // 대상: lessons()
    // [기능] 끝난 본인 수업만 반환하고 제한된 일지 본문은 노출하지 않습니다.
    Map<String,Object> lessons(AuthService.Actor actor){
        String trainer=trainer(actor);var rows=db.queryForList("SELECT b.*,a.display_name_ciphertext,a.status member_account_status,j.body_ciphertext,j.status journal_status,j.version journal_version FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id JOIN gym.accounts a ON a.id=m.account_id LEFT JOIN gym.pt_journals j ON j.booking_id=b.id WHERE a.status<>'WITHDRAWN' AND b.trainer_id=?::bigint AND b.status IN ('CONFIRMED','ENDED') AND b.ends_at<=now() ORDER BY b.starts_at DESC",trainer);
        return Map.of("lessons",rows.stream().map(row->{
            boolean visible="VISIBLE".equals(row.get("journal_status"));
            var result=new LinkedHashMap<String,Object>();result.put("id",row.get("id").toString());result.put("memberName",crypto.decrypt((byte[])row.get("display_name_ciphertext")));result.put("date",BookingService.local(BookingService.instant(row.get("starts_at"))).toLocalDate().toString());result.put("time",BookingService.local(BookingService.instant(row.get("starts_at"))).toLocalTime().toString());result.put("durationMinutes",Duration.between(BookingService.instant(row.get("starts_at")),BookingService.instant(row.get("ends_at"))).toMinutes());result.put("journal",visible?crypto.decrypt((byte[])row.get("body_ciphertext")):"");result.put("version",row.get("journal_version")==null?0:row.get("journal_version"));result.put("attended","ATTENDED".equals(row.get("outcome")));result.put("editable",!"NO_SHOW".equals(row.get("outcome"))&&"ACTIVE".equals(row.get("member_account_status"))&&(row.get("journal_status")==null||visible));return result;
        }).toList());
    }
    // 대상: save()
    // [기능] 본인 완료 수업·일지 버전을 검사한 뒤 암호화 본문과 수정 이력을 함께 저장합니다.
    AuthService.Reply save(AuthService.Actor actor,String id,Map<String,Object> body){
        String trainer=trainer(actor);String text=AuthService.text(body,"body",5000).strip();int size=text.codePointCount(0,text.length());
        if(size==0||!Boolean.TRUE.equals(body.get("attended"))||!(body.get("version") instanceof Number version)||version.doubleValue()!=version.intValue())throw ApiError.invalid("진행한 수업인지 확인하고 1~5000자의 일지를 입력해 주세요.");
        var bookings=db.queryForList("SELECT b.*,a.status member_account_status FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE b.id=?::bigint AND b.trainer_id=?::bigint FOR UPDATE OF b",AuthService.id(id),trainer);
        if(bookings.isEmpty())throw new ApiError(404,"LESSON_NOT_FOUND","본인이 진행한 수업만 작성할 수 있어요.");var booking=bookings.getFirst();
        if(!List.of("CONFIRMED","ENDED").contains(booking.get("status"))||BookingService.instant(booking.get("ends_at")).isAfter(Instant.now())||"NO_SHOW".equals(booking.get("outcome"))||!"ACTIVE".equals(booking.get("member_account_status")))throw new ApiError(409,"LESSON_NOT_COMPLETED","완료된 본인 수업만 작성할 수 있어요.");
        // [처리 흐름] 수업 행 잠금과 일지 버전으로 중복 생성과 덮어쓰기를 막습니다.
        var existing=db.queryForList("SELECT * FROM gym.pt_journals WHERE booking_id=?::bigint FOR UPDATE",id);
        int current=existing.isEmpty()?0:((Number)existing.getFirst().get("version")).intValue();if(current!=version.intValue())throw new ApiError(409,"JOURNAL_CHANGED","일지가 변경됐어요. 다시 불러와 주세요.");
        if(!existing.isEmpty()&&(!"VISIBLE".equals(existing.getFirst().get("status"))||!trainer.equals(existing.getFirst().get("author_trainer_id").toString())))throw new ApiError(403,"JOURNAL_RESTRICTED","이 일지는 수정할 수 없어요.");
        byte[] encrypted=crypto.encrypt(text);Long journal;
        if(existing.isEmpty())journal=db.queryForObject("INSERT INTO gym.pt_journals(booking_id,member_id,author_trainer_id,body_ciphertext,body_char_count,encryption_key_ref,status) VALUES(?::bigint,?,?::bigint,?,?,'local-dev','VISIBLE') RETURNING id",Long.class,id,booking.get("member_id"),trainer,encrypted,size);
        else {journal=((Number)existing.getFirst().get("id")).longValue();db.update("UPDATE gym.pt_journals SET body_ciphertext=?,body_char_count=?,version=version+1,updated_at=now() WHERE id=?",encrypted,size,journal);}
        db.update("INSERT INTO gym.pt_journal_revisions(journal_id,version,body_ciphertext,body_char_count,editor_account_id,reason_code) VALUES(?,?,?,?,?::bigint,?)",journal,current+1,encrypted,size,actor.id(),current==0?"CREATED":"UPDATED");
        db.update("UPDATE gym.pt_bookings SET outcome='ATTENDED',version=version+1 WHERE id=?::bigint",id);
        if(current==0)new NotificationService(db,crypto).member(booking.get("member_id").toString(),"JOURNAL","journal:"+journal,"완료한 PT 수업의 새 일지가 등록됐어요. 마이페이지의 PT 완료 일지에서 확인해 주세요.");
        return AuthService.Reply.ok(Map.of("journalId",journal.toString(),"version",current+1));
    }
}
