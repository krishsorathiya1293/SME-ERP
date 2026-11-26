package com.erp.formsmanagement.service.attendance;

import com.erp.api.attendancemanagement.model.StaffDay;
import com.erp.api.attendancemanagement.model.StaffDayStatus;
import com.erp.formsmanagement.domain.entity.attendance.AttendanceAdjustmentEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffDepartmentEntity;
import com.erp.formsmanagement.domain.entity.attendance.WorkDay;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * One worker, one day: turns punches (or a manual edit) into the row of the client's salary
 * statement. Pure and stateless, so the statement, Salary Paid, payment history and dashboard all
 * read a day the same way.
 *
 * <p>The rule is purely hourly:
 *
 * <ul>
 *   <li>In = first punch, Out = last punch. Punches alternate in, out, in, out: with 4+ the
 *       break is every out→in gap (2nd→3rd, 4th→5th, ...), otherwise no break: the department's
 *       break is never assumed. A hand-edited day is read the same way from its edited list.
 *   <li>Worked = (Out − In) − break.
 *   <li>Payable = worked hours × per-hour salary. No overtime, deduction or half day: 10 hours at
 *       ₹50 is ₹500.
 * </ul>
 *
 * Coming in after the department's in-time is still marked "Late Commer", for the record only.
 *
 * <p>{@code date} is a working day (7 AM to 7 AM, see {@link WorkDay}); punches are that working
 * day's, so an 8 PM in and 3 AM out are one shift on the first date.
 */
public final class StaffDayCalculator {

  private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

  private StaffDayCalculator() {}

  /** Everything known about the worker that a day's pay depends on. */
  public record Rates(
      StaffDepartmentEntity department,
      Double perHourSalary,
      LocalDate joiningDate,
      LocalDate balanceFrom,
      DayOfWeek weeklyOff,
      List<RateStep> steps) {

    /** No salary history: one rate for every day (attendance-only views pass no rate at all). */
    public Rates(
        StaffDepartmentEntity department,
        Double perHourSalary,
        LocalDate joiningDate,
        LocalDate balanceFrom,
        DayOfWeek weeklyOff) {
      this(department, perHourSalary, joiningDate, balanceFrom, weeklyOff, List.of());
    }

    /** The worker has, or has had, a salary - so a period can be paid. */
    public boolean salarySet() {
      if (perHourSalary != null && perHourSalary > 0) return true;
      return steps != null && steps.stream().anyMatch(s -> s.perHour() > 0);
    }

    /** The rate in force today. */
    public double perHour() {
      return perHourSalary != null && perHourSalary > 0 ? perHourSalary : 0;
    }

    /** The salary in force on {@code date}: the latest one that had started by then. */
    public RateStep stepOn(LocalDate date) {
      if (steps == null || steps.isEmpty()) return new RateStep(null, perHour(), null);
      RateStep found = RateStep.NONE;
      for (RateStep s : steps) {
        if (s.from().isAfter(date)) break;
        found = s;
      }
      return found;
    }

    public double perHourOn(LocalDate date) {
      return stepOn(date).perHour();
    }
  }

  /** One entry of a worker's salary history, oldest first in {@link Rates#steps()}. */
  public record RateStep(LocalDate from, double perHour, Double perDay) {
    static final RateStep NONE = new RateStep(null, 0, null);
  }

  /**
   * @param punches that day's device punches, any order
   * @param adjustment a manual edit for the day, or null
   */
  public static StaffDay calculate(
      LocalDate date,
      List<LocalDateTime> punches,
      AttendanceAdjustmentEntity adjustment,
      Rates rates,
      LocalDate today) {

    StaffDay day = new StaffDay().date(date).late(false);
    day.manual(adjustment != null).note(adjustment == null ? null : adjustment.getNote());
    day.manualBreakMinutes(adjustment == null ? null : adjustment.getBreakMinutes());
    day.breakMinutes(0).excessBreakMinutes(0).workedMinutes(0);
    day.payable(0.0);

    List<LocalTime> device = new ArrayList<>();
    if (punches != null) {
      // A double tap on the device would flip every in/out after it, so a punch within a minute
      // of the one before is dropped.
      LocalDateTime last = null;
      for (LocalDateTime p : punches.stream().sorted().toList()) {
        if (last != null && p.isBefore(last.plusMinutes(2).withSecond(0).withNano(0))) continue;
        device.add(p.toLocalTime().withSecond(0).withNano(0));
        last = p.withSecond(0).withNano(0);
      }
    }
    List<LocalTime> times = adjustment != null ? adjustment.times() : device;
    day.punches(times.stream().map(HM::format).toList());
    day.devicePunches(device.stream().map(HM::format).toList());

    if (date.isAfter(today)) return status(day, StaffDayStatus.UPCOMING, "");
    if (rates.joiningDate() != null && date.isBefore(rates.joiningDate()) && times.isEmpty()) {
      return status(day, StaffDayStatus.NOT_JOINED, "Not joined");
    }

    if (times.isEmpty()) {
      if (rates.weeklyOff() != null && date.getDayOfWeek() == rates.weeklyOff()) {
        return status(day, StaffDayStatus.WEEKLY_OFF, "Weekly Off");
      }
      return status(day, StaffDayStatus.ABSENT, adjustment != null ? "Absent (manual)" : "Absent");
    }

    LocalTime in = times.get(0);
    StaffDepartmentEntity dept = rates.department();
    day.morningIn(HM.format(in));
    day.late(dept != null && WorkDay.after(in, dept.getInTime1()));

    if (times.size() == 1) {
      return status(
          day,
          date.equals(today) ? StaffDayStatus.AT_WORK : StaffDayStatus.MISSED_PUNCH,
          date.equals(today) ? "At work" : "Missed punch");
    }

    LocalTime out = times.get(times.size() - 1);
    day.nightOut(HM.format(out));

    // Break: only the real gap when they punched out and back in. Workers punch for lunch, so
    // the department's break is never assumed; it is only the yardstick for "excess break".
    int deptBreak = dept == null ? 0 : dept.breakMinutes();
    int breakMinutes = 0;
    if (adjustment != null && adjustment.getBreakMinutes() != null) {
      breakMinutes = Math.max(0, adjustment.getBreakMinutes());
    } else if (times.size() >= 4) {
      breakMinutes = gapMinutes(times);
      if (times.size() <= 5) day.breakFrom(HM.format(times.get(1))).breakTo(HM.format(times.get(2)));
    }
    // Measured within the 7-to-7 working day: in 20:00, out 03:00 = 7 hours.
    int worked = Math.max(0, WorkDay.between(in, out) - breakMinutes);
    day.breakMinutes(breakMinutes)
        .excessBreakMinutes(Math.max(0, breakMinutes - deptBreak))
        .workedMinutes(worked);

    // Paid at the salary in force on this day, so a raise never re-prices earlier days.
    double perHour = rates.perHourOn(date);
    if (perHour > 0) day.payable(round2(worked * perHour / 60.0));
    String label = Boolean.TRUE.equals(day.getLate()) ? "Present (Late Commer)" : "Present";

    if (rates.balanceFrom() != null && date.isBefore(rates.balanceFrom())) {
      // Shown so the times are visible, but paid by the old software, not the ERP.
      day.payable(0.0);
      return status(day, StaffDayStatus.BEFORE_START, label + " · before ERP start");
    }
    return status(day, StaffDayStatus.PRESENT, label);
  }

  /**
   * Minutes spent out between an out and the next in: the 2nd→3rd, 4th→5th, ... punch. The last
   * punch is always the day's out, so a gap ending on it doesn't count.
   */
  static int gapMinutes(List<LocalTime> times) {
    int sum = 0;
    for (int i = 1; i + 1 < times.size() - 1; i += 2) {
      sum += WorkDay.between(times.get(i), times.get(i + 1));
    }
    return sum;
  }

  private static StaffDay status(StaffDay day, StaffDayStatus s, String label) {
    return day.status(s).statusLabel(label);
  }

  public static double round2(double v) {
    return Math.round(v * 100.0) / 100.0;
  }
}
