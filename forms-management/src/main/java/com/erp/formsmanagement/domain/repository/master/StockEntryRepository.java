package com.erp.formsmanagement.domain.repository.master;

import com.erp.formsmanagement.domain.entity.master.StockEntryEntity;
import com.erp.repository.CoreRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public interface StockEntryRepository extends CoreRepository<StockEntryEntity, Long> {
  List<StockEntryEntity> findByItem_IdOrderByEntryDateDescIdDesc(Long itemId);

  /** In the order the entries were made — the order the running "stock after" figures follow. */
  List<StockEntryEntity> findByItem_IdOrderByIdAsc(Long itemId);

  /** The size's latest recount: the stock it states already has everything before it in it. */
  Optional<StockEntryEntity> findFirstByItem_IdAndEntryTypeOrderByEntryDateDescIdDesc(
      Long itemId, String entryType);

  /** The size's first entry, when stock of it began to be kept. */
  Optional<StockEntryEntity> findFirstByItem_IdOrderByEntryDateAscIdAsc(Long itemId);
}
