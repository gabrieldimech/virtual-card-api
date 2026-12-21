-- Every amount has a currency. All existing cards and ledger rows were in euros.
ALTER TABLE card ADD COLUMN currency CHAR(3) NOT NULL DEFAULT 'EUR';
ALTER TABLE card ALTER COLUMN currency DROP DEFAULT;
ALTER TABLE card ADD CONSTRAINT ck_card_currency CHECK (currency IN ('EUR', 'USD', 'GBP'));

-- A declined row keeps the currency that was asked for, which may differ from the card's
ALTER TABLE card_transaction ADD COLUMN currency CHAR(3) NOT NULL DEFAULT 'EUR';
ALTER TABLE card_transaction ALTER COLUMN currency DROP DEFAULT;
ALTER TABLE card_transaction ADD CONSTRAINT ck_card_transaction_currency CHECK (currency IN ('EUR', 'USD', 'GBP'));

-- Money that moved must be in the card's currency, so the ledger always adds up in one currency.
-- A safety net like ck_card_balance_not_negative: the conditional UPDATE already refuses a mismatch.
CREATE FUNCTION reject_successful_transaction_in_other_currency() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.status = 'SUCCESSFUL' AND NEW.currency <> (SELECT currency FROM card WHERE id = NEW.card_id) THEN
        RAISE EXCEPTION 'card_transaction % is in %, but its card is not', NEW.id, NEW.currency
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_card_transaction_currency_matches_card
    BEFORE INSERT ON card_transaction
    FOR EACH ROW
EXECUTE FUNCTION reject_successful_transaction_in_other_currency();
