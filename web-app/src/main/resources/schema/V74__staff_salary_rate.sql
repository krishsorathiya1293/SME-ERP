-- ============================================================
-- Salary history. A worker's per-hour salary used to be one number on
-- attendance_employee, so raising it re-priced every day not yet settled,
-- back to the start. Now each salary is a row that starts on a date:
-- a day is paid at the rate in force on that day.
--
-- Rows are never edited. A salary can only start after the worker's last
-- paid period ("Pagar Didho"); a row entered by mistake and not yet paid
-- is marked deleted, not removed, so the history stays complete.
--
-- attendance_employee.per_hour_salary / per_day_salary stay as a copy of
-- the rate in force today (lists and "is salary set" read them); pay is
-- always worked out from this table.
-- ============================================================
CREATE TABLE IF NOT EXISTS staff_salary_rate
(
    id              BIGSERIAL PRIMARY KEY,
    emp_code        VARCHAR(50)      NOT NULL,
    effective_from  DATE             NOT NULL,
    per_hour_salary DOUBLE PRECISION NOT NULL CHECK (per_hour_salary >= 0),
    per_day_salary  DOUBLE PRECISION CHECK (per_day_salary IS NULL OR per_day_salary >= 0),
    reason          VARCHAR(255),
    created_by      VARCHAR(255),
    deleted         BOOLEAN          NOT NULL DEFAULT FALSE,
    deleted_by      VARCHAR(255),
    deleted_at      TIMESTAMP(6),
    created_at      TIMESTAMP(6),
    last_updated_at TIMESTAMP(6)
);

-- One live salary per worker per start date.
CREATE UNIQUE INDEX IF NOT EXISTS uq_staff_salary_rate_live
    ON staff_salary_rate (emp_code, effective_from) WHERE NOT deleted;
CREATE INDEX IF NOT EXISTS ix_staff_salary_rate_emp ON staff_salary_rate (emp_code);

-- Every worker's salary as it stands today becomes their opening rate,
-- dated 2000-01-01 so it covers every day already worked. Nothing changes
-- in anyone's balance: the same rate still prices the same days.
INSERT INTO staff_salary_rate (emp_code, effective_from, per_hour_salary, per_day_salary,
                               reason, created_by, created_at, last_updated_at)
SELECT e.emp_code, DATE '2000-01-01', e.per_hour_salary, e.per_day_salary,
       'Salary before salary history was introduced', 'system', now(), now()
FROM attendance_employee e
WHERE e.per_hour_salary IS NOT NULL
  AND e.per_hour_salary > 0
  AND NOT EXISTS (SELECT 1 FROM staff_salary_rate r WHERE r.emp_code = e.emp_code);
