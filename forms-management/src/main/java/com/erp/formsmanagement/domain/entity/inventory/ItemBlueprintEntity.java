package com.erp.formsmanagement.domain.entity.inventory;

import com.erp.audit.AuditInfo;
import com.erp.formsmanagement.domain.entity.master.CategoryEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.util.List;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "item_inventory")
@EntityListeners(AuditingEntityListener.class)
public class ItemBlueprintEntity extends AuditInfo {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private String itemName;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "category_id")
  private CategoryEntity category;

  @OneToMany(mappedBy = "item", cascade = CascadeType.ALL, orphanRemoval = true)
  private List<ItemBlueprintDataEntity> sizes;

  /** Active sizes only for catalog/API mapping; JPA continues to persist the full relationship. */
  public List<ItemBlueprintDataEntity> getSizes() {
    if (sizes == null) return null;
    return sizes.stream()
        .filter(size -> !size.isRemovedFromMaster())
        .collect(Collectors.toList());
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ItemBlueprintEntity)) return false;
    return id != null && id.equals(((ItemBlueprintEntity) o).id);
  }

  @Override
  public int hashCode() {
    return getClass().hashCode();
  }
}
