// 会话运行时恢复日志中的单条不可变已接受命令，私有构造配合静态工厂创建。
// 不变式：按 kind 恰好存在一个命令或市场推进/日转换载荷，其余字段必须为 null；
// 被拒绝与幂等重放命令被有意排除，因其不改变已提交状态。
// ADVANCE_MARKET_TICK 区分全市场、定向品种与仅节拍三种范围，节拍与日期均非负；
// OPEN_MARKET_DAY 必须携带 64 位小写十六进制的开盘包哈希，CLOSE_MARKET_DAY 不得携带任何推进或开盘载荷。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;

/**
 * 会话运行时恢复日志中的一条不可变已接受命令。
 *
 * <p>根据 {@link #kind()}，恰好存在一个命令或市场推进访问器。 被拒绝和幂等重放命令被有意排除，因为它们不会变更 已提交的运行时状态。
 */
public final class SessionRuntimeRestoreJournalEntryV1 {
  private final SessionRuntimeRestoreJournalEntryKindV1 kind;
  private final OrderSubmissionCommandV1 submissionCommand;
  private final OrderCancelCommandV1 cancellationCommand;
  private final CashTradingTickCommandV1 processingCommand;
  private final Long marketAdvanceTick;
  private final String marketAdvanceInstrumentId;
  private final boolean marketAdvanceAll;
  private final Long marketDayId;
  private final String marketDayOpenBundleHash;

  private SessionRuntimeRestoreJournalEntryV1(
      SessionRuntimeRestoreJournalEntryKindV1 kind,
      OrderSubmissionCommandV1 submissionCommand,
      OrderCancelCommandV1 cancellationCommand,
      CashTradingTickCommandV1 processingCommand,
      Long marketAdvanceTick,
      String marketAdvanceInstrumentId,
      boolean marketAdvanceAll,
      Long marketDayId,
      String marketDayOpenBundleHash) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.submissionCommand = submissionCommand;
    this.cancellationCommand = cancellationCommand;
    this.processingCommand = processingCommand;
    this.marketAdvanceTick = marketAdvanceTick;
    this.marketAdvanceInstrumentId =
        marketAdvanceInstrumentId == null
            ? null
            : RuntimeSnapshotText.requireIdentifier(
                marketAdvanceInstrumentId, "marketAdvanceInstrumentId", 128);
    this.marketAdvanceAll = marketAdvanceAll;
    if (marketDayId != null && marketDayId.longValue() < 0L) {
      throw new IllegalArgumentException("marketDayId must be non-negative");
    }
    this.marketDayId = marketDayId;
    this.marketDayOpenBundleHash =
        marketDayOpenBundleHash == null
            ? null
            : RuntimeSnapshotText.requireSha256(marketDayOpenBundleHash, "marketDayOpenBundleHash");
    switch (kind) {
      case SUBMIT:
        requireOnly(submissionCommand, cancellationCommand, processingCommand, marketAdvanceTick);
        requireNoMarketAdvance();
        requireNoDayOpen();
        break;
      case CANCEL:
        requireOnly(cancellationCommand, submissionCommand, processingCommand, marketAdvanceTick);
        requireNoMarketAdvance();
        requireNoDayOpen();
        break;
      case PROCESS_TICK:
        requireOnly(processingCommand, submissionCommand, cancellationCommand, marketAdvanceTick);
        requireNoMarketAdvance();
        requireNoDayOpen();
        break;
      case ADVANCE_MARKET_TICK:
        requireOnly(marketAdvanceTick, submissionCommand, cancellationCommand, processingCommand);
        requireNoDayOpen();
        if (marketAdvanceAll && marketAdvanceInstrumentId != null) {
          throw new IllegalArgumentException(
              "all-market advance cannot carry an instrument identity");
        }
        break;
      case CLOSE_MARKET_DAY:
        requireOnly(
            marketDayId,
            submissionCommand,
            cancellationCommand,
            processingCommand,
            marketAdvanceTick,
            marketAdvanceInstrumentId);
        if (marketAdvanceAll || marketDayOpenBundleHash != null) {
          throw new IllegalArgumentException("close-day entry contains unrelated payloads");
        }
        break;
      case OPEN_MARKET_DAY:
        requireOnly(
            marketDayId,
            submissionCommand,
            cancellationCommand,
            processingCommand,
            marketAdvanceTick,
            marketAdvanceInstrumentId);
        if (marketAdvanceAll) {
          throw new IllegalArgumentException("open-day entry cannot carry a market advance scope");
        }
        if (marketDayOpenBundleHash == null) {
          throw new IllegalArgumentException("Open-day entry requires an opening bundle hash");
        }
        break;
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  /**
   * 创建一条已接受的提交条目。
   *
   * @param command 确切的已接受客户端提交命令
   * @return 不可变日志条目
   * @throws NullPointerException 如果 {@code command} 为 {@code null}
   */
  public static SessionRuntimeRestoreJournalEntryV1 submission(OrderSubmissionCommandV1 command) {
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.SUBMIT,
        Objects.requireNonNull(command, "command"),
        null,
        null,
        null,
        null,
        false,
        null,
        null);
  }

  /**
   * 创建一条已接受的撤销条目。
   *
   * @param command 确切的已接受撤销或过期命令
   * @return 不可变日志条目
   * @throws NullPointerException 如果 {@code command} 为 {@code null}
   */
  public static SessionRuntimeRestoreJournalEntryV1 cancellation(OrderCancelCommandV1 command) {
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.CANCEL,
        null,
        Objects.requireNonNull(command, "command"),
        null,
        null,
        null,
        false,
        null,
        null);
  }

  /**
   * 创建一条已接受的处理节拍条目。
   *
   * @param command 确切的已接受节拍命令
   * @return 不可变日志条目
   * @throws NullPointerException 如果 {@code command} 为 {@code null}
   */
  public static SessionRuntimeRestoreJournalEntryV1 processing(CashTradingTickCommandV1 command) {
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.PROCESS_TICK,
        null,
        null,
        Objects.requireNonNull(command, "command"),
        null,
        null,
        false,
        null,
        null);
  }

  /**
   * 创建一条已提交的仅市场节拍推进。
   *
   * @param targetTick 非负目标市场节拍
   * @return 不可变日志条目
   * @throws IllegalArgumentException 如果 {@code targetTick} 为负数
   */
  public static SessionRuntimeRestoreJournalEntryV1 marketAdvance(long targetTick) {
    if (targetTick < 0L) {
      throw new IllegalArgumentException("targetTick must be non-negative");
    }
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.ADVANCE_MARKET_TICK,
        null,
        null,
        null,
        Long.valueOf(targetTick),
        null,
        false,
        null,
        null);
  }

  /**
   * 为特定交易品种通道创建一条已提交的仅市场推进。
   *
   * @param instrumentId 确切的通道标识
   * @param targetTick 非负目标市场节拍
   * @return 不可变日志条目
   * @throws IllegalArgumentException 如果标识或节拍无效
   */
  public static SessionRuntimeRestoreJournalEntryV1 marketAdvance(
      String instrumentId, long targetTick) {
    if (targetTick < 0L) {
      throw new IllegalArgumentException("targetTick must be non-negative");
    }
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.ADVANCE_MARKET_TICK,
        null,
        null,
        null,
        Long.valueOf(targetTick),
        RuntimeSnapshotText.requireIdentifier(instrumentId, "instrumentId", 128),
        false,
        null,
        null);
  }

  /**
   * 创建一条覆盖所有同步通道的已提交全市场推进。
   *
   * @param targetTick 所有通道共享的非负目标节拍
   * @return 不可变日志条目
   * @throws IllegalArgumentException 如果 {@code targetTick} 为负数
   */
  public static SessionRuntimeRestoreJournalEntryV1 allMarketsAdvance(long targetTick) {
    if (targetTick < 0L) {
      throw new IllegalArgumentException("targetTick must be non-negative");
    }
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.ADVANCE_MARKET_TICK,
        null,
        null,
        null,
        Long.valueOf(targetTick),
        null,
        true,
        null,
        null);
  }

  /**
   * 创建一条已提交的完整次日开盘转换。
   *
   * @param targetDay 确切的下一个市场日
   * @param bundleHash 完整开盘包的规范哈希
   * @return 不可变日志条目
   * @throws IllegalArgumentException 如果日期或哈希无效
   */
  public static SessionRuntimeRestoreJournalEntryV1 marketDayOpen(
      long targetDay, String bundleHash) {
    if (targetDay < 0L) {
      throw new IllegalArgumentException("targetDay must be non-negative");
    }
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.OPEN_MARKET_DAY,
        null,
        null,
        null,
        null,
        null,
        false,
        Long.valueOf(targetDay),
        RuntimeSnapshotText.requireSha256(bundleHash, "bundleHash"));
  }

  /**
   * 创建一条已提交的完整市场日收盘。
   *
   * @param targetDay 最后一个可执行节拍已提交的日期
   * @return 不可变日志条目
   * @throws IllegalArgumentException 如果日期为负数
   */
  public static SessionRuntimeRestoreJournalEntryV1 marketDayClose(long targetDay) {
    if (targetDay < 0L) {
      throw new IllegalArgumentException("targetDay must be non-negative");
    }
    return new SessionRuntimeRestoreJournalEntryV1(
        SessionRuntimeRestoreJournalEntryKindV1.CLOSE_MARKET_DAY,
        null,
        null,
        null,
        null,
        null,
        false,
        Long.valueOf(targetDay),
        null);
  }

  /**
   * 返回稳定的条目类别。
   *
   * @return 条目类别
   */
  public SessionRuntimeRestoreJournalEntryKindV1 kind() {
    return kind;
  }

  /**
   * 当这是提交条目时返回提交命令。
   *
   * @return 可选的提交命令
   */
  public Optional<OrderSubmissionCommandV1> submissionCommand() {
    return Optional.ofNullable(submissionCommand);
  }

  /**
   * 当这是撤销条目时返回撤销命令。
   *
   * @return 可选的撤销命令
   */
  public Optional<OrderCancelCommandV1> cancellationCommand() {
    return Optional.ofNullable(cancellationCommand);
  }

  /**
   * 当这是处理条目时返回处理命令。
   *
   * @return 可选的处理命令
   */
  public Optional<CashTradingTickCommandV1> processingCommand() {
    return Optional.ofNullable(processingCommand);
  }

  /**
   * 返回仅市场推进的目标市场节拍。
   *
   * @return 可选的非负节拍
   */
  public OptionalLong marketAdvanceTick() {
    return marketAdvanceTick == null
        ? OptionalLong.empty()
        : OptionalLong.of(marketAdvanceTick.longValue());
  }

  /**
   * 返回定向市场推进的显式通道标识。
   *
   * @return 可选的通道标识
   */
  public Optional<String> marketAdvanceInstrumentId() {
    return Optional.ofNullable(marketAdvanceInstrumentId);
  }

  /**
   * 返回此推进是否覆盖所有同步的市场通道。
   *
   * @return 对于全市场推进为 {@code true}
   */
  public boolean marketAdvanceAll() {
    return marketAdvanceAll;
  }

  /**
   * 返回开盘日转换的目标市场日。
   *
   * @return 可选的非负日期标识
   */
  public OptionalLong marketDayId() {
    return marketDayId == null ? OptionalLong.empty() : OptionalLong.of(marketDayId.longValue());
  }

  /**
   * 返回开盘日转换的完整开盘包哈希。
   *
   * @return 可选的小写 SHA-256 摘要
   */
  public Optional<String> marketDayOpenBundleHash() {
    return Optional.ofNullable(marketDayOpenBundleHash);
  }

  /** 比较类别和确切的命令载荷。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SessionRuntimeRestoreJournalEntryV1)) {
      return false;
    }
    SessionRuntimeRestoreJournalEntryV1 that = (SessionRuntimeRestoreJournalEntryV1) other;
    if (kind != that.kind) {
      return false;
    }
    switch (kind) {
      case SUBMIT:
        return sameSubmission(submissionCommand, that.submissionCommand);
      case CANCEL:
        return sameCancellation(cancellationCommand, that.cancellationCommand);
      case PROCESS_TICK:
        return sameProcessing(processingCommand, that.processingCommand);
      case ADVANCE_MARKET_TICK:
        return marketAdvanceTick.equals(that.marketAdvanceTick)
            && Objects.equals(marketAdvanceInstrumentId, that.marketAdvanceInstrumentId)
            && marketAdvanceAll == that.marketAdvanceAll;
      case CLOSE_MARKET_DAY:
        return marketDayId.equals(that.marketDayId);
      case OPEN_MARKET_DAY:
        return marketDayId.equals(that.marketDayId)
            && marketDayOpenBundleHash.equals(that.marketDayOpenBundleHash);
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    switch (kind) {
      case SUBMIT:
        return Objects.hash(
            kind,
            submissionCommand.accountId(),
            submissionCommand.instrumentId(),
            submissionCommand.orderType(),
            submissionCommand.side(),
            submissionCommand.requestedQuantity(),
            submissionCommand.limitPrice(),
            submissionCommand.triggerPrice(),
            submissionCommand.protectionBps(),
            submissionCommand.timeInForce(),
            submissionCommand.generationId(),
            submissionCommand.idempotencyKey(),
            submissionCommand.createdMoment(),
            submissionCommand.globalSequenceNo());
      case CANCEL:
        return Objects.hash(
            kind,
            cancellationCommand.accountId(),
            cancellationCommand.orderId(),
            cancellationCommand.expectedVersion(),
            cancellationCommand.targetStatus(),
            cancellationCommand.reasonCode(),
            cancellationCommand.tick(),
            cancellationCommand.generationId(),
            cancellationCommand.idempotencyKey(),
            cancellationCommand.globalSequenceNo());
      case PROCESS_TICK:
        return Objects.hash(
            kind,
            processingCommand.accountId(),
            processingCommand.orderId(),
            processingCommand.expectedOrderVersion(),
            processingCommand.generationId(),
            processingCommand.expectedLedgerVersion(),
            processingCommand.dayId(),
            processingCommand.tick(),
            processingCommand.dayTickFence(),
            processingCommand.tickBudgetRemaining(),
            processingCommand.dayBudgetRemaining(),
            processingCommand.lotSize(),
            processingCommand.participantLiquidityInputHash(),
            processingCommand.marketBaseSnapshotHash(),
            processingCommand.transactionId(),
            processingCommand.transactionIdempotencyKey(),
            processingCommand.fillId(),
            processingCommand.globalSequenceNo());
      case ADVANCE_MARKET_TICK:
        return Objects.hash(kind, marketAdvanceTick, marketAdvanceInstrumentId, marketAdvanceAll);
      case CLOSE_MARKET_DAY:
        return Objects.hash(kind, marketDayId);
      case OPEN_MARKET_DAY:
        return Objects.hash(kind, marketDayId, marketDayOpenBundleHash);
      default:
        throw new AssertionError("unreachable journal entry kind");
    }
  }

  private static boolean sameSubmission(
      OrderSubmissionCommandV1 first, OrderSubmissionCommandV1 second) {
    return first.accountId().equals(second.accountId())
        && first.instrumentId().equals(second.instrumentId())
        && first.orderType() == second.orderType()
        && first.side() == second.side()
        && first.requestedQuantity().equals(second.requestedQuantity())
        && first.limitPrice().equals(second.limitPrice())
        && first.triggerPrice().equals(second.triggerPrice())
        && first.protectionBps().equals(second.protectionBps())
        && first.timeInForce() == second.timeInForce()
        && first.generationId().equals(second.generationId())
        && first.idempotencyKey().equals(second.idempotencyKey())
        && first.createdMoment() == second.createdMoment()
        && first.globalSequenceNo() == second.globalSequenceNo()
        && first.marginLeverage().equals(second.marginLeverage());
  }

  private static boolean sameCancellation(OrderCancelCommandV1 first, OrderCancelCommandV1 second) {
    return first.accountId().equals(second.accountId())
        && first.orderId().equals(second.orderId())
        && first.expectedVersion() == second.expectedVersion()
        && first.targetStatus() == second.targetStatus()
        && first.reasonCode() == second.reasonCode()
        && first.tick() == second.tick()
        && first.generationId().equals(second.generationId())
        && first.idempotencyKey().equals(second.idempotencyKey())
        && first.globalSequenceNo() == second.globalSequenceNo();
  }

  private static boolean sameProcessing(
      CashTradingTickCommandV1 first, CashTradingTickCommandV1 second) {
    return first.accountId().equals(second.accountId())
        && first.orderId().equals(second.orderId())
        && first.expectedOrderVersion() == second.expectedOrderVersion()
        && first.generationId().equals(second.generationId())
        && first.expectedLedgerVersion() == second.expectedLedgerVersion()
        && first.dayId() == second.dayId()
        && first.tick() == second.tick()
        && first.dayTickFence() == second.dayTickFence()
        && first.tickBudgetRemaining().equals(second.tickBudgetRemaining())
        && first.dayBudgetRemaining().equals(second.dayBudgetRemaining())
        && first.lotSize().equals(second.lotSize())
        && first.participantLiquidityInputHash().equals(second.participantLiquidityInputHash())
        && first.marketBaseSnapshotHash().equals(second.marketBaseSnapshotHash())
        && first.transactionId().equals(second.transactionId())
        && first.transactionIdempotencyKey().equals(second.transactionIdempotencyKey())
        && first.fillId().equals(second.fillId())
        && first.globalSequenceNo() == second.globalSequenceNo();
  }

  /** 要求所选条目类别恰好有一个非空载荷。 */
  private static void requireOnly(Object required, Object... forbidden) {
    Objects.requireNonNull(required, "required entry payload");
    for (Object value : forbidden) {
      if (value != null) {
        throw new IllegalArgumentException("journal entry contains multiple payloads");
      }
    }
  }

  /** 拒绝非推进日志条目上的市场推进字段。 */
  private void requireNoMarketAdvance() {
    if (marketAdvanceTick != null || marketAdvanceInstrumentId != null || marketAdvanceAll) {
      throw new IllegalArgumentException("journal entry contains market-advance payloads");
    }
  }

  /** 拒绝非开盘日志条目上的开盘日字段。 */
  private void requireNoDayOpen() {
    if (marketDayId != null || marketDayOpenBundleHash != null) {
      throw new IllegalArgumentException("journal entry contains day-open payloads");
    }
  }
}
