-- 대상: gym.trainer_weekly_schedule, gym.trainer_date_schedule
-- 기존 휴게 시간을 목록으로 옮기고 특정 날짜의 휴무·근무시간을 따로 저장할 수 있게 합니다.
BEGIN;
ALTER TABLE gym.trainer_weekly_schedule ADD COLUMN IF NOT EXISTS breaks jsonb;
UPDATE gym.trainer_weekly_schedule SET breaks=CASE WHEN break_start_minute IS NULL THEN '[]'::jsonb ELSE jsonb_build_array(jsonb_build_object('start',break_start_minute,'end',break_end_minute)) END WHERE breaks IS NULL;
ALTER TABLE gym.trainer_weekly_schedule ALTER COLUMN breaks SET DEFAULT '[]'::jsonb, ALTER COLUMN breaks SET NOT NULL;
CREATE TABLE IF NOT EXISTS gym.trainer_date_schedule (
 trainer_id bigint NOT NULL REFERENCES gym.trainers,
 schedule_date date NOT NULL,
 day_off boolean NOT NULL,
 start_minute integer NOT NULL CHECK(start_minute BETWEEN 0 AND 1410 AND start_minute%30=0),
 end_minute integer NOT NULL CHECK(end_minute BETWEEN 30 AND 1440 AND end_minute%30=0),
 duration_minutes integer NOT NULL CHECK(duration_minutes IN (30,60)),
 breaks jsonb NOT NULL DEFAULT '[]'::jsonb CHECK(jsonb_typeof(breaks)='array'),
 changed_by bigint NOT NULL REFERENCES gym.accounts,
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(trainer_id,schedule_date),
 CHECK(end_minute>start_minute)
);
-- Retain historical slot durations while allowing a replacement interval at the same start.
DO $$ DECLARE item record; BEGIN
 FOR item IN SELECT conname FROM pg_constraint WHERE conrelid='gym.trainer_slots'::regclass AND contype='u' AND pg_get_constraintdef(oid)='UNIQUE (trainer_id, starts_at)' LOOP
  EXECUTE format('ALTER TABLE gym.trainer_slots DROP CONSTRAINT %I',item.conname);
 END LOOP;
 IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='gym.trainer_slots'::regclass AND conname='trainer_slots_interval_unique') THEN
  ALTER TABLE gym.trainer_slots ADD CONSTRAINT trainer_slots_interval_unique UNIQUE(trainer_id,starts_at,ends_at);
 END IF;
END $$;
GRANT SELECT,INSERT,UPDATE,DELETE ON gym.trainer_date_schedule TO gym_app;
COMMIT;
