// 投资组合估值快照：组合已提交现金桶、持仓批次、市场时钟、标价和未实现盈亏。
// 所有子证据必须共享代际与时点，估值哈希覆盖完整有序载荷；任何证据缺失都以结构化原因失败。
package org.sectorbourse.contracts.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 不可变的已提交账户投资组合估值。
 *
 * <p>现金保持为账本拥有的现金子账户总额。持仓成本和盯市价值是 分开的观察字段，未实现盈亏永远不会改变可提现现金。
 */
public final class PortfolioValuationSnapshotV1 {
  private static final Comparator<PortfolioPositionValuationV1> POSITION_ORDER =
      new Comparator<PortfolioPositionValuationV1>() {
        @Override
        public int compare(PortfolioPositionValuationV1 left, PortfolioPositionValuationV1 right) {
          return left.instrumentId().compareTo(right.instrumentId());
        }
      };

  private final String accountId;
  private final LedgerPartitionVersion ledgerVersion;
  private final String ledgerHash;
  private final long positionLotVersion;
  private final String positionLotPayloadHash;
  private final String marketClockHash;
  private final long asOfTick;
  private final long dayId;
  private final Money cash;
  private final Money cashFree;
  private final Money orderReserved;
  private final Money availableToWithdraw;
  private final Money positionCost;
  private final Money positionMarketValue;
  private final Money totalEquity;
  private final Money totalUnrealizedPnl;
  private final List<PortfolioPositionValuationV1> positions;
  private final String markPriceSetHash;
  private final String valuationHash;

  /**
   * 创建一份完整的已提交投资组合估值。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param ledgerVersion 已提交的账户分区版本
   * @param ledgerHash 已提交的账本哈希
   * @param positionLotVersion 已提交的持仓批次版本
   * @param positionLotPayloadHash 已提交的持仓批次载荷哈希
   * @param marketClockHash 已提交的聚合市场时钟证据哈希
   * @param asOfTick 共同的已提交盯市 tick
   * @param dayId 共同的已提交盯市日
   * @param cash 已提交的现金子账户总额
   * @param cashFree 已提交的可立即支用现金
   * @param orderReserved 已提交的订单预留现金
   * @param availableToWithdraw 已提交的可提现现金
   * @param positionCost 已提交的批次成本合计
   * @param positionMarketValue 盯市持仓价值合计
   * @param totalEquity 现金加盯市持仓价值
   * @param totalUnrealizedPnl 盯市价值减持仓成本
   * @param positions 按交易品种的已提交估值
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果聚合算术或排序不能闭合
   */
  public PortfolioValuationSnapshotV1(
      String accountId,
      LedgerPartitionVersion ledgerVersion,
      String ledgerHash,
      long positionLotVersion,
      String positionLotPayloadHash,
      String marketClockHash,
      long asOfTick,
      long dayId,
      Money cash,
      Money cashFree,
      Money orderReserved,
      Money availableToWithdraw,
      Money positionCost,
      Money positionMarketValue,
      Money totalEquity,
      Money totalUnrealizedPnl,
      List<PortfolioPositionValuationV1> positions) {
    this.accountId = AccountContractText.requireIdentifier(accountId, "accountId", 64);
    this.ledgerVersion = Objects.requireNonNull(ledgerVersion, "ledgerVersion");
    this.ledgerHash = AccountContractText.requireSha256(ledgerHash, "ledgerHash");
    if (positionLotVersion < 0L || asOfTick < 0L || dayId < 0L) {
      throw new IllegalArgumentException(
          "portfolio lot, tick, and day versions must be non-negative");
    }
    this.positionLotVersion = positionLotVersion;
    this.positionLotPayloadHash =
        AccountContractText.requireSha256(positionLotPayloadHash, "positionLotPayloadHash");
    this.marketClockHash = AccountContractText.requireSha256(marketClockHash, "marketClockHash");
    this.asOfTick = asOfTick;
    this.dayId = dayId;
    this.cash = nonNegative(cash, "cash");
    this.cashFree = nonNegative(cashFree, "cashFree");
    this.orderReserved = nonNegative(orderReserved, "orderReserved");
    this.availableToWithdraw = nonNegative(availableToWithdraw, "availableToWithdraw");
    if (!this.cash.equals(this.cashFree.plus(this.orderReserved))) {
      throw new IllegalArgumentException("cash must equal cashFree plus orderReserved");
    }
    if (this.availableToWithdraw.compareTo(this.cashFree) > 0) {
      throw new IllegalArgumentException("availableToWithdraw must not exceed cashFree");
    }
    this.positionCost = nonNegative(positionCost, "positionCost");
    this.positionMarketValue = nonNegative(positionMarketValue, "positionMarketValue");
    this.totalEquity = nonNegative(totalEquity, "totalEquity");
    this.totalUnrealizedPnl = Objects.requireNonNull(totalUnrealizedPnl, "totalUnrealizedPnl");
    Objects.requireNonNull(positions, "positions");
    List<PortfolioPositionValuationV1> copied =
        new ArrayList<PortfolioPositionValuationV1>(positions.size());
    Money cost = Money.zero();
    Money market = Money.zero();
    for (PortfolioPositionValuationV1 position : positions) {
      copied.add(Objects.requireNonNull(position, "position"));
      cost = cost.plus(position.costBasis());
      market = market.plus(position.marketValue());
    }
    Collections.sort(copied, POSITION_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).instrumentId().equals(copied.get(index).instrumentId())) {
        throw new IllegalArgumentException("portfolio positions must have unique instruments");
      }
    }
    this.positions = Collections.unmodifiableList(copied);
    if (!positionCost.equals(cost)
        || !positionMarketValue.equals(market)
        || !totalUnrealizedPnl.equals(market.minus(cost))
        || !totalEquity.equals(this.cash.plus(market))) {
      throw new IllegalArgumentException("portfolio aggregate valuation is not closed");
    }
    this.markPriceSetHash = computeMarkPriceSetHash();
    this.valuationHash = computeValuationHash();
  }

  /**
   * 返回账户标识。
   *
   * @return 可见 ASCII 账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回已提交的账本版本。
   *
   * @return 已提交的分区版本
   */
  public LedgerPartitionVersion ledgerVersion() {
    return ledgerVersion;
  }

  /**
   * 返回已提交的账本哈希。
   *
   * @return 小写 SHA-256 账本哈希
   */
  public String ledgerHash() {
    return ledgerHash;
  }

  /**
   * 返回已提交的持仓批次版本。
   *
   * @return 非负批次版本
   */
  public long positionLotVersion() {
    return positionLotVersion;
  }

  /**
   * 返回已提交的持仓批次载荷哈希。
   *
   * @return 小写 SHA-256 批次哈希
   */
  public String positionLotPayloadHash() {
    return positionLotPayloadHash;
  }

  /**
   * 返回已提交的聚合市场时钟证据哈希。
   *
   * @return 小写 SHA-256 市场时钟哈希
   */
  public String marketClockHash() {
    return marketClockHash;
  }

  /**
   * 返回共同的已提交盯市 tick。
   *
   * @return 非负盯市 tick
   */
  public long asOfTick() {
    return asOfTick;
  }

  /**
   * 返回共同的已提交盯市日。
   *
   * @return 非负盯市日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回已提交现金，包括订单预留现金。
   *
   * @return 非负现金总额
   */
  public Money cash() {
    return cash;
  }

  /**
   * 返回已提交的可立即支用现金。
   *
   * @return 非负可用现金
   */
  public Money cashFree() {
    return cashFree;
  }

  /**
   * 返回已提交的订单预留现金。
   *
   * @return 非负预留现金
   */
  public Money orderReserved() {
    return orderReserved;
  }

  /**
   * 返回已提交的可提现现金。
   *
   * @return 非负且不大于可用现金的可提现现金
   */
  public Money availableToWithdraw() {
    return availableToWithdraw;
  }

  /**
   * 返回已提交的批次成本合计。
   *
   * @return 非负成本
   */
  public Money positionCost() {
    return positionCost;
  }

  /**
   * 返回盯市持仓价值合计。
   *
   * @return 非负市值
   */
  public Money positionMarketValue() {
    return positionMarketValue;
  }

  /**
   * 返回现金加盯市持仓价值。
   *
   * @return 非负总权益
   */
  public Money totalEquity() {
    return totalEquity;
  }

  /**
   * 返回盯市价值减成本。
   *
   * @return 带符号的未实现盈亏
   */
  public Money totalUnrealizedPnl() {
    return totalUnrealizedPnl;
  }

  /**
   * 返回按交易品种标识排序的各品种估值。
   *
   * @return 不可变的有序估值列表
   */
  public List<PortfolioPositionValuationV1> positions() {
    return Collections.unmodifiableList(new ArrayList<PortfolioPositionValuationV1>(positions));
  }

  /**
   * 返回聚合盯市报价证据哈希。
   *
   * @return 小写 SHA-256 盯市集合哈希
   */
  public String markPriceSetHash() {
    return markPriceSetHash;
  }

  /**
   * 返回完整的估值证据哈希。
   *
   * @return 小写 SHA-256 估值哈希
   */
  public String valuationHash() {
    return valuationHash;
  }

  /** 计算按固定顺序绑定的标价证据集合哈希。 */
  private String computeMarkPriceSetHash() {
    MessageDigest digest = digest();
    update(digest, "PORTFOLIO_MARK_SET_V1");
    update(digest, marketClockHash);
    update(digest, Integer.toString(positions.size()));
    for (PortfolioPositionValuationV1 position : positions) {
      update(digest, position.instrumentId());
      update(digest, position.markQuoteHash());
    }
    return finish(digest);
  }

  /** 计算覆盖全部估值字段的证据哈希。 */
  private String computeValuationHash() {
    MessageDigest digest = digest();
    update(digest, "PORTFOLIO_VALUATION_V1");
    update(digest, accountId);
    update(digest, Long.toString(ledgerVersion.value()));
    update(digest, ledgerHash);
    update(digest, Long.toString(positionLotVersion));
    update(digest, positionLotPayloadHash);
    update(digest, marketClockHash);
    update(digest, Long.toString(asOfTick));
    update(digest, Long.toString(dayId));
    update(digest, Long.toString(cash.minorUnits()));
    update(digest, Long.toString(cashFree.minorUnits()));
    update(digest, Long.toString(orderReserved.minorUnits()));
    update(digest, Long.toString(availableToWithdraw.minorUnits()));
    update(digest, Long.toString(positionCost.minorUnits()));
    update(digest, Long.toString(positionMarketValue.minorUnits()));
    update(digest, Long.toString(totalEquity.minorUnits()));
    update(digest, Long.toString(totalUnrealizedPnl.minorUnits()));
    update(digest, markPriceSetHash);
    update(digest, Integer.toString(positions.size()));
    for (PortfolioPositionValuationV1 position : positions) {
      update(digest, position.instrumentId());
      update(digest, Long.toString(position.quantity().units()));
      update(digest, Long.toString(position.costBasis().minorUnits()));
      update(digest, Long.toString(position.markPrice().raw()));
      update(digest, Long.toString(position.marketValue().minorUnits()));
      update(digest, Long.toString(position.unrealizedPnl().minorUnits()));
      update(digest, position.markQuoteHash());
    }
    return finish(digest);
  }

  /** 创建 SHA-256 摘要器。 */
  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 追加一个带长度前缀的 UTF-8 值。 */
  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  /** 返回小写十六进制摘要。 */
  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    StringBuilder result = new StringBuilder(encoded.length * 2);
    for (byte value : encoded) {
      result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      result.append(Character.forDigit(value & 0x0f, 16));
    }
    return result.toString();
  }

  /** 要求金额非负。 */
  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
