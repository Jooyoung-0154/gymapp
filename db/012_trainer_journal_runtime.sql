BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.pt_journals TO gym_app;
GRANT SELECT,INSERT ON gym.pt_journal_revisions TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.pt_journals_id_seq,gym.pt_journal_revisions_id_seq TO gym_app;
COMMIT;
