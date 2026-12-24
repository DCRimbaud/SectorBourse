/*
 * 职责：读取活动 Rust authority 的分红视图，并通过 ABI81 投影为玩家分红 UI DTO。
 * 输入输出：TradingSessionProvider 与玩家账户输出过滤、报价标注和排序后的视图。
 * 边界：读取不推进 runtime；支付只把 claimId 交给 Rust authority。
 * 失败语义：会话不匹配、runtime 缺失或原生读取/投影异常返回空；支付异常返回明确拒绝。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustCashTradingReadPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** 活动 Rust 分红 runtime 的玩家 UI 适配器。 */
final class StarsectorDividendUiProvider
    implements DividendUiProvider, DividendPaymentUiCommandPort {
  private static final Logger LOG = Logger.getLogger(StarsectorDividendUiProvider.class);
  private static final long FAILURE_LOG_INTERVAL_MILLIS = 30_000L;
  private static final String SETTLE_FAILED = "DIVIDEND_SETTLE_FAILED";

  private final TradingSessionProvider sessionProvider;
  private long lastFailureLogMillis;

  StarsectorDividendUiProvider(TradingSessionProvider sessionProvider) {
    this.sessionProvider = Objects.requireNonNull(sessionProvider, "sessionProvider");
  }

  @Override
  public Optional<DividendUiViewV1> read(
      String accountId, Set<String> quotedInstrumentIds, String activeScenario) {
    String checkedAccount = DividendUiProvider.requireText(accountId, "accountId");
    Set<String> quotes = immutableVisibleIdentifiers(quotedInstrumentIds);
    try {
      Optional<RustAuthoritativeCashSessionV1> cash = activeCashSession();
      if (!cash.isPresent()) {
        return Optional.empty();
      }
      Optional<LiveRuntimeDomainAdapterV1.DividendViewV1> source =
          cash.get().dividendView(activeScenario);
      if (!source.isPresent()) {
        return Optional.empty();
      }
      return Optional.of(
          StarsectorDividendUiViewProjectionV1.INSTANCE.project(
              source.get(), checkedAccount, quotes));
    } catch (RuntimeException | LinkageError failure) {
      logFailure("read", failure);
      return Optional.empty();
    }
  }

  @Override
  public DividendPaymentUiResultV1 settle(String claimId) {
    String checkedClaimId = DividendUiProvider.requireText(claimId, "claimId");
    try {
      Optional<RustAuthoritativeCashSessionV1> cash = activeCashSession();
      if (!cash.isPresent()) {
        return DividendPaymentUiResultV1.rejected(checkedClaimId, "NO_ACTIVE_RUNTIME");
      }
      LiveRuntimeDomainAdapterV1.DividendPaymentSettlementV1 result =
          cash.get().settleDividendPayment(checkedClaimId);
      if (!checkedClaimId.equals(result.claimId())) {
        return DividendPaymentUiResultV1.rejected(checkedClaimId, "CLAIM_ID_MISMATCH");
      }
      return DividendPaymentUiResultV1.settled(
          result.ledgerStatus() == LiveRuntimeDomainAdapterV1.DividendLedgerStatusV1.REPLAYED,
          checkedClaimId,
          result.observation().sequence(),
          result.paymentAmountMinorUnits());
    } catch (RuntimeException | LinkageError failure) {
      logFailure("settle", failure);
      return DividendPaymentUiResultV1.rejected(checkedClaimId, SETTLE_FAILED);
    }
  }

  private Optional<RustAuthoritativeCashSessionV1> activeCashSession() {
    Optional<? extends TradingRuntimeSessionV1> session = sessionProvider.read();
    if (!session.isPresent() || !(session.get() instanceof RustTradingRuntimeSessionV1)) {
      return Optional.empty();
    }
    RustCashTradingReadPortV1 readPort =
        ((RustTradingRuntimeSessionV1) session.get()).cashSession();
    return readPort instanceof RustAuthoritativeCashSessionV1
        ? Optional.of((RustAuthoritativeCashSessionV1) readPort)
        : Optional.empty();
  }

  private static Set<String> immutableVisibleIdentifiers(Set<String> values) {
    Objects.requireNonNull(values, "quotedInstrumentIds");
    Set<String> result = new TreeSet<String>();
    for (String value : values) {
      String checked = DividendUiProvider.requireText(value, "quotedInstrumentId");
      if (checked.length() > 128) {
        throw new IllegalArgumentException("quotedInstrumentId exceeds its limit");
      }
      result.add(checked);
    }
    return Collections.unmodifiableSet(result);
  }

  private void logFailure(String operation, Throwable failure) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    LOG.warn("[SXB][DIVIDEND][UI] " + operation + " failed closed.", failure);
  }
}
