ALTER TABLE live_round_transitions
    DROP CHECK ck_live_round_window,
    ADD CONSTRAINT ck_live_round_window CHECK (
        deadline > opened_at
        AND ((operation='OPEN_NEXT' AND phase='OPEN' AND closed_at IS NULL)
          OR (operation IN ('HOST_CLOSE_DUE','EXPIRE','FORCE_CLOSE','HOST_CLOSE_EARLY')
              AND phase IN ('CLOSED','FINISHED') AND closed_at IS NOT NULL
              AND closed_at BETWEEN opened_at AND deadline))
        AND (operation NOT IN ('HOST_CLOSE_DUE','EXPIRE') OR closed_at=deadline)
        AND (operation<>'HOST_CLOSE_EARLY' OR closed_at<deadline)
    );
