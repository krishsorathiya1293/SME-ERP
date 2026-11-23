-- A dispatch now takes its pieces out of the size's stock, as kg (pcs x weight per pc) — but only
-- the part a job work on the same order line has not already taken, so goods are never counted
-- out twice. What a dispatch took is kept on the dispatch itself, so editing it moves the
-- difference and deleting it puts back exactly that much. NULL = it never drew from stock: dated
-- before stock was entered (10 Nov 2026, or the size's last recount), or its size had no stock.
ALTER TABLE order_dispatch
    ADD COLUMN IF NOT EXISTS stock_kg DOUBLE PRECISION;

-- stock_entry.entry_type gains DISPATCH (taken out by a dispatch) and DISP_BACK (put back when a
-- dispatch is edited down or deleted). The column is VARCHAR(10), which both fit.

-- One-time data fixes that run from the application (they need its stock rules, which SQL alone
-- cannot follow). A row here means that fix has run and must not run again.
CREATE TABLE IF NOT EXISTS data_fix_run
(
    name   VARCHAR(100) PRIMARY KEY,
    run_at TIMESTAMP NOT NULL DEFAULT NOW()
);
