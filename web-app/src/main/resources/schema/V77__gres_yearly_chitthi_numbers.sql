-- Preserve historical monthly Chitthi numbers while assigning future serials yearly.
ALTER TABLE sme_erp.gres_fillings
    ADD COLUMN IF NOT EXISTS ch_no_year INT,
    ADD COLUMN IF NOT EXISTS ch_no_yearly_serial INT;

UPDATE sme_erp.gres_fillings
SET ch_no_year = EXTRACT(YEAR FROM chitthi_date)::INT
WHERE chitthi_date IS NOT NULL
  AND ch_no_year IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS ux_gres_fillings_yearly_ch_no
    ON sme_erp.gres_fillings (ch_no_year, ch_no_yearly_serial)
    WHERE ch_no_yearly_serial IS NOT NULL;
