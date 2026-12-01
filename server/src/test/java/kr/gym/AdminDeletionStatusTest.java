// [목적] 임시 DB의 실제 관리자 현황 API에서 권한·개인정보 제외·완료 근거·페이지 이동을 확인합니다.
package kr.gym;

import tools.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties="gym.bootstrap=false")
@AutoConfigureMockMvc
class AdminDeletionStatusTest {
    @Autowired MockMvc mvc; @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired ObjectMapper json;
    @Value("${spring.datasource.url}") String url;
    JdbcTemplate owner;String operatorId,memberId;Cookie operator,member,trainer;
    record Login(String id,Cookie cookie) {}
    @BeforeEach void setup() throws Exception {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
        var config=json.readTree(Files.readString(Path.of("../.validation/dev-postgres/connection.json")));
        owner=new JdbcTemplate(new DriverManagerDataSource(url,config.path("user").asText(),config.path("password").asText()));
        // [처리 흐름] 구조만 복사한 임시 DB 안에서 앞선 시험의 가상 접수만 비웁니다.
        owner.execute("TRUNCATE gym_private.deletion_requests CASCADE");
        var op=login("OPERATOR");operatorId=op.id();operator=op.cookie();var user=login("MEMBER");memberId=user.id();member=user.cookie();trainer=login("TRAINER").cookie();
    }
    Login login(String role){
        String id=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'test',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST status account"),crypto.hashPassword("TestOnly!Password123")).toString();
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,?,?::bigint)",id,role,id);
        String token=crypto.randomToken();boolean op=role.equals("OPERATOR");
        db.update("INSERT INTO gym.account_sessions(account_id,token_hash,privilege,security_version,last_seen_at,expires_at) VALUES(?::bigint,?,?,1,now(),now()+CASE WHEN ? THEN interval '12 hours' ELSE interval '30 days' END)",id,crypto.fingerprint("session:"+token),op?"OPERATOR":"STANDARD",op);
        return new Login(id,new Cookie("GYM_SESSION",token));
    }
    long request(String status,String reason){
        return owner.queryForObject("INSERT INTO gym_private.deletion_requests(subject_ref,trigger_type,target_scope,status,requested_at,target_complete_at,completed_at,exception_reason_code,responsible_ref,exception_end_condition) VALUES('TEST_SECRET_SUBJECT','WITHDRAWAL','MEMBER_SERVICE_AND_BACKUPS',?,now()-interval '2 hours',now()+interval '22 hours',CASE WHEN ?='COMPLETED' THEN now() ELSE NULL END,?,'privacy-desk','TEST_SECRET_END_CONDITION') RETURNING id",Long.class,status,status,reason);
    }
    void live(long id){owner.update("INSERT INTO gym_private.member_purge_evidence(request_id,service_deleted_at,attempts) VALUES(?,now()-interval '30 minutes',1)",id);}
    void manifest(long id,boolean backup,boolean key){
        owner.update("INSERT INTO gym_private.deletion_manifest(request_id,resource_type,opaque_resource_ref,kms_key_ref,access_blocked_at,live_deleted_at,key_destroyed_at,backup_purged_at) VALUES(?,'visits','TEST_SECRET_RESOURCE','TEST_SECRET_KEY',now()-interval '2 hours',now()-interval '30 minutes',CASE WHEN ? THEN now()-interval '5 minutes' ELSE NULL END,CASE WHEN ? THEN now() ELSE NULL END)",id,key,backup);
    }
    MvcResult getStatus(String path,Cookie cookie,String... params) throws Exception {
        var request=get("/api/v1/admin/deletion-requests"+path);if(cookie!=null)request.cookie(cookie);
        for(int i=0;i<params.length;i+=2)request.param(params[i],params[i+1]);return mvc.perform(request).andReturn();
    }
    JsonNode data(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");
    }
    Set<String> keys(JsonNode node){
        var result=new HashSet<String>();if(node.isObject()){node.properties().forEach(entry->{result.add(entry.getKey());result.addAll(keys(entry.getValue()));});}else if(node.isArray())node.forEach(item->result.addAll(keys(item)));return result;
    }
    @Test void onlyActiveOperatorsCanReadSafeProjectedListAndDetail() throws Exception {
        long id=request("EXCEPTION","TEST_SECRET_INTERNAL_REASON");live(id);manifest(id,false,false);
        assertThat(getStatus("",null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getStatus("",member).getResponse().getStatus()).isEqualTo(403);assertThat(getStatus("/"+id,member).getResponse().getStatus()).isEqualTo(403);
        assertThat(getStatus("",trainer).getResponse().getStatus()).isEqualTo(403);
        var list=data(getStatus("",operator));var detail=data(getStatus("/"+id,operator));
        assertThat(list.path("items").size()).isEqualTo(1);assertThat(detail.path("id").asText()).isEqualTo(Long.toString(id));
        assertThat(detail.path("reason").asText()).isEmpty();assertThat(detail.path("resources").get(0).path("kind").asText()).isEqualTo("ATTENDANCE");
        assertThat(detail.toString()).doesNotContain("TEST_SECRET", "01000000000");
        assertThat(keys(detail)).doesNotContain("name","phone","memberId","accountId","subject_ref","subjectRef","payload_ciphertext","keyRef","kms_key_ref","reviewReference","exception_end_condition","lastErrorCode");
        assertThat(db.queryForObject("SELECT has_schema_privilege(current_user,'gym_private','USAGE')",Boolean.class)).isFalse();
        assertThat(db.queryForObject("SELECT has_function_privilege(current_user,'gym.run_member_purge(bigint,jsonb)','EXECUTE')",Boolean.class)).isFalse();
        assertThatThrownBy(()->db.queryForObject("SELECT gym.admin_deletion_status(?::bigint)::text",String.class,memberId)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        db.update("UPDATE gym.accounts SET status='SUSPENDED' WHERE id=?::bigint",operatorId);
        assertThat(getStatus("",operator).getResponse().getStatus()).isEqualTo(401);
    }
    @Test void stagesAndCompletionRequireActualRecordedEvidence() throws Exception {
        var expected=new LinkedHashMap<Long,String>();
        expected.put(request("BLOCKED_ACCESS",null),"RECEIVED");
        long settlement=request("EXCEPTION","SETTLEMENT_REQUIRED");expected.put(settlement,"SETTLEMENT");
        owner.update("UPDATE gym_private.deletion_requests SET target_complete_at=now()-interval '1 hour' WHERE id=?",settlement);
        expected.put(request("EXCEPTION","RETENTION_REVIEW_REQUIRED"),"REVIEW");
        expected.put(request("EXCEPTION","LIVE_PURGE_FAILED"),"FAILED");
        expected.put(request("PURGING",null),"PURGING");
        long source=request("EXCEPTION","BACKUP_AND_KEY_EVIDENCE_REQUIRED");live(source);manifest(source,false,false);expected.put(source,"LIVE_PURGED");
        long incomplete=request("COMPLETED",null);expected.put(incomplete,"VERIFY_REQUIRED");
        long noKey=request("COMPLETED",null);live(noKey);manifest(noKey,true,false);expected.put(noKey,"VERIFY_REQUIRED");
        long completed=request("COMPLETED",null);live(completed);manifest(completed,true,true);expected.put(completed,"COMPLETED");
        var all=data(getStatus("",operator,"openOnly","false"));assertThat(all.path("items").size()).isEqualTo(expected.size());
        for(var item:all.path("items"))assertThat(item.path("stage").asText()).isEqualTo(expected.get(Long.parseLong(item.path("id").asText())));
        assertThat(all.path("summary").path("completed").asInt()).isEqualTo(1);assertThat(all.path("summary").path("pending").asInt()).isEqualTo(expected.size()-1);
        var pending=data(getStatus("",operator));assertThat(pending.path("items").size()).isEqualTo(expected.size()-1);
        assertThat(data(getStatus("/"+settlement,operator)).path("overdue").asBoolean()).isTrue();
        assertThat(data(getStatus("/"+incomplete,operator)).path("completedAt").isNull()).isTrue();
        assertThat(data(getStatus("/"+source,operator)).path("resources").get(0).path("backupDone").asBoolean()).isFalse();
        owner.update("UPDATE gym_private.deletion_manifest SET backup_purged_at=NULL WHERE request_id=?",completed);
        assertThat(data(getStatus("/"+completed,operator)).path("stage").asText()).isEqualTo("VERIFY_REQUIRED");
        assertThat(data(getStatus("",operator)).path("summary").path("completed").asInt()).isZero();
    }
    @Test void twentyItemCursorHasNoDuplicatesAndOtherPrivateScopesStayHidden() throws Exception {
        var expected=new TreeSet<Long>();for(int i=0;i<27;i++)expected.add(request("BLOCKED_ACCESS",null));
        long hidden=owner.queryForObject("INSERT INTO gym_private.deletion_requests(subject_ref,trigger_type,target_scope,status,target_complete_at) VALUES('TEST_SECRET_SUBJECT','SENSITIVE_CONTENT','JOURNAL','REQUESTED',now()+interval '1 day') RETURNING id",Long.class);
        var first=data(getStatus("",operator));assertThat(first.path("items").size()).isEqualTo(20);String cursor=first.path("nextCursor").asText();assertThat(cursor).isNotEmpty();
        var second=data(getStatus("",operator,"before",cursor));assertThat(second.path("items").size()).isEqualTo(7);assertThat(second.path("nextCursor").asText()).isEmpty();
        var seen=new ArrayList<Long>();for(var page:List.of(first,second))for(var item:page.path("items"))seen.add(Long.parseLong(item.path("id").asText()));
        assertThat(seen).doesNotHaveDuplicates().containsExactlyElementsOf(expected.descendingSet());
        assertThat(first.path("summary").path("total").asInt()).isEqualTo(27);
        assertThat(getStatus("/"+hidden,operator).getResponse().getStatus()).isEqualTo(404);
        assertThat(getStatus("",operator,"before","9999999999999999999").getResponse().getStatus()).isEqualTo(422);
        assertThat(getStatus("/bad",operator).getResponse().getStatus()).isEqualTo(404);
    }
}
