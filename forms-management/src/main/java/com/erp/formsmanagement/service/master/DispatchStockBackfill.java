package com.erp.formsmanagement.service.master;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Once the app is up, makes the dispatches entered since 10 Nov 2026 take their stock (see
 * {@link StockEntryService#backfillDispatches}). It runs a single time: a row in data_fix_run marks
 * it done, in the same transaction, so a failed run leaves nothing behind and is tried again on
 * the next start.
 */
@Slf4j
@Component
public class DispatchStockBackfill {

  private final StockEntryService stock;

  public DispatchStockBackfill(StockEntryService stock) {
    this.stock = stock;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void run() {
    try {
      int lines = stock.backfillDispatches();
      if (lines >= 0) {
        log.info("Dispatch stock backfill: settled {} order line(s) dispatched since 10 Nov", lines);
      }
    } catch (RuntimeException e) {
      log.error("Dispatch stock backfill failed; it will be tried again on the next start", e);
    }
  }
}
