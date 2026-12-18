-- Only the public practice start writer sets this durable processing scope.
-- Existing bindings and older writers keep the false default.
ALTER TABLE attempt_start_binding
    ADD COLUMN public_practice BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT chk_start_binding_public_practice CHECK (public_practice IN (FALSE, TRUE));
