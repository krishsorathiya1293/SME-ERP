package com.erp.formsmanagement.domain.repository.order;

import com.erp.formsmanagement.domain.entity.order.OrderDispatchEntity;
import com.erp.repository.CoreRepository;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderDispatchRepository extends CoreRepository<OrderDispatchEntity, Long> {

  List<OrderDispatchEntity> findAllByOrderItemId(Long orderItemId);

  @Query("SELECT COALESCE(SUM(d.dispatchPcs), 0) FROM OrderDispatchEntity d WHERE d.orderItem.id = :itemId")
  Double sumDispatchPcsByOrderItemId(@Param("itemId") Long itemId);

  /** A line's dispatches in the order they happened — the order stock is given back in reverse. */
  @Query(
      "SELECT d FROM OrderDispatchEntity d WHERE d.orderItem.id = :itemId"
          + " ORDER BY d.dispatchDate ASC NULLS FIRST, d.id ASC")
  List<OrderDispatchEntity> findInOrderByOrderItemId(@Param("itemId") Long itemId);

  /** Kg the dispatches of a line hold out of stock, as a plain figure (see orderLineDeleted). */
  @Query(
      "SELECT COALESCE(SUM(d.stockKg), 0) FROM OrderDispatchEntity d"
          + " WHERE d.orderItem.id = :itemId AND d.stockKg IS NOT NULL")
  Double sumStockKgByOrderItemId(@Param("itemId") Long itemId);

  /** Dispatches dated on or after {@code from} that do not draw from stock yet — the backfill. */
  @Query(
      "SELECT d FROM OrderDispatchEntity d WHERE d.stockKg IS NULL AND d.dispatchDate >= :from"
          + " ORDER BY d.dispatchDate ASC, d.id ASC")
  List<OrderDispatchEntity> findUntrackedSince(@Param("from") java.time.LocalDate from);
}
