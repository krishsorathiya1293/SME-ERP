package com.erp.formsmanagement.service.order.impl;

import com.erp.api.ordermanagement.model.NewOrderDispatch;
import com.erp.api.ordermanagement.model.OrderDispatch;
import com.erp.api.ordermanagement.model.PaginatedResultOrderDispatch;
import com.erp.formsmanagement.clientportal.service.ClientOrderFulfillmentService;
import com.erp.formsmanagement.domain.entity.order.OrderDispatchEntity;
import com.erp.formsmanagement.domain.entity.order.OrderItemEntity;
import com.erp.formsmanagement.domain.repository.order.OrderDispatchRepository;
import com.erp.formsmanagement.domain.repository.order.OrderItemRepository;
import com.erp.formsmanagement.mapper.order.OrderDispatchMapper;
import com.erp.formsmanagement.service.master.StockEntryService;
import com.erp.formsmanagement.service.order.OrderDispatchService;
import com.erp.service.AbstractSpecificationServiceV2;
import com.erp.util.GetAllQuery;
import com.erp.util.PageMapper;
import com.erp.util.PaginationUtils;
import com.erp.wrappers.CreateResult;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class OrderDispatchServiceImpl
    extends AbstractSpecificationServiceV2<
        OrderDispatchEntity, NewOrderDispatch, OrderDispatch, Long>
    implements OrderDispatchService {

  private final OrderDispatchRepository orderDispatchRepository;
  private final OrderItemRepository orderItemRepository;
  private final ClientOrderFulfillmentService clientOrderFulfillmentService;
  private final StockEntryService stockEntryService;

  public OrderDispatchServiceImpl(
      OrderDispatchRepository orderDispatchRepository,
      OrderItemRepository orderItemRepository,
      ClientOrderFulfillmentService clientOrderFulfillmentService,
      OrderDispatchMapper orderDispatchMapper,
      StockEntryService stockEntryService) {
    super(orderDispatchRepository, orderDispatchMapper);
    this.stockEntryService = stockEntryService;
    this.orderDispatchRepository = orderDispatchRepository;
    this.orderItemRepository = orderItemRepository;
    this.clientOrderFulfillmentService = clientOrderFulfillmentService;
  }

  /**
   * Redeclared to make it transactional (the class-level annotation does not reach a method
   * inherited from the base service): a dispatch now takes its pieces out of stock, and is refused
   * when there is not enough, so the dispatch and its stock change commit or fail as one.
   */
  @Override
  @Transactional
  public CreateResult<OrderDispatch> save(Long itemId, NewOrderDispatch request) {
    CreateResult<OrderDispatch> result = super.save(itemId, request);
    orderDispatchRepository.flush();
    stockEntryService.settleDispatches(List.of(itemId), true, null);
    return result;
  }

  /** Transactional for the same reason as {@link #save}: the edit and its stock change are one. */
  @Override
  @Transactional
  public OrderDispatch update(Long itemId, Long id, NewOrderDispatch request) {
    OrderDispatch result = super.update(itemId, id, request);
    orderDispatchRepository.flush();
    stockEntryService.settleDispatches(List.of(itemId), true, null);
    return result;
  }

  @Override
  protected void afterCreate(OrderDispatchEntity entity, Long itemId, NewOrderDispatch request) {
    OrderItemEntity orderItem = orderItemRepository.findById(itemId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order item not found"));

    double newPcs = request.getDispatchPcs() != null ? request.getDispatchPcs() : 0;
    double alreadyDispatched = orderDispatchRepository.sumDispatchPcsByOrderItemId(itemId);
    double orderQty = orderItem.getQtyPc() != null ? orderItem.getQtyPc() : 0;

    entity.setOrderItem(orderItem);
    // Whether this dispatch draws from stock at all; save() then takes what it owes.
    stockEntryService.dispatchCreated(entity, orderItem);
    orderItem.setPendingPc(pendingAfter(orderQty, alreadyDispatched + newPcs));
    orderItemRepository.save(orderItem);
    clientOrderFulfillmentService.syncByOrderItem(orderItem);
  }

  @Override
  protected void afterUpdate(OrderDispatchEntity entity, Long itemId, NewOrderDispatch request) {
    OrderItemEntity orderItem = orderItemRepository.findById(itemId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order item not found"));

    double updatedPcs = request.getDispatchPcs() != null ? request.getDispatchPcs() : 0;
    double alreadyDispatched = orderDispatchRepository.sumDispatchPcsByOrderItemId(itemId)
        - (entity.getDispatchPcs() != null ? entity.getDispatchPcs() : 0);
    double orderQty = orderItem.getQtyPc() != null ? orderItem.getQtyPc() : 0;

    entity.setOrderItem(orderItem);
    orderItem.setPendingPc(pendingAfter(orderQty, alreadyDispatched + updatedPcs));
    orderItemRepository.save(orderItem);
    clientOrderFulfillmentService.syncByOrderItem(orderItem);
  }

  @Override
  @Transactional
  public void deleteById(Long itemId, Long dispatchId) {
    OrderDispatchEntity dispatch = orderDispatchRepository.findById(dispatchId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Dispatch not found"));
    // What it took out of stock goes back before it disappears.
    stockEntryService.dispatchDeleted(dispatch);

    double deletedPcs = dispatch.getDispatchPcs() != null ? dispatch.getDispatchPcs() : 0;
    OrderItemEntity orderItem = dispatch.getOrderItem();
    orderDispatchRepository.deleteById(dispatchId);

    double remaining = orderDispatchRepository.sumDispatchPcsByOrderItemId(orderItem.getId());
    double orderQty = orderItem.getQtyPc() != null ? orderItem.getQtyPc() : 0;
    orderItem.setPendingPc(pendingAfter(orderQty, remaining));
    orderItemRepository.save(orderItem);
    orderDispatchRepository.flush();
    // Job work on the line may now cover less of what is left, so the rest settles up.
    stockEntryService.settleDispatches(List.of(orderItem.getId()), false, null);
    clientOrderFulfillmentService.syncByOrderItem(orderItem);
  }

  /**
   * What is still owed on the line after {@code dispatched} pieces have gone.
   *
   * <p>There is deliberately no ceiling on what may be dispatched. The works routinely send more
   * than the order says — an over-run gets given rather than scrapped — and the old cap turned
   * that ordinary event into a 400 the office could not get past. Recording what actually left the
   * building beats recording what was supposed to.
   *
   * <p>Pending is floored at zero because it answers "how much do we still owe", and nobody owes a
   * negative quantity. The surplus is not lost: {@code totalDispatchedPc} keeps the true figure,
   * so the two together still say "ordered 100, sent 120".
   */
  private static double pendingAfter(double orderQty, double dispatched) {
    return Math.max(0d, orderQty - dispatched);
  }

  @Override
  @Transactional(readOnly = true)
  public PaginatedResultOrderDispatch getAll(Long itemId, GetAllQuery<String> query) {
    Specification<OrderDispatchEntity> spec =
            (root, q, cb) -> cb.equal(root.get("orderItem").get("id"), itemId);

    Page<OrderDispatchEntity> results =
        orderDispatchRepository.findAll(
            spec,
            PaginationUtils.getPageRequest(
                query.page(), query.size(), query.direction(), query.sortBy()));

    return PageMapper.toResult(
        results, mapper()::toDomain, PaginatedResultOrderDispatch::new, PaginatedResultOrderDispatch::setData);
  }
}
