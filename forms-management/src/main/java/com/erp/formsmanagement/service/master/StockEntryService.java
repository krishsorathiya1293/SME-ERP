package com.erp.formsmanagement.service.master;

import com.erp.api.mastermanagement.model.Item;
import com.erp.api.mastermanagement.model.NewStockEntry;
import com.erp.api.mastermanagement.model.NewStockEntryType;
import com.erp.api.mastermanagement.model.StockEntry;
import com.erp.api.mastermanagement.model.StockEntryType;
import com.erp.api.mastermanagement.model.StockEntryUnit;
import com.erp.formsmanagement.domain.entity.inventory.ItemBlueprintDataEntity;
import com.erp.formsmanagement.domain.entity.master.ItemEntity;
import com.erp.formsmanagement.domain.entity.master.StockEntryEntity;
import com.erp.formsmanagement.domain.entity.master.StockStatus;
import com.erp.formsmanagement.domain.entity.order.ElementType;
import com.erp.formsmanagement.domain.entity.order.JobWorkEntity;
import com.erp.formsmanagement.domain.entity.order.OrderDispatchEntity;
import com.erp.formsmanagement.domain.entity.order.OrderItemEntity;
import com.erp.formsmanagement.domain.repository.inventory.ItemBlueprintDataRepository;
import com.erp.formsmanagement.domain.repository.master.ItemRepository;
import com.erp.formsmanagement.domain.repository.master.StockEntryRepository;
import com.erp.formsmanagement.domain.repository.order.JobWorkRepository;
import com.erp.formsmanagement.domain.repository.order.OrderDispatchRepository;
import com.erp.formsmanagement.domain.repository.order.OrderItemRepository;
import com.erp.formsmanagement.mapper.master.ItemMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Stock of a size, kept by peti. The kg typed in comes off the client's weighing machine with the
 * petis on it, so petis x empty peti weight is taken off to get the net kg; pcs = net kg / weight
 * per pc, rounded down, as the stock dialog always worked it out.
 *
 * <p>By hand: ADD puts an entry on top of the stock ("10 peti there, 4 more came"), MINUS takes
 * one off it, SET replaces it (a recount). Every entry is kept with its date and the stock right
 * after it. An entry can also be removed outright — that leaves nothing behind, the stock simply
 * goes back to what it would be without it.
 *
 * <p>An entry is given in one of three units. PETI is the weighing-machine case above. KG is loose
 * weight with no petis. PCS is a count of pieces, turned into kg as pcs x weight per pc ("10 pcs at
 * 0.100 kg = 1 kg"). The stock itself is always kg, and the pieces shown are always kg / weight
 * per pc — so the kg of a PCS entry is kept exact rather than rounded to the gram, or the pieces
 * would not count back to what was typed.
 *
 * <p>By job work: a chitthi sent to the plater takes its net kg out of the same stock (JW_OUT) and
 * is refused when the size has less than that. Editing the chitthi moves the difference, deleting
 * it puts the kg back (JW_BACK). A size with no stock row has zero available stock, so it cannot
 * be issued to job work until material is recorded in Stock Master.
 *
 * <p>By dispatch: pieces sent to the customer use the same stock as kg (pcs x weight per pc),
 * after crediting what job work on that order line already took. Dispatches are always recorded;
 * stock goes down only as far as the counted amount available, and any excess is tracked separately
 * so edits and deletes can adjust it safely. A dispatch dated before stock was entered (10 Nov
 * 2026), or before its size's last recount, was already outside the stock that was counted and
 * takes nothing.
 */
@Service
@Transactional
public class StockEntryService {

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  /** Half a gram. Weights are kept to 3 decimals, so anything under this is rounding, not stock. */
  private static final double EPS = 0.0005;

  private static final String ADD = "ADD";
  private static final String MINUS = "MINUS";
  private static final String SET = "SET";
  private static final String JW_OUT = "JW_OUT";
  private static final String JW_BACK = "JW_BACK";
  private static final String DISPATCH = "DISPATCH";
  private static final String DISP_BACK = "DISP_BACK";

  /** Stock was first entered on this day; a dispatch dated before it never left counted stock. */
  public static final LocalDate DISPATCH_STOCK_FROM = LocalDate.of(2026, 11, 10);

  private final ItemRepository items;
  private final StockEntryRepository entries;
  private final ItemBlueprintDataRepository sizes;
  private final ItemMapper itemMapper;
  private final JobWorkRepository jobWorks;
  private final OrderDispatchRepository dispatches;
  private final OrderItemRepository orderItems;
  private final JdbcTemplate jdbc;

  public StockEntryService(
      ItemRepository items,
      StockEntryRepository entries,
      ItemBlueprintDataRepository sizes,
      ItemMapper itemMapper,
      JobWorkRepository jobWorks,
      OrderDispatchRepository dispatches,
      OrderItemRepository orderItems,
      JdbcTemplate jdbc) {
    this.jdbc = jdbc;
    this.jobWorks = jobWorks;
    this.dispatches = dispatches;
    this.orderItems = orderItems;
    this.items = items;
    this.entries = entries;
    this.sizes = sizes;
    this.itemMapper = itemMapper;
  }

  @Transactional(readOnly = true)
  public List<StockEntry> list(Long sizeId) {
    return items
        .findFirstBySize_IdOrderByIdAsc(sizeId)
        .map(i -> entries.findByItem_IdOrderByEntryDateDescIdDesc(i.getId()))
        .orElse(List.of())
        .stream()
        .map(StockEntryService::toDomain)
        .toList();
  }

  // ── By hand: add, minus, set ──────────────────────────────────────────────

  public Item create(NewStockEntry in) {
    ItemBlueprintDataEntity size =
        sizes
            .findById(in.getSizeId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Size not found"));
    ItemEntity item = locked(size.getId()).orElseGet(() -> newItem(size));

    boolean add = in.getType() == NewStockEntryType.ADD;
    boolean minus = in.getType() == NewStockEntryType.MINUS;
    StockEntryUnit unit = in.getUnit() == null ? StockEntryUnit.PETI : in.getUnit();
    boolean byPeti = unit == StockEntryUnit.PETI;
    boolean byPcs = unit == StockEntryUnit.PCS;

    // Only what the chosen unit uses is read; the rest of the request is ignored, not trusted.
    int peti = byPeti && in.getPetiCount() != null ? in.getPetiCount() : 0;
    double gross = byPcs || in.getGrossKg() == null ? 0 : in.getGrossKg();
    double count = byPcs && in.getPcs() != null ? in.getPcs() : 0;
    double emptyWt =
        in.getEmptyPetiWeight() != null
            ? in.getEmptyPetiWeight()
            : item.getEmptyPetiWeight() == null ? 0 : item.getEmptyPetiWeight();
    double wpc = in.getWeightPerPc() == null ? 0 : in.getWeightPerPc();
    if (peti < 0 || gross < 0 || emptyWt < 0 || wpc < 0 || count < 0) {
      throw bad("Values can't be negative");
    }

    // The kg this entry stands for.
    double net;
    if (byPcs) {
      if (count != Math.rint(count)) throw bad("Pcs must be a whole number");
      if (count > 0 && wpc <= 0) throw bad("Enter the weight per pc");
      // Left exact, not rounded to the gram: a piece weight is often a dozen weight / 12, and
      // 10 x 0.120833... rounded to 1.208 kg would count back as 9 pieces, not 10.
      net = count * wpc;
    } else if (byPeti) {
      net = round3(gross - peti * emptyWt);
      if (net < 0) {
        throw bad(
            "Empty peti weight ("
                + round3(peti * emptyWt)
                + " kg) is more than the "
                + round3(gross)
                + " kg typed in");
      }
    } else {
      net = round3(gross);
    }
    boolean nothing = byPcs ? count == 0 : byPeti ? peti == 0 && gross == 0 : gross == 0;
    String what = byPcs ? "pcs" : byPeti ? "petis and kg" : "kg";
    if (add && nothing) throw bad("Enter the " + what + " to add");
    if (minus && nothing) throw bad("Enter the " + what + " to take off");
    if (net > 0 && wpc <= 0) throw bad("Enter the weight per pc");

    int oldPeti = item.getPetiCount() == null ? 0 : item.getPetiCount();
    double oldKg = item.getItemKg() == null ? 0 : item.getItemKg();
    if (minus && item.getId() == null) throw bad("There is no stock for this size yet");
    if (minus && net > oldKg + EPS) {
      throw bad(
          "Only "
              + kg(oldKg)
              + " kg ("
              + whole(pcs(oldKg, wpc))
              + " pcs) in stock, cannot take off "
              + kg(net)
              + " kg"
              + (byPcs ? " (" + whole(count) + " pcs)" : ""));
    }

    // Petis are a count of crates on the shelf, not the stock itself, so a minus that names more
    // crates than are listed just empties the count rather than failing on it. Loose kg and pcs
    // do not come in crates, so they leave the count alone.
    int totalPeti =
        !byPeti ? oldPeti : add ? oldPeti + peti : minus ? Math.max(0, oldPeti - peti) : peti;
    double totalKg = tidy(add ? oldKg + net : minus ? oldKg - net : net);

    // A SET that names the stock already there only changed settings (low stock warning, weight
    // per pc). The kg on file is kept as it is: the form shows it to the gram, and writing that
    // rounded figure back would shave a piece off a stock that was entered in pieces.
    boolean sameStock =
        !add && !minus && totalPeti == oldPeti && Math.abs(totalKg - oldKg) <= EPS;
    if (sameStock) totalKg = oldKg;
    double totalPc = pcs(totalKg, wpc);
    boolean stockChanged =
        add || minus || !sameStock || !Objects.equals(item.getTotalPc(), totalPc);

    item.setPetiCount(totalPeti);
    item.setEmptyPetiWeight(emptyWt);
    item.setWeightPerPc(wpc);
    item.setItemKg(totalKg);
    item.setTotalPc(totalPc);
    if (in.getLowStockWarning() != null) item.setLowStockWarning(in.getLowStockWarning());
    if (item.getStockStatus() == null) item.setStockStatus(StockStatus.IN_STOCK);
    item = items.save(item);

    if (stockChanged) {
      // What a SET stands for is the stock it states; an ADD or MINUS, the amount it moves.
      double entryKg = add || minus ? net : totalKg;
      StockEntryEntity e = new StockEntryEntity();
      e.setItem(item);
      e.setEntryType(in.getType().name());
      e.setEntryUnit(unit.name());
      e.setEntryDate(in.getEntryDate() == null ? LocalDate.now(IST) : in.getEntryDate());
      e.setPetiCount(peti);
      e.setGrossKg(byPcs ? null : round3(gross));
      e.setEmptyPetiWeight(byPeti ? emptyWt : null);
      e.setNetKg(entryKg);
      e.setWeightPerPc(wpc);
      e.setPcs(byPcs ? count : pcs(entryKg, wpc));
      e.setTotalPetiAfter(totalPeti);
      e.setTotalKgAfter(totalKg);
      e.setTotalPcAfter(totalPc);
      e.setNote(trim(in.getNote()));
      entries.save(e);
    }
    return itemMapper.toDomain(item);
  }

  // ── Remove an entry outright ──────────────────────────────────────────────

  /**
   * Deletes one hand-made entry as if it had never been typed. Nothing records the removal.
   *
   * <p>The stock moves back by what the entry had changed, and so do the "stock after" figures of
   * the entries made on top of it. A later recount (SET) stops that: a recount states the stock
   * outright, so nothing from before it reaches today's figure — the entry just goes.
   */
  public Item remove(Long entryId) {
    StockEntryEntity entry =
        entries
            .findById(entryId)
            .orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Stock entry not found"));
    String type = entry.getEntryType();
    if (JW_OUT.equals(type) || JW_BACK.equals(type)) {
      throw bad("This entry belongs to a job work. Edit or delete the job work instead.");
    }
    if (DISPATCH.equals(type) || DISP_BACK.equals(type)) {
      throw bad("This entry belongs to a dispatch. Edit or delete the dispatch instead.");
    }

    Long sizeId = entry.getItem().getSize() == null ? null : entry.getItem().getSize().getId();
    ItemEntity item = (sizeId == null ? Optional.<ItemEntity>empty() : locked(sizeId))
        .filter(i -> i.getId().equals(entry.getItem().getId()))
        .orElse(entry.getItem());

    List<StockEntryEntity> all = entries.findByItem_IdOrderByIdAsc(item.getId());
    int at = -1;
    for (int i = 0; i < all.size(); i++) {
      if (all.get(i).getId().equals(entryId)) {
        at = i;
        break;
      }
    }

    // What this entry changed the stock by.
    double dKg;
    int dPeti;
    int entryPeti = entry.getPetiCount() == null ? 0 : entry.getPetiCount();
    if (ADD.equals(type)) {
      dKg = entry.getNetKg();
      dPeti = entryPeti;
    } else if (MINUS.equals(type)) {
      dKg = -entry.getNetKg();
      dPeti = -entryPeti;
    } else {
      // A recount replaced whatever stood before it, which is the entry just ahead of it.
      StockEntryEntity before = at > 0 ? all.get(at - 1) : null;
      double baseKg = before == null ? 0 : before.getTotalKgAfter();
      int basePeti = before == null || before.getTotalPetiAfter() == null ? 0 : before.getTotalPetiAfter();
      int afterPeti = entry.getTotalPetiAfter() == null ? 0 : entry.getTotalPetiAfter();
      dKg = entry.getTotalKgAfter() - baseKg;
      dPeti = afterPeti - basePeti;
    }

    // Entries stacked on top of it, up to the next recount.
    List<StockEntryEntity> onTop = new ArrayList<>();
    boolean recountedSince = false;
    for (int i = at + 1; at >= 0 && i < all.size(); i++) {
      if (SET.equals(all.get(i).getEntryType())) {
        recountedSince = true;
        break;
      }
      onTop.add(all.get(i));
    }

    if (!recountedSince) {
      double have = item.getItemKg() == null ? 0 : item.getItemKg();
      if (have - dKg < -EPS) {
        throw bad(
            "Cannot remove this entry. It put "
                + kg(dKg)
                + " kg into stock and only "
                + kg(have)
                + " kg is left. Use Minus instead.");
      }
      move(item, -dKg, -dPeti);
    }
    for (StockEntryEntity later : onTop) {
      double laterKg = tidy(later.getTotalKgAfter() - dKg);
      int laterPeti = later.getTotalPetiAfter() == null ? 0 : later.getTotalPetiAfter();
      later.setTotalKgAfter(laterKg);
      later.setTotalPetiAfter(Math.max(0, laterPeti - dPeti));
      later.setTotalPcAfter(pcs(laterKg, weightPerPc(item, later.getWeightPerPc())));
    }
    entries.saveAll(onTop);
    entries.delete(entry);
    return itemMapper.toDomain(item);
  }

  // ── By job work ───────────────────────────────────────────────────────────

  /**
   * A chitthi being raised: its net kg leaves the size's stock, or the save is refused because the
   * size does not have that much. Call it once the net kg and the chitthi number are worked out.
   */
  public void jobWorkSent(JobWorkEntity jw) {
    jw.setStockKg(null);
    jw.setStockPeti(null);
    if (jw.getSize() == null) throw bad("Select a size before sending material to job work");
    ItemEntity item =
        locked(jw.getSize().getId())
            .orElseThrow(
                () ->
                    bad(
                        "No stock is recorded for this size. Add the received material to Stock Master before sending it to job work."));

    double send = sentKg(jw);
    double have = item.getItemKg() == null ? 0 : item.getItemKg();
    if (send > have + EPS) {
      throw bad(
          "Not enough stock. Only "
              + kg(have)
              + " kg ("
              + whole(item.getTotalPc())
              + " pcs) in stock, cannot send "
              + kg(send)
              + " kg to job work.");
    }
    int petis = Math.min(sentPetis(jw), item.getPetiCount() == null ? 0 : item.getPetiCount());
    if (send > 0 || petis > 0) {
      move(item, -send, -petis);
      record(
          item,
          JW_OUT,
          send,
          petis,
          jw.getPetiWeightKg(),
          "Sent to job work " + label(jw) + party(jw),
          jw.getJobDate());
    }
    jw.setStockKg(send);
    jw.setStockPeti(petis);
  }

  /**
   * A chitthi that was edited: the stock moves by the difference between what it held and what it
   * holds now. {@code previousSizeId} is the size it was on before the edit.
   */
  public void jobWorkEdited(JobWorkEntity jw, Long previousSizeId) {
    if (jw.getStockKg() == null) return; // it never drew from stock, so an edit does not start to

    Long sizeId = jw.getSize() == null ? null : jw.getSize().getId();
    if (!Objects.equals(previousSizeId, sizeId)) {
      putBack(jw, previousSizeId, "Job work " + label(jw) + " moved to another size");
      jobWorkSent(jw);
      return;
    }

    ItemEntity item = sizeId == null ? null : locked(sizeId).orElse(null);
    if (item == null) {
      // The size's stock row has gone since; there is nothing left to adjust against.
      jw.setStockKg(null);
      jw.setStockPeti(null);
      return;
    }

    double held = jw.getStockKg();
    int heldPetis = jw.getStockPeti() == null ? 0 : jw.getStockPeti();
    double now = sentKg(jw);
    double more = round3(now - held);
    int morePetis = sentPetis(jw) - heldPetis;
    if (Math.abs(more) < EPS && morePetis == 0) return;

    double have = item.getItemKg() == null ? 0 : item.getItemKg();
    if (more > have + EPS) {
      throw bad(
          "Not enough stock. Only "
              + kg(have)
              + " kg more in stock, cannot raise this job work from "
              + kg(held)
              + " kg to "
              + kg(now)
              + " kg.");
    }
    // Never take more crates than the shelf lists.
    morePetis = Math.min(morePetis, item.getPetiCount() == null ? 0 : item.getPetiCount());

    move(item, -more, -morePetis);
    boolean out = more > 0 || (Math.abs(more) < EPS && morePetis > 0);
    record(
        item,
        out ? JW_OUT : JW_BACK,
        Math.abs(more),
        Math.abs(morePetis),
        jw.getPetiWeightKg(),
        "Job work " + label(jw) + " edited",
        null);
    jw.setStockKg(now);
    jw.setStockPeti(heldPetis + morePetis);
  }

  /** A chitthi about to be deleted: whatever it took out of stock goes back in. */
  public void jobWorkDeleted(JobWorkEntity jw) {
    Long sizeId = jw.getSize() == null ? null : jw.getSize().getId();
    putBack(jw, sizeId, "Job work " + label(jw) + " deleted");
  }

  /**
   * An order line about to be deleted. The database takes the line's chitthis down with it (FK
   * cascade), so the stock they hold is put back first.
   *
   * <p>Works from plain values, not {@code JobWorkEntity}: a loaded chitthi would still point at
   * the line once it is removed, and Hibernate refuses to flush an entity that references a
   * removed one.
   */
  public void orderLineDeleted(Long orderItemId) {
    if (orderItemId == null) return;
    // The line's dispatches go with it too (FK cascade); whatever they took comes back first.
    double dispatched = orZero(dispatches.sumStockKgByOrderItemId(orderItemId));
    if (dispatched > EPS) {
      Long sizeId =
          orderItems
              .findById(orderItemId)
              .map(OrderItemEntity::getItemSize)
              .map(ItemBlueprintDataEntity::getId)
              .orElse(null);
      ItemEntity item = sizeId == null ? null : locked(sizeId).orElse(null);
      if (item != null) {
        move(item, dispatched, 0);
        record(
            item, DISP_BACK, dispatched, 0, null, "Dispatches deleted with their order line", null);
      }
    }
    List<JobWorkRepository.StockHold> holds = jobWorks.findStockHeldByOrderItemId(orderItemId);
    if (holds.isEmpty()) return;
    for (JobWorkRepository.StockHold hold : holds) {
      String label =
          hold.getJobWorkLabel() != null && !hold.getJobWorkLabel().isBlank()
              ? hold.getJobWorkLabel()
              : hold.getChitthiNo() != null && !hold.getChitthiNo().isBlank()
                  ? hold.getChitthiNo()
                  : "JW-" + hold.getId();
      giveBack(
          hold.getSizeId(),
          hold.getStockKg() == null ? 0 : hold.getStockKg(),
          hold.getStockPeti() == null ? 0 : hold.getStockPeti(),
          hold.getPetiWeightKg(),
          "Job work " + label + " deleted with its order line");
    }
    // In the same transaction as the put-back, so a chitthi that somehow outlives the line can
    // never hand the same kg back a second time.
    jobWorks.clearStockHeldByOrderItemId(orderItemId);
  }

  // ── By dispatch ───────────────────────────────────────────────────────────

  /**
   * A dispatch about to be saved for the first time: decides whether it draws from stock at all.
   * It does when its size has stock and it is dated on or after both 10 Nov 2026 and the size's
   * last recount; it is then marked with 0 kg, and {@link #settleDispatches} takes what it owes.
   */
  public void dispatchCreated(OrderDispatchEntity d, OrderItemEntity line) {
    d.setStockKg(null);
    Long sizeId = line == null || line.getItemSize() == null ? null : line.getItemSize().getId();
    if (sizeId == null) return;
    ItemEntity item = items.findFirstBySize_IdOrderByIdAsc(sizeId).orElse(null);
    if (item == null) return; // no stock row for this size: not tracked
    LocalDate date = d.getDispatchDate() == null ? LocalDate.now(IST) : d.getDispatchDate();
    if (drawsFromStock(item, date, null)) d.setStockKg(0d);
  }

  /**
   * One time: the dispatches already entered since stock was first entered (10 Nov 2026) take
   * their pieces out of stock, as if dispatch had always done so. Each is checked the same way a
   * new one is (its size has stock, it is not before the size's last recount), and job work on the
   * line is allowed for. Goods that have already left are never refused, so a size that comes out
   * short goes to zero. The movement is dated today, as the stock it lands on is today's.
   *
   * @return the order lines settled, or -1 if this has already been run
   */
  public int backfillDispatches() {
    int fresh =
        jdbc.update(
            "INSERT INTO sme_erp.data_fix_run (name) VALUES (?) ON CONFLICT (name) DO NOTHING",
            "dispatch_stock_from_2026_11_10");
    if (fresh == 0) return -1;
    List<Long> lines = new ArrayList<>();
    for (OrderDispatchEntity d : dispatches.findUntrackedSince(DISPATCH_STOCK_FROM)) {
      OrderItemEntity line = d.getOrderItem();
      if (line == null || line.getItemSize() == null) continue;
      ItemEntity item = items.findFirstBySize_IdOrderByIdAsc(line.getItemSize().getId()).orElse(null);
      if (item == null) continue;
      if (drawsFromStock(item, d.getDispatchDate(), d.getCreatedAt())) {
        d.setStockKg(0d);
        lines.add(line.getId());
      }
    }
    dispatches.flush();
    settleDispatches(lines, LocalDate.now(IST));
    return new LinkedHashSet<>(lines).size();
  }

  /** A dispatch about to be deleted: whatever it took out of stock goes back in. */
  public void dispatchDeleted(OrderDispatchEntity d) {
    double held = orZero(d.getStockKg());
    d.setStockKg(null);
    d.setStockShortfallKg(null);
    OrderItemEntity line = d.getOrderItem();
    if (held <= EPS || line == null || line.getItemSize() == null) return;
    ItemEntity item = locked(line.getItemSize().getId()).orElse(null);
    if (item == null) return;
    move(item, held, 0);
    record(item, DISP_BACK, held, 0, null, "Dispatch deleted" + order(line), null);
  }

  /**
   * Brings what the dispatches of these order lines hold out of stock in line with what they owe,
   * moving only the difference. Any quantity over available stock is recorded as an unstocked
   * dispatch shortfall, so the physical stock balance never goes below zero.
   *
   * <p>{@code date} is the history date of the movement; null = the dispatch's own date when
   * taking out, today when giving back.
   */
  public void settleDispatches(Collection<Long> orderItemIds, LocalDate date) {
    if (orderItemIds == null) return;
    for (Long id : new LinkedHashSet<>(orderItemIds)) {
      if (id != null) settleLine(id, date);
    }
  }

  private void settleLine(Long orderItemId, LocalDate date) {
    OrderItemEntity line = orderItems.findById(orderItemId).orElse(null);
    if (line == null || line.getItemSize() == null) return;
    Long sizeId = line.getItemSize().getId();
    List<OrderDispatchEntity> rows = dispatches.findInOrderByOrderItemId(orderItemId);
    if (rows.stream().allMatch(r -> r.getStockKg() == null)) return; // nothing here draws
    ItemEntity item = locked(sizeId).orElse(null);
    if (item == null) return;
    double wpc = weightPerPc(item, null);
    if (wpc <= 0) return; // pieces cannot be turned into kg for this size

    double all = 0;
    double untracked = 0;
    double held = 0;
    double shortfall = 0;
    for (OrderDispatchEntity r : rows) {
      double kg = Math.max(0, orZero(r.getDispatchPcs())) * wpc;
      all += kg;
      if (r.getStockKg() == null) untracked += kg;
      else held += r.getStockKg();
      shortfall += orZero(r.getStockShortfallKg());
    }
    double covered = coveredByJobWork(orderItemId, sizeId);
    // Dispatches that do not draw are the older ones, so job work is counted against them first.
    double owed = Math.max(0, all - covered) - Math.max(0, untracked - covered);
    double more = owed - held - shortfall;
    if (Math.abs(more) < EPS) return;

    if (more > 0) {
      double have = Math.max(0, orZero(item.getItemKg()));
      double taken = Math.min(more, have);
      double unstocked = more - taken;
      // The latest dispatch that draws carries the extra.
      OrderDispatchEntity last = null;
      for (OrderDispatchEntity r : rows) if (r.getStockKg() != null) last = r;
      last.setStockKg(orZero(last.getStockKg()) + taken);
      last.setStockShortfallKg(orZero(last.getStockShortfallKg()) + unstocked);
      if (taken > EPS) move(item, -taken, 0);
      LocalDate on = date != null ? date : last.getDispatchDate();
      if (taken > EPS) record(item, DISPATCH, taken, 0, null, "Dispatched" + order(line), on);
    } else {
      double back = -more;
      double left = back;
      double stockBack = 0;
      for (int i = rows.size() - 1; i >= 0 && left > EPS; i--) {
        OrderDispatchEntity r = rows.get(i);
        double shortTake = Math.min(orZero(r.getStockShortfallKg()), left);
        if (shortTake > 0) {
          r.setStockShortfallKg(tidy(orZero(r.getStockShortfallKg()) - shortTake));
          left -= shortTake;
        }
        if (left <= EPS) continue;
        if (r.getStockKg() == null || r.getStockKg() <= 0) continue;
        double take = Math.min(r.getStockKg(), left);
        r.setStockKg(tidy(r.getStockKg() - take));
        left -= take;
        stockBack += take;
      }
      if (stockBack > EPS) {
        move(item, stockBack, 0);
        record(item, DISP_BACK, stockBack, 0, null, "Dispatch changed" + order(line), date);
      }
    }
    dispatches.saveAll(rows);
  }

  /**
   * Whether a dispatch on {@code date} came out of the stock that was counted: on or after 10 Nov
   * 2026, and after the size's last recount (or its first entry, if never recounted). On the day
   * of that entry, a dispatch typed after it counts; {@code createdAt} null means "being typed now".
   */
  public boolean drawsFromStock(ItemEntity item, LocalDate date, LocalDateTime createdAt) {
    if (date == null || date.isBefore(DISPATCH_STOCK_FROM)) return false;
    StockEntryEntity base =
        entries
            .findFirstByItem_IdAndEntryTypeOrderByEntryDateDescIdDesc(item.getId(), SET)
            .or(() -> entries.findFirstByItem_IdOrderByEntryDateAscIdAsc(item.getId()))
            .orElse(null);
    if (base == null || base.getEntryDate() == null) return true;
    if (date.isAfter(base.getEntryDate())) return true;
    if (date.isBefore(base.getEntryDate())) return false;
    return createdAt == null
        || base.getCreatedAt() == null
        || createdAt.isAfter(base.getCreatedAt());
  }

  /** Kg the chitthis of this line have already taken out of the size's stock. */
  private double coveredByJobWork(Long orderItemId, Long sizeId) {
    double kg = orZero(jobWorks.sumStockKgOfLine(orderItemId, sizeId));
    for (JobWorkRepository.MergedShare s : jobWorks.findMergedSharesOfLine(orderItemId, sizeId)) {
      double stock = orZero(s.getStockKg());
      double whole = orZero(s.getQtyKg());
      double share = orZero(s.getShareKg());
      kg += whole > 0 ? stock * Math.min(1, share / whole) : 0;
    }
    return kg;
  }

  private static String order(OrderItemEntity line) {
    if (line == null || line.getOrder() == null) return "";
    String party =
        line.getOrder().getParty() == null ? null : line.getOrder().getParty().getName();
    return ", order "
        + line.getOrder().getId()
        + (party == null || party.isBlank() ? "" : " (" + party.trim() + ")");
  }

  private static double orZero(Double v) {
    return v == null ? 0 : v;
  }

  private void putBack(JobWorkEntity jw, Long sizeId, String note) {
    double held = jw.getStockKg() == null ? 0 : jw.getStockKg();
    int heldPetis = jw.getStockPeti() == null ? 0 : jw.getStockPeti();
    jw.setStockKg(null);
    jw.setStockPeti(null);
    giveBack(sizeId, held, heldPetis, jw.getPetiWeightKg(), note);
  }

  private void giveBack(Long sizeId, double kg, int petis, Double petiWeightKg, String note) {
    if (sizeId == null || (kg <= 0 && petis <= 0)) return;
    ItemEntity item = locked(sizeId).orElse(null);
    if (item == null) return;
    move(item, kg, petis);
    record(item, JW_BACK, kg, petis, petiWeightKg, note, null);
  }

  /** Changes the stock row by a signed kg and peti amount; pcs always follow from the kg. */
  private void move(ItemEntity item, double dKg, int dPeti) {
    double totalKg = tidy((item.getItemKg() == null ? 0 : item.getItemKg()) + dKg);
    int totalPeti = Math.max(0, (item.getPetiCount() == null ? 0 : item.getPetiCount()) + dPeti);
    item.setItemKg(totalKg);
    item.setPetiCount(totalPeti);
    double wpc = weightPerPc(item, null);
    if (wpc > 0) item.setTotalPc(pcs(totalKg, wpc));
    else if (totalKg <= 0) item.setTotalPc(0d);
    items.save(item);
  }

  /** Writes a job work's or dispatch's movement into the history; magnitudes kept positive. */
  private void record(
      ItemEntity item,
      String type,
      double netKg,
      int petis,
      Double emptyPetiWeight,
      String note,
      LocalDate date) {
    double wpc = weightPerPc(item, null);
    StockEntryEntity e = new StockEntryEntity();
    e.setItem(item);
    e.setEntryType(type);
    e.setEntryUnit(StockEntryUnit.KG.name());
    e.setEntryDate(date == null ? LocalDate.now(IST) : date);
    e.setPetiCount(petis);
    e.setEmptyPetiWeight(emptyPetiWeight);
    e.setNetKg(round3(netKg));
    e.setWeightPerPc(wpc > 0 ? wpc : null);
    e.setPcs(pcs(netKg, wpc));
    e.setTotalPetiAfter(item.getPetiCount());
    e.setTotalKgAfter(item.getItemKg() == null ? 0 : item.getItemKg());
    e.setTotalPcAfter(item.getTotalPc() == null ? 0 : item.getTotalPc());
    e.setNote(note.length() > 255 ? note.substring(0, 255) : note);
    entries.save(e);
  }

  private Optional<ItemEntity> locked(Long sizeId) {
    return items.lockBySizeId(sizeId).stream().findFirst();
  }

  /** Net kg the chitthi sends out — what the job work itself calls its Qty Kg. */
  private static double sentKg(JobWorkEntity jw) {
    return jw.getQtyKg() == null ? 0 : Math.max(0, round3(jw.getQtyKg()));
  }

  /** Crates that leave with it. Drums are the plater's, not shelf petis, so they do not count. */
  private static int sentPetis(JobWorkEntity jw) {
    if (jw.getElementType() == ElementType.DRUM || jw.getElementCount() == null) return 0;
    return (int) Math.max(0, Math.round(jw.getElementCount()));
  }

  /** The stock's own weight per pc, else the one given, else the size's 1-pc weight. */
  private static double weightPerPc(ItemEntity item, Double fallback) {
    if (item.getWeightPerPc() != null && item.getWeightPerPc() > 0) return item.getWeightPerPc();
    if (fallback != null && fallback > 0) return fallback;
    Double ofSize = item.getSize() == null ? null : item.getSize().getPcsWeight();
    return ofSize != null && ofSize > 0 ? ofSize : 0;
  }

  private static String label(JobWorkEntity jw) {
    if (jw.getJobWorkLabel() != null && !jw.getJobWorkLabel().isBlank()) return jw.getJobWorkLabel();
    if (jw.getChitthiNo() != null && !jw.getChitthiNo().isBlank()) return jw.getChitthiNo();
    return jw.getId() == null ? "(new)" : "JW-" + jw.getId();
  }

  private static String party(JobWorkEntity jw) {
    String name = jw.getParty() == null ? null : jw.getParty().getName();
    return name == null || name.isBlank() ? "" : " (" + name.trim() + ")";
  }

  private static ItemEntity newItem(ItemBlueprintDataEntity size) {
    ItemEntity i = new ItemEntity();
    i.setSize(size);
    i.setItemKg(0d);
    i.setTotalPc(0d);
    i.setPetiCount(0);
    i.setLowStockWarning(0d);
    i.setStockStatus(StockStatus.IN_STOCK);
    return i;
  }

  /** Whole pieces in {@code kg}: kg / weight per pc, rounded down (with slack for float error). */
  static double pcs(double kg, double wpc) {
    return kg > 0 && wpc > 0 ? Math.floor(kg / wpc + 1e-7) : 0;
  }

  /**
   * A stock weight as it is kept: exact, but with float noise snapped back to the gram
   * (49.900000000000006 is 49.9) and never below zero. Weighed figures therefore stay at three
   * decimals, while a weight that came from a piece count keeps the fraction it needs.
   *
   * <p>A crumb under a gram can be left behind — weighed kg taken out of a stock that was entered
   * in pieces. It is kept on purpose: putting that same kg back (a job work deleted) must land on
   * the pieces there were before, and it would not if the crumb had been thrown away.
   */
  static double tidy(double v) {
    if (v < 1e-9) return 0;
    double gram = round3(v);
    return Math.abs(v - gram) < 1e-9 ? gram : v;
  }

  static double round3(double v) {
    return Math.round(v * 1000d) / 1000d;
  }

  /** A weight for a message: 3 decimals at most, no trailing zeros ("50", "12.5"). */
  private static String kg(double v) {
    BigDecimal d = BigDecimal.valueOf(round3(v)).stripTrailingZeros();
    return d.scale() < 0 ? d.setScale(0).toPlainString() : d.toPlainString();
  }

  private static String whole(Double v) {
    return String.valueOf(v == null ? 0 : Math.round(v));
  }

  private static String trim(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  private static ResponseStatusException bad(String msg) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
  }

  private static StockEntry toDomain(StockEntryEntity e) {
    return new StockEntry()
        .id(e.getId())
        .type(StockEntryType.valueOf(e.getEntryType()))
        // Rows from before units existed were all weighed by the peti.
        .unit(
            e.getEntryUnit() == null
                ? StockEntryUnit.PETI
                : StockEntryUnit.valueOf(e.getEntryUnit()))
        .entryDate(e.getEntryDate())
        .petiCount(e.getPetiCount())
        .grossKg(e.getGrossKg())
        .emptyPetiWeight(e.getEmptyPetiWeight())
        .netKg(e.getNetKg())
        .weightPerPc(e.getWeightPerPc())
        .pcs(e.getPcs())
        .totalPetiAfter(e.getTotalPetiAfter())
        .totalKgAfter(e.getTotalKgAfter())
        .totalPcAfter(e.getTotalPcAfter())
        .note(e.getNote())
        .createdAt(
            e.getCreatedAt() == null ? null : e.getCreatedAt().atZone(IST).toOffsetDateTime());
  }
}
