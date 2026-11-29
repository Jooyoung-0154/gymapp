// [목적] 임시 DB에서 탈퇴 접수·인증 회수·계약 보존·실패 원복을 실제 API로 확인합니다.
package kr.gym;

import tools.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest(properties="gym.bootstrap=false")
@AutoConfigureMockMvc
class WithdrawalFlowTest {
    @Autowired MockMvc mvc; @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired ObjectMapper json;
    @Autowired AuthService auth; @Autowired FacilityService facility; @Autowired PtAdminService pt; @Autowired BookingService bookings; @Autowired TransactionTemplate tx;
    @Value("${spring.datasource.url}") String url;
    JdbcTemplate owner;
    final String password="TestOnly!Withdrawal123";
    record Person(String id,String phone,String member) {}
    Person user;Cookie first,second;
    @BeforeEach void setup() throws Exception {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
        // [정의] 비공개 대장 확인용 소유자 연결도 폐기용 DB로만 향합니다. 앱의 권한은 늘리지 않습니다.
        var connection=json.readTree(Files.readString(Path.of("../.validation/dev-postgres/connection.json")));
        owner=new JdbcTemplate(new DriverManagerDataSource(url,connection.path("user").asText(),connection.path("password").asText()));
        user=person("MEMBER");first=login(user);second=login(user);
    }
    Person person(String role){
        String phone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        String id=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),crypto.encrypt("TEST 탈퇴"),crypto.hashPassword(password)).toString();
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,?,?::bigint)",id,role,id);
        String member=role.equals("MEMBER")?db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now()) RETURNING id",Long.class,id,id).toString():"";
        return new Person(id,phone,member);
    }
    MvcResult command(String path,Map<String,Object> body,Cookie cookie,String key) throws Exception {
        var request=post("/api/v1"+path).with(csrf()).contentType("application/json").header("Idempotency-Key",key).content(json.writeValueAsBytes(body));
        if(cookie!=null)request.cookie(cookie);return mvc.perform(request).andReturn();
    }
    MvcResult command(String path,Map<String,Object> body,Cookie cookie) throws Exception{return command(path,body,cookie,UUID.randomUUID().toString());}
    JsonNode data(MvcResult result) throws Exception{return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");}
    Cookie login(Person person) throws Exception {
        var result=command("/auth/login",Map.of("phone",person.phone(),"password",password),null);assertThat(result.getResponse().getStatus()).isEqualTo(200);
        var header=result.getResponse().getHeaders("Set-Cookie").stream().filter(value->value.startsWith("GYM_SESSION=")).findFirst().orElseThrow();
        return new Cookie("GYM_SESSION",header.split(";",2)[0].substring("GYM_SESSION=".length()));
    }
    Map<String,Object> body(){return new LinkedHashMap<>(Map.of("currentPassword",password,"version",1,"confirmed",true,"settlementAcknowledged",true));}
    long requests(){return owner.queryForObject("SELECT count(*) FROM gym_private.deletion_requests WHERE subject_ref=? AND trigger_type='WITHDRAWAL'",Long.class,"account:"+user.id());}
    int me(Cookie cookie) throws Exception{return mvc.perform(get("/api/v1/me").cookie(cookie)).andReturn().getResponse().getStatus();}

    @Test void receiptRevokesSessionsQrPushAndPreservesRemainingContracts() throws Exception {
        var other=person("MEMBER");var otherSession=login(other);var operator=person("OPERATOR");var operatorSession=login(operator);
        var op=auth.authenticate(operatorSession.getValue());var actor=auth.authenticate(first.getValue());var today=LocalDate.now(CheckinRules.SEOUL);
        var saved=new HashMap<String,String>();
        tx.executeWithoutResult(status->{
            var hours=new ArrayList<Map<String,Object>>();for(int day=1;day<=7;day++)hours.add(Map.of("weekday",day,"closed",false,"opensAt","00:00","closesAt","00:00","overnight",true));
            facility.saveSettings(op,Map.of("name","TEST 탈퇴 시설","normalFrom",10,"crowdedFrom",20,"hours",hours));
            saved.put("facility",auth.registerMembership(op,user.id(),Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(30).toString())).data().get("membershipId").toString());
            var trainer=pt.trainer(op,Map.of("accountId",person("TRAINER").id())).data().get("trainerId").toString();
            pt.register(op,Map.of("accountId",user.id(),"trainerId",trainer,"credits",5),UUID.randomUUID().toString());
            var slot=pt.publish(op,Map.of("trainerId",trainer,"date",today.plusDays(2).toString(),"time","11:00")).data().get("slotId").toString();
            var booking=(Map<?,?>)bookings.create(actor,Map.of("slotId",slot),UUID.randomUUID().toString()).data().get("booking");saved.put("booking",booking.get("id").toString());
            saved.put("pause",auth.requestPause(actor,Map.of("from",today.plusDays(4).toString(),"until",today.plusDays(4).toString())).data().get("id").toString());
        });
        Long push=owner.queryForObject("INSERT INTO gym.push_devices(account_id,platform,token_hash,token_ciphertext,key_ref) VALUES(?::bigint,'ANDROID',?,?,'local-dev') RETURNING id",Long.class,user.id(),crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("TEST push"));
        var qr=command("/me/qr",Map.of(),first);assertThat(qr.getResponse().getStatus()).isEqualTo(200);var qrData=data(qr);
        var scanner=command("/admin/checkin-devices",Map.of(),operatorSession);assertThat(scanner.getResponse().getStatus()).isEqualTo(200);
        var preview=mvc.perform(get("/api/v1/me/deletion-requests/preview").cookie(first)).andReturn();assertThat(preview.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(preview).path("facilityDays").asInt()).isEqualTo(31);assertThat(data(preview).path("ptRemaining").asInt()).isEqualTo(5);assertThat(data(preview).path("ptHeld").asInt()).isEqualTo(1);assertThat(data(preview).path("bookings").asInt()).isEqualTo(1);assertThat(data(preview).path("pendingPauses").asInt()).isEqualTo(1);
        var body=body();body.put("accountId",other.id());String key=UUID.randomUUID().toString();
        var result=command("/me/deletion-requests",body,first,key);assertThat(result.getResponse().getStatus()).isEqualTo(202);
        var receipt=data(result);assertThat(receipt.path("status").asText()).isEqualTo("BLOCKED_ACCESS");assertThat(receipt.path("requestId").asText()).isNotBlank();assertThat(receipt.has("phone")).isFalse();
        var record=owner.queryForMap("SELECT * FROM gym_private.deletion_requests WHERE id=?::bigint",receipt.path("requestId").asText());assertThat(record.get("subject_ref")).isEqualTo("account:"+user.id());assertThat(record.get("status")).isEqualTo("BLOCKED_ACCESS");assertThat(record.get("completed_at")).isNull();assertThat(requests()).isEqualTo(1);
        assertThat(result.getResponse().getHeaders("Set-Cookie")).anySatisfy(value->assertThat(value).contains("GYM_SESSION=","Max-Age=0"));
        assertThat(me(first)).isEqualTo(401);assertThat(me(second)).isEqualTo(401);assertThat(me(otherSession)).isEqualTo(200);
        assertThat(command("/auth/login",Map.of("phone",user.phone(),"password",password),null).getResponse().getStatus()).isEqualTo(401);
        assertThat(command("/me/deletion-requests",body,first,key).getResponse().getStatus()).isEqualTo(401);assertThat(requests()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT status FROM gym.members WHERE id=?::bigint",String.class,user.member())).isEqualTo("WITHDRAWN");
        assertThat(db.queryForObject("SELECT revoked_at IS NOT NULL FROM gym.member_qr_credentials WHERE id=?::bigint",Boolean.class,qrData.path("credentialId").asText())).isTrue();
        assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM gym.push_devices WHERE id=?",Boolean.class,push)).isTrue();
        var consume=command("/admin/checkins",Map.of("deviceId",data(scanner).path("deviceId").asText(),"qrToken",qrData.path("token").asText()),operatorSession);assertThat(consume.getResponse().getStatus()).isEqualTo(403);
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,saved.get("facility")).toLocalDate()).isEqualTo(today.plusDays(30));
        assertThat(db.queryForObject("SELECT balance FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,user.member())).isEqualTo(5);assertThat(db.queryForObject("SELECT held_count FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,user.member())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,saved.get("booking"))).isEqualTo("CONFIRMED");assertThat(db.queryForObject("SELECT status FROM gym.pause_requests WHERE id=?::bigint",String.class,saved.get("pause"))).isEqualTo("REQUESTED");
    }
    @Test void wrongPasswordMissingConsentStaleVersionAndStaffCannotWithdraw() throws Exception {
        var invalid=body();invalid.put("currentPassword","WrongOnly!Password123");assertThat(command("/me/deletion-requests",invalid,first).getResponse().getStatus()).isEqualTo(422);
        invalid=body();invalid.put("settlementAcknowledged",false);assertThat(command("/me/deletion-requests",invalid,first).getResponse().getStatus()).isEqualTo(422);
        invalid=body();invalid.put("version",2);assertThat(command("/me/deletion-requests",invalid,first).getResponse().getStatus()).isEqualTo(409);
        assertThat(command("/me/deletion-requests",body(),null).getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/v1/me/deletion-requests").cookie(first).contentType("application/json").content(json.writeValueAsBytes(body())).header("Idempotency-Key",UUID.randomUUID().toString())).andReturn().getResponse().getStatus()).isEqualTo(403);
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'TRAINER',?::bigint)",user.id(),user.id());
        assertThat(command("/me/deletion-requests",body(),first).getResponse().getStatus()).isEqualTo(403);assertThat(requests()).isZero();assertThat(me(second)).isEqualTo(200);
        assertThat(db.queryForObject("SELECT status FROM gym.accounts WHERE id=?::bigint",String.class,user.id())).isEqualTo("ACTIVE");
    }
    @Test void queueFailureRollsBackAccessRevocationAndCanRetryWithoutPrivateTablePrivileges() throws Exception {
        assertThat(db.queryForObject("SELECT has_schema_privilege(current_user,'gym_private','USAGE')",Boolean.class)).isFalse();
        String key=UUID.randomUUID().toString();
        owner.execute("REVOKE EXECUTE ON FUNCTION gym.enqueue_member_withdrawal(bigint) FROM gym_app");
        try{
            assertThat(command("/me/deletion-requests",body(),first,key).getResponse().getStatus()).isEqualTo(503);
            assertThat(me(first)).isEqualTo(200);assertThat(me(second)).isEqualTo(200);assertThat(requests()).isZero();
            assertThat(db.queryForObject("SELECT status FROM gym.accounts WHERE id=?::bigint",String.class,user.id())).isEqualTo("ACTIVE");
        }finally{owner.execute("GRANT EXECUTE ON FUNCTION gym.enqueue_member_withdrawal(bigint) TO gym_app");}
        assertThat(command("/me/deletion-requests",body(),first,key).getResponse().getStatus()).isEqualTo(202);assertThat(requests()).isEqualTo(1);
    }
}
