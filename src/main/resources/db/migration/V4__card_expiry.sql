ALTER TABLE card ADD COLUMN expires_at TIMESTAMPTZ;

-- Existing cards get the default validity. New cards get virtual-card.expiry.validity from the application.
UPDATE card SET expires_at = created_at + INTERVAL '3 years';

ALTER TABLE card ALTER COLUMN expires_at SET NOT NULL;

-- For the expiry job, which looks for expired cards that are still open
CREATE INDEX ix_card_open_expires_at ON card (expires_at) WHERE status <> 'CLOSED';
