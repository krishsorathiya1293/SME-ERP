-- Keep sizes referenced by orders, job works, and stock history, but permanently hide them from
-- active stock master and item selection lists after the user deletes a stock row.
ALTER TABLE size_inventory
    ADD COLUMN IF NOT EXISTS removed_from_master BOOLEAN NOT NULL DEFAULT FALSE;
