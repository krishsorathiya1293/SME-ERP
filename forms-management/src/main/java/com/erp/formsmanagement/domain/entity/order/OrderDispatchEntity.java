package com.erp.formsmanagement.domain.entity.order;

import com.erp.audit.AuditInfo;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.Objects;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "order_dispatch")
@EntityListeners(AuditingEntityListener.class)
public class OrderDispatchEntity extends AuditInfo {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "order_item_id", nullable = false)
  private OrderItemEntity orderItem;

  private LocalDate dispatchDate;
  private Double dispatchPcs;

  /**
   * Kg this dispatch has taken out of its size's stock. NULL = it does not draw from stock at all
   * (dated before stock was entered, or the size had no stock); 0 = it draws, but job work on the
   * line had already taken those goods out.
   */
  private Double stockKg;

  /** Kg of this dispatch that exceeded the counted stock available when it was recorded. */
  private Double stockShortfallKg;

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof OrderDispatchEntity e)) return false;
    return id != null && id.equals(e.id);
  }

  @Override
  public int hashCode() {
    return Objects.hashCode(id);
  }
}
