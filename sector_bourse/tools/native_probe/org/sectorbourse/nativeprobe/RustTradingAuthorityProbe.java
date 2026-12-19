/*
 * 职责：使用真实 DLL 验证 Java 市场投影、Rust 权威会话和 tick 同步的生产组合路径。
 * 边界：不启动 Starsector，不写正式存档；只使用可丢弃内存运行时验证 typed 命令和账户读回。
 * 风险：该探针证明生产桥能运行，不证明真实 Campaign Save、UI 线程或跨 Mod 行为。
 */
package org.sectorbourse.nativeprobe;

import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.RustWalletLedgerPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.persistence.memory.RustLiveHistoryPartCodec;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletPort;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletSagaJournal;
import org.sectorbourse.modules.accounting.wallet.WalletSagaService;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;

/** Rust 生产权威组合的最小本机探针。 */
public final class RustTradingAuthorityProbe {
  private static final String ACCOUNT_ID = "acct-beta";
  private static final String INSTRUMENT_ID = "equity:bbb";
  private static final GenerationId GENERATION = GenerationId.of(1L);

  private RustTradingAuthorityProbe() {}

  /**
   * 运行 Java 市场源到 Rust 权威的一条完整 tick 路径。
   *
   * @return 稳定探针摘要
   */
  public static String run() {
    validateStockOnlyTick();
    CoreSessionRuntime marketSource = LiveRuntimeParityProbe.createJavaRuntime();
    RustTradingAuthorityV1 authority = null;
    try {
      try {
        authority = RustTradingAuthorityV1.initialize(marketSource, ACCOUNT_ID);
      } catch (LiveRuntimeClientException failure) {
        throw new IllegalStateException(
            "production authority initialize failed: "
                + failure.diagnosticCode()
                + " diagnostic="
                + failure.diagnostic().orElse(""),
            failure);
      }
      requireSame(0L, authority.observation().tick());
      authority.initializeStage5FundRuntime("probe-fund-runtime-v1");
      OrderResultV1 submitted = authority.submit(marketBuy());
      if (submitted.status()
          != org.sectorbourse.contracts.order.OrderCommandStatusV1.ACCEPTED) {
        throw new IllegalStateException("Rust authority rejected probe market order");
      }
      if (!marketSource.advanceToNextExecutionTick()) {
        throw new IllegalStateException("Java market source did not advance one probe tick");
      }
      try {
        authority.afterJavaMarketAdvanced();
      } catch (LiveRuntimeClientException failure) {
        throw new IllegalStateException(
            "production authority tick failed: "
                + failure.diagnosticCode()
                + " diagnostic="
                + failure.diagnostic().orElse(""),
            failure);
      }
      requireSame(1L, authority.observation().tick());
      authority.afterJavaMarketAdvanced();
      requireSame(1L, authority.observation().tick());
      CashTradingAccountReadViewV1 account = authority.cashSession().readAccount(ACCOUNT_ID);
      if (account.positions().isEmpty()) {
        throw new IllegalStateException("Rust authority did not materialize a filled position");
      }
      String snapshot = authority.canonicalSnapshotJson();
      authority.close();
      authority = RustTradingAuthorityV1.restore(marketSource, ACCOUNT_ID, snapshot);
      CashTradingAccountReadViewV1 restoredAccount =
          authority.cashSession().readAccount(ACCOUNT_ID);
      if (restoredAccount.positions().size() != account.positions().size()) {
        throw new IllegalStateException("Rust authority restore lost a filled position");
      }
      CashTradingAccountReadViewV1 deposited;
      try {
        InMemoryWalletPort externalWallet =
            new InMemoryWalletPort(
                java.util.Collections.singletonMap(ACCOUNT_ID, Money.ofCredits(1_000L)));
        InMemoryWalletSagaJournal walletJournal = new InMemoryWalletSagaJournal();
        WalletSagaService walletSaga =
            new WalletSagaService(
                externalWallet,
                walletJournal,
                new RustWalletLedgerPortV1(authority.cashSession()),
                ignored -> Money.zero(),
                ACCOUNT_ID);
        WalletSagaResult walletResult =
            walletSaga.execute(
                WalletSagaCommand.deposit(
                    "production-wallet-deposit",
                    ACCOUNT_ID,
                    Money.ofCredits(25L),
                    1L));
        if (walletResult.outcome() != WalletSagaOutcome.COMPLETED) {
          throw new IllegalStateException(
              "Rust wallet saga did not complete: "
                  + walletResult.diagnosticCode().orElse("no diagnostic"));
        }
        String transactionId =
            walletResult
                .intent()
                .orElseThrow(() -> new IllegalStateException("wallet intent is missing"))
                .depositTransactionId();
        if (!new RustWalletLedgerPortV1(authority.cashSession())
            .hasCommittedTransaction(ACCOUNT_ID, transactionId)) {
          throw new IllegalStateException(
              "Rust wallet ledger did not expose committed transaction");
        }
        deposited = authority.cashSession().readAccount(ACCOUNT_ID);
        long expectedCash =
            restoredAccount.cashFree().minorUnits() + Money.ofCredits(25L).minorUnits();
        if (deposited.cashFree().minorUnits() != expectedCash) {
          throw new IllegalStateException("Rust wallet deposit did not update cash");
        }
        WalletSagaResult withdrawal =
            walletSaga.execute(
                WalletSagaCommand.withdraw(
                    "production-wallet-withdraw",
                    ACCOUNT_ID,
                    Money.ofCredits(5L),
                    1L));
        if (withdrawal.outcome() != WalletSagaOutcome.COMPLETED) {
          throw new IllegalStateException(
              "Rust wallet withdrawal did not complete: "
                  + withdrawal.diagnosticCode().orElse("no diagnostic"));
        }
        deposited = authority.cashSession().readAccount(ACCOUNT_ID);
        long finalCash =
            restoredAccount.cashFree().minorUnits() + Money.ofCredits(20L).minorUnits();
        if (deposited.cashFree().minorUnits() != finalCash) {
          throw new IllegalStateException("Rust wallet withdrawal did not update cash");
        }
      } catch (WalletSagaPortException failure) {
        throw new IllegalStateException("Rust wallet ledger probe failed", failure);
      }
      Price terminationPrice =
          marketSource
              .currentMarketState(INSTRUMENT_ID)
              .orElseThrow(
                  () -> new IllegalStateException("Rust authority market quote is unavailable"))
              .snapshot()
              .ask();
      TerminationSettlementCommandV1 termination =
          new TerminationSettlementCommandV1(
              "authority-probe-termination",
              ACCOUNT_ID,
              "company-probe",
              INSTRUMENT_ID,
              "authority-probe-plan",
              "authority-probe-quote",
              repeat('a'),
              repeat('b'),
              repeat('c'),
              GENERATION,
              authority.observation().dayId(),
              authority.observation().tick());
      String auditBatchIdentityHash = repeat('d');
      long preTerminationSequence = authority.cashSession().observation().sequence();
      org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1
              .TerminationSettlementReceiptV1
          terminationReceipt =
              authority
                  .cashSession()
                  .settleTermination(
                      termination,
                      auditBatchIdentityHash,
                      terminationPrice,
                      RatePpm.ofUnitInterval(100L),
                      Money.zero(),
                      RateBps.ofMinorUnits(0L),
                      preTerminationSequence);
      if (terminationReceipt.status()
              != org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1
                  .MutationStatusV1.APPLIED
          || terminationReceipt.settledQuantity() <= 0L
          || !terminationReceipt.beforePositionVersion().isPresent()
          || !terminationReceipt.afterPositionVersion().isPresent()
          || terminatedInstrumentPosition(authority, INSTRUMENT_ID) != 0L) {
        throw new IllegalStateException("Rust termination settlement did not clear position");
      }
      String terminatedSnapshot = authority.canonicalSnapshotJson();
      String historyPart = RustLiveHistoryPartCodec.encode(terminatedSnapshot);
      String restoredSnapshot = RustLiveHistoryPartCodec.decodeOptional(historyPart);
      if (restoredSnapshot == null) {
        throw new IllegalStateException("termination HISTORY wrapper did not preserve live authority");
      }
      authority.close();
      authority = RustTradingAuthorityV1.restore(marketSource, ACCOUNT_ID, restoredSnapshot);
      long replayBaseSequence = authority.cashSession().observation().sequence();
      executeDeposit(authority, Money.ofCredits(1L), "authority-probe-post-restore");
      org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1
              .TerminationReceiptViewV1
          readByKey =
              authority
                  .cashSession()
                  .terminationReceiptByIdempotencyKey(
                      ACCOUNT_ID, "authority-probe-termination", replayBaseSequence)
                  .orElseThrow(
                      () ->
                          new IllegalStateException(
                              "persisted termination receipt is missing by idempotency key"));
      org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1
              .TerminationReceiptViewV1
          readByTransaction =
              authority
                  .cashSession()
                  .terminationReceiptByTransactionId(
                      ACCOUNT_ID, terminationReceipt.transactionId())
                  .orElseThrow(
                      () ->
                          new IllegalStateException(
                              "persisted termination receipt is missing by transaction id"));
      if (!readByKey.transactionId().equals(terminationReceipt.transactionId())
          || !readByTransaction.transactionId().equals(terminationReceipt.transactionId())
          || !readByKey.auditBatchIdentityHash().equals(auditBatchIdentityHash)) {
        throw new IllegalStateException("persisted termination receipt lookup is inconsistent");
      }
      org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1
              .TerminationSettlementReceiptV1
          replayedTermination =
              authority
                  .cashSession()
                  .settleTermination(
                      termination,
                      auditBatchIdentityHash,
                      terminationPrice,
                      RatePpm.ofUnitInterval(100L),
                      Money.zero(),
                      RateBps.ofMinorUnits(0L),
                      replayBaseSequence);
      if (!replayedTermination.replayed()
          || authority.cashSession().observation().sequence() <= replayBaseSequence
          || !replayedTermination
              .transactionId()
              .equals(terminationReceipt.transactionId())
          || !replayedTermination
              .beforePositionHash()
              .equals(terminationReceipt.beforePositionHash())
          || !replayedTermination
              .afterPositionHash()
              .equals(terminationReceipt.afterPositionHash())) {
        throw new IllegalStateException("Rust termination settlement replay was not identical");
      }
      return "RUST_AUTHORITY_PRODUCTION_PATH=PASS account="
          + deposited.accountId()
          + " positions="
          + deposited.positions().size()
          + " termination="
          + terminationReceipt.status()
          + "/"
          + replayedTermination.status()
          + " receiptLookup=PASS"
          + " stockOnlyTick=PASS"
          + " tick="
          + authority.observation().tick();
    } finally {
      if (authority != null) {
        authority.close();
      }
      marketSource.close();
    }
  }

  private static void validateStockOnlyTick() {
    CoreSessionRuntime marketSource = LiveRuntimeParityProbe.createJavaRuntime();
    RustTradingAuthorityV1 authority = null;
    try {
      authority = RustTradingAuthorityV1.initialize(marketSource, ACCOUNT_ID);
      if (!marketSource.advanceToNextExecutionTick()) {
        throw new IllegalStateException("stock-only Java market did not advance");
      }
      authority.afterJavaMarketAdvanced();
      requireSame(1L, authority.observation().tick());
    } finally {
      if (authority != null) {
        authority.close();
      }
      marketSource.close();
    }
  }

  private static OrderSubmissionCommandV1 marketBuy() {
    return new OrderSubmissionCommandV1(
        ACCOUNT_ID,
        INSTRUMENT_ID,
        OrderType.MARKET,
        OrderSide.BUY,
        Quantity.ofUnits(1L),
        null,
        null,
        null,
        TimeInForce.GTC,
        GENERATION,
        "authority-probe-market-buy",
        0L);
  }

  private static void executeDeposit(
      RustTradingAuthorityV1 authority, Money amount, String commandId) {
    InMemoryWalletPort externalWallet =
        new InMemoryWalletPort(
            java.util.Collections.singletonMap(ACCOUNT_ID, Money.ofCredits(1_000L)));
    WalletSagaService walletSaga =
        new WalletSagaService(
            externalWallet,
            new InMemoryWalletSagaJournal(),
            new RustWalletLedgerPortV1(authority.cashSession()),
            ignored -> Money.zero(),
            ACCOUNT_ID);
    WalletSagaResult result =
        walletSaga.execute(
            WalletSagaCommand.deposit(
                commandId, ACCOUNT_ID, amount, authority.observation().tick()));
    if (result.outcome() != WalletSagaOutcome.COMPLETED) {
      throw new IllegalStateException(
          "Rust sequence-advancing deposit failed: "
              + result.diagnosticCode().orElse("no diagnostic"));
    }
  }

  private static void requireSame(long expected, long actual) {
    if (!Objects.equals(Long.valueOf(expected), Long.valueOf(actual))) {
      throw new IllegalStateException(
          "Rust authority tick differs: expected=" + expected + " actual=" + actual);
    }
  }

  private static long terminatedInstrumentPosition(
      RustTradingAuthorityV1 authority, String instrumentId) {
    long units = 0L;
    for (CashTradingAccountReadViewV1.PositionV1 position :
        authority.cashSession().readAccount(ACCOUNT_ID).positions()) {
      if (instrumentId.equals(position.instrumentId())) {
        units = Math.addExact(units, position.quantity().units());
      }
    }
    return units;
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
