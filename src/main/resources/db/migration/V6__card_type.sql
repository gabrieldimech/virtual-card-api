-- The product a card is issued as. Every existing card is a standard, reusable one.
ALTER TABLE card ADD COLUMN type VARCHAR(20) NOT NULL DEFAULT 'STANDARD';
ALTER TABLE card ALTER COLUMN type DROP DEFAULT;
ALTER TABLE card ADD CONSTRAINT ck_card_type CHECK (type IN ('STANDARD', 'SINGLE_USE'));
