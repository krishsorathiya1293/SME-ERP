package com.erp.formsmanagement.domain.entity.attendance;

import com.erp.audit.AuditInfo;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * One salary a worker has had, from {@code effectiveFrom} until the next one starts. Never edited:
 * a raise is a new row, and a row entered by mistake (and not yet paid) is marked deleted.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "staff_salary_rate")
@EntityListeners(AuditingEntityListener.class)
public class StaffSalaryRateEntity extends AuditInfo {

  /** The opening salary is dated here so it covers every day before the first change. */
  public static final LocalDate OPENING = LocalDate.of(2000, 1, 1);

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private String empCode;
  private LocalDate effectiveFrom;
  private double perHourSalary;

  /** Shown on the slip only; pay is worked hours x per hour. */
  private Double perDaySalary;

  private String reason;
  private String createdBy;
  private boolean deleted;
  private String deletedBy;
  private LocalDateTime deletedAt;

  public boolean isOpening() {
    return OPENING.equals(effectiveFrom);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof StaffSalaryRateEntity e)) return false;
    return id != null && id.equals(e.id);
  }

  @Override
  public int hashCode() {
    return getClass().hashCode();
  }
}
