package com.erp.formsmanagement.domain.repository.attendance;

import com.erp.formsmanagement.domain.entity.attendance.StaffSalaryRateEntity;
import com.erp.repository.CoreRepository;
import java.util.Collection;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public interface StaffSalaryRateRepository extends CoreRepository<StaffSalaryRateEntity, Long> {
  /** A worker's live salary history, oldest first. */
  List<StaffSalaryRateEntity> findByEmpCodeAndDeletedFalseOrderByEffectiveFromAsc(String empCode);

  List<StaffSalaryRateEntity> findByEmpCodeInAndDeletedFalse(Collection<String> empCodes);
}
