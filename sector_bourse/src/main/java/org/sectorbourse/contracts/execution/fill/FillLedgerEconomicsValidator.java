// 成交上下文与已提交账本事务之间的精确经济闭环校验，无状态工具类。
// validate 校验账户、成交标识、tick、方向、TRADE_SETTLEMENT/COMMITTED 状态及 sourceEventId/sourceBusinessKey
// 围栏，并核对买卖两侧的过账集合。
// 买卖都允许最低手续费高于极小成交额；卖出净到账为负时，差额从可用现金借记。
// validateStageTwo 额外拒绝 CASH_RESERVED_ORDER 与 REALIZED_PNL 账户；validateStageThree 按持仓、预留现金与已实现盈亏逐项核对
// Stage 3 结算形态，卖出时盈亏由名义金额与账面成本之差决定。
// 持仓过账必须携带与成交一致的标的标识和数量，形态不符抛 IllegalArgumentException。

package org.sectorbourse.contracts.execution.fill;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.CashMath;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/** 成交上下文与已提交记录共享的精确账本经济闭环。 */
final class FillLedgerEconomicsValidator {
  private FillLedgerEconomicsValidator() {}

  /**
   * 校验账户、来源标识、方向、名义金额、费用以及完整的过账集合。
   *
   * @param accountId 预期的持有账户
   * @param fillId 预期的成交事件标识
   * @param tick 预期的执行 tick
   * @param side 预期的买入或卖出方向
   * @param quantity 已实现数量
   * @param price 已实现价格
   * @param fee 非负的结算费用
   * @param transaction 候选的交易-结算事务
   */
  static void validate(
      String accountId,
      String fillId,
      long tick,
      OrderSide side,
      Quantity quantity,
      Price price,
      Money fee,
      LedgerTransaction transaction) {
    String checkedAccount = FillContractText.requireIdentifier(accountId, "accountId", 64);
    String checkedFillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(quantity, "quantity");
    Objects.requireNonNull(price, "price");
    Objects.requireNonNull(fee, "fee");
    Objects.requireNonNull(transaction, "transaction");
    if (quantity.units() <= 0L) {
      throw new IllegalArgumentException("fill quantity must be positive");
    }
    if (tick < 0L || fee.isNegative()) {
      throw new IllegalArgumentException("fill tick and fee must be non-negative");
    }
    if (!checkedAccount.equals(transaction.accountId())
        || transaction.kind() != LedgerTransactionKind.TRADE_SETTLEMENT
        || transaction.status() != LedgerStatus.COMMITTED
        || transaction.tick() != tick
        || !transaction.sourceEventId().isPresent()
        || !checkedFillId.equals(transaction.sourceEventId().get())
        || !transaction.sourceBusinessKey().isPresent()
        || !("sector_bourse.fill/" + checkedFillId).equals(transaction.sourceBusinessKey().get())) {
      throw new IllegalArgumentException("ledger fill identity is not closed");
    }

    Money notional = CashMath.priceTimesQuantity(price, quantity);
    List<LedgerPosting> expected = new ArrayList<LedgerPosting>();
    if (side == OrderSide.BUY) {
      expected.add(LedgerPosting.debit(AccountCode.LONG_POSITION, notional));
      if (fee.isPositive()) {
        expected.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      expected.add(LedgerPosting.credit(AccountCode.CASH_FREE, notional.plus(fee)));
    } else {
      Money cashDebit = notional.minus(fee);
      if (cashDebit.isPositive()) {
        expected.add(LedgerPosting.debit(AccountCode.CASH_FREE, cashDebit));
      } else if (cashDebit.isNegative()) {
        expected.add(LedgerPosting.credit(AccountCode.CASH_FREE, cashDebit.negated()));
      }
      if (fee.isPositive()) {
        expected.add(LedgerPosting.debit(AccountCode.FEE_EXPENSE, fee));
      }
      expected.add(LedgerPosting.credit(AccountCode.LONG_POSITION, notional));
    }
    Collections.sort(expected);
    if (!expected.equals(transaction.postings())
        && !matchesStageThreeSettlement(side, quantity, notional, fee, transaction.postings())) {
      throw new IllegalArgumentException(
          "ledger postings do not match the realized fill economics");
    }
  }

  /** 校验精确的 Stage 2 结算形态，并拒绝仅限 Stage 3 的账户。 */
  static void validateStageTwo(
      String accountId,
      String fillId,
      long tick,
      OrderSide side,
      Quantity quantity,
      Price price,
      Money fee,
      LedgerTransaction transaction) {
    validate(accountId, fillId, tick, side, quantity, price, fee, transaction);
    for (LedgerPosting posting : transaction.postings()) {
      if (posting.accountCode() == AccountCode.CASH_RESERVED_ORDER
          || posting.accountCode() == AccountCode.REALIZED_PNL) {
        throw new IllegalArgumentException("Stage 2 fill cannot use Stage 3 settlement accounts");
      }
    }
  }

  /** 对照已提交的批次证据校验精确的 Stage 3 结算形态。 */
  static void validateStageThree(
      String accountId,
      String fillId,
      long tick,
      OrderSide side,
      Quantity quantity,
      Price price,
      Money fee,
      LedgerTransaction transaction,
      String instrumentId,
      Money carryingAmount) {
    validate(accountId, fillId, tick, side, quantity, price, fee, transaction);
    Money notional = CashMath.priceTimesQuantity(price, quantity);
    Money feeDebit = Money.zero();
    Money cashFreeDebit = Money.zero();
    Money cashFreeCredit = Money.zero();
    Money cashReservedCredit = Money.zero();
    Money positionDebit = Money.zero();
    Money positionCredit = Money.zero();
    Money realizedPnlDebit = Money.zero();
    Money realizedPnlCredit = Money.zero();
    for (LedgerPosting posting : transaction.postings()) {
      switch (posting.accountCode()) {
        case LONG_POSITION:
          if (!validPositionPosting(posting, quantity, instrumentId)) {
            throw new IllegalArgumentException(
                "position posting instrument or quantity is invalid");
          }
          positionDebit = positionDebit.plus(posting.debit());
          positionCredit = positionCredit.plus(posting.credit());
          break;
        case FEE_EXPENSE:
          if (posting.credit().isPositive()) {
            throw new IllegalArgumentException("fee posting must be a debit");
          }
          feeDebit = feeDebit.plus(posting.debit());
          break;
        case CASH_FREE:
          cashFreeDebit = cashFreeDebit.plus(posting.debit());
          cashFreeCredit = cashFreeCredit.plus(posting.credit());
          break;
        case CASH_RESERVED_ORDER:
          if (posting.debit().isPositive()) {
            throw new IllegalArgumentException("reserved cash posting must be a credit");
          }
          cashReservedCredit = cashReservedCredit.plus(posting.credit());
          break;
        case REALIZED_PNL:
          realizedPnlDebit = realizedPnlDebit.plus(posting.debit());
          realizedPnlCredit = realizedPnlCredit.plus(posting.credit());
          break;
        default:
          throw new IllegalArgumentException("unexpected Stage 3 settlement posting");
      }
    }
    if (!feeDebit.equals(fee)) {
      throw new IllegalArgumentException("Stage 3 fee is inconsistent");
    }
    if (side == OrderSide.BUY) {
      if (!positionDebit.equals(notional)
          || !positionCredit.isZero()
          || !cashReservedCredit.isPositive()
          || !realizedPnlDebit.isZero()
          || !realizedPnlCredit.isZero()
          || !cashReservedCredit.minus(cashFreeDebit).equals(notional.plus(fee))) {
        throw new IllegalArgumentException("Stage 3 buy postings are inconsistent");
      }
      return;
    }
    Money expectedPnlDebit =
        carryingAmount.compareTo(notional) > 0 ? carryingAmount.minus(notional) : Money.zero();
    Money expectedPnlCredit =
        notional.compareTo(carryingAmount) > 0 ? notional.minus(carryingAmount) : Money.zero();
    Money expectedNetCash = notional.minus(fee);
    Money expectedCashDebit = expectedNetCash.isPositive() ? expectedNetCash : Money.zero();
    Money expectedCashCredit =
        expectedNetCash.isNegative() ? expectedNetCash.negated() : Money.zero();
    if (!positionDebit.isZero()
        || !positionCredit.equals(carryingAmount)
        || !cashFreeDebit.equals(expectedCashDebit)
        || !cashFreeCredit.equals(expectedCashCredit)
        || !cashReservedCredit.isZero()
        || !realizedPnlDebit.equals(expectedPnlDebit)
        || !realizedPnlCredit.equals(expectedPnlCredit)) {
      throw new IllegalArgumentException("Stage 3 sell postings are inconsistent");
    }
  }

  /** 接受具备预留感知的 Stage 3 结算形态，且不削弱标识围栏。 */
  private static boolean matchesStageThreeSettlement(
      OrderSide side, Quantity quantity, Money notional, Money fee, List<LedgerPosting> postings) {
    Money feeDebit = Money.zero();
    Money cashFreeDebit = Money.zero();
    Money cashFreeCredit = Money.zero();
    Money cashReservedCredit = Money.zero();
    Money positionDebit = Money.zero();
    Money positionCredit = Money.zero();
    Money realizedPnlDebit = Money.zero();
    Money realizedPnlCredit = Money.zero();
    for (LedgerPosting posting : postings) {
      switch (posting.accountCode()) {
        case LONG_POSITION:
          if (!validPositionPosting(posting, quantity)) {
            return false;
          }
          positionDebit = positionDebit.plus(posting.debit());
          positionCredit = positionCredit.plus(posting.credit());
          break;
        case FEE_EXPENSE:
          if (posting.credit().isPositive()) {
            return false;
          }
          feeDebit = feeDebit.plus(posting.debit());
          break;
        case CASH_FREE:
          cashFreeDebit = cashFreeDebit.plus(posting.debit());
          cashFreeCredit = cashFreeCredit.plus(posting.credit());
          break;
        case CASH_RESERVED_ORDER:
          if (posting.debit().isPositive()) {
            return false;
          }
          cashReservedCredit = cashReservedCredit.plus(posting.credit());
          break;
        case REALIZED_PNL:
          realizedPnlDebit = realizedPnlDebit.plus(posting.debit());
          realizedPnlCredit = realizedPnlCredit.plus(posting.credit());
          break;
        default:
          return false;
      }
    }
    if (!feeDebit.equals(fee)) {
      return false;
    }
    if (!realizedPnlDebit.isZero() && !realizedPnlCredit.isZero()) {
      return false;
    }
    if (side == OrderSide.BUY) {
      return positionDebit.equals(notional)
          && positionCredit.isZero()
          && cashReservedCredit.isPositive()
          && cashFreeCredit.isZero()
          && realizedPnlDebit.isZero()
          && realizedPnlCredit.isZero()
          && cashReservedCredit.minus(cashFreeDebit).equals(notional.plus(fee));
    }
    Money expectedNetCash = notional.minus(fee);
    Money expectedCashDebit = expectedNetCash.isPositive() ? expectedNetCash : Money.zero();
    Money expectedCashCredit =
        expectedNetCash.isNegative() ? expectedNetCash.negated() : Money.zero();
    return positionDebit.isZero()
        && positionCredit.isPositive()
        && cashReservedCredit.isZero()
        && cashFreeCredit.equals(expectedCashCredit)
        && cashFreeDebit.equals(expectedCashDebit);
  }

  /** 要求 stage-three 持仓元数据描述已实现的成交数量。 */
  private static boolean validPositionPosting(
      LedgerPosting posting, Quantity quantity, String instrumentId) {
    if (!posting.instrumentId().isPresent()
        || !posting.quantity().isPresent()
        || !posting.instrumentId().get().equals(instrumentId)) {
      return false;
    }
    return posting.quantity().getAsLong() == quantity.units();
  }

  /** 要求 Stage 3 持仓过账描述已实现的成交数量。 */
  private static boolean validPositionPosting(LedgerPosting posting, Quantity quantity) {
    return posting.instrumentId().isPresent()
        && posting.quantity().isPresent()
        && posting.quantity().getAsLong() == quantity.units();
  }
}
