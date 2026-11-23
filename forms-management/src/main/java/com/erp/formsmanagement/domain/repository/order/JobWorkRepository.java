package com.erp.formsmanagement.domain.repository.order;

import com.erp.formsmanagement.domain.entity.order.JobWorkEntity;
import com.erp.formsmanagement.domain.entity.order.JobWorkReturnEntity;
import com.erp.formsmanagement.domain.entity.order.JobWorkReturnState;
import com.erp.formsmanagement.domain.entity.order.JobWorkStatus;
import com.erp.formsmanagement.domain.entity.order.JobWorkType;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.erp.repository.CoreRepository;

public interface JobWorkRepository extends CoreRepository<JobWorkEntity, Long> {

  /**
   * Highest job work number assigned to the given party within [startDate, endDate). Used to derive
   * the next per-party, per-month sequence number (max + 1).
   */
  @Query(
"""
    SELECT COALESCE(MAX(jw.jobWorkNo), 0)
    FROM JobWorkEntity jw
    WHERE jw.party.id = :partyId
      AND jw.createdAt >= :startDate
      AND jw.createdAt < :endDate
""")
  Integer findMaxJobWorkNoForPartyInRange(
      @Param("partyId") Long partyId,
      @Param("startDate") LocalDateTime startDate,
      @Param("endDate") LocalDateTime endDate);

  /** What one chitthi is holding out of its size's stock, read as plain values. */
  interface StockHold {
    Long getId();

    Long getSizeId();

    Double getStockKg();

    Integer getStockPeti();

    Double getPetiWeightKg();

    String getJobWorkLabel();

    String getChitthiNo();
  }

  /**
   * The stock held by the chitthis of an order line that is about to be deleted.
   *
   * <p>Deliberately not entities. The line's row is deleted through JPA while its chitthis go by
   * the database's FK cascade; a loaded {@code JobWorkEntity} would then still point at the removed
   * line and Hibernate refuses to flush that. Plain values leave nothing behind in the session.
   */
  @Query(
"""
    SELECT jw.id AS id, jw.size.id AS sizeId, jw.stockKg AS stockKg, jw.stockPeti AS stockPeti,
           jw.petiWeightKg AS petiWeightKg, jw.jobWorkLabel AS jobWorkLabel, jw.chitthiNo AS chitthiNo
    FROM JobWorkEntity jw
    WHERE jw.orderItem.id = :orderItemId
      AND jw.stockKg IS NOT NULL
    ORDER BY jw.id
""")
  List<StockHold> findStockHeldByOrderItemId(@Param("orderItemId") Long orderItemId);

  /**
   * Kg taken out of a size's stock by the ordinary (not merged) chitthis of one order line. With
   * the merged ones below, it is what a dispatch of that line no longer has to take.
   */
  @Query(
"""
    SELECT COALESCE(SUM(jw.stockKg), 0)
    FROM JobWorkEntity jw
    WHERE jw.orderItem.id = :orderItemId
      AND jw.size.id = :sizeId
      AND jw.stockKg IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM JobWorkOrderItemEntity a WHERE a.jobWork = jw)
""")
  Double sumStockKgOfLine(@Param("orderItemId") Long orderItemId, @Param("sizeId") Long sizeId);

  /** A merged chitthi's stock and how much of its weight one line's share is. */
  interface MergedShare {
    Double getStockKg();

    Double getQtyKg();

    Double getShareKg();
  }

  @Query(
"""
    SELECT jw.stockKg AS stockKg, jw.qtyKg AS qtyKg, a.qtyKg AS shareKg
    FROM JobWorkOrderItemEntity a JOIN a.jobWork jw
    WHERE a.orderItem.id = :orderItemId
      AND jw.size.id = :sizeId
      AND jw.stockKg IS NOT NULL
""")
  List<MergedShare> findMergedSharesOfLine(
      @Param("orderItemId") Long orderItemId, @Param("sizeId") Long sizeId);

  /** Every order line a chitthi covers: its own line and, when merged, the lines it shares. */
  @Query(
"""
    SELECT a.orderItem.id FROM JobWorkOrderItemEntity a WHERE a.jobWork.id = :jobWorkId
""")
  List<Long> findMergedLineIds(@Param("jobWorkId") Long jobWorkId);

  /** Marks those chitthis as holding nothing, once their stock has been put back. */
  @Modifying
  @Query(
"""
    UPDATE JobWorkEntity jw SET jw.stockKg = NULL, jw.stockPeti = NULL
    WHERE jw.orderItem.id = :orderItemId
      AND jw.stockKg IS NOT NULL
""")
  int clearStockHeldByOrderItemId(@Param("orderItemId") Long orderItemId);

  default Specification<JobWorkEntity> filterByOrderItemId(Long orderItemId) {
    return (root, query, cb) ->
        orderItemId == null ? null : cb.equal(root.get("orderItem").get("id"), orderItemId);
  }

  default Specification<JobWorkEntity> filterBySearch(Optional<String> search) {
    return (root, query, cb) ->
        search
            .filter(s -> !s.isBlank())
            .map(
                s -> {
                  String like = "%" + s.toLowerCase() + "%";
                  // party + size are non-null ManyToOne, so these are inner joins — no rows dropped.
                  // chitthiNo is nullable; a null column simply never matches the LIKE.
                  return cb.or(
                      cb.like(cb.lower(root.get("party").get("name")), like),
                      cb.like(cb.lower(root.get("finish")), like),
                      cb.like(cb.lower(root.get("chitthiNo")), like),
                      cb.like(cb.lower(root.get("jobWorkLabel")), like),
                      cb.like(cb.lower(root.get("size").get("sizeInInch")), like),
                      cb.like(cb.lower(root.get("size").get("sizeInMm")), like),
                      cb.like(
                          cb.lower(root.get("size").get("item").get("itemName")),
                          like));
                })
            .orElse(null);
  }

  default Specification<JobWorkEntity> filterByType(JobWorkType type) {
    return (root, query, cb) -> type == null ? null : cb.equal(root.get("jobWorkType"), type);
  }

  default Specification<JobWorkEntity> filterByStatus(JobWorkStatus status) {
    return (root, query, cb) -> status == null ? null : cb.equal(root.get("status"), status);
  }

  /**
   * Narrows to how much of each chitthi has come back. The returned weight is summed in a
   * correlated subquery rather than a join, so the row count stays one-per-job-work and the same
   * specification can drive both the paginated listing and the stat-card counts.
   *
   * <p>A job work that went out with no weight recorded ({@code qtyKg} null or 0) can never be
   * "fully returned" by arithmetic, so it stays in Pending until something comes back.
   */
  default Specification<JobWorkEntity> filterByReturnState(JobWorkReturnState state) {
    return (root, query, cb) -> {
      if (state == null) return null;

      Subquery<Double> returned = query.subquery(Double.class);
      Root<JobWorkReturnEntity> ret = returned.from(JobWorkReturnEntity.class);
      returned
          .select(
              cb.sum(
                  cb.sum(
                      cb.coalesce(ret.get("returnKg"), 0.0), cb.coalesce(ret.get("ghati"), 0.0))))
          .where(cb.equal(ret.get("jobWork"), root));

      Expression<Double> returnedKg = cb.coalesce(returned, 0.0);
      Expression<Double> sentKg = cb.coalesce(root.get("qtyKg"), 0.0);

      return switch (state) {
        case PENDING -> cb.lessThanOrEqualTo(returnedKg, 0.0);
        case PARTIALLY_RETURNED ->
            cb.and(cb.greaterThan(returnedKg, 0.0), cb.lessThan(returnedKg, sentKg));
        case FULLY_RETURNED ->
            cb.and(cb.greaterThan(returnedKg, 0.0), cb.greaterThanOrEqualTo(returnedKg, sentKg));
      };
    };
  }

  List<JobWorkEntity> findByPartyIdAndJobDateBetweenOrderByJobDateAsc(
      Long partyId, LocalDate startDate, LocalDate endDate);
}
