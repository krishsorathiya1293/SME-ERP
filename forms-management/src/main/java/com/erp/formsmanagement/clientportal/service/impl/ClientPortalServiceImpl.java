package com.erp.formsmanagement.clientportal.service.impl;

import com.erp.api.clientportalmanagement.model.CatalogItem;
import com.erp.api.clientportalmanagement.model.CatalogItemSize;
import com.erp.api.clientportalmanagement.model.ChangePasswordRequest;
import com.erp.api.clientportalmanagement.model.ClientItemJobWork;
import com.erp.api.clientportalmanagement.model.ClientOrder;
import com.erp.api.clientportalmanagement.model.ClientOrderItem;
import com.erp.api.clientportalmanagement.model.ClientProfile;
import com.erp.api.clientportalmanagement.model.Company;
import com.erp.api.clientportalmanagement.model.NewOrderRequest;
import com.erp.api.clientportalmanagement.model.NewOrderRequestItem;
import com.erp.api.clientportalmanagement.model.OrderRequest;
import com.erp.api.clientportalmanagement.model.PaginatedResultClientOrder;
import com.erp.api.clientportalmanagement.model.PaginatedResultOrderRequest;
import com.erp.api.clientportalmanagement.model.PartyType;
import com.erp.api.clientportalmanagement.model.UpdateClientProfileRequest;
import com.erp.exception.EntityNotFoundException;
import com.erp.formsmanagement.clientportal.ClientPortalConstants;
import com.erp.formsmanagement.clientportal.domain.entity.ClientOrderRequestEntity;
import com.erp.formsmanagement.clientportal.domain.entity.ClientOrderRequestItemEntity;
import com.erp.formsmanagement.clientportal.domain.entity.ClientOrderRequestStatus;
import com.erp.formsmanagement.clientportal.domain.repository.ClientOrderRequestRepository;
import com.erp.formsmanagement.clientportal.mapper.ClientOrderRequestMapper;
import com.erp.formsmanagement.clientportal.mapper.OrderLineStagesMapper;
import com.erp.formsmanagement.clientportal.service.ClientOrderFulfillmentService;
import com.erp.formsmanagement.clientportal.service.ClientOrderFulfillmentService.ItemFulfillment;
import com.erp.formsmanagement.clientportal.service.ClientPortalService;
import com.erp.formsmanagement.clientportal.service.CurrentClientProvider;
import com.erp.formsmanagement.domain.entity.client.ClientInventoryEntity;
import com.erp.formsmanagement.domain.entity.master.PartyEntity;
import com.erp.formsmanagement.domain.entity.order.JobWorkEntity;
import com.erp.formsmanagement.domain.entity.order.OrderEntity;
import com.erp.formsmanagement.domain.entity.order.OrderItemEntity;
import com.erp.formsmanagement.domain.repository.client.ClientInventoryRepository;
import com.erp.formsmanagement.domain.repository.inventory.ItemBlueprintDataRepository;
import com.erp.formsmanagement.domain.repository.inventory.ItemBlueprintRepository;
import com.erp.formsmanagement.domain.repository.master.PartyRepository;
import com.erp.formsmanagement.domain.repository.order.OrderRepository;
import com.erp.usermanagement.model.entity.UserEntity;
import com.erp.usermanagement.service.UserService;
import com.erp.util.PageMapper;
import com.erp.util.PaginationUtils;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ClientPortalServiceImpl implements ClientPortalService {

  private final CurrentClientProvider currentClientProvider;
  private final PartyRepository partyRepository;
  private final OrderRepository orderRepository;
  private final UserService userService;
  private final ItemBlueprintRepository itemBlueprintRepository;
  private final ItemBlueprintDataRepository itemBlueprintDataRepository;
  private final ClientInventoryRepository clientInventoryRepository;
  private final ClientOrderRequestRepository clientOrderRequestRepository;
  private final ClientOrderRequestMapper clientOrderRequestMapper;
  private final ClientOrderFulfillmentService clientOrderFulfillmentService;

  @Override
  @Transactional(readOnly = true)
  public ClientProfile getMyProfile() {
    UserEntity user = currentClientProvider.getCurrentUser();
    PartyEntity party = getActiveParty();
    return toClientProfile(user, party);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Company> getMyCompanies() {
    return currentClientProvider.accessibleParties().stream()
        .map(p -> new Company().partyId(p.getId()).partyName(p.getName()))
        .toList();
  }

  @Override
  @Transactional
  public ClientProfile updateMyProfile(UpdateClientProfileRequest request) {
    UserEntity user = currentClientProvider.getCurrentUser();
    PartyEntity party = getActiveParty();

    if (request.getEmail() != null) {
      party.setEmail(request.getEmail());
    }
    if (request.getContactNo() != null) {
      party.setContactNo(request.getContactNo());
    }
    party = partyRepository.save(party);

    return toClientProfile(user, party);
  }

  @Override
  @Transactional
  public void changeMyPassword(ChangePasswordRequest request) {
    UserEntity user = currentClientProvider.getCurrentUser();
    userService.changePassword(user.getId(), request.getCurrentPassword(), request.getNewPassword());
  }

  @Override
  @Transactional(readOnly = true)
  public PaginatedResultClientOrder getMyOrders(
      Optional<Integer> page,
      Optional<Integer> size,
      Optional<String> sortBy,
      Optional<String> sortDirection) {
    Long partyId = currentClientProvider.getActivePartyId();
    Pageable pageable = PaginationUtils.getPageRequest(page, size, sortDirection, sortBy);
    Page<OrderEntity> orders =
        orderRepository.findAll(
            Specification.<OrderEntity>where(
                    (root, q, cb) -> cb.equal(root.get("party").get("id"), partyId))
                .and(orderRepository.notAMergedOrder()),
            pageable);

    var data = orders.getContent().stream().map(this::toClientOrder).toList();

    return new PaginatedResultClientOrder()
        .data(data)
        .empty(data.isEmpty())
        .last(orders.isLast())
        .first(orders.isFirst())
        .totalPages(orders.getTotalPages())
        .totalElements((int) orders.getTotalElements())
        .size(data.size());
  }

  @Override
  @Transactional(readOnly = true)
  public List<CatalogItem> getMyCatalog() {
    return getCatalogForParty(currentClientProvider.getActivePartyId(), false);
  }

  @Override
  @Transactional(readOnly = true)
  public List<CatalogItem> getCatalogForParty(Long partyId, boolean allItems) {
    if (!partyRepository.existsById(partyId)) {
      throw new EntityNotFoundException("Party not found with id: " + partyId);
    }

    // A client_inventory row exists only for the specific sizes the admin has assigned/sells to this
    // client, and it carries that client's own packing (pcs/box, pcs/carton) from the client
    // management sheet. If the client has any such rows, restrict the catalog to exactly those sizes
    // and use their per-client packing. If none are configured, we sell everything, so fall back to
    // the full catalog with the stock-master packing.
    Map<Long, ClientInventoryEntity> clientPackingBySizeId =
        clientInventoryRepository.findByParty_Id(partyId).stream()
            .collect(Collectors.toMap(ci -> ci.getSize().getId(), ci -> ci, (a, b) -> a));

    // Everything is shown either because nothing is set up for the party, or because the office
    // asked for the lot. The party's own packing still applies to any size it does have a row for.
    boolean restrict = !allItems && !clientPackingBySizeId.isEmpty();

    return itemBlueprintRepository.findAll().stream()
        .map(item -> toCatalogItem(item, clientPackingBySizeId, restrict))
        .filter(catalogItem -> !catalogItem.getSizes().isEmpty())
        .toList();
  }

  @Override
  @Transactional
  public OrderRequest submitOrderRequest(NewOrderRequest request) {
    UserEntity user = currentClientProvider.getCurrentUser();
    PartyEntity party = getActivePartyForWrite();

    ClientOrderRequestEntity entity = new ClientOrderRequestEntity();
    entity.setParty(party);
    entity.setStatus(ClientOrderRequestStatus.PENDING_APPROVAL);
    entity.setOrderDate(request.getOrderDate() != null ? request.getOrderDate() : LocalDate.now());
    entity.setItems(
        request.getItems().stream().map(item -> toItemEntity(item, entity)).toList());

    ClientOrderRequestEntity saved = clientOrderRequestRepository.save(entity);
    return clientOrderRequestMapper.toDomain(saved, user.getUsername());
  }

  @Override
  @Transactional(readOnly = true)
  public PaginatedResultOrderRequest getMyOrderRequests(
      Optional<Integer> page,
      Optional<Integer> size,
      Optional<String> sortBy,
      Optional<String> sortDirection) {
    UserEntity user = currentClientProvider.getCurrentUser();
    Long partyId = currentClientProvider.getActivePartyId();
    Pageable pageable = PaginationUtils.getPageRequest(page, size, sortDirection, sortBy);
    Page<ClientOrderRequestEntity> requests =
        clientOrderRequestRepository.findByParty_Id(partyId, pageable);

    return PageMapper.toResult(
        requests,
        entity -> {
          Optional<OrderEntity> order = orderOf(entity);
          return clientOrderRequestMapper.toDomain(
              entity,
              user.getUsername(),
              order.map(clientOrderFulfillmentService::describeByLine).orElseGet(Map::of),
              order.map(OrderEntity::getScrap).orElse(null));
        },
        PaginatedResultOrderRequest::new,
        PaginatedResultOrderRequest::setData);
  }

  /**
   * The order this request became, if it still exists. Looked up by id rather than through the
   * lazy association so a request whose order has since been deleted degrades to "nothing known"
   * instead of blowing up on a dangling proxy. Both the per-line progress and the scrap are read
   * off it, so it is fetched once.
   */
  private Optional<OrderEntity> orderOf(ClientOrderRequestEntity entity) {
    return entity.getOrder() == null
        ? Optional.empty()
        : orderRepository.findById(entity.getOrder().getId());
  }

  private ClientOrderRequestItemEntity toItemEntity(
      NewOrderRequestItem dto, ClientOrderRequestEntity request) {
    ClientOrderRequestItemEntity item = new ClientOrderRequestItemEntity();
    item.setRequest(request);

    if (dto.getItemId() != null) {
      itemBlueprintRepository.findById(dto.getItemId()).ifPresent(item::setItem);
    }
    if (dto.getSizeId() != null) {
      itemBlueprintDataRepository.findById(dto.getSizeId()).ifPresent(item::setItemSize);
    }

    item.setItemName(dto.getItemName());
    item.setCategory(dto.getCategory());
    item.setSizeInInch(dto.getSizeInInch());
    item.setSizeInMm(dto.getSizeInMm());
    item.setPlating(dto.getPlating());
    item.setQtyPc(dto.getQtyPc());
    item.setQtyKg(dto.getQtyKg());
    item.setPendingPc(dto.getQtyPc());
    return item;
  }

  private CatalogItem toCatalogItem(
      com.erp.formsmanagement.domain.entity.inventory.ItemBlueprintEntity item,
      Map<Long, ClientInventoryEntity> clientPackingBySizeId,
      boolean restrict) {
    var sizes =
        item.getSizes() == null
            ? List.<CatalogItemSize>of()
            : item.getSizes().stream()
                .filter(s -> !restrict || clientPackingBySizeId.containsKey(s.getId()))
                .map(
                    s -> {
                      var cs = new CatalogItemSize()
                            .id(s.getId())
                            .sizeInInch(s.getSizeInInch())
                            .sizeInMm(s.getSizeInMm())
                            .dozenWeight(s.getDozenWeight());
                      applyPacking(cs, s, clientPackingBySizeId);
                      return cs;
                    })
                .toList();

    return new CatalogItem()
        .id(item.getId())
        .itemName(item.getItemName())
        .category(item.getCategory() == null ? null : item.getCategory().getName())
        .sizes(sizes)
        .platings(ClientPortalConstants.FINISH_OPTIONS);
  }

  /**
   * Sets the box/carton packing for a catalog size. The packing comes from the client's own
   * client_inventory row (the client management sheet) when it has one for the size; a blank client
   * cell, or no row at all, falls back to the stock-master inventory so the Box/Carton unit is not
   * lost.
   */
  private void applyPacking(
      CatalogItemSize cs,
      com.erp.formsmanagement.domain.entity.inventory.ItemBlueprintDataEntity size,
      Map<Long, ClientInventoryEntity> clientPackingBySizeId) {
    var base = size.getInventory();
    Integer basePcsPerBox = base == null ? null : base.getPcsPerBox();
    Integer baseBoxPerCarton = base == null ? null : base.getBoxPerCarton();
    Integer basePcsPerCarton = base == null ? null : base.getPcsPerCarton();

    ClientInventoryEntity ci = clientPackingBySizeId.get(size.getId());
    cs.pcsPerBox(ci != null && ci.getPcsPerBox() != null ? ci.getPcsPerBox() : basePcsPerBox);
    cs.boxPerCarton(
        ci != null && ci.getBoxPerCarton() != null ? ci.getBoxPerCarton() : baseBoxPerCarton);
    cs.pcsPerCarton(
        ci != null && ci.getPcsPerCarton() != null ? ci.getPcsPerCarton() : basePcsPerCarton);
  }

  private PartyEntity getActiveParty() {
    Long partyId = currentClientProvider.getActivePartyId();
    return partyRepository
        .findById(partyId)
        .orElseThrow(() -> new EntityNotFoundException("Party not found with id: " + partyId));
  }

  /**
   * Resolves the active party for a WRITE, refusing to guess for a group login (see
   * {@link CurrentClientProvider#requireActivePartyId()}). Prevents an order from being silently
   * created for the first company when the client's company selection didn't reach the server.
   */
  private PartyEntity getActivePartyForWrite() {
    Long partyId = currentClientProvider.requireActivePartyId();
    return partyRepository
        .findById(partyId)
        .orElseThrow(() -> new EntityNotFoundException("Party not found with id: " + partyId));
  }

  private ClientProfile toClientProfile(UserEntity user, PartyEntity party) {
    return new ClientProfile()
        .username(user.getUsername())
        .partyId(party.getId())
        .name(party.getName())
        .gst(party.getGst())
        .contactNo(party.getContactNo())
        .email(party.getEmail())
        .partyType(party.getPartyType() == null ? null : PartyType.valueOf(party.getPartyType().name()));
  }

  private ClientOrder toClientOrder(OrderEntity order) {
    // Computed once per order — every line's stage split comes from the same pass.
    Map<Long, ItemFulfillment> byItemId =
        clientOrderFulfillmentService.describeByOrderItemId(order);

    var items =
        order.getOrderItems() == null
            ? java.util.List.<ClientOrderItem>of()
            : order.getOrderItems().stream()
                .map(item -> toClientOrderItem(item, byItemId.get(item.getId())))
                .toList();

    return new ClientOrder()
        .id(order.getId())
        .orderDate(order.getOrderDate())
        .items(items)
        .createdAt(toOffsetDateTime(order));
  }

  private ClientOrderItem toClientOrderItem(OrderItemEntity item, ItemFulfillment fulfillment) {
    // A line folded into a merge keeps nothing of its own: its chitthis and dispatches moved to the
    // merged line, where the work now happens. Its figures come from this line's part of that work
    // (worked out in the fulfillment), and the job-work details from the merged line's chitthis.
    if (item.isMergedAway()) {
      OrderItemEntity worked = item.getMergedIntoItem();
      Double dispatched = fulfillment == null ? null : fulfillment.dispatchedPc();
      // Pending stays unset until something has gone out, as it does on an unmerged line. Written
      // as if/else on purpose: a conditional mixing this Double with a double unboxes the null.
      Double pending = item.getPendingPc();
      if (item.getQtyPc() != null && dispatched != null && dispatched > 0) {
        pending = Math.max(0d, item.getQtyPc() - dispatched);
      }
      boolean sent =
          fulfillment != null && fulfillment.sentKg() != null && fulfillment.sentKg() > 0;
      return baseClientOrderItem(item)
          .pendingPc(pending)
          .dispatchedPc(dispatched)
          .jobActionDone(sent)
          // Nothing of this line at the plater means no job work to show, merged or not.
          .jobWork(sent ? toClientItemJobWork(worked.getJobWorks(), fulfillment) : null)
          .stages(OrderLineStagesMapper.toStages(fulfillment));
    }
    return baseClientOrderItem(item)
        .pendingPc(item.getPendingPc())
        .dispatchedPc(item.getTotalDispatchedPc())
        .jobActionDone(!item.getJobWorks().isEmpty())
        .jobWork(toClientItemJobWork(item.getJobWorks(), fulfillment))
        .stages(OrderLineStagesMapper.toStages(fulfillment));
  }

  private ClientOrderItem baseClientOrderItem(OrderItemEntity item) {
    return new ClientOrderItem()
        .id(item.getId())
        .itemName(
            item.getItemSize() == null || item.getItemSize().getItem() == null
                ? null
                : item.getItemSize().getItem().getItemName())
        .sizeInInch(item.getItemSize() == null ? null : item.getItemSize().getSizeInInch())
        .sizeInMm(item.getItemSize() == null ? null : item.getItemSize().getSizeInMm())
        .plating(item.getPlating())
        .qtyPc(item.getQtyPc())
        .qtyKg(item.getQtyKg());
  }

  /**
   * Rolled-up job-work progress for a line, across every batch it was sent out on. Ghati (loss
   * burnt off during the process) is tracked separately from the returned weight, since both count
   * against what is still lying with the job worker but only the returned part can be dispatched.
   *
   * <p>Type, finish and job number come from the most recent batch — with several batches open
   * there is no single answer, and the latest is the one the client is waiting on. The weights are
   * sums, so they describe the whole line.
   */
  private ClientItemJobWork toClientItemJobWork(
      List<JobWorkEntity> jobWorks, ItemFulfillment fulfillment) {
    if (jobWorks == null || jobWorks.isEmpty()) {
      return null;
    }

    JobWorkEntity latest = jobWorks.get(jobWorks.size() - 1);

    return new ClientItemJobWork()
        .type(latest.getJobWorkType() == null ? null : latest.getJobWorkType().name())
        .typeLabel(latest.getJobWorkType() == null ? null : latest.getJobWorkType().getValue())
        .status(latest.getStatus() == null ? null : latest.getStatus().name())
        .finish(latest.getFinish())
        .jobWorkNo(latest.getJobWorkNo())
        .sentKg(fulfillment == null ? null : fulfillment.sentKg())
        .returnedKg(fulfillment == null ? null : fulfillment.returnedKg())
        .ghatiKg(fulfillment == null ? null : fulfillment.ghatiKg())
        .remainingKg(fulfillment == null ? null : fulfillment.remainingKg());
  }

  private OffsetDateTime toOffsetDateTime(OrderEntity order) {
    return order.getCreatedAt() == null ? null : order.getCreatedAt().atOffset(ZoneOffset.UTC);
  }
}
