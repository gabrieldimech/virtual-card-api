-- The publisher only takes an event if its aggregate has no earlier unpublished one
CREATE INDEX ix_outbox_event_unpublished_aggregate ON outbox_event (aggregate_id, sequence_number)
    WHERE published_at IS NULL;
