-- Older writers admit only before start and leave the version unset.
ALTER TABLE live_memberships
    ADD COLUMN admitted_round_version BIGINT NULL,
    ADD CONSTRAINT ck_live_membership_admitted_round_version CHECK (
        admitted_round_version IS NULL OR admitted_round_version >= 0
    );
