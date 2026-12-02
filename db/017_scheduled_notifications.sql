-- 대상: 017_scheduled_notifications.sql
-- 예약 예정·시설 만료 작업을 원본 업무와 같은 트랜잭션에서 계획하고 변경 시 교체합니다.
BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.notification_jobs TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.notification_jobs_id_seq TO gym_app;

-- 대상: gym.plan_pt_reminders()
-- [기능] 예약 한 건의 이전 미발송 작업을 폐기하고 미래의 25시간/1시간 전 작업만 만듭니다.
CREATE OR REPLACE FUNCTION gym.plan_pt_reminders(p_booking bigint) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
 UPDATE gym.notification_jobs SET status='CANCELLED' WHERE booking_id=p_booking AND type_code='PT_REMINDER' AND status='PENDING';
 INSERT INTO gym.notification_jobs(recipient_account_id,type_code,booking_id,source_version,dedupe_key,scheduled_at,status)
 SELECT recipient.account_id,'PT_REMINDER',b.id,b.version,
        'auto:pt:'||b.id||':v'||b.version||':h'||h.hours||':'||recipient.account_id,
        b.starts_at-make_interval(hours=>h.hours),'PENDING'
 FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id JOIN gym.trainers t ON t.id=b.trainer_id
 CROSS JOIN (VALUES(25),(1)) h(hours)
 CROSS JOIN LATERAL (SELECT m.account_id UNION SELECT t.account_id) recipient
 JOIN gym.accounts a ON a.id=recipient.account_id
 WHERE b.id=p_booking AND b.status='CONFIRMED' AND m.status='ACTIVE' AND t.status='ACTIVE' AND a.status='ACTIVE'
   AND b.starts_at-make_interval(hours=>h.hours)>=statement_timestamp()
 ON CONFLICT(dedupe_key) DO UPDATE SET status='PENDING',source_version=EXCLUDED.source_version
 WHERE notification_jobs.status IN ('PENDING','CANCELLED','EXPIRED');
END;
$$;

-- 대상: gym.plan_facility_expiry()
-- [기능] 휴회·보상·연속 갱신을 포함한 해당 회원의 최신 시설 계약 종료일을 기준으로 다시 계획합니다.
CREATE OR REPLACE FUNCTION gym.plan_facility_expiry(p_member bigint) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
 UPDATE gym.notification_jobs SET status='CANCELLED'
 WHERE type_code='FACILITY_EXPIRY' AND status='PENDING' AND membership_id IN (SELECT id FROM gym.memberships WHERE member_id=p_member);
 INSERT INTO gym.notification_jobs(recipient_account_id,type_code,membership_id,source_version,dedupe_key,scheduled_at,status)
 SELECT m.account_id,'FACILITY_EXPIRY',p.id,p.version,
        'auto:facility:'||p.id||':'||p.current_expires_on||':d'||d.days||':'||m.account_id,
        (p.current_expires_on-d.days+time '09:00') AT TIME ZONE 'Asia/Seoul','PENDING'
 FROM gym.memberships p JOIN gym.members m ON m.id=p.member_id JOIN gym.accounts a ON a.id=m.account_id
 CROSS JOIN (VALUES(7),(1)) d(days)
 WHERE p.member_id=p_member AND p.status='REGISTERED' AND m.status='ACTIVE' AND a.status='ACTIVE'
   AND NOT EXISTS(SELECT 1 FROM gym.memberships renewal WHERE renewal.member_id=p.member_id AND renewal.status='REGISTERED' AND renewal.id<>p.id AND renewal.starts_on<=p.current_expires_on+1 AND renewal.current_expires_on>p.current_expires_on)
   AND (p.current_expires_on-d.days+time '09:00') AT TIME ZONE 'Asia/Seoul'>=statement_timestamp()
 ON CONFLICT(dedupe_key) DO UPDATE SET status='PENDING',source_version=EXCLUDED.source_version
 WHERE notification_jobs.status IN ('PENDING','CANCELLED','EXPIRED');
END;
$$;

-- 대상: gym.schedule_pt_notifications()
-- [처리 흐름] 직접 SQL·휴회 승인·출석 보상 경로도 빠지지 않도록 원본 테이블 변경에서 호출합니다.
CREATE OR REPLACE FUNCTION gym.schedule_pt_notifications() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 PERFORM gym.plan_pt_reminders(NEW.id);
 RETURN NEW;
END;
$$;
CREATE OR REPLACE FUNCTION gym.schedule_facility_notifications() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 PERFORM gym.plan_facility_expiry(NEW.member_id);
 RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS pt_booking_notification_plan ON gym.pt_bookings;
CREATE TRIGGER pt_booking_notification_plan AFTER INSERT OR UPDATE OF starts_at,ends_at,trainer_id,status,version ON gym.pt_bookings
FOR EACH ROW EXECUTE FUNCTION gym.schedule_pt_notifications();
DROP TRIGGER IF EXISTS facility_notification_plan ON gym.memberships;
CREATE TRIGGER facility_notification_plan AFTER INSERT OR UPDATE OF starts_on,current_expires_on,status,version ON gym.memberships
FOR EACH ROW EXECUTE FUNCTION gym.schedule_facility_notifications();
REVOKE ALL ON FUNCTION gym.plan_pt_reminders(bigint),gym.plan_facility_expiry(bigint),gym.schedule_pt_notifications(),gym.schedule_facility_notifications() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gym.plan_pt_reminders(bigint),gym.plan_facility_expiry(bigint),gym.schedule_pt_notifications(),gym.schedule_facility_notifications() TO gym_app;

-- [처리 흐름] 처음 적용할 때도 미래 목표만 등록합니다. 이미 지나간 목표는 소급 생성하지 않습니다.
SELECT gym.plan_pt_reminders(id) FROM gym.pt_bookings WHERE status='CONFIRMED' AND starts_at>statement_timestamp();
SELECT gym.plan_facility_expiry(id) FROM gym.members WHERE status='ACTIVE';
COMMIT;
