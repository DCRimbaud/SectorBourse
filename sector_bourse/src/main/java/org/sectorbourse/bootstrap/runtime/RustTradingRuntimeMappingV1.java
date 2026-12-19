/*
 * 职责：把 Rust typed 账户读视图映射为 Java 终端账户、批次和成交展示对象。
 * 输入/输出：Rust 账户视图与同 tick clean mark 输出 CashAccountSnapshotV1、PositionLotV1 和成交摘要。
 * 不变量：账本元数据必须已物化，只允许 Stage 3 现金桶，批次成本闭包不得溢出。
 * 边界：纯映射，不调用 Rust、不读取市场、不修改账本，也不构造完整 fill 证据。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;

/** Rust typed 账户读视图到终端值对象的纯映射。 */
public final class RustTradingRuntimeMappingV1 {
  private RustTradingRuntimeMappingV1() {}

  /** 把 Rust 账户视图和同一已提交市场标记映射为现金账户快照。 */
  public static CashAccountSnapshotV1 mapAccount(
      CashTradingAccountReadViewV1 account,
      List<PositionLotV1> positions,
      Map<String, Price> cleanMarks) {
    Objects.requireNonNull(account, "account");
    Objects.requireNonNull(positions, "positions");
    Objects.requireNonNull(cleanMarks, "cleanMarks");
    if (account.cashRestrictedShort().isPositive()
        || account.cashSettlementHoldback().isPositive()
        || account.cashPayableReserve().isPositive()) {
      throw new IllegalStateException("Stage 3 does not materialize restricted cash buckets");
    }
    if (!account.ledgerVersion().isPresent() || !account.ledgerHash().isPresent()) {
      throw new IllegalStateException("Rust account ledger metadata is not materialized");
    }
    Money positionValue = Money.zero();
    try {
      for (PositionLotV1 lot : positions) {
        Price mark = cleanMarks.get(lot.instrumentId());
        if (mark == null) {
          throw new IllegalStateException(
              "committed clean mark is missing for " + lot.instrumentId());
        }
        long marketValue = Math.multiplyExact(mark.raw(), lot.signedQuantity());
        if (marketValue < 0L) {
          throw new IllegalStateException("cash position market value must be non-negative");
        }
        positionValue = positionValue.plus(Money.ofMinorUnits(marketValue));
      }
    } catch (ArithmeticException overflow) {
      throw new IllegalStateException("position carrying value overflow", overflow);
    }
    return new CashAccountSnapshotV1(
        account.accountId(),
        LedgerPartitionVersion.of(account.ledgerVersion().getAsLong()),
        account.ledgerHash().get(),
        account.cash(),
        account.cashFree(),
        account.orderReserved(),
        positionValue,
        account.cashFree());
  }

  /** 把 Rust 物化批次映射为 Java position lots。 */
  public static List<PositionLotV1> mapPositions(CashTradingAccountReadViewV1 account) {
    Objects.requireNonNull(account, "account");
    List<PositionLotV1> result = new ArrayList<PositionLotV1>();
    for (CashTradingAccountReadViewV1.PositionV1 position : account.positions()) {
      for (CashTradingAccountReadViewV1.LotV1 lot : position.lots()) {
        result.add(
            new PositionLotV1(
                lot.lotId(),
                lot.instrumentId(),
                lot.signedQuantityUnits(),
                lot.openedTick(),
                lot.costPerUnit(),
                lot.sourceFillId()));
      }
    }
    return Collections.unmodifiableList(result);
  }

  /** 把 Rust recentFills 摘要映射为终端成交视图。 */
  public static List<TradingFillViewV1> mapFills(CashTradingAccountReadViewV1 account) {
    Objects.requireNonNull(account, "account");
    List<TradingFillViewV1> result = new ArrayList<TradingFillViewV1>(account.recentFills().size());
    for (CashTradingAccountReadViewV1.FillV1 fill : account.recentFills()) {
      result.add(
          new TradingFillViewV1(
              fill.fillId(),
              account.accountId(),
              account.observation().generationId(),
              fill.orderId(),
              fill.instrumentId(),
              fill.side(),
              fill.gameDay(),
              fill.transactionTick(),
              fill.quantity(),
              fill.fillPrice(),
              fill.feeMinorUnits().isPresent()
                  ? Long.valueOf(fill.feeMinorUnits().getAsLong())
                  : null,
              fill.realizedPnlMinorUnits().isPresent()
                  ? Long.valueOf(fill.realizedPnlMinorUnits().getAsLong())
                  : null,
              fill.positionEffect(),
              "RUST_ABI_ACCOUNT_SNAPSHOT"));
    }
    return Collections.unmodifiableList(result);
  }

  /** 只把非终态订单映射为活动快照；终态订单必须走独立历史读取路径。 */
  public static List<OrderReadViewV1> mapActiveOrders(CashTradingOrderReadViewV1 orders) {
    return mapOrders(orders, false);
  }

  /** 只把终态订单映射为历史快照。 */
  public static List<OrderReadViewV1> mapTerminalOrders(CashTradingOrderReadViewV1 orders) {
    return mapOrders(orders, true);
  }

  private static List<OrderReadViewV1> mapOrders(
      CashTradingOrderReadViewV1 orders, boolean terminal) {
    Objects.requireNonNull(orders, "orders");
    List<OrderReadViewV1> active = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : orders.orderViews()) {
      if (view.order().status().isTerminal() == terminal) {
        active.add(view);
      }
    }
    return Collections.unmodifiableList(active);
  }
}
