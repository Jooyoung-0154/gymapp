package kr.gym;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

/** 실제 DB용 시험. fixture·원장·운영시간은 각 시험 끝에 롤백된다. */
@SpringBootTest(properties={"gym.bootstrap=false","gym.pt.scheduling-enabled=false","gym.streak.scheduling-enabled=false"})
@Transactional
class BookingFlowTest {
    @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired FacilityService facility;
    @Autowired PtAdminService admin; @Autowired AuthService auth;
    BookingService service; AuthService.Actor operator,user,other;
    String trainer,slot1,slot2,member; LocalDate date; Instant clock;
    String account(String name) {
        return db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt(name),crypto.hashPassword("TestOnly!Password123")).toString();
    }
    AuthService.Actor member(String name) {
        String account=account(name);
        db.update("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now())",account,operator.id());
        return new AuthService.Actor(account,"1",List.of("MEMBER"));
    }
    @BeforeEach void fixture() {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
        operator=new AuthService.Actor(account("TEST PT 운영자"),"1",List.of("OPERATOR"));
        user=member("TEST PT 회원");other=member("TEST PT 다른 회원");
        member=db.queryForObject("SELECT id FROM gym.members WHERE account_id=?::bigint",Long.class,user.id()).toString();
        var hours=new ArrayList<Map<String,Object>>();for(int i=1;i<=7;i++)hours.add(Map.of("weekday",i,"closed",false,"opensAt","00:00","closesAt","00:00","overnight",true));
        facility.saveSettings(operator,Map.of("name","TEST PT 시설","normalFrom",10,"crowdedFrom",20,"hours",hours));
        trainer=admin.trainer(operator,Map.of("accountId",account("TEST PT 트레이너"))).data().get("trainerId").toString();
        LocalDate today=LocalDate.now(CheckinRules.SEOUL);date=today.plusDays(2);clock=Instant.now();service=new BookingService(db,crypto,facility,Clock.fixed(clock,ZoneOffset.UTC));
        admin.register(operator,Map.of("accountId",user.id(),"trainerId",trainer,"credits",2),UUID.randomUUID().toString());
        slot1=admin.publish(operator,Map.of("trainerId",trainer,"date",date.toString(),"time","11:00")).data().get("slotId").toString();
        slot2=admin.publish(operator,Map.of("trainerId",trainer,"date",date.toString(),"time","13:00")).data().get("slotId").toString();
    }
    @SuppressWarnings("unchecked") Map<String,Object> item(AuthService.Reply reply) { return (Map<String,Object>)reply.data().get("booking"); }
    Map<String,Object> create(String slot) { return item(service.create(user,Map.of("slotId",slot),UUID.randomUUID().toString())); }
    int held() { return db.queryForObject("SELECT held_count FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,member); }
    int balance() { return db.queryForObject("SELECT balance FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,member); }
    // [기능] 미래 예정은 알림함과 별도로 저장하고 예약 변경·취소 때 폐기합니다.
    @Test void reminderJobsArePlannedForBothRecipientsAndReplacedOnMove() {
        var booking=create(slot1);String id=booking.get("id").toString();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE booking_id=?::bigint AND status='PENDING'",Integer.class,id)).isEqualTo(4);
        service.move(user,id,Map.of("version",1,"slotId",slot2),UUID.randomUUID().toString());
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE booking_id=?::bigint AND status='PENDING' AND source_version=2",Integer.class,id)).isEqualTo(4);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE booking_id=?::bigint AND status='CANCELLED'",Integer.class,id)).isEqualTo(4);
        service.cancel(user,id,Map.of("version",2),UUID.randomUUID().toString());
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE booking_id=?::bigint AND status='PENDING'",Integer.class,id)).isZero();
    }
    @Test void facilityExpiryUsesKoreanMorningAndSuppressesContinuouslyRenewedPass() {
        var today=LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(30);
        String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        assertThat(db.queryForList("SELECT scheduled_at FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING' ORDER BY scheduled_at",pass).stream().map(r->BookingService.instant(r.get("scheduled_at"))).toList()).containsExactly(expiry.minusDays(7).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant(),expiry.minusDays(1).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant());
        String next=auth.registerMembership(operator,user.id(),Map.of("startsOn",expiry.plusDays(1).toString(),"expiresOn",expiry.plusDays(30).toString())).data().get("membershipId").toString();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING'",Integer.class,pass)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING'",Integer.class,next)).isEqualTo(2);
    }
    @Autowired org.springframework.transaction.support.TransactionTemplate notificationTransactions;
    ScheduledNotifications notificationsAt(Instant instant,Instant started){return new ScheduledNotifications(db,crypto,notificationTransactions,Clock.fixed(instant,ZoneOffset.UTC),started);}
    int reminderCount(){return db.queryForObject("SELECT count(*) FROM gym.notifications WHERE type_code='PT_REMINDER' AND recipient_account_id=?::bigint",Integer.class,user.id());}
    @Test void scheduledPtNotificationsAreNotEarlyAndAreMaterializedOnlyOnceAtBothTimes() {
        create(slot1);Instant first=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant().minus(Duration.ofHours(25)),started=first.minusSeconds(60);
        assertThat(notificationsAt(first.minusMillis(1),started).run()).isZero();
        assertThat(notificationsAt(first,started).run()).isEqualTo(2);assertThat(reminderCount()).isEqualTo(1);
        assertThat(notificationsAt(first.plusSeconds(1),started).run()).isZero();
        assertThat(notificationsAt(first.plus(Duration.ofHours(24)),started).run()).isEqualTo(2);assertThat(reminderCount()).isEqualTo(2);
    }
    @Test void shortNoticeBookingNeverPlansPast25HourReminder() {
        var start=LocalDateTime.now(CheckinRules.SEOUL).plusHours(23).withMinute(0).withSecond(0).withNano(0);
        String slot=admin.publish(operator,Map.of("trainerId",trainer,"date",start.toLocalDate().toString(),"time",start.toLocalTime().toString())).data().get("slotId").toString();String id=create(slot).get("id").toString();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE booking_id=?::bigint AND status='PENDING'",Integer.class,id)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT min(scheduled_at) FROM gym.notification_jobs WHERE booking_id=?::bigint",java.sql.Timestamp.class,id).toInstant()).isEqualTo(start.atZone(CheckinRules.SEOUL).toInstant().minus(Duration.ofHours(1)));
    }
    @Test void changedOrInactiveSourcesAreRecheckedBeforeMaterializing() {
        String id=create(slot1).get("id").toString();Instant first=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant().minus(Duration.ofHours(25));
        db.update("UPDATE gym.notification_jobs SET source_version=source_version+1 WHERE booking_id=?::bigint",id);
        assertThat(notificationsAt(first,first.minusSeconds(60)).run()).isZero();assertThat(reminderCount()).isZero();
        String next=create(slot2).get("id").toString();db.update("UPDATE gym.accounts SET status='SUSPENDED' WHERE id=?::bigint",user.id());
        assertThat(notificationsAt(first.plus(Duration.ofHours(2)),first.minusSeconds(60)).run()).isEqualTo(1);assertThat(reminderCount()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications n JOIN gym.notification_jobs j ON j.id=n.job_id WHERE j.booking_id=?::bigint",Integer.class,next)).isEqualTo(1);
    }
    @Test void restartAndLongOutageDoNotCatchUpPastReminders() {
        create(slot1);Instant first=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant().minus(Duration.ofHours(25));
        assertThat(notificationsAt(first.plusSeconds(1),first.plusSeconds(1)).run()).isZero();assertThat(reminderCount()).isZero();
        assertThat(notificationsAt(first.plusSeconds(91),first.minusSeconds(60)).run()).isZero();assertThat(reminderCount()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE status='EXPIRED' AND recipient_account_id=?::bigint",Integer.class,user.id())).isEqualTo(1);
    }
    @Test void facilityExpiryIsMaterializedAtNineInKoreaAndExtensionReplacesFutureJobs() {
        var today=LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(30);
        String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        Instant first=expiry.minusDays(7).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant();
        assertThat(notificationsAt(first.minusSeconds(1),first.minusSeconds(60)).run()).isZero();assertThat(notificationsAt(first,first.minusSeconds(60)).run()).isEqualTo(1);
        assertThat(notificationsAt(first.plusSeconds(2),first.minusSeconds(60)).run()).isZero();
        db.update("UPDATE gym.memberships SET current_expires_on=current_expires_on+1,version=version+1 WHERE id=?::bigint",pass);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING' AND source_version=2",Integer.class,pass)).isEqualTo(2);
        assertThat(notificationsAt(first.plus(Duration.ofDays(1)),first.minusSeconds(60)).run()).isEqualTo(1);
        String body=crypto.decrypt(db.queryForObject("SELECT body_ciphertext FROM gym.notifications WHERE type_code='FACILITY_EXPIRY' AND recipient_account_id=?::bigint ORDER BY id DESC LIMIT 1",byte[].class,user.id()));assertThat(body).contains(expiry.plusDays(1).toString());
    }
    @Test void cancellingRenewalRestoresOnlyUndeliveredExpiryTargets() {
        var today=LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(30);
        String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        Instant first=expiry.minusDays(7).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant();notificationsAt(first,first.minusSeconds(60)).run();
        String next=auth.registerMembership(operator,user.id(),Map.of("startsOn",expiry.plusDays(1).toString(),"expiresOn",expiry.plusDays(30).toString())).data().get("membershipId").toString();
        db.update("UPDATE gym.memberships SET status='CANCELLED',version=version+1 WHERE id=?::bigint",next);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='MATERIALIZED'",Integer.class,pass)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING'",Integer.class,pass)).isEqualTo(1);
        assertThat(notificationsAt(first.plusSeconds(1),first.minusSeconds(60)).run()).isZero();
    }
    @Test void multipleWorkersCannotCreateTheSameScheduledNotificationTwice() throws Exception {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
        String id=create(slot1).get("id").toString();Instant first=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant().minus(Duration.ofHours(25));
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();org.springframework.test.context.transaction.TestTransaction.end();
        try(var workers=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var one=workers.submit(()->notificationsAt(first,first.minusSeconds(60)).run());var two=workers.submit(()->notificationsAt(first,first.minusSeconds(60)).run());
            assertThat(one.get(10,java.util.concurrent.TimeUnit.SECONDS)+two.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(2);assertThat(reminderCount()).isEqualTo(1);
        }finally{
            String key=UUID.randomUUID().toString();var body=Map.<String,Object>of("version",1);auth.operation("account:"+user.id(),"/me/bookings/"+id+"/cancel",key,body,()->service.cancel(user,id,body,key));
            org.springframework.test.context.transaction.TestTransaction.start();
        }
    }
    @Test void creditsCanBeRegisteredAndToppedUpWithoutDatesOrFacilityMembership() {
        admin.register(operator,Map.of("accountId",user.id(),"trainerId",trainer,"credits",3),UUID.randomUUID().toString());
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_passes WHERE member_id=?::bigint AND starts_on IS NULL AND original_expires_on IS NULL AND current_expires_on IS NULL",Integer.class,member)).isEqualTo(2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("registered",true).containsEntry("available",5).doesNotContainKey("expiresOn");
        var search=(List<?>)admin.searchPeople(operator,"member","TEST PT 회원").get("people");
        assertThat(search).hasSize(1);
        assertThat(((Number)((Map<?,?>)search.getFirst()).get("ptRemaining")).intValue()).isEqualTo(5);
        create(slot1);create(slot2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("remaining",5).containsEntry("held",2).containsEntry("available",3);
    }
    @Test void weeklyTimetableSupportsHalfHourAndPreservesExistingBookingsOnDayOff() {
        create(slot1);
        var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(new HashMap<>(Map.of("weekday",w,"off",w!=date.getDayOfWeek().getValue(),"startsAt","11:00","endsAt","14:00","durationMinutes",30,"breakEnabled",true,"breakStartsAt","12:00","breakEndsAt","13:00")));
        var body=Map.<String,Object>of("trainerId",trainer,"days",days);
        admin.saveSchedule(operator,body);
        assertThat(db.queryForObject("SELECT status FROM gym.trainer_slots WHERE id=?::bigint",String.class,slot1)).isEqualTo("WITHDRAWN");
        assertThat(db.queryForObject("SELECT count(*) FROM gym.trainer_slots WHERE trainer_id=?::bigint AND status='PUBLISHED' AND starts_at>=? AND starts_at<?",Integer.class,trainer,BookingService.ts(date.atTime(12,0).atZone(CheckinRules.SEOUL).toInstant()),BookingService.ts(date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant()))).isZero();
        String halfSlot=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant())).toString();
        var halfHour=create(halfSlot);
        assertThat(((Number)halfHour.get("durationMinutes")).intValue()).isEqualTo(30);
        Instant start=date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant();
        var justBeforeEnd=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(1799),ZoneOffset.UTC));
        justBeforeEnd.settle(member);assertThat(balance()).isEqualTo(1);assertThat(held()).isEqualTo(1);
        var ended=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(1800),ZoneOffset.UTC));
        ended.settle(member);assertThat(balance()).isZero();assertThat(held()).isZero();
        days.forEach(day->day.put("off",true));admin.saveSchedule(operator,body);
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,halfHour.get("id"))).isEqualTo("ENDED");
        assertThat((List<?>)admin.schedule(operator,trainer).get("days")).hasSize(7);
        assertThatThrownBy(()->admin.saveSchedule(user,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.status).isEqualTo(403));
    }
    @Test void cancelledPreservedBookingCannotBeRebookedOnNewDayOff() {
        var first=create(slot1);var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(Map.of("weekday",w,"off",true,"startsAt","09:00","endsAt","18:00","durationMinutes",60,"breakEnabled",false));
        admin.saveSchedule(operator,Map.of("trainerId",trainer,"days",days));
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,first.get("id"))).isEqualTo("CONFIRMED");
        service.cancel(user,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());
        assertThatThrownBy(()->create(slot1)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isIn("CLOSED_OR_PAUSED","SLOT_NOT_AVAILABLE"));
        assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
    }
    @Test void dateOverrideWithMultipleBreaksSurvivesWeeklySaveAndCanBeReset() {
        var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(Map.of("weekday",w,"off",false,"startsAt","11:00","endsAt","14:00","durationMinutes",60,"breaks",List.of()));
        var weekly=Map.<String,Object>of("trainerId",trainer,"days",days);admin.saveSchedule(operator,weekly);
        var special=Map.<String,Object>of("off",false,"startsAt","11:00","endsAt","14:00","durationMinutes",30,"breaks",List.of(Map.of("startsAt","11:30","endsAt","12:00"),Map.of("startsAt","12:30","endsAt","13:00")));
        var body=Map.<String,Object>of("trainerId",trainer,"date",date.toString(),"day",special);admin.saveScheduleDate(operator,body);
        var overrides=(List<?>)admin.scheduleDates(operator,trainer,YearMonth.from(date).toString()).get("overrides");assertThat(overrides).hasSize(1);
        var saved=(Map<?,?>)((Map<?,?>)overrides.getFirst()).get("day");assertThat((List<?>)saved.get("breaks")).hasSize(2);
        admin.saveSchedule(operator,weekly);
        Instant noon=date.atTime(12,0).atZone(CheckinRules.SEOUL).toInstant();
        String slot=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(noon)).toString();
        var booking=create(slot);assertThat(((Number)booking.get("durationMinutes")).intValue()).isEqualTo(30);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Integer.class,trainer,BookingService.ts(noon.plusSeconds(1800)))).isZero();
        admin.saveScheduleDate(operator,Map.of("trainerId",trainer,"date",date.toString(),"reset",true));
        assertThat((List<?>)admin.scheduleDates(operator,trainer,YearMonth.from(date).toString()).get("overrides")).isEmpty();
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,booking.get("id"))).isEqualTo("CONFIRMED");
        service.cancel(user,booking.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());
        String restored=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(noon)).toString();
        assertThat(((Number)create(restored).get("durationMinutes")).intValue()).isEqualTo(60);
    }
    @Test void pauseApprovalExtendsFacilityShiftsRenewalAndCancelsPtWithoutCharging() {
        var today=LocalDate.now(CheckinRules.SEOUL);String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(30).toString())).data().get("membershipId").toString();
        String renewal=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.plusDays(31).toString(),"expiresOn",today.plusDays(60).toString())).data().get("membershipId").toString();
        create(slot1);create(slot2);
        var body=Map.<String,Object>of("from",date.toString(),"until",date.plusDays(2).toString());String key=UUID.randomUUID().toString();
        var result=auth.operation("account:"+user.id(),"/me/pauses",key,body,()->auth.requestPause(user,body));String pause=result.data().get("id").toString();
        assertThat(auth.pauses(user)).containsEntry("usedDays",3);
        var decision=Map.<String,Object>of("version",1,"decision","APPROVE");String approvalKey=UUID.randomUUID().toString();
        var approved=auth.operation("account:"+operator.id(),"/admin/pauses/"+pause+"/decision",approvalKey,decision,()->auth.decidePause(operator,pause,decision));
        var replay=auth.operation("account:"+operator.id(),"/admin/pauses/"+pause+"/decision",approvalKey,decision,()->auth.decidePause(operator,pause,decision));assertThat(replay.data()).isEqualTo(approved.data());
        assertThat(approved.data()).containsEntry("extendedDays",3).containsEntry("cancelledBookings",2);assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs j JOIN gym.pt_bookings b ON b.id=j.booking_id WHERE b.member_id=?::bigint AND j.status='PENDING'",Integer.class,member)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING'",Integer.class,pass)).isZero();
        assertThat(db.queryForList("SELECT scheduled_at FROM gym.notification_jobs WHERE membership_id=?::bigint AND status='PENDING' ORDER BY scheduled_at",renewal).stream().map(r->BookingService.instant(r.get("scheduled_at"))).toList()).containsExactly(today.plusDays(56).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant(),today.plusDays(62).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant());
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,pass).toLocalDate()).isEqualTo(today.plusDays(33));
        assertThat(db.queryForObject("SELECT starts_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,renewal).toLocalDate()).isEqualTo(today.plusDays(34));
        assertThatThrownBy(()->create(slot1)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("CLOSED_OR_PAUSED"));
        assertThatThrownBy(()->auth.decidePause(operator,pause,decision)).isInstanceOf(ApiError.class);
    }
    @Test void annualPauseLimitIncludesPendingAndCancellationReleasesTheQuota() {
        var today=LocalDate.now(CheckinRules.SEOUL);var first=today.plusYears(1).withDayOfYear(1);
        auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",first.plusDays(90).toString()));
        var requested=auth.requestPause(user,Map.of("from",first.toString(),"until",first.plusDays(29).toString()));String id=requested.data().get("id").toString();
        assertThatThrownBy(()->auth.requestPause(user,Map.of("from",first.plusDays(30).toString(),"until",first.plusDays(30).toString()))).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("PAUSE_ANNUAL_LIMIT"));
        assertThatThrownBy(()->auth.cancelPause(other,id,Map.of("version",1))).isInstanceOf(ApiError.class);
        auth.cancelPause(user,id,Map.of("version",1));
        assertThat(auth.requestPause(user,Map.of("from",first.plusDays(30).toString(),"until",first.plusDays(30).toString())).status()).isEqualTo(200);
        assertThatThrownBy(()->auth.requestPause(user,Map.of("from",today.toString(),"until",today.toString()))).isInstanceOf(ApiError.class);
    }
    @Test void pauseBatchDisplaysAnnualTotalsAndApprovesMultipleRequestsOnce() {
        var today=LocalDate.now(CheckinRules.SEOUL);var first=today.plusYears(1).withDayOfYear(1);
        auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",first.plusDays(90).toString()));
        String a=auth.requestPause(user,Map.of("from",first.toString(),"until",first.plusDays(9).toString())).data().get("id").toString();
        String b=auth.requestPause(user,Map.of("from",first.plusDays(19).toString(),"until",first.plusDays(23).toString())).data().get("id").toString();
        var list=(List<?>)auth.adminPauses(operator).get("requests");var item=(Map<?,?>)list.stream().filter(value->a.equals(((Map<?,?>)value).get("id"))).findFirst().orElseThrow();
        assertThat(item.get("bulkEligible")).isEqualTo(true);var usage=(Map<?,?>)((List<?>)item.get("annualUsage")).getFirst();assertThat(usage.get("pendingDays")).isEqualTo(15);assertThat(usage.get("totalDays")).isEqualTo(15);assertThat(usage.get("usedDays")).isEqualTo(0);
        var body=Map.<String,Object>of("targets",List.of(Map.of("id",a,"version",1),Map.of("id",b,"version",1)));String key=UUID.randomUUID().toString();
        var approved=auth.operation("account:"+operator.id(),"/admin/pauses/approve-batch",key,body,()->auth.approvePauses(operator,body));var replay=auth.operation("account:"+operator.id(),"/admin/pauses/approve-batch",key,body,()->auth.approvePauses(operator,body));
        assertThat(approved.data()).containsEntry("approvedCount",2).containsEntry("extendedDays",15);assertThat(replay.data()).isEqualTo(approved.data());
    }
    @Test void exactlyThirtyDaysRequiresIndividualApproval() {
        var today=LocalDate.now(CheckinRules.SEOUL);var first=today.plusYears(1).withDayOfYear(1);auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",first.plusDays(60).toString()));
        String id=auth.requestPause(user,Map.of("from",first.toString(),"until",first.plusDays(29).toString())).data().get("id").toString();
        assertThatThrownBy(()->auth.approvePauses(operator,Map.of("targets",List.of(Map.of("id",id,"version",1))))).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("PAUSE_BULK_LIMIT"));
        assertThat(auth.decidePause(operator,id,Map.of("version",1,"decision","APPROVE")).status()).isEqualTo(200);
    }
    @Test void failedLaterBatchApprovalRollsBackEarlierApprovalAndExtension() {
        var today=LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(30);
        String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        String otherPass=auth.registerMembership(operator,other.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        var dates=Map.<String,Object>of("from",date.toString(),"until",date.toString());String a=auth.requestPause(user,dates).data().get("id").toString(),b=auth.requestPause(other,dates).data().get("id").toString();
        db.update("UPDATE gym.memberships SET status='CANCELLED' WHERE id=?::bigint",otherPass);
        var body=Map.<String,Object>of("targets",List.of(Map.of("id",a,"version",1),Map.of("id",b,"version",1)));String key=UUID.randomUUID().toString();
        var reply=auth.operation("account:"+operator.id(),"/admin/pauses/approve-batch",key,body,()->auth.approvePauses(operator,body));assertThat(reply.status()).isEqualTo(422);
        assertThat(db.queryForObject("SELECT status FROM gym.pause_requests WHERE id=?::bigint",String.class,a)).isEqualTo("REQUESTED");assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,pass).toLocalDate()).isEqualTo(expiry);
    }
    // [기능] 관리자 삭제가 새 조회에서도 유지되고 회원 이력·한도·승인 연장을 바꾸지 않는지 확인합니다.
    @Test void pauseDeletionPreservesMemberHistoryQuotaAndExtension() {
        var today=LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(60);
        String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",expiry.toString())).data().get("membershipId").toString();
        String id=auth.requestPause(user,Map.of("from",date.toString(),"until",date.toString())).data().get("id").toString();
        auth.decidePause(operator,id,Map.of("version",1,"decision","APPROVE"));
        var before=auth.pauses(user);var target=Map.<String,Object>of("targets",List.of(Map.of("id",id,"version",2)));
        assertThat(auth.deleteProcessedPauses(operator,target).data().get("deletedCount")).isEqualTo(1);
        assertThat((List<?>)auth.adminPauses(operator).get("requests")).isEmpty();
        assertThat((List<?>)auth.adminPauses(operator).get("requests")).isEmpty();
        var after=auth.pauses(user);assertThat((List<?>)after.get("requests")).hasSize(1);
        assertThat(after.get("usedDays")).isEqualTo(before.get("usedDays"));assertThat(after.get("usageByYear")).isEqualTo(before.get("usageByYear"));
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,pass).toLocalDate()).isEqualTo(expiry.plusDays(1));
        String pending=auth.requestPause(user,Map.of("from",date.plusDays(2).toString(),"until",date.plusDays(2).toString())).data().get("id").toString();
        var requests=(List<?>)auth.adminPauses(operator).get("requests");assertThat(requests).hasSize(1);
        var visible=(Map<?,?>)requests.getFirst();assertThat(visible.get("id")).isEqualTo(pending);
        assertThat((List<?>)visible.get("annualUsage")).anySatisfy(value->assertThat(((Map<?,?>)value).get("approvedDays")).isEqualTo(1));
    }
    @Test void pauseDeletionRejectsPendingAndMemberRequests() {
        var today=LocalDate.now(CheckinRules.SEOUL);
        auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(60).toString()));
        String id=auth.requestPause(user,Map.of("from",date.toString(),"until",date.toString())).data().get("id").toString();
        var body=Map.<String,Object>of("targets",List.of(Map.of("id",id,"version",1)));
        assertThatThrownBy(()->auth.deleteProcessedPauses(user,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.status).isEqualTo(403));
        assertThatThrownBy(()->auth.deleteProcessedPauses(operator,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("PAUSE_CHANGED"));
        assertThat(db.queryForObject("SELECT admin_deleted_at FROM gym.pause_requests WHERE id=?::bigint",java.sql.Timestamp.class,id)).isNull();
    }
    @Test void pauseDeletionChecksEveryVersionBeforeChangingAnyRequest() {
        var today=LocalDate.now(CheckinRules.SEOUL);
        auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(60).toString()));
        String a=auth.requestPause(user,Map.of("from",date.toString(),"until",date.toString())).data().get("id").toString();
        String b=auth.requestPause(user,Map.of("from",date.plusDays(2).toString(),"until",date.plusDays(2).toString())).data().get("id").toString();
        auth.decidePause(operator,a,Map.of("version",1,"decision","REJECT"));auth.decidePause(operator,b,Map.of("version",1,"decision","REJECT"));
        var body=Map.<String,Object>of("targets",List.of(Map.of("id",a,"version",2),Map.of("id",b,"version",1)));
        assertThatThrownBy(()->auth.deleteProcessedPauses(operator,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("PAUSE_CHANGED"));
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pause_requests WHERE member_id=?::bigint AND admin_deleted_at IS NOT NULL",Integer.class,member)).isZero();
    }
    String pastLesson() {
        String original=create(slot1).get("id").toString();Instant start=Instant.now().atZone(CheckinRules.SEOUL).withMinute(0).withSecond(0).withNano(0).minusHours(2).toInstant(),end=start.plusSeconds(3600);
        Long slot=db.queryForObject("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?::bigint,?,?,'PUBLISHED',?::bigint) RETURNING id",Long.class,trainer,BookingService.ts(start),BookingService.ts(end),operator.id());
        return db.queryForObject("INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id) SELECT member_id,trainer_id,assignment_id,?,pt_pass_id,?,?,'ENDED',?,policy_version_id FROM gym.pt_bookings WHERE id=?::bigint RETURNING id",Long.class,slot,BookingService.ts(start),BookingService.ts(end),BookingService.ts(end),original).toString();
    }
    @Test void trainerOwnJournalSurvivesReassignmentAndOtherTrainerCannotEditIt() {
        String booking=pastLesson(),account=db.queryForObject("SELECT account_id FROM gym.trainers WHERE id=?::bigint",Long.class,trainer).toString();var writer=new AuthService.Actor(account,"1",List.of("TRAINER"));
        var journal=auth.saveTrainerJournal(writer,booking,Map.of("body","TEST 스쿼트 수업 기록","attended",true,"version",0));assertThat(journal.data()).containsEntry("version",1);
        String secondAccount=account("TEST 새 트레이너"),secondTrainer=admin.trainer(operator,Map.of("accountId",secondAccount)).data().get("trainerId").toString();var another=new AuthService.Actor(secondAccount,"1",List.of("TRAINER"));
        String previous=admin.assignment(operator,user.id()).get("assignmentId").toString();admin.assign(operator,Map.of("accountId",user.id(),"trainerId",secondTrainer,"expectedAssignmentId",previous));
        assertThat(admin.assignment(operator,user.id())).containsEntry("trainerId",secondTrainer);
        assertThat(db.queryForObject("SELECT trainer_id FROM gym.pt_bookings WHERE id=?::bigint",Long.class,booking)).isEqualTo(Long.valueOf(trainer));
        assertThat((List<?>)auth.trainerLessons(another).get("lessons")).isEmpty();
        assertThatThrownBy(()->auth.saveTrainerJournal(another,booking,Map.of("body","다른 수업","attended",true,"version",1))).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("LESSON_NOT_FOUND"));
        auth.saveTrainerJournal(writer,booking,Map.of("body","TEST 수정된 수업 기록","attended",true,"version",1));
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_journal_revisions WHERE journal_id=?::bigint",Integer.class,journal.data().get("journalId"))).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='JOURNAL'",Integer.class,user.id())).isEqualTo(1);
        var bookings=(List<?>)service.summary(user,YearMonth.from(date).toString()).get("bookings");var own=(Map<?,?>)bookings.stream().filter(value->booking.equals(((Map<?,?>)value).get("id"))).findFirst().orElseThrow();assertThat(own.get("journal")).isEqualTo("TEST 수정된 수업 기록");
        assertThatThrownBy(()->auth.saveTrainerJournal(writer,booking,Map.of("body","오래된 수정","attended",true,"version",1))).isInstanceOf(ApiError.class);
        assertThatThrownBy(()->admin.assign(operator,Map.of("accountId",user.id(),"trainerId",trainer,"expectedAssignmentId",previous))).isInstanceOf(ApiError.class);
    }
    @Test void journalRejectsFutureCancelledAndNonTrainerWrites() {
        String future=create(slot1).get("id").toString(),account=db.queryForObject("SELECT account_id FROM gym.trainers WHERE id=?::bigint",Long.class,trainer).toString();var writer=new AuthService.Actor(account,"1",List.of("TRAINER"));
        var body=Map.<String,Object>of("body","TEST 수업 일지","attended",true,"version",0);
        assertThatThrownBy(()->auth.saveTrainerJournal(writer,future,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("LESSON_NOT_COMPLETED"));
        assertThatThrownBy(()->auth.saveTrainerJournal(user,future,body)).isInstanceOf(ApiError.class);assertThatThrownBy(()->auth.saveTrainerJournal(operator,future,body)).isInstanceOf(ApiError.class);
        service.cancel(user,future,Map.of("version",1),UUID.randomUUID().toString());assertThatThrownBy(()->auth.saveTrainerJournal(writer,future,body)).isInstanceOf(ApiError.class);
    }
    @Test void createHoldsAndIdempotentReplayDoesNotHoldAgain() {
        String key=UUID.randomUUID().toString();var body=Map.<String,Object>of("slotId",slot1);
        var first=auth.operation("account:"+user.id(),"/me/bookings",key,body,()->service.create(user,body,key));
        var again=auth.operation("account:"+user.id(),"/me/bookings",key,body,()->service.create(user,body,key));
        assertThat(first.data()).isEqualTo(again.data());assertThat(held()).isEqualTo(1);assertThat(balance()).isEqualTo(2);
        // [기능] 응답 재확인에도 회원과 수업 트레이너에게 각각 한 건만 생깁니다.
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE type_code='PT_BOOKED' AND recipient_account_id IN (?::bigint,(SELECT account_id FROM gym.trainers WHERE id=?::bigint))",Integer.class,user.id(),trainer)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE type_code='PT_BOOKED' AND recipient_account_id=?::bigint",Integer.class,other.id())).isZero();
    }
    @Test void consecutiveBookingsAndFailedChangeKeepOriginalAndHold() {
        var first=create(slot1);create(slot2);assertThat(held()).isEqualTo(2);
        assertThatThrownBy(()->service.move(user,first.get("id").toString(),Map.of("slotId",slot2,"version",1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("SLOT_CONFLICT"));
        assertThat(db.queryForObject("SELECT slot_id FROM gym.pt_bookings WHERE id=?::bigint",Long.class,first.get("id"))).isEqualTo(Long.valueOf(slot1));assertThat(held()).isEqualTo(2);
    }
    @Test void successfulChangeUsesSameHoldAndOnTimeCancelReleasesIt() {
        var first=create(slot1);String id=first.get("id").toString();
        service.move(user,id,Map.of("slotId",slot2,"version",1),UUID.randomUUID().toString());assertThat(held()).isEqualTo(1);
        service.cancel(user,id,Map.of("version",2),UUID.randomUUID().toString());assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
    }
    // [목적] BR-17/TC06에 따라 정확히 종료 시각은 차감 전이고 경과 후에만 1회 차감합니다.
    @Test void settlementWaitsUntilAfterExactEndBoundary() {
        var booking=create(slot1);Instant end=date.atTime(12,0).atZone(CheckinRules.SEOUL).toInstant();
        var exact=new BookingService(db,crypto,facility,Clock.fixed(end,ZoneOffset.UTC));
        exact.settle(member);assertThat(balance()).isEqualTo(2);assertThat(held()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=?::bigint AND kind='CONSUME'",Integer.class,booking.get("id"))).isZero();
        var elapsed=new BookingService(db,crypto,facility,Clock.fixed(end.plusMillis(1),ZoneOffset.UTC));
        elapsed.settle(member);elapsed.settle(member);assertThat(balance()).isEqualTo(1);assertThat(held()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=?::bigint AND kind='CONSUME'",Integer.class,booking.get("id"))).isEqualTo(1);
    }
    @Test void lateCancellationChargesOnlyAfterOriginalEndAndOnlyOnce() {
        var first=create(slot1);Instant start=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant();
        var late=new BookingService(db,crypto,facility,Clock.fixed(start.minusSeconds(60),ZoneOffset.UTC));
        late.cancel(user,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());assertThat(held()).isEqualTo(1);assertThat(balance()).isEqualTo(2);
        var ended=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(3600).plusMillis(1),ZoneOffset.UTC));
        ended.settle(member);ended.settle(member);assertThat(held()).isZero();assertThat(balance()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=?::bigint AND kind='CONSUME'",Integer.class,first.get("id"))).isEqualTo(1);
    }
    @Test void otherMemberCannotReadOrCancelThisBooking() {
        var first=create(slot1);
        assertThatThrownBy(()->service.cancel(other,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("BOOKING_NOT_FOUND"));
        assertThat((List<?>)service.summary(other,YearMonth.from(date).toString()).get("bookings")).isEmpty();
    }
    @Test void lastCreditAndOccupiedTrainerAreEnforcedForDifferentMembers() {
        db.update("UPDATE gym.pt_passes SET balance=1 WHERE member_id=?::bigint",member);create(slot1);
        assertThatThrownBy(()->create(slot2)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("NO_PT_CREDIT"));
        var today=LocalDate.now(CheckinRules.SEOUL);
        admin.register(operator,Map.of("accountId",other.id(),"trainerId",trainer,"credits",1),UUID.randomUUID().toString());
        assertThatThrownBy(()->service.create(other,Map.of("slotId",slot1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("SLOT_CONFLICT"));
    }
    @Test void legacyDatesDoNotLimitCreditsAndStaleVersionsAreRejected() {
        var first=create(slot1);
        assertThatThrownBy(()->service.move(user,first.get("id").toString(),Map.of("slotId",slot2,"version",0),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("BOOKING_CHANGED"));
        db.update("UPDATE gym.pt_passes SET starts_on=current_date-2,original_expires_on=current_date-1,current_expires_on=current_date-1 WHERE member_id=?::bigint",member);
        create(slot2);
        assertThat(held()).isEqualTo(2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("registered",true).containsEntry("remaining",2);
    }
}
