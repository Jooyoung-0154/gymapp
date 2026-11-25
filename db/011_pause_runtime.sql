BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.pause_requests TO gym_app;
GRANT SELECT,INSERT ON gym.pause_policy_versions,gym.membership_adjustments TO gym_app;
GRANT UPDATE ON gym.memberships TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.pause_requests_id_seq,gym.pause_policy_versions_id_seq,gym.membership_adjustments_id_seq TO gym_app;
COMMIT;
