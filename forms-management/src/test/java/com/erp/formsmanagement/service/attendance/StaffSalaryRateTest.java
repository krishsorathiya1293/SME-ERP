package com.erp.formsmanagement.service.attendance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.erp.api.attendancemanagement.model.StaffDay;
import com.erp.api.attendancemanagement.model.StaffDayStatus;
import com.erp.formsmanagement.domain.entity.attendance.AttendanceEmployeeEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffSalaryPaymentEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffSalaryRateEntity;
import com.erp.formsmanagement.service.attendance.StaffDayCalculator.RateStep;
import com.erp.formsmanagement.service.attendance.StaffDayCalculator.Rates;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Salary history: a day is paid at the salary in force on that day, a raise never re-prices
 * earlier days, and what a paid period froze never moves.
 */
class StaffSalaryRateTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 11, 26);

  private static AttendanceEmployeeEntity worker(Double profileRate) {
    AttendanceEmployeeEntity e = new AttendanceEmployeeEntity();
    e.setEmpCode("1001");
    e.setName("Ravi");
    e.setPerHourSalary(profileRate);
    e.setBalanceFrom(LocalDate.of(2026, 10, 1));
    return e;
  }

  private static StaffSalaryRateEntity rate(LocalDate from, double perHour) {
    StaffSalaryRateEntity r = new StaffSalaryRateEntity();
    r.setEmpCode("1001");
    r.setEffectiveFrom(from);
    r.setPerHourSalary(perHour);
    return r;
  }

  /** 09:00 to 09:00 + hours on every day in [from, to]. */
  private static Map<LocalDate, List<LocalDateTime>> punches(LocalDate from, LocalDate to, int hours) {
    Map<LocalDate, List<LocalDateTime>> m = new HashMap<>();
    for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
      m.put(d, List.of(d.atTime(9, 0), d.atTime(9 + hours, 0)));
    }
    return m;
  }

  private static StaffLedger ledger(
      AttendanceEmployeeEntity e,
      Map<LocalDate, List<LocalDateTime>> punches,
      List<StaffSalaryPaymentEntity> payments,
      List<StaffSalaryRateEntity> rates) {
    return new StaffLedger(e, null, TODAY, punches, null, payments, null, null, rates);
  }

  @Test
  void aDayIsPaidAtTheSalaryInForceOnThatDay() {
    List<StaffSalaryRateEntity> rates =
        List.of(rate(StaffSalaryRateEntity.OPENING, 50), rate(LocalDate.of(2026, 11, 15), 60));
    StaffLedger l =
        ledger(worker(60.0), punches(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 20), 8), null, rates);

    assertEquals(400.0, l.day(LocalDate.of(2026, 11, 14)).getPayable());
    assertEquals(480.0, l.day(LocalDate.of(2026, 11, 15)).getPayable());
    // 10..14 Nov = 5 days at 50, 15..20 Nov = 6 days at 60
    assertEquals(
        5 * 400.0 + 6 * 480.0,
        l.liveSalary(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 20), List.of()));
    assertEquals(60.0, l.rates.perHour(), "current salary is the one in force today");
  }

  @Test
  void aRaiseDatedInTheFutureChangesNothingYet() {
    Map<LocalDate, List<LocalDateTime>> p = punches(LocalDate.of(2026, 11, 1), TODAY, 8);
    StaffLedger before = ledger(worker(50.0), p, null, List.of(rate(StaffSalaryRateEntity.OPENING, 50)));
    StaffLedger after =
        ledger(
            worker(50.0),
            p,
            null,
            List.of(rate(StaffSalaryRateEntity.OPENING, 50), rate(LocalDate.of(2026, 12, 1), 80)));
    assertEquals(before.balanceNow(), after.balanceNow());
    assertEquals(50.0, after.rates.perHour());
    assertEquals(80.0, after.rates.perHourOn(LocalDate.of(2026, 12, 1)));
  }

  @Test
  void aPaidPeriodIsNeverRepricedByALaterRaise() {
    Map<LocalDate, List<LocalDateTime>> p = punches(LocalDate.of(2026, 10, 1), TODAY, 8);
    // October was settled at 50/hour: 31 days x 400
    StaffSalaryPaymentEntity oct = new StaffSalaryPaymentEntity();
    oct.setEmpCode("1001");
    oct.setPeriodFrom(LocalDate.of(2026, 10, 1));
    oct.setPeriodTo(LocalDate.of(2026, 10, 31));
    oct.setTotalSalary(31 * 400.0);
    oct.setPayable(31 * 400.0);
    oct.setPaidAmount(31 * 400.0);

    List<StaffSalaryRateEntity> raised =
        List.of(rate(StaffSalaryRateEntity.OPENING, 50), rate(LocalDate.of(2026, 11, 15), 60));
    StaffLedger l = ledger(worker(60.0), p, List.of(oct), raised);

    assertEquals(31 * 400.0, l.periodSalary(oct), "the paid period keeps its salary");
    assertEquals(0.0, l.balanceBefore(LocalDate.of(2026, 11, 1)), "fully paid, nothing carried");
    // November so far: 1..14 at 50, 15..26 at 60
    assertEquals(14 * 400.0 + 12 * 480.0, l.balanceNow());
  }

  @Test
  void aRemovedChangeIsIgnoredAndAProfileOnlySalaryStillCounts() {
    StaffSalaryRateEntity removed = rate(LocalDate.of(2026, 11, 15), 999);
    removed.setDeleted(true);
    List<RateStep> steps =
        StaffLedger.steps(worker(50.0), List.of(rate(StaffSalaryRateEntity.OPENING, 50), removed));
    assertEquals(1, steps.size());
    assertEquals(50.0, StaffLedger.current(steps, TODAY).perHour());

    // no history rows at all: the salary on the profile is treated as the salary all along
    List<RateStep> fallback = StaffLedger.steps(worker(45.0), null);
    assertEquals(1, fallback.size());
    assertEquals(45.0, StaffLedger.current(fallback, LocalDate.of(2026, 1, 1)).perHour());
    assertTrue(StaffLedger.steps(worker(null), null).isEmpty());
  }

  @Test
  void aSalaryThatStartsLaterPaysNothingBeforeItsDate() {
    StaffLedger l =
        ledger(
            worker(null),
            punches(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 10), 8),
            null,
            List.of(rate(LocalDate.of(2026, 11, 6), 50)));
    assertEquals(0.0, l.day(LocalDate.of(2026, 11, 5)).getPayable());
    assertEquals(400.0, l.day(LocalDate.of(2026, 11, 6)).getPayable());
    assertTrue(l.rates.salarySet());
    assertFalse(ledger(worker(null), null, null, null).rates.salarySet());
  }

  /** The important one: with no salary change, every day pays exactly what it did before. */
  @Test
  void withNoChangeEveryDayPaysExactlyAsBefore() {
    Random r = new Random(42);
    for (int i = 0; i < 500; i++) {
      double perHour = Math.round(r.nextDouble() * 20000) / 100.0;
      LocalDate date = LocalDate.of(2026, 1, 1).plusDays(r.nextInt(320));
      List<LocalDateTime> p = new ArrayList<>();
      int punchCount = r.nextInt(6);
      LocalDateTime t = date.atTime(7 + r.nextInt(3), r.nextInt(60));
      for (int k = 0; k < punchCount; k++) {
        p.add(t);
        t = t.plusMinutes(20 + r.nextInt(240));
      }
      // before: one rate for every day
      Rates old = new Rates(null, perHour, null, LocalDate.of(2026, 1, 1), null);
      // now: the same rate as the opening entry of a history
      AttendanceEmployeeEntity e = worker(perHour);
      e.setBalanceFrom(LocalDate.of(2026, 1, 1));
      StaffLedger l =
          ledger(e, Map.of(date, p), null, List.of(rate(StaffSalaryRateEntity.OPENING, perHour)));

      StaffDay want = StaffDayCalculator.calculate(date, p, null, old, TODAY);
      StaffDay got = l.day(date);
      assertEquals(want.getStatus(), got.getStatus(), "case " + i);
      assertEquals(want.getWorkedMinutes(), got.getWorkedMinutes(), "case " + i);
      assertEquals(want.getPayable(), got.getPayable(), "case " + i);
      if (got.getStatus() == StaffDayStatus.PRESENT && perHour > 0) {
        assertEquals(
            StaffDayCalculator.round2(got.getWorkedMinutes() * perHour / 60.0), got.getPayable());
      }
    }
  }
}
