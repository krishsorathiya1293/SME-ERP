package com.erp.formsmanagement.service.attendance;

import static com.erp.formsmanagement.service.attendance.StaffDayCalculator.round2;

import com.erp.api.attendancemanagement.model.AttendanceAdjustmentInput;
import com.erp.api.attendancemanagement.model.BonusJama;
import com.erp.api.attendancemanagement.model.BonusJamaInput;
import com.erp.api.attendancemanagement.model.BonusJamaType;
import com.erp.api.attendancemanagement.model.Gender;
import com.erp.api.attendancemanagement.model.PayMode;
import com.erp.api.attendancemanagement.model.PaymentHistoryRow;
import com.erp.api.attendancemanagement.model.PaymentMode;
import com.erp.api.attendancemanagement.model.RecentTransaction;
import com.erp.api.attendancemanagement.model.SalaryPayment;
import com.erp.api.attendancemanagement.model.SalaryPaymentInput;
import com.erp.api.attendancemanagement.model.SalaryRate;
import com.erp.api.attendancemanagement.model.SalaryRateHistory;
import com.erp.api.attendancemanagement.model.SalaryRateInput;
import com.erp.api.attendancemanagement.model.SalaryStatement;
import com.erp.api.attendancemanagement.model.StaffBrief;
import com.erp.api.attendancemanagement.model.StaffDashboard;
import com.erp.api.attendancemanagement.model.StaffDay;
import com.erp.api.attendancemanagement.model.StaffDayStatus;
import com.erp.api.attendancemanagement.model.StaffDepartment;
import com.erp.api.attendancemanagement.model.StaffDepartmentInput;
import com.erp.api.attendancemanagement.model.StaffImage;
import com.erp.api.attendancemanagement.model.StaffPhotosInput;
import com.erp.api.attendancemanagement.model.StaffProfile;
import com.erp.api.attendancemanagement.model.StaffProfileInput;
import com.erp.api.attendancemanagement.model.StaffSettings;
import com.erp.api.attendancemanagement.model.StaffSummary;
import com.erp.api.attendancemanagement.model.Upad;
import com.erp.api.attendancemanagement.model.UpadInput;
import com.erp.api.attendancemanagement.model.WeekDay;
import com.erp.formsmanagement.domain.entity.attendance.AttendanceAdjustmentEntity;
import com.erp.formsmanagement.domain.entity.attendance.AttendanceEmployeeEntity;
import com.erp.formsmanagement.domain.entity.attendance.AttendancePunchEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffBonusJamaEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffDepartmentEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffSalaryPaymentEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffSalaryRateEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffSettingEntity;
import com.erp.formsmanagement.domain.entity.attendance.StaffUpadEntity;
import com.erp.formsmanagement.domain.entity.attendance.WorkDay;
import com.erp.formsmanagement.domain.repository.attendance.AttendanceAdjustmentRepository;
import com.erp.formsmanagement.domain.repository.attendance.AttendanceEmployeeRepository;
import com.erp.formsmanagement.domain.repository.attendance.AttendancePunchRepository;
import com.erp.formsmanagement.domain.repository.attendance.StaffBonusJamaRepository;
import com.erp.formsmanagement.domain.repository.attendance.StaffDepartmentRepository;
import com.erp.formsmanagement.domain.repository.attendance.StaffSalaryPaymentRepository;
import com.erp.formsmanagement.domain.repository.attendance.StaffSalaryRateRepository;
import com.erp.formsmanagement.service.attendance.StaffDayCalculator.RateStep;
import com.erp.formsmanagement.domain.repository.attendance.StaffSettingRepository;
import com.erp.formsmanagement.domain.repository.attendance.StaffUpadRepository;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Staff & payroll, as laid out in the client's "Attendence Software.xlsx": Add Emp., Profile,
 * Salary Paid (Pagar Didho), Upad, Payment History, the PagarGuru-style statement and the
 * dashboard. Day pay comes from {@link StaffDayCalculator}; balances from {@link StaffLedger}.
 */
@Service
@Transactional
public class StaffService {

  private static final int MAX_IMAGE_CHARS = 2_000_000;
  private static final long MAX_RANGE_DAYS = 400;
  private static final DateTimeFormatter AMPM = DateTimeFormatter.ofPattern("hh:mma", Locale.ENGLISH);

  private final AttendanceEmployeeRepository employees;
  private final StaffDepartmentRepository departments;
  private final AttendancePunchRepository punches;
  private final AttendanceAdjustmentRepository adjustments;
  private final StaffUpadRepository upads;
  private final StaffSalaryPaymentRepository payments;
  private final StaffSettingRepository settings;
  private final StaffBonusJamaRepository bonusJama;
  private final StaffSalaryRateRepository salaryRates;

  public StaffService(
      AttendanceEmployeeRepository employees,
      StaffDepartmentRepository departments,
      AttendancePunchRepository punches,
      AttendanceAdjustmentRepository adjustments,
      StaffUpadRepository upads,
      StaffSalaryPaymentRepository payments,
      StaffSettingRepository settings,
      StaffBonusJamaRepository bonusJama,
      StaffSalaryRateRepository salaryRates) {
    this.employees = employees;
    this.departments = departments;
    this.punches = punches;
    this.adjustments = adjustments;
    this.upads = upads;
    this.payments = payments;
    this.settings = settings;
    this.bonusJama = bonusJama;
    this.salaryRates = salaryRates;
  }

  // ================================================================== settings

  @Transactional(readOnly = true)
  public StaffSettings getSettings() {
    return new StaffSettings()
        .weekStart(WeekDay.valueOf(weekStart().name()))
        .weeklyOff(weeklyOff() == null ? "NONE" : weeklyOff().name());
  }

  public StaffSettings updateSettings(StaffSettings in) {
    if (in.getWeekStart() != null) put(StaffSettingEntity.WEEK_START, in.getWeekStart().name());
    if (in.getWeeklyOff() != null) {
      String off = in.getWeeklyOff().trim().toUpperCase();
      if (!off.equals("NONE")) parseDay(off);
      put(StaffSettingEntity.WEEKLY_OFF, off);
    }
    return getSettings();
  }

  DayOfWeek weekStart() {
    String v = setting(StaffSettingEntity.WEEK_START);
    return v == null ? DayOfWeek.SATURDAY : parseDay(v);
  }

  /** The factory's weekly holiday, or null. */
  public DayOfWeek weeklyOff() {
    String v = setting(StaffSettingEntity.WEEKLY_OFF);
    return v == null || v.equals("NONE") ? null : parseDay(v);
  }

  private String setting(String key) {
    return settings.findById(key).map(StaffSettingEntity::getValue).orElse(null);
  }

  private void put(String key, String value) {
    StaffSettingEntity e = settings.findById(key).orElseGet(StaffSettingEntity::new);
    e.setKey(key);
    e.setValue(value);
    settings.save(e);
  }

  private static DayOfWeek parseDay(String v) {
    try {
      return DayOfWeek.valueOf(v.trim().toUpperCase());
    } catch (IllegalArgumentException e) {
      throw bad("Unknown day: " + v);
    }
  }

  // ================================================================== departments

  @Transactional(readOnly = true)
  public List<StaffDepartment> listDepartments() {
    return departments.findAllByOrderByNameAsc().stream().map(this::toDepartment).toList();
  }

  public StaffDepartment createDepartment(StaffDepartmentInput in) {
    departments
        .findByNameIgnoreCase(in.getName().trim())
        .ifPresent(d -> {
          throw new ResponseStatusException(HttpStatus.CONFLICT, "Department already exists");
        });
    StaffDepartmentEntity e = new StaffDepartmentEntity();
    applyDepartment(e, in);
    return toDepartment(departments.save(e));
  }

  public StaffDepartment updateDepartment(Long id, StaffDepartmentInput in) {
    StaffDepartmentEntity e = department(id);
    departments
        .findByNameIgnoreCase(in.getName().trim())
        .filter(other -> !other.getId().equals(id))
        .ifPresent(d -> {
          throw new ResponseStatusException(HttpStatus.CONFLICT, "Department already exists");
        });
    applyDepartment(e, in);
    return toDepartment(departments.save(e));
  }

  public void deleteDepartment(Long id) {
    StaffDepartmentEntity e = department(id);
    long used = employees.countByStaffDepartmentIdAndDeletedFalse(id);
    if (used > 0) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, used + " employee(s) are in this department - move them first");
    }
    departments.delete(e);
  }

  private void applyDepartment(StaffDepartmentEntity e, StaffDepartmentInput in) {
    if (isBlank(in.getName())) throw bad("Department name is required");
    LocalTime in1 = time(in.getInTime1(), "In time");
    LocalTime out1 = time(in.getOutTime1(), "Out time");
    LocalTime in2 = isBlank(in.getInTime2()) ? null : time(in.getInTime2(), "Second in time");
    LocalTime out2 = isBlank(in.getOutTime2()) ? null : time(in.getOutTime2(), "Second out time");
    // Within the 7 AM - 7 AM working day, so a night shift like 20:00 -> 04:00 is valid.
    if (!WorkDay.after(out1, in1)) throw bad("Out time must be after in time");
    if ((in2 == null) != (out2 == null)) throw bad("Give both times after the break, or neither");
    if (in2 != null && (!WorkDay.after(in2, out1) || !WorkDay.after(out2, in2))) {
      throw bad("Times after the break must come after the first half");
    }
    e.setName(in.getName().trim());
    e.setInTime1(in1);
    e.setOutTime1(out1);
    e.setInTime2(in2);
    e.setOutTime2(out2);
  }

  private StaffDepartmentEntity department(Long id) {
    return departments
        .findById(id)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Department not found"));
  }

  StaffDepartment toDepartment(StaffDepartmentEntity e) {
    if (e == null) return null;
    return new StaffDepartment()
        .id(e.getId())
        .name(e.getName())
        .inTime1(hm(e.getInTime1()))
        .outTime1(hm(e.getOutTime1()))
        .inTime2(hm(e.getInTime2()))
        .outTime2(hm(e.getOutTime2()))
        .breakMinutes(e.breakMinutes())
        .standardMinutes(e.standardMinutes())
        .employeeCount((int) employees.countByStaffDepartmentIdAndDeletedFalse(e.getId()));
  }

  // ================================================================== employees

  @Transactional(readOnly = true)
  public List<StaffSummary> listEmployees(boolean includeInactive) {
    List<AttendanceEmployeeEntity> list =
        employees.findByDeletedFalse().stream()
            .filter(e -> includeInactive || e.isActive())
            .toList();
    LocalDate today = WorkDay.today();
    Map<String, StaffLedger> ledgers = ledgers(list, earliestStart(list, today), today);
    Map<String, LocalDateTime> lastPunch = lastPunches();
    return list.stream()
        .map(
            e -> {
              StaffLedger l = ledgers.get(e.getEmpCode());
              LocalDateTime last = lastPunch.get(e.getEmpCode());
              return new StaffSummary()
                  .empCode(e.getEmpCode())
                  .name(e.getFullName())
                  .phone(e.getPhone())
                  .departmentName(
                      e.getStaffDepartment() == null ? null : e.getStaffDepartment().getName())
                  .photoThumb(e.getPhotoThumb())
                  .active(e.isActive())
                  .perHourSalary(l.rates.perHour() > 0 ? l.rates.perHour() : null)
                  .payMode(payMode(e))
                  .balance(l.balanceNow())
                  .pendingLoan(l.pendingLoanNow())
                  .salarySet(l.rates.salarySet())
                  .lastPunchTime(last == null ? null : last.toString())
                  .todayStatus(l.day(today).getStatus());
            })
        .sorted(
            Comparator.comparing(
                (StaffSummary s) -> s.getName() == null ? "~" + s.getEmpCode() : s.getName(),
                String.CASE_INSENSITIVE_ORDER))
        .toList();
  }

  @Transactional(readOnly = true)
  public StaffProfile getProfile(String empCode) {
    return toProfile(employee(empCode));
  }

  /** Add Employee. A code the device already knows just gets its profile filled in. */
  public StaffProfile createEmployee(StaffProfileInput in) {
    if (isBlank(in.getEmpCode())) throw bad("Device code is required");
    String code = in.getEmpCode().trim();
    AttendanceEmployeeEntity e = employees.findByEmpCode(code).orElse(null);
    if (e != null && !e.isDeleted() && !isBlank(e.getName())) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "Code " + code + " already belongs to " + e.getFullName());
    }
    if (e == null) {
      e = new AttendanceEmployeeEntity();
      e.setEmpCode(code);
    }
    e.setDeleted(false);
    e.setActive(true);
    applyProfile(e, in);
    return toProfile(employees.save(e));
  }

  public StaffProfile updateEmployee(String empCode, StaffProfileInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    if (!isBlank(in.getEmpCode()) && !in.getEmpCode().trim().equals(e.getEmpCode())) {
      throw bad("The device code can't be changed - add a new employee instead");
    }
    applyProfile(e, in);
    return toProfile(employees.save(e));
  }

  public StaffProfile setActive(String empCode, boolean active) {
    AttendanceEmployeeEntity e = employee(empCode);
    e.setActive(active);
    return toProfile(employees.save(e));
  }

  /** Hidden from the ERP from now on; punches, payments and upad history stay. */
  public void deleteEmployee(String empCode) {
    AttendanceEmployeeEntity e = employee(empCode);
    e.setDeleted(true);
    e.setActive(false);
    employees.save(e);
  }

  public void updatePhotos(String empCode, StaffPhotosInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    if (in.getPhoto() != null) e.setPhoto(image(in.getPhoto(), "Photo"));
    if (in.getPhotoThumb() != null) e.setPhotoThumb(image(in.getPhotoThumb(), "Photo"));
    if (in.getAadharPhoto() != null) e.setAadharPhoto(image(in.getAadharPhoto(), "Aadhar photo"));
    employees.save(e);
  }

  @Transactional(readOnly = true)
  public StaffImage aadharPhoto(String empCode) {
    return new StaffImage().dataUrl(employee(empCode).getAadharPhoto());
  }

  private static String image(String dataUrl, String what) {
    if (dataUrl.isEmpty()) return null;
    if (!dataUrl.startsWith("data:image/")) throw bad(what + " must be an image");
    if (dataUrl.length() > MAX_IMAGE_CHARS) throw bad(what + " is too large");
    return dataUrl;
  }

  private void applyProfile(AttendanceEmployeeEntity e, StaffProfileInput in) {
    if (isBlank(in.getName())) throw bad("Worker name is required");
    if ((in.getPerHourSalary() != null && in.getPerHourSalary() < 0)
        || (in.getPerDaySalary() != null && in.getPerDaySalary() < 0)) throw bad("Salary can't be negative");
    e.setName(in.getName().trim());
    e.setGender(in.getGender() == null ? null : in.getGender().name());
    e.setPhone(trim(in.getPhone()));
    e.setAadharNo(trim(in.getAadharNo()));
    e.setBirthDate(in.getBirthDate());
    e.setReference(trim(in.getReference()));
    e.setJoiningDate(in.getJoiningDate());
    e.setStaffDepartment(in.getDepartmentId() == null ? null : department(in.getDepartmentId()));
    applySalary(e, in);
    e.setPayMode(in.getPayMode() == null ? PayMode.WEEKLY.name() : in.getPayMode().name());
    e.setOpeningBalance(in.getOpeningBalance() == null ? 0 : in.getOpeningBalance());
    e.setOpeningLoan(in.getOpeningLoan() == null ? 0 : in.getOpeningLoan());
    LocalDate from = in.getBalanceFrom();
    if (from == null && e.getBalanceFrom() == null && e.isSalarySet()) from = WorkDay.today();
    if (from != null) e.setBalanceFrom(from);
  }

  // ============================================================ salary history

  /**
   * Salary on the Add / Edit form. The first salary a worker gets becomes their opening rate.
   * After that the form can't change it: a salary changes only through {@link
   * #createSalaryRate}, from a chosen date, so earlier days keep the salary they were worked at.
   */
  private void applySalary(AttendanceEmployeeEntity e, StaffProfileInput in) {
    List<StaffSalaryRateEntity> history = history(e);
    Double hour = in.getPerHourSalary();
    if (history.isEmpty()) {
      if (hour != null && hour > 0) {
        StaffSalaryRateEntity opening = new StaffSalaryRateEntity();
        opening.setEmpCode(e.getEmpCode());
        opening.setEffectiveFrom(StaffSalaryRateEntity.OPENING);
        opening.setPerHourSalary(hour);
        opening.setPerDaySalary(in.getPerDaySalary());
        opening.setReason("Opening salary");
        opening.setCreatedBy(currentUser());
        salaryRates.save(opening);
      }
      e.setPerDaySalary(in.getPerDaySalary());
      e.setPerHourSalary(hour);
      return;
    }
    RateStep now = StaffLedger.current(StaffLedger.steps(e, history), WorkDay.today());
    if (hour != null && Math.abs(hour - now.perHour()) > 0.005) {
      throw bad(
          "Salary can't be edited here. Open the worker's profile, choose Change Salary and pick"
              + " the date the new salary starts from");
    }
  }

  /** The worker's live salary rows, oldest first; a salary that only sits on the profile is recorded. */
  private List<StaffSalaryRateEntity> history(AttendanceEmployeeEntity e) {
    if (e.getEmpCode() == null) return new ArrayList<>();
    List<StaffSalaryRateEntity> rows =
        new ArrayList<>(salaryRates.findByEmpCodeAndDeletedFalseOrderByEffectiveFromAsc(e.getEmpCode()));
    if (rows.isEmpty() && e.isSalarySet()) {
      StaffSalaryRateEntity opening = new StaffSalaryRateEntity();
      opening.setEmpCode(e.getEmpCode());
      opening.setEffectiveFrom(StaffSalaryRateEntity.OPENING);
      opening.setPerHourSalary(e.getPerHourSalary());
      opening.setPerDaySalary(e.getPerDaySalary());
      opening.setReason("Opening salary");
      opening.setCreatedBy("system");
      rows.add(salaryRates.save(opening));
    }
    return rows;
  }

  private LocalDate lastPaidTo(String empCode) {
    return payments.findByEmpCodeIn(List.of(empCode)).stream()
        .map(StaffSalaryPaymentEntity::getPeriodTo)
        .max(LocalDate::compareTo)
        .orElse(null);
  }

  @Transactional(readOnly = true)
  public SalaryRateHistory salaryRates(String empCode) {
    AttendanceEmployeeEntity e = employee(empCode);
    return toHistory(e, salaryRates.findByEmpCodeAndDeletedFalseOrderByEffectiveFromAsc(empCode));
  }

  /**
   * A new salary from a chosen date. Refused for any date in or before a paid period, so what was
   * paid can never be re-priced; and only ever added after the latest change, never in between.
   */
  public SalaryRateHistory createSalaryRate(String empCode, SalaryRateInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    LocalDate from = in.getEffectiveFrom();
    Double hour = in.getPerHourSalary();
    Double perDay = in.getPerDaySalary();
    if (from == null) throw bad("Choose the date the new salary starts from");
    if (hour == null || hour.isNaN() || hour <= 0) throw bad("Enter the new per-hour salary");
    if (hour > 100_000) throw bad("The per-hour salary is too large");
    if (perDay != null && (perDay.isNaN() || perDay < 0 || perDay > 10_000_000)) {
      throw bad("The per-day salary is not valid");
    }
    String reason = trim(in.getReason());
    if (reason != null && reason.length() > 255) throw bad("The reason is too long");

    LocalDate today = WorkDay.today();
    if (!from.isAfter(StaffSalaryRateEntity.OPENING)) throw bad("That start date is too far back");
    if (from.isAfter(today.plusDays(366))) throw bad("The start date can't be more than a year ahead");
    if (e.getJoiningDate() != null && from.isBefore(e.getJoiningDate())) {
      throw bad("The start date can't be before the joining date (" + dmy(e.getJoiningDate()) + ")");
    }
    LocalDate lastPaid = lastPaidTo(empCode);
    if (lastPaid != null && !from.isAfter(lastPaid)) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT,
          "Salary is already paid up to "
              + dmy(lastPaid)
              + ". The new salary can start from "
              + dmy(lastPaid.plusDays(1))
              + " at the earliest");
    }

    List<StaffSalaryRateEntity> history = history(e);
    if (!history.isEmpty()) {
      StaffSalaryRateEntity latest = history.get(history.size() - 1);
      if (latest.getEffectiveFrom().equals(from)) {
        throw bad("A salary starting " + dmy(from) + " already exists. Remove it first if it is wrong");
      }
      if (latest.getEffectiveFrom().isAfter(from)) {
        throw bad(
            "A later salary change starting "
                + dmy(latest.getEffectiveFrom())
                + " already exists. Remove it first");
      }
      boolean sameDay =
          perDay == null
              ? latest.getPerDaySalary() == null
              : latest.getPerDaySalary() != null && Math.abs(latest.getPerDaySalary() - perDay) < 0.005;
      if (Math.abs(latest.getPerHourSalary() - hour) < 0.005 && sameDay) {
        throw bad("Nothing has changed from the current salary");
      }
    }

    StaffSalaryRateEntity row = new StaffSalaryRateEntity();
    row.setEmpCode(empCode);
    row.setEffectiveFrom(from);
    row.setPerHourSalary(hour);
    row.setPerDaySalary(perDay);
    row.setReason(reason);
    row.setCreatedBy(currentUser());
    history.add(salaryRates.save(row));

    // First salary ever: the balance starts counting from the date it starts.
    if (e.getBalanceFrom() == null) e.setBalanceFrom(from);
    mirrorSalary(e, history);
    employees.save(e);
    return toHistory(e, history);
  }

  /** Only a change that has not been paid yet; kept in the table, marked deleted. */
  public void deleteSalaryRate(Long id) {
    StaffSalaryRateEntity row =
        salaryRates
            .findById(id)
            .filter(r -> !r.isDeleted())
            .orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Salary change not found"));
    AttendanceEmployeeEntity e = employee(row.getEmpCode());
    if (row.isOpening()) throw bad("The opening salary can't be removed");
    LocalDate lastPaid = lastPaidTo(row.getEmpCode());
    if (lastPaid != null && !row.getEffectiveFrom().isAfter(lastPaid)) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT,
          "This salary has already been paid (up to " + dmy(lastPaid) + ") and can't be removed");
    }
    row.setDeleted(true);
    row.setDeletedBy(currentUser());
    row.setDeletedAt(LocalDateTime.now());
    salaryRates.save(row);
    List<StaffSalaryRateEntity> history =
        salaryRates.findByEmpCodeAndDeletedFalseOrderByEffectiveFromAsc(row.getEmpCode()).stream()
            .filter(r -> !r.getId().equals(id))
            .toList();
    mirrorSalary(e, history);
    employees.save(e);
  }

  /** Keep the profile's copy at the salary in force today (or the first one, if none has started). */
  private static void mirrorSalary(AttendanceEmployeeEntity e, List<StaffSalaryRateEntity> history) {
    if (history.isEmpty()) return;
    List<RateStep> steps = StaffLedger.steps(e, history);
    RateStep now = StaffLedger.current(steps, WorkDay.today());
    if (now.from() == null) now = steps.get(0);
    e.setPerHourSalary(now.perHour());
    e.setPerDaySalary(now.perDay());
  }

  private SalaryRateHistory toHistory(AttendanceEmployeeEntity e, List<StaffSalaryRateEntity> rows) {
    LocalDate today = WorkDay.today();
    LocalDate lastPaid = lastPaidTo(e.getEmpCode());
    RateStep now = StaffLedger.current(StaffLedger.steps(e, rows), today);
    List<SalaryRate> out =
        rows.stream()
            .filter(r -> !r.isDeleted())
            .sorted(Comparator.comparing(StaffSalaryRateEntity::getEffectiveFrom).reversed())
            .map(
                r ->
                    new SalaryRate()
                        .id(r.getId())
                        .effectiveFrom(r.getEffectiveFrom())
                        .perHourSalary(r.getPerHourSalary())
                        .perDaySalary(r.getPerDaySalary())
                        .reason(r.getReason())
                        .createdBy(r.getCreatedBy())
                        .createdAt(r.getCreatedAt() == null ? null : r.getCreatedAt().toString())
                        .opening(r.isOpening())
                        .upcoming(r.getEffectiveFrom().isAfter(today))
                        .locked(
                            r.isOpening()
                                || (lastPaid != null && !r.getEffectiveFrom().isAfter(lastPaid))))
            .toList();
    return new SalaryRateHistory()
        .empCode(e.getEmpCode())
        .name(e.getFullName())
        .rates(out)
        .currentPerHourSalary(now.perHour() > 0 ? now.perHour() : null)
        .currentPerDaySalary(now.perDay())
        .lastPaidTo(lastPaid)
        .earliestEffectiveFrom(lastPaid != null ? lastPaid.plusDays(1) : e.getJoiningDate());
  }

  private static String currentUser() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    return a == null || a.getName() == null ? "unknown" : a.getName();
  }

  private static String dmy(LocalDate d) {
    return d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
  }

  private StaffProfile toProfile(AttendanceEmployeeEntity e) {
    LocalDate today = WorkDay.today();
    StaffLedger l = ledger(e, earliestStart(List.of(e), today), today);
    LocalDate lastPaid = l.lastPaidTo();
    LocalDate[] suggested = suggestedPeriod(e, lastPaid, today);
    LocalDateTime last = punches.findLatestPunchFor(e.getEmpCode());
    StaffDepartmentEntity d = e.getStaffDepartment();
    return new StaffProfile()
        .empCode(e.getEmpCode())
        .name(e.getFullName())
        .deviceName(e.getDeviceName())
        .gender(e.getGender() == null ? null : Gender.valueOf(e.getGender()))
        .phone(e.getPhone())
        .aadharNo(e.getAadharNo())
        .birthDate(e.getBirthDate())
        .reference(e.getReference())
        .joiningDate(e.getJoiningDate())
        .department(toDepartment(d))
        .perDaySalary(l.rates.stepOn(today).perDay())
        .perHourSalary(l.rates.perHour() > 0 ? l.rates.perHour() : null)
        .payMode(payMode(e))
        .openingBalance(e.getOpeningBalance())
        .openingLoan(e.getOpeningLoan())
        .balanceFrom(e.getBalanceFrom())
        .active(e.isActive())
        .photo(e.getPhoto())
        .photoThumb(e.getPhotoThumb())
        .hasAadharPhoto(e.getAadharPhoto() != null)
        .balance(l.balanceNow())
        .pendingLoan(l.pendingLoanNow())
        .lastPaidTo(lastPaid)
        .suggestedPeriodFrom(suggested[0])
        .suggestedPeriodTo(suggested[1])
        .lastPunchTime(last == null ? null : last.toString());
  }

  private AttendanceEmployeeEntity employee(String empCode) {
    return employees
        .findByEmpCode(empCode)
        .filter(e -> !e.isDeleted())
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found"));
  }

  private static PayMode payMode(AttendanceEmployeeEntity e) {
    return e.getPayMode() == null ? PayMode.WEEKLY : PayMode.valueOf(e.getPayMode());
  }

  // ================================================================== days & manual edits

  @Transactional(readOnly = true)
  public List<StaffDay> days(String empCode, LocalDate from, LocalDate to) {
    checkRange(from, to);
    AttendanceEmployeeEntity e = employee(empCode);
    return ledger(e, from, to).days(from, to);
  }

  public StaffDay adjustDay(String empCode, LocalDate date, AttendanceAdjustmentInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    if (date.isAfter(WorkDay.today())) throw bad("Can't edit a future day");
    boolean absent = Boolean.TRUE.equals(in.getAbsent());
    List<LocalTime> times = absent ? List.of() : adjustedTimes(in);
    if (!absent && times.isEmpty()) throw bad("Give the in time, or mark the day absent");
    if (in.getBreakMinutes() != null && in.getBreakMinutes() < 0) throw bad("Break can't be negative");
    AttendanceAdjustmentEntity a =
        adjustments.findByEmpCodeAndWorkDate(e.getEmpCode(), date).orElseGet(AttendanceAdjustmentEntity::new);
    a.setEmpCode(e.getEmpCode());
    a.setWorkDate(date);
    a.setAbsent(absent);
    a.setInTime(times.isEmpty() ? null : times.get(0));
    a.setOutTime(times.size() < 2 ? null : times.get(times.size() - 1));
    a.setPunchTimes(
        times.isEmpty() ? null : times.stream().map(LocalTime::toString).collect(Collectors.joining(",")));
    a.setBreakMinutes(absent ? null : in.getBreakMinutes());
    a.setNote(trim(in.getNote()));
    adjustments.save(a);
    return ledger(e, date, date).day(date);
  }

  /**
   * The edited day's in/outs, in working-day order: the punches list, or in + out from older
   * clients. An out after midnight (in 20:00, out 03:00) is the same working day.
   */
  private static List<LocalTime> adjustedTimes(AttendanceAdjustmentInput in) {
    List<LocalTime> times = new ArrayList<>();
    if (in.getPunches() != null && !in.getPunches().isEmpty()) {
      for (String p : in.getPunches()) if (!isBlank(p)) times.add(time(p, "Punch time"));
    } else {
      if (!isBlank(in.getInTime())) times.add(time(in.getInTime(), "In time"));
      if (!isBlank(in.getOutTime())) {
        if (times.isEmpty()) throw bad("Give the in time, or mark the day absent");
        LocalTime out = time(in.getOutTime(), "Out time");
        if (!WorkDay.after(out, times.get(0))) throw bad("Out time must be after in time");
        times.add(out);
      }
    }
    if (times.size() > 20) throw bad("At most 20 punches in a day");
    times.sort(Comparator.comparingInt(WorkDay::minuteOf));
    for (int i = 1; i < times.size(); i++) {
      if (times.get(i).equals(times.get(i - 1))) throw bad("Punch " + times.get(i) + " is there twice");
    }
    return times;
  }

  public StaffDay clearAdjustment(String empCode, LocalDate date) {
    AttendanceEmployeeEntity e = employee(empCode);
    adjustments.findByEmpCodeAndWorkDate(e.getEmpCode(), date).ifPresent(adjustments::delete);
    adjustments.flush();
    return ledger(e, date, date).day(date);
  }

  // ================================================================== statement

  @Transactional(readOnly = true)
  public SalaryStatement statement(String empCode, LocalDate from, LocalDate to) {
    checkRange(from, to);
    AttendanceEmployeeEntity e = employee(empCode);
    LocalDate loadFrom = min(from, e.getBalanceFrom());
    return statement(e, ledger(e, loadFrom, to), from, to);
  }

  private SalaryStatement statement(
      AttendanceEmployeeEntity e, StaffLedger l, LocalDate from, LocalDate to) {
    List<StaffDay> days = l.days(from, to);
    StaffSalaryPaymentEntity paid =
        l.payments.stream()
            .filter(p -> p.getPeriodFrom().equals(from) && p.getPeriodTo().equals(to))
            .findFirst()
            .orElse(null);
    boolean overlaps =
        l.payments.stream()
            .anyMatch(p -> p != paid && !p.getPeriodFrom().isAfter(to) && !p.getPeriodTo().isBefore(from));

    int present = 0, absent = 0, off = 0, late = 0, worked = 0;
    double live = 0;
    for (StaffDay d : days) {
      switch (d.getStatus()) {
        case PRESENT -> {
          present++;
          live += d.getPayable();
        }
        case ABSENT, MISSED_PUNCH -> absent++;
        case WEEKLY_OFF -> off++;
        default -> {}
      }
      if (Boolean.TRUE.equals(d.getLate())) late++;
      worked += d.getWorkedMinutes() == null ? 0 : d.getWorkedMinutes();
    }

    double opening = paid != null ? paid.getOpeningBalance() : l.balanceBefore(from);
    double total = paid != null ? round2(l.periodSalary(paid)) : round2(live);
    double bonus = paid != null ? paid.getBonus() : 0;
    double loanDed = paid != null ? paid.getLoanDeduction() : 0;
    // Bonus and upad jama entered between salaries, on days in this period.
    List<StaffBonusJamaEntity> entries = l.bonusJama(from, to);
    double extraBonus = 0, extraBonusPaid = 0, jamaCash = 0;
    for (StaffBonusJamaEntity b : entries) {
      if (b.isBonus()) {
        extraBonus += b.getAmount();
        extraBonusPaid += b.getPaidNow();
      } else {
        jamaCash += b.getAmount();
      }
    }
    // Upad given on days in this period: shown on Pagar didho and taken from this salary.
    List<StaffUpadEntity> periodUpads =
        l.upads.stream()
            .filter(u -> !u.getEntryDate().isBefore(from) && !u.getEntryDate().isAfter(to))
            .sorted(
                Comparator.comparing(StaffUpadEntity::getEntryDate)
                    .thenComparing(StaffUpadEntity::getId, Comparator.nullsLast(Long::compareTo)))
            .toList();
    double upadGiven = periodUpads.stream().mapToDouble(StaffUpadEntity::getAmount).sum();

    // Not paid yet: upad given during the period is an advance on this salary, so it is cut from
    // it — as much as the salary covers; the rest stays pending upad. Older upad is cut only when
    // typed in on Pagar didho.
    boolean planned = paid == null;
    if (planned) {
      double upadNow = l.loanBefore(from) + upadGiven - jamaCash;
      double beforeJama = opening + total + extraBonus - extraBonusPaid + bonus;
      loanDed = round2(Math.max(0, Math.min(upadGiven - jamaCash, Math.min(upadNow, beforeJama))));
    }
    double toPay = round2(opening + total + extraBonus - extraBonusPaid + bonus - loanDed);
    double paidAmount = paid != null ? paid.getPaidAmount() : 0;

    double loanGiven = e.getOpeningLoan();
    for (StaffUpadEntity u : l.upads) if (!u.getEntryDate().isAfter(to)) loanGiven += u.getAmount();
    double loanDeducted = 0;
    for (StaffSalaryPaymentEntity p : l.payments) {
      if (!p.getPeriodFrom().isAfter(to)) loanDeducted += p.getLoanDeduction();
    }
    for (StaffBonusJamaEntity b : l.bonusJama) {
      if (!b.getEntryDate().isAfter(to)) loanDeducted += b.loanEffect();
    }
    // The upad this statement would cut, so pending upad reads as it will be after the salary.
    if (planned) loanDeducted += loanDed;

    StaffDepartmentEntity d = e.getStaffDepartment();
    StaffDayCalculator.Rates r = l.rates;
    RateStep slipRate = r.stepOn(to.isAfter(l.today) ? l.today : to);
    return new SalaryStatement()
        .empCode(e.getEmpCode())
        .name(e.getFullName())
        .photoThumb(e.getPhotoThumb())
        .departmentName(d == null ? null : d.getName())
        .timing(timing(d))
        .joiningDate(e.getJoiningDate())
        .payMode(payMode(e))
        // the salary in force at the end of the period, which is what the slip is headed with
        .perHourSalary(slipRate.perHour() > 0 ? round2(slipRate.perHour()) : null)
        .perDaySalary(slipRate.perDay())
        .standardMinutes(d == null ? null : d.standardMinutes())
        .salarySet(r.salarySet())
        .periodFrom(from)
        .periodTo(to)
        .totalDays((int) ChronoUnit.DAYS.between(from, to) + 1)
        .presentDays((double) present)
        .absentDays(absent)
        .weeklyOffDays(off)
        .lateDays(late)
        .totalWorkedMinutes(worked)
        .totalSalary(total)
        .openingBalance(opening)
        .bonus(bonus)
        .loanDeduction(loanDed)
        .extraBonus(round2(extraBonus))
        .extraBonusPaid(round2(extraBonusPaid))
        .upadJamaCash(round2(jamaCash))
        .bonusJama(entries.stream().map(b -> toBonusJama(b, l)).toList())
        .salaryToPay(toPay)
        .paidAmount(paidAmount)
        .closingBalance(round2(toPay - paidAmount))
        .loanBefore(l.loanBefore(from))
        .upadGiven(round2(upadGiven))
        .upads(periodUpads.stream().map(u -> toUpad(u, e)).toList())
        .totalLoanGiven(round2(loanGiven))
        .totalLoanDeducted(round2(loanDeducted))
        .pendingLoan(round2(loanGiven - loanDeducted))
        .payment(paid == null ? null : toPayment(paid, e, l))
        .overlapsPayment(overlaps)
        .days(days);
  }

  /** "08:00am TO 07:20pm (10:20 Hours / Break Hours 01:00)", as on the PagarGuru statement. */
  private static String timing(StaffDepartmentEntity d) {
    if (d == null) return null;
    return AMPM.format(d.getInTime1()).toLowerCase(Locale.ENGLISH)
        + " TO "
        + AMPM.format(d.dayEnd()).toLowerCase(Locale.ENGLISH)
        + " ("
        + hhmm(d.standardMinutes())
        + " Hours / Break Hours "
        + hhmm(d.breakMinutes())
        + ")";
  }

  // ================================================================== salary paid (Pagar Didho)

  @Transactional(readOnly = true)
  public List<SalaryPayment> listPayments(String empCode) {
    AttendanceEmployeeEntity e = employee(empCode);
    List<StaffSalaryPaymentEntity> list = payments.findByEmpCodeOrderByPeriodFromDescIdDesc(e.getEmpCode());
    if (list.isEmpty()) return List.of();
    LocalDate first = list.stream().map(StaffSalaryPaymentEntity::getPeriodFrom).min(LocalDate::compareTo).get();
    LocalDate last = list.stream().map(StaffSalaryPaymentEntity::getPeriodTo).max(LocalDate::compareTo).get();
    StaffLedger l = ledger(e, first, last);
    return list.stream().map(p -> toPayment(p, e, l)).toList();
  }

  public SalaryPayment createPayment(String empCode, SalaryPaymentInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    LocalDate from = in.getPeriodFrom();
    LocalDate to = in.getPeriodTo();
    checkRange(from, to);
    if (in.getPaymentMode() == null) throw bad("Choose how the salary was paid");
    double paid = nz(in.getPaidAmount());
    double bonus = nz(in.getBonus());
    double loanDed = nz(in.getLoanDeduction());
    if (paid < 0 || bonus < 0 || loanDed < 0) throw bad("Amounts can't be negative");

    StaffLedger l = ledger(e, min(from, e.getBalanceFrom()), to);
    if (!l.rates.salarySet()) throw bad("Set the per-hour salary first");
    StaffSalaryPaymentEntity clash =
        l.payments.stream()
            .filter(p -> !p.getPeriodFrom().isAfter(to) && !p.getPeriodTo().isBefore(from))
            .findFirst()
            .orElse(null);
    if (clash != null) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT,
          "Salary for " + clash.getPeriodFrom() + " to " + clash.getPeriodTo() + " is already paid");
    }
    double pendingLoan = l.loanBefore(to.plusDays(1));
    if (loanDed > pendingLoan + 0.01) {
      throw bad("Loan jama (" + loanDed + ") is more than the pending upad (" + pendingLoan + ")");
    }

    SalaryStatement s = statement(e, l, from, to);
    // The salary is frozen only for days already worked: up to today if today's shift is done,
    // else yesterday. Days after that (a monthly worker paid mid-month) still count when worked.
    LocalDate today = l.today;
    LocalDate through =
        to.isBefore(today)
            ? to
            : l.day(today).getStatus() == StaffDayStatus.PRESENT ? today : today.minusDays(1);
    StaffSalaryPaymentEntity p = new StaffSalaryPaymentEntity();
    p.setSalaryThrough(through);
    p.setEmpCode(e.getEmpCode());
    p.setPeriodFrom(from);
    p.setPeriodTo(to);
    p.setOpeningBalance(s.getOpeningBalance());
    p.setTotalSalary(s.getTotalSalary());
    p.setBonus(bonus);
    p.setLoanDeduction(loanDed);
    p.setPayable(
        round2(
            s.getOpeningBalance()
                + s.getTotalSalary()
                + s.getExtraBonus()
                - s.getExtraBonusPaid()
                + bonus
                - loanDed));
    p.setPaidAmount(paid);
    p.setPaymentMode(in.getPaymentMode().name());
    p.setPaidOn(in.getPaidOn() == null ? LocalDate.now() : in.getPaidOn());
    p.setNote(trim(in.getNote()));
    return toPayment(payments.save(p), e, null);
  }

  public void deletePayment(Long id) {
    payments.delete(
        payments
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found")));
  }

  /**
   * A payment as shown in the list. With a ledger, the salary includes the days of the period
   * worked after the payment was saved, and the amount still owed grows by the same.
   */
  private SalaryPayment toPayment(
      StaffSalaryPaymentEntity p, AttendanceEmployeeEntity e, StaffLedger l) {
    double later = l == null ? 0 : round2(l.periodSalary(p) - p.getTotalSalary());
    return new SalaryPayment()
        .id(p.getId())
        .empCode(p.getEmpCode())
        .employeeName(e == null ? null : e.getFullName())
        .periodFrom(p.getPeriodFrom())
        .periodTo(p.getPeriodTo())
        .openingBalance(p.getOpeningBalance())
        .totalSalary(round2(p.getTotalSalary() + later))
        .bonus(p.getBonus())
        .loanDeduction(p.getLoanDeduction())
        .payable(round2(p.getPayable() + later))
        .paidAmount(p.getPaidAmount())
        .balanceAfter(round2(p.balanceAfter() + later))
        .paymentMode(PaymentMode.valueOf(p.getPaymentMode()))
        .paidOn(p.getPaidOn())
        .note(p.getNote());
  }

  // ================================================================== upad

  @Transactional(readOnly = true)
  public List<Upad> listUpads(String empCode) {
    AttendanceEmployeeEntity e = employee(empCode);
    return upads.findByEmpCodeOrderByEntryDateDescIdDesc(e.getEmpCode()).stream()
        .map(u -> toUpad(u, e))
        .toList();
  }

  public Upad createUpad(String empCode, UpadInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    if (in.getAmount() == null || in.getAmount() <= 0) throw bad("Enter the upad amount");
    if (in.getPaymentMode() == null) throw bad("Choose how the upad was given");
    StaffUpadEntity u = new StaffUpadEntity();
    u.setEmpCode(e.getEmpCode());
    u.setEntryDate(in.getEntryDate() == null ? LocalDate.now() : in.getEntryDate());
    u.setAmount(in.getAmount());
    u.setPaymentMode(in.getPaymentMode().name());
    u.setNote(trim(in.getNote()));
    return toUpad(upads.save(u), e);
  }

  public void deleteUpad(Long id) {
    upads.delete(
        upads
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Upad not found")));
  }

  private static Upad toUpad(StaffUpadEntity u, AttendanceEmployeeEntity e) {
    return new Upad()
        .id(u.getId())
        .empCode(u.getEmpCode())
        .employeeName(e == null ? null : e.getFullName())
        .entryDate(u.getEntryDate())
        .amount(u.getAmount())
        .paymentMode(PaymentMode.valueOf(u.getPaymentMode()))
        .note(u.getNote());
  }

  // ================================================================== bonus / jama between salaries

  @Transactional(readOnly = true)
  public List<BonusJama> listBonusJama(String empCode) {
    AttendanceEmployeeEntity e = employee(empCode);
    List<StaffSalaryPaymentEntity> paid = payments.findByEmpCodeIn(List.of(e.getEmpCode()));
    return bonusJama.findByEmpCodeOrderByEntryDateDescIdDesc(e.getEmpCode()).stream()
        .map(b -> toBonusJama(b, StaffLedger.covered(b.getEntryDate(), paid)))
        .toList();
  }

  /**
   * A bonus or upad jama on any day, from Pagar Didho. Unlike a salary payment it settles
   * nothing: the pay week stays open and the entry is counted in that week's payable.
   */
  public BonusJama createBonusJama(String empCode, BonusJamaInput in) {
    AttendanceEmployeeEntity e = employee(empCode);
    if (in.getType() == null) throw bad("Choose bonus or jama");
    double amount = nz(in.getAmount());
    if (amount <= 0) throw bad("Enter the amount");
    LocalDate date = in.getEntryDate() == null ? WorkDay.today() : in.getEntryDate();
    boolean isBonus = in.getType() == BonusJamaType.BONUS;
    double paidNow = isBonus ? nz(in.getPaidNow()) : 0;
    if (paidNow < 0) throw bad("Paid now can't be negative");
    if (paidNow > amount + 0.001) throw bad("Paid now is more than the bonus");
    if ((paidNow > 0 || !isBonus) && in.getPaymentMode() == null) {
      throw bad(isBonus ? "Choose how the bonus was paid" : "Choose how the upad came back");
    }

    StaffLedger l = ledger(e, min(date, e.getBalanceFrom()), date);
    StaffSalaryPaymentEntity settled = l.paymentCovering(date);
    if (settled != null) {
      throw bad(
          "Salary for "
              + settled.getPeriodFrom()
              + " to "
              + settled.getPeriodTo()
              + " is already paid - pick a later date");
    }
    if (!isBonus) {
      double pending = l.loanBefore(date.plusDays(1));
      if (amount > pending + 0.01) {
        throw bad("Jama (" + amount + ") is more than the pending upad (" + round2(pending) + ")");
      }
    }

    StaffBonusJamaEntity b = new StaffBonusJamaEntity();
    b.setEmpCode(e.getEmpCode());
    b.setEntryType(in.getType().name());
    b.setEntryDate(date);
    b.setAmount(amount);
    b.setPaidNow(paidNow);
    b.setPaymentMode(
        in.getPaymentMode() == null || (isBonus && paidNow <= 0) ? null : in.getPaymentMode().name());
    b.setNote(trim(in.getNote()));
    return toBonusJama(bonusJama.save(b), false);
  }

  public void deleteBonusJama(Long id) {
    StaffBonusJamaEntity b =
        bonusJama
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found"));
    if (StaffLedger.covered(b.getEntryDate(), payments.findByEmpCodeIn(List.of(b.getEmpCode())))) {
      throw bad("That salary is already paid - undo the payment first");
    }
    bonusJama.delete(b);
  }

  private static BonusJama toBonusJama(StaffBonusJamaEntity b, StaffLedger l) {
    return toBonusJama(b, l.paymentCovering(b.getEntryDate()) != null);
  }

  private static BonusJama toBonusJama(StaffBonusJamaEntity b, boolean settled) {
    return new BonusJama()
        .id(b.getId())
        .empCode(b.getEmpCode())
        .type(BonusJamaType.valueOf(b.getEntryType()))
        .entryDate(b.getEntryDate())
        .amount(b.getAmount())
        .paidNow(b.getPaidNow())
        .paymentMode(b.getPaymentMode() == null ? null : PaymentMode.valueOf(b.getPaymentMode()))
        .note(b.getNote())
        .settled(settled);
  }

  // ================================================================== payment history

  /** One row per pay period (by the worker's pay mode) in [from, to], newest first. */
  @Transactional(readOnly = true)
  public List<PaymentHistoryRow> paymentHistory(String empCode, LocalDate from, LocalDate to) {
    checkRange(from, to);
    AttendanceEmployeeEntity e = employee(empCode);
    StaffLedger l = ledger(e, from, to);
    PayMode mode = payMode(e);
    List<PaymentHistoryRow> rows = new ArrayList<>();
    // Nothing to show before the ERP took over this worker's salary.
    LocalDate first = e.getBalanceFrom() != null && e.getBalanceFrom().isAfter(from) ? e.getBalanceFrom() : from;
    for (LocalDate start = periodStart(first, mode); !start.isAfter(to); ) {
      LocalDate end = periodEnd(start, mode);
      LocalDate pFrom = start.isBefore(first) ? first : start;
      LocalDate pTo = end.isAfter(to) ? to : end;
      List<StaffSalaryPaymentEntity> inPeriod =
          l.payments.stream()
              .filter(p -> !p.getPeriodFrom().isBefore(pFrom) && !p.getPeriodFrom().isAfter(pTo))
              .toList();
      double salary = l.liveSalary(pFrom, pTo, inPeriod);
      double paid = 0, loanDed = 0, bonus = 0;
      Set<String> modes = new LinkedHashSet<>();
      for (StaffSalaryPaymentEntity p : inPeriod) {
        salary += p.getTotalSalary();
        paid += p.getPaidAmount();
        loanDed += p.getLoanDeduction();
        bonus += p.getBonus();
        modes.add(modeLabel(p.getPaymentMode()));
      }
      for (StaffBonusJamaEntity b : l.bonusJama(pFrom, pTo)) {
        if (b.isBonus()) {
          bonus += b.getAmount();
          paid += b.getPaidNow();
        } else {
          loanDed += b.getAmount();
        }
        if (b.getPaymentMode() != null) modes.add(modeLabel(b.getPaymentMode()));
      }
      double loanGiven = 0;
      for (StaffUpadEntity u : l.upads) {
        if (!u.getEntryDate().isBefore(pFrom) && !u.getEntryDate().isAfter(pTo)) {
          loanGiven += u.getAmount();
          modes.add(modeLabel(u.getPaymentMode()));
        }
      }
      boolean settled = true;
      for (LocalDate d = pFrom; !d.isAfter(pTo); d = d.plusDays(1)) {
        if (!StaffLedger.covered(d, inPeriod)) {
          settled = false;
          break;
        }
      }
      rows.add(
          new PaymentHistoryRow()
              .periodFrom(pFrom)
              .periodTo(pTo)
              .totalSalary(round2(salary))
              .loanGiven(round2(loanGiven))
              .loanDeducted(round2(loanDed))
              .bonus(round2(bonus))
              .paidSalary(round2(paid))
              .settled(settled)
              .paymentModes(String.join(", ", modes)));
      start = end.plusDays(1);
    }
    rows.sort(Comparator.comparing(PaymentHistoryRow::getPeriodFrom).reversed());
    return rows;
  }

  private static String modeLabel(String mode) {
    return switch (mode) {
      case "CASH" -> "Cash";
      case "UPI" -> "UPI";
      case "BANK_TRANSFER" -> "Bank";
      case "CHEQUE" -> "Cheque";
      default -> mode;
    };
  }

  // ================================================================== dashboard

  @Transactional(readOnly = true)
  public StaffDashboard dashboard() {
    LocalDate today = WorkDay.today();
    LocalDate weekFrom = today.with(TemporalAdjusters.previousOrSame(weekStart()));
    LocalDate weekTo = weekFrom.plusDays(6);
    LocalDate yesterday = today.minusDays(1);
    LocalDateTime recentCutoff = WorkDay.startOf(today.minusDays(AttendanceService.ACTIVE_WINDOW_DAYS));

    List<AttendanceEmployeeEntity> all = employees.findByDeletedFalse();
    Map<String, LocalDateTime> lastPunch = lastPunches();
    // On the floor = active and either set up for salary or seen on the device lately.
    List<AttendanceEmployeeEntity> staff =
        all.stream()
            .filter(AttendanceEmployeeEntity::isActive)
            .filter(
                e -> e.isSalarySet()
                    || (lastPunch.get(e.getEmpCode()) != null
                        && lastPunch.get(e.getEmpCode()).isAfter(recentCutoff)))
            .toList();
    Map<String, StaffLedger> ledgers =
        ledgers(staff, min(min(earliestStart(staff, today), weekFrom), yesterday), today);

    int present = 0, atWork = 0, late = 0, absent = 0, missed = 0, notSet = 0;
    double weekSalary = 0, balance = 0, loan = 0;
    List<StaffBrief> lateList = new ArrayList<>();
    List<StaffBrief> absentList = new ArrayList<>();
    List<StaffBrief> missedList = new ArrayList<>();
    List<StaffBrief> balances = new ArrayList<>();
    for (AttendanceEmployeeEntity e : staff) {
      StaffLedger l = ledgers.get(e.getEmpCode());
      StaffDay d = l.day(today);
      switch (d.getStatus()) {
        case PRESENT -> present++;
        case AT_WORK -> {
          present++;
          atWork++;
        }
        case ABSENT -> {
          absent++;
          absentList.add(brief(e, null, null));
        }
        default -> {}
      }
      if (Boolean.TRUE.equals(d.getLate())) {
        late++;
        lateList.add(brief(e, d.getMorningIn(), null));
      }
      StaffDay y = l.day(yesterday);
      if (y.getStatus() == StaffDayStatus.MISSED_PUNCH) {
        missed++;
        missedList.add(brief(e, y.getMorningIn(), null));
      }
      if (!e.isSalarySet()) {
        notSet++;
        continue;
      }
      weekSalary += l.liveSalary(weekFrom, today, List.of());
      double b = l.balanceNow();
      if (b > 0) balance += b;
      loan += l.pendingLoanNow();
      balances.add(brief(e, null, b));
    }
    lateList.sort(Comparator.comparing(StaffBrief::getTime, Comparator.nullsLast(String::compareTo)).reversed());
    balances.sort(Comparator.comparing(StaffBrief::getAmount).reversed());

    double paidWeek = 0, upadWeek = 0;
    Map<String, AttendanceEmployeeEntity> byCode =
        all.stream().collect(Collectors.toMap(AttendanceEmployeeEntity::getEmpCode, Function.identity(), (a, b) -> a));
    List<RecentTransaction> recent = new ArrayList<>();
    for (StaffSalaryPaymentEntity p : payments.findAll()) {
      if (!p.getPaidOn().isBefore(weekFrom) && !p.getPaidOn().isAfter(weekTo)) paidWeek += p.getPaidAmount();
    }
    for (StaffUpadEntity u : upads.findAll()) {
      if (!u.getEntryDate().isBefore(weekFrom) && !u.getEntryDate().isAfter(weekTo)) upadWeek += u.getAmount();
    }
    // Bonus handed over on the day is money paid out this week too.
    for (StaffBonusJamaEntity b : bonusJama.findByEntryDateBetween(weekFrom, weekTo)) {
      paidWeek += b.getPaidNow();
    }
    for (StaffSalaryPaymentEntity p : payments.findTop10ByOrderByPaidOnDescIdDesc()) {
      AttendanceEmployeeEntity e = byCode.get(p.getEmpCode());
      recent.add(
          new RecentTransaction()
              .kind(RecentTransaction.KindEnum.SALARY)
              .id(p.getId())
              .empCode(p.getEmpCode())
              .employeeName(e == null ? p.getEmpCode() : e.getFullName())
              .photoThumb(e == null ? null : e.getPhotoThumb())
              .date(p.getPaidOn())
              .amount(p.getPaidAmount())
              .paymentMode(PaymentMode.valueOf(p.getPaymentMode()))
              .periodFrom(p.getPeriodFrom())
              .periodTo(p.getPeriodTo()));
    }
    for (StaffUpadEntity u : upads.findTop10ByOrderByEntryDateDescIdDesc()) {
      AttendanceEmployeeEntity e = byCode.get(u.getEmpCode());
      recent.add(
          new RecentTransaction()
              .kind(RecentTransaction.KindEnum.UPAD)
              .id(u.getId())
              .empCode(u.getEmpCode())
              .employeeName(e == null ? u.getEmpCode() : e.getFullName())
              .photoThumb(e == null ? null : e.getPhotoThumb())
              .date(u.getEntryDate())
              .amount(u.getAmount())
              .paymentMode(PaymentMode.valueOf(u.getPaymentMode())));
    }
    for (StaffBonusJamaEntity b : bonusJama.findTop10ByOrderByEntryDateDescIdDesc()) {
      AttendanceEmployeeEntity e = byCode.get(b.getEmpCode());
      recent.add(
          new RecentTransaction()
              .kind(b.isBonus() ? RecentTransaction.KindEnum.BONUS : RecentTransaction.KindEnum.JAMA)
              .id(b.getId())
              .empCode(b.getEmpCode())
              .employeeName(e == null ? b.getEmpCode() : e.getFullName())
              .photoThumb(e == null ? null : e.getPhotoThumb())
              .date(b.getEntryDate())
              .amount(b.getAmount())
              .paymentMode(b.getPaymentMode() == null ? null : PaymentMode.valueOf(b.getPaymentMode())));
    }
    recent.sort(Comparator.comparing(RecentTransaction::getDate).reversed());

    DayOfWeek off = weeklyOff();
    return new StaffDashboard()
        .date(today)
        .activeStaff(staff.size())
        .present(present)
        .atWork(atWork)
        .late(late)
        .absent(absent)
        .missedPunch(missed)
        .weeklyOff(off != null && today.getDayOfWeek() == off)
        .weekFrom(weekFrom)
        .weekTo(weekTo)
        .salaryThisWeek(round2(weekSalary))
        .paidThisWeek(round2(paidWeek))
        .upadThisWeek(round2(upadWeek))
        .totalBalance(round2(balance))
        .totalPendingLoan(round2(loan))
        .salaryNotSetCount(notSet)
        .lateToday(lateList)
        .absentToday(absentList)
        .missedPunchYesterday(missedList)
        .topBalances(balances.stream().filter(b -> b.getAmount() > 0).limit(8).toList())
        .recent(recent.stream().limit(10).toList());
  }

  private static StaffBrief brief(AttendanceEmployeeEntity e, String time, Double amount) {
    return new StaffBrief()
        .empCode(e.getEmpCode())
        .name(e.getFullName())
        .photoThumb(e.getPhotoThumb())
        .departmentName(e.getStaffDepartment() == null ? null : e.getStaffDepartment().getName())
        .time(time)
        .amount(amount == null ? null : round2(amount));
  }

  // ================================================================== loading

  private StaffLedger ledger(AttendanceEmployeeEntity e, LocalDate from, LocalDate to) {
    return ledgers(List.of(e), from, to).get(e.getEmpCode());
  }

  /** Bulk-load punches, edits, payments and upads for these workers over [from, to]. */
  private Map<String, StaffLedger> ledgers(
      Collection<AttendanceEmployeeEntity> list, LocalDate from, LocalDate to) {
    Set<String> codes = list.stream().map(AttendanceEmployeeEntity::getEmpCode).collect(Collectors.toSet());
    LocalDate today = WorkDay.today();
    LocalDate end = to.isAfter(today) ? to : today;
    Map<String, Map<LocalDate, List<LocalDateTime>>> punchMap = new HashMap<>();
    Map<String, Map<LocalDate, AttendanceAdjustmentEntity>> adjMap = new HashMap<>();
    Map<String, List<StaffSalaryPaymentEntity>> payMap = new HashMap<>();
    Map<String, List<StaffUpadEntity>> upadMap = new HashMap<>();
    Map<String, List<StaffBonusJamaEntity>> bonusMap = new HashMap<>();
    Map<String, List<StaffSalaryRateEntity>> rateMap = new HashMap<>();
    if (!codes.isEmpty()) {
      for (StaffSalaryRateEntity r : salaryRates.findByEmpCodeInAndDeletedFalse(codes)) {
        rateMap.computeIfAbsent(r.getEmpCode(), k -> new ArrayList<>()).add(r);
      }
      List<AttendancePunchEntity> rows =
          codes.size() == 1
              ? punches.findByEmpCodeAndPunchTimeBetweenOrderByPunchTimeAsc(
                  codes.iterator().next(), WorkDay.startOf(from), WorkDay.endOf(end))
              : punches.findByPunchTimeBetweenOrderByPunchTimeAsc(
                  WorkDay.startOf(from), WorkDay.endOf(end));
      for (AttendancePunchEntity p : rows) {
        if (!codes.contains(p.getEmpCode())) continue;
        punchMap
            .computeIfAbsent(p.getEmpCode(), k -> new HashMap<>())
            .computeIfAbsent(WorkDay.of(p.getPunchTime()), k -> new ArrayList<>())
            .add(p.getPunchTime());
      }
      for (AttendanceAdjustmentEntity a : adjustments.findByEmpCodeInAndWorkDateBetween(codes, from, end)) {
        adjMap.computeIfAbsent(a.getEmpCode(), k -> new HashMap<>()).put(a.getWorkDate(), a);
      }
      for (StaffSalaryPaymentEntity p : payments.findByEmpCodeIn(codes)) {
        payMap.computeIfAbsent(p.getEmpCode(), k -> new ArrayList<>()).add(p);
      }
      for (StaffUpadEntity u : upads.findByEmpCodeIn(codes)) {
        upadMap.computeIfAbsent(u.getEmpCode(), k -> new ArrayList<>()).add(u);
      }
      for (StaffBonusJamaEntity b : bonusJama.findByEmpCodeIn(codes)) {
        bonusMap.computeIfAbsent(b.getEmpCode(), k -> new ArrayList<>()).add(b);
      }
    }
    DayOfWeek off = weeklyOff();
    Map<String, StaffLedger> out = new HashMap<>();
    for (AttendanceEmployeeEntity e : list) {
      String c = e.getEmpCode();
      out.put(
          c,
          new StaffLedger(
              e,
              off,
              today,
              punchMap.get(c),
              adjMap.get(c),
              payMap.get(c),
              upadMap.get(c),
              bonusMap.get(c),
              rateMap.get(c)));
    }
    return out;
  }

  /** Earliest date any of these workers' balances need attendance from. */
  private static LocalDate earliestStart(List<AttendanceEmployeeEntity> list, LocalDate today) {
    LocalDate earliest = today;
    for (AttendanceEmployeeEntity e : list) {
      if (e.getBalanceFrom() != null && e.getBalanceFrom().isBefore(earliest)) earliest = e.getBalanceFrom();
    }
    return earliest;
  }

  private Map<String, LocalDateTime> lastPunches() {
    Map<String, LocalDateTime> out = new HashMap<>();
    for (Object[] r : punches.findLatestPunchPerEmployee()) out.put((String) r[0], (LocalDateTime) r[1]);
    return out;
  }

  // ================================================================== pay periods

  private LocalDate[] suggestedPeriod(AttendanceEmployeeEntity e, LocalDate lastPaid, LocalDate today) {
    // First unpaid day: right after the last settled period, else where the ERP took over.
    PayMode mode = payMode(e);
    LocalDate start =
        lastPaid != null
            ? lastPaid.plusDays(1)
            : e.getBalanceFrom() != null ? e.getBalanceFrom() : periodStart(today, mode);
    return new LocalDate[] {start, periodEnd(start, mode)};
  }

  LocalDate periodStart(LocalDate d, PayMode mode) {
    return switch (mode) {
      case DAILY -> d;
      case WEEKLY -> d.with(TemporalAdjusters.previousOrSame(weekStart()));
      case FIFTEEN_DAYS -> d.getDayOfMonth() <= 15 ? d.withDayOfMonth(1) : d.withDayOfMonth(16);
      case MONTHLY -> d.withDayOfMonth(1);
    };
  }

  LocalDate periodEnd(LocalDate start, PayMode mode) {
    return switch (mode) {
      case DAILY -> start;
      case WEEKLY ->
          start.with(TemporalAdjusters.previousOrSame(weekStart())).plusDays(6);
      case FIFTEEN_DAYS ->
          start.getDayOfMonth() <= 15 ? start.withDayOfMonth(15) : start.with(TemporalAdjusters.lastDayOfMonth());
      case MONTHLY -> start.with(TemporalAdjusters.lastDayOfMonth());
    };
  }

  // ================================================================== helpers

  private static void checkRange(LocalDate from, LocalDate to) {
    if (from == null || to == null) throw bad("Pick a start and end date");
    if (to.isBefore(from)) throw bad("End date is before the start date");
    if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) throw bad("Pick a shorter date range");
  }

  private static LocalDate min(LocalDate a, LocalDate b) {
    if (a == null) return b;
    if (b == null) return a;
    return a.isBefore(b) ? a : b;
  }

  private static LocalTime time(String v, String what) {
    if (isBlank(v)) throw bad(what + " is required");
    try {
      return LocalTime.parse(v.trim().length() == 4 ? "0" + v.trim() : v.trim()).withSecond(0).withNano(0);
    } catch (DateTimeParseException e) {
      throw bad(what + " must look like 08:30");
    }
  }

  private static String hm(LocalTime t) {
    return t == null ? null : String.format("%02d:%02d", t.getHour(), t.getMinute());
  }

  private static String hhmm(int minutes) {
    return String.format("%02d:%02d", minutes / 60, minutes % 60);
  }

  private static double nz(Double v) {
    return v == null ? 0 : v;
  }

  private static String trim(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  private static ResponseStatusException bad(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }
}
