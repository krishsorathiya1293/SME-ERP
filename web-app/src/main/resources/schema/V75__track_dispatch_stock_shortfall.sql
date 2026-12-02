-- Keep the pieces dispatched even when the counted stock is short, while preserving the physical
-- stock balance at zero. This separates stock actually removed from the unstocked dispatch amount.
ALTER TABLE order_dispatch
    ADD COLUMN IF NOT EXISTS stock_shortfall_kg DOUBLE PRECISION;
