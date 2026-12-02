-- 대상: gym.trainer_weekly_schedule
-- 트레이너별로 요일, 근무 시간, 수업 단위, 휴게 시간을 저장합니다.
BEGIN;
CREATE TABLE IF NOT EXISTS gym.trainer_weekly_schedule (
 trainer_id bigint NOT NULL REFERENCES gym.trainers,
 weekday integer NOT NULL CHECK(weekday BETWEEN 1 AND 7),
 day_off boolean NOT NULL,
 start_minute integer NOT NULL CHECK(start_minute BETWEEN 0 AND 1410 AND start_minute%30=0),
 end_minute integer NOT NULL CHECK(end_minute BETWEEN 30 AND 1440 AND end_minute%30=0),
 duration_minutes integer NOT NULL CHECK(duration_minutes IN (30,60)),
 break_start_minute integer,
 break_end_minute integer,
 changed_by bigint NOT NULL REFERENCES gym.accounts,
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(trainer_id,weekday),
 CHECK(end_minute>start_minute),
 CHECK((break_start_minute IS NULL AND break_end_minute IS NULL) OR (break_start_minute IS NOT NULL AND break_end_minute IS NOT NULL AND break_start_minute>=start_minute AND break_end_minute<=end_minute AND break_end_minute>break_start_minute AND break_start_minute%30=0 AND break_end_minute%30=0))
);
-- Locate only the former fixed one-hour checks; preserve all unrelated constraints.
DO $$ DECLARE item record; BEGIN
 FOR item IN SELECT conname,conrelid::regclass AS target FROM pg_constraint WHERE conrelid IN ('gym.trainer_slots'::regclass,'gym.pt_bookings'::regclass) AND contype='c' AND pg_get_constraintdef(oid) LIKE '%ends_at - starts_at%' AND pg_get_constraintdef(oid) NOT LIKE '%00:30:00%' LOOP
  EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I',item.target,item.conname);
 END LOOP;
 IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='gym.trainer_slots'::regclass AND conname='trainer_slots_duration') THEN
  ALTER TABLE gym.trainer_slots ADD CONSTRAINT trainer_slots_duration CHECK(ends_at-starts_at IN (interval '30 minutes',interval '1 hour'));
 END IF;
 IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='gym.pt_bookings'::regclass AND conname='pt_bookings_duration') THEN
  ALTER TABLE gym.pt_bookings ADD CONSTRAINT pt_bookings_duration CHECK(ends_at-starts_at IN (interval '30 minutes',interval '1 hour'));
 END IF;
END $$;
GRANT SELECT,INSERT,UPDATE ON gym.trainer_weekly_schedule TO gym_app;
COMMIT;
