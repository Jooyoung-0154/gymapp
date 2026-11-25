BEGIN;
GRANT SELECT,INSERT,UPDATE ON gym.pt_passes,gym.trainer_assignments,gym.trainer_slots,gym.pt_bookings,gym.pt_holds TO gym_app;
GRANT UPDATE(status) ON gym.trainers TO gym_app;
GRANT SELECT,INSERT ON gym.trainers,gym.pt_booking_events,gym.pt_credit_entries TO gym_app;
GRANT SELECT ON gym.pt_journals,gym.pt_charge_exceptions TO gym_app;
GRANT USAGE,SELECT ON SEQUENCE gym.trainers_id_seq,gym.trainer_assignments_id_seq,gym.trainer_slots_id_seq,gym.pt_passes_id_seq,gym.pt_bookings_id_seq,gym.pt_booking_events_id_seq,gym.pt_credit_entries_id_seq TO gym_app;
COMMIT;
