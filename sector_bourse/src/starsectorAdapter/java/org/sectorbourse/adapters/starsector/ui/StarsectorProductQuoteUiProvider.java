/*
 * 职责：把活动 Rust authority 已提交商品报价映射为 UI 窄端口视图。
 * 输入/输出：TradingSessionProvider 输出可选 ProductQuoteUiProvider 视图。
 * 边界：只调用 owner-thread 只读报价端口；native DTO 和类检查封装在本适配器内。
 * 失败语义：会话类型不匹配、运行时空或原生读取异常均返回空，不构造伪报价。
 * 最近修改：2026-12-08 23:56:00 +08:00
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustCashTradingReadPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** 从活动 Rust bound session 读取商品报价的 UI 适配器。 */
final class StarsectorProductQuoteUiProvider implements ProductQuoteUiProvider {
  private static final Logger LOG = Logger.getLogger(StarsectorProductQuoteUiProvider.class);
  private static final long FAILURE_LOG_INTERVAL_MILLIS = 30_000L;

  private final TradingSessionProvider sessionProvider;
  private long lastFailureLogMillis;

  StarsectorProductQuoteUiProvider(TradingSessionProvider sessionProvider) {
    this.sessionProvider = Objects.requireNonNull(sessionProvider, "sessionProvider");
  }

  @Override
  public Optional<ProductQuoteUiViewV1> read(ProductQuoteKeyV1 selected, int historyDays) {
    if (historyDays < 0 || historyDays > MAX_HISTORY_DAYS) {
      throw new IllegalArgumentException("historyDays is outside the supported range");
    }
    if (selected == null && historyDays != 0) {
      throw new IllegalArgumentException("historyDays requires a selected commodity");
    }
    try {
      Optional<? extends TradingRuntimeSessionV1> session = sessionProvider.read();
      if (!session.isPresent() || !(session.get() instanceof RustTradingRuntimeSessionV1)) {
        return Optional.empty();
      }
      RustCashTradingReadPortV1 readPort =
          ((RustTradingRuntimeSessionV1) session.get()).cashSession();
      if (!(readPort instanceof RustAuthoritativeCashSessionV1)) {
        return Optional.empty();
      }
      RustAuthoritativeCashSessionV1 cash = (RustAuthoritativeCashSessionV1) readPort;
      Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> allQuotes = cash.productQuotes();
      if (!allQuotes.isPresent()) {
        return Optional.empty();
      }
      List<LiveRuntimeDomainAdapterV1.CommodityDailyBarViewV1> history = Collections.emptyList();
      if (selected != null && historyDays > 0) {
        Optional<LiveRuntimeDomainAdapterV1.ProductQuotesViewV1> selectedHistory =
            cash.productQuoteHistory(selected.sourceModId(), selected.commodityId(), historyDays);
        if (!selectedHistory.isPresent()
            || selectedHistory.get().observation().sequence()
                != allQuotes.get().observation().sequence()) {
          return Optional.empty();
        }
        history = selectedHistory.get().history();
      }
      return Optional.of(map(allQuotes.get(), history));
    } catch (RuntimeException | LinkageError failure) {
      logFailure(failure);
      return Optional.empty();
    }
  }

  private void logFailure(Throwable failure) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    LOG.warn("[SXB][PRODUCT][UI] Commodity quote read failed closed.", failure);
  }

  private static ProductQuoteUiViewV1 map(
      LiveRuntimeDomainAdapterV1.ProductQuotesViewV1 source,
      List<LiveRuntimeDomainAdapterV1.CommodityDailyBarViewV1> historySource) {
    List<ProductQuoteV1> quotes = new ArrayList<ProductQuoteV1>(source.quotes().size());
    for (LiveRuntimeDomainAdapterV1.CommodityQuoteViewV1 quote : source.quotes()) {
      quotes.add(
          new ProductQuoteV1(
              quote.sourceModId(),
              quote.commodityId(),
              quote.gameDay(),
              quote.tick(),
              optionalRaw(quote.bidRaw()),
              optionalRaw(quote.askRaw()),
              quote.midRaw(),
              quote.supplyUnits(),
              quote.demandUnits(),
              quote.marketCount()));
    }
    List<ProductDailyBarV1> history = new ArrayList<ProductDailyBarV1>(historySource.size());
    for (LiveRuntimeDomainAdapterV1.CommodityDailyBarViewV1 bar : historySource) {
      history.add(
          new ProductDailyBarV1(
              bar.gameDay(),
              bar.openRaw(),
              bar.highRaw(),
              bar.lowRaw(),
              bar.closeRaw(),
              bar.firstTick(),
              bar.lastTick(),
              bar.observationCount()));
    }
    return new ProductQuoteUiViewV1(source.observation().sequence(), quotes, history);
  }

  private static OptionalLong optionalRaw(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }
}
