/*
 * 职责：把已提交 Java 市场投影映射为 Rust live-runtime 的严格初始化 JSON 和外部报价数组。
 * 输入输出：已启动 CoreSessionRuntime 与账户身份输入；输出 canonical 初始化配置，或省略 Rust 权威日消耗和快照哈希的外部报价。
 * 不变量：所有报价必须属于同一代际、游戏日和 tick；账户读取不得把活动订单伪装成可直接迁移状态。
 * 边界：只做值到 JSON 的映射，不调用 native、不读取游戏 API，也不修改 Java 运行时。
 * 失败语义：活动订单、空市场、跨 lane 时钟不一致或账户身份不一致时立即拒绝，不输出半份配置。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;

/**
 * Rust live-runtime 的纯 Java 配置映射器。
 *
 * <p>该类只负责把已经提交的 Java 市场、账户和策略值转成 ABI6 严格 JSON。它不决定权威边界， 也不承担 native 加载；组合根必须在成功映射后才创建 Rust 会话。
 */
public final class RustLiveRuntimeConfigMapperV1 {
  private RustLiveRuntimeConfigMapperV1() {}

  /**
   * 生成 Rust live-runtime 的初始化配置。
   *
   * @param runtime 已启动且可写的 Java 市场投影运行时
   * @param accountId 要迁移的账户身份
   * @return 严格 camelCase JSON
   */
  public static String encodeInitializeConfig(CoreSessionRuntime runtime, String accountId) {
    Objects.requireNonNull(runtime, "runtime");
    String requiredAccountId = requireText(accountId, "accountId");
    CoreSessionRuntimeReadSnapshotV1 snapshot = runtime.readSnapshot(requiredAccountId);
    if (!snapshot.activeOrders().isEmpty()) {
      throw new IllegalStateException(
          "Rust live-runtime migration does not support pre-existing active orders");
    }
    Map<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>(snapshot.marketStates());
    FillStagedCommitMarketStateV1 primary =
        snapshot
            .marketState()
            .orElseThrow(() -> new IllegalStateException("Java runtime has no primary market"));
    requireConsistentClock(markets, primary);

    CashAccountSnapshotV1 account = snapshot.account();
    if (!requiredAccountId.equals(account.accountId())) {
      throw new IllegalStateException("Java account read view returned a different account");
    }
    OrderCapacityPolicyV1 capacity = runtime.orderCapacityPolicy();
    OrderReservationPolicyV1 reservation = runtime.reservationPolicy();
    StringBuilder out = new StringBuilder(16_384);
    out.append('{');
    field(out, "generation", snapshot.identity().generationId().value(), true);
    numberField(out, "dayId", primary.snapshot().dayId(), true);
    numberField(out, "tick", primary.snapshot().tick(), true);
    numberField(out, "ticksPerDay", primary.dayState().ticksPerDay(), true);
    numberField(out, "maxActiveOrders", capacity.maximumActiveOrdersPerAccount(), true);
    key(out, "reservationPolicy", true);
    appendReservationPolicy(out, reservation);
    out.append(',');
    key(out, "quotes", true);
    appendQuotes(out, markets.values(), Collections.<String, Long>emptyMap());
    out.append(',');
    key(out, "accounts", true);
    out.append('[');
    out.append('{');
    field(out, "accountId", account.accountId(), true);
    numberField(out, "cashMinorUnits", account.cash().minorUnits(), true);
    key(out, "positions", true);
    appendPositions(out, snapshot);
    out.append('}');
    out.append(']');
    out.append('}');
    return out.toString();
  }

  /**
   * 生成当前已提交市场状态的报价数组。
   *
   * @param snapshot 一次屏障租约内捕获的最小市场快照
   * @return Rust {@code SET_QUOTES} 所需严格 JSON 数组
   */
  public static String encodeQuotes(CommittedMarketQuoteSnapshotV1 snapshot) {
    return encodeQuotes(snapshot, Collections.<String, Long>emptyMap());
  }

  /**
   * 生成当前已提交市场状态的报价数组，并允许使用 Rust 已提交日消耗覆盖 Java 投影值。
   *
   * @param snapshot 一次屏障租约内捕获的最小市场快照
   * @param dailyConsumption Rust 运行时的工具日消耗
   * @return Rust {@code SET_QUOTES} 所需严格 JSON 数组
   */
  public static String encodeQuotes(
      CommittedMarketQuoteSnapshotV1 snapshot, Map<String, Long> dailyConsumption) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(dailyConsumption, "dailyConsumption");
    StringBuilder out = new StringBuilder(16_384);
    appendQuotes(out, snapshot.markets().values(), dailyConsumption);
    return out.toString();
  }

  /**
   * 生成由 Rust 绑定日消耗和 snapshot hash 的外部报价数组。
   *
   * @param snapshot 一次屏障租约内捕获的最小市场快照
   * @return Rust {@code SET_EXTERNAL_QUOTES} 所需严格 JSON 数组
   */
  public static String encodeExternalQuotes(CommittedMarketQuoteSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder out = new StringBuilder(externalQuoteBufferCapacity(snapshot.markets().size()));
    out.append('[');
    boolean first = true;
    for (FillStagedCommitMarketStateV1 market : snapshot.markets().values()) {
      if (!first) {
        out.append(',');
      }
      first = false;
      appendExternalQuote(out, market.snapshot());
    }
    out.append(']');
    return out.toString();
  }

  /** 按典型外部报价字段尺寸预留缓冲，避免 90 余个市场反复扩容复制。 */
  private static int externalQuoteBufferCapacity(int marketCount) {
    long estimated = 32L + (long) marketCount * 768L;
    return (int) Math.min(96L * 1024L * 1024L, estimated);
  }

  /** 校验所有 lane 共享同一代际、游戏日和 tick。 */
  private static void requireConsistentClock(
      Map<String, FillStagedCommitMarketStateV1> markets, FillStagedCommitMarketStateV1 primary) {
    if (markets.isEmpty()) {
      throw new IllegalStateException("Java runtime has no market lanes");
    }
    String generation = primary.snapshot().generationId();
    long day = primary.snapshot().dayId();
    long tick = primary.snapshot().tick();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      LiquiditySnapshot quote = entry.getValue().snapshot();
      if (!generation.equals(quote.generationId())
          || day != quote.dayId()
          || tick != quote.tick()
          || !entry.getKey().equals(quote.instrumentId())) {
        throw new IllegalStateException("market lanes do not share one generation/day/tick fence");
      }
    }
  }

  /** 写入预占策略对象。 */
  private static void appendReservationPolicy(StringBuilder out, OrderReservationPolicyV1 policy) {
    out.append('{');
    field(out, "policyId", policy.policyId(), true);
    numberField(out, "priceBufferBps", policy.priceBufferBps().minorUnits(), true);
    numberField(out, "impactBufferBps", policy.impactBufferBps().minorUnits(), true);
    numberField(out, "feeRateBps", policy.feeRateBps().minorUnits(), true);
    numberField(out, "minimumFeeMinorUnits", policy.minimumFee().minorUnits(), true);
    field(out, "policyHash", policy.policyHash(), false);
    out.append('}');
  }

  /** 写入按工具身份排序的报价数组。 */
  private static void appendQuotes(
      StringBuilder out,
      Iterable<FillStagedCommitMarketStateV1> markets,
      Map<String, Long> dailyConsumption) {
    out.append('[');
    boolean first = true;
    for (FillStagedCommitMarketStateV1 market : markets) {
      if (!first) {
        out.append(',');
      }
      first = false;
      appendQuote(out, market.snapshot(), dailyConsumption);
    }
    out.append(']');
  }

  /** 写入一个完整流动性快照。 */
  private static void appendQuote(
      StringBuilder out, LiquiditySnapshot quote, Map<String, Long> dailyConsumption) {
    Long consumed = dailyConsumption.get(quote.instrumentId());
    LiquiditySnapshot effective =
        consumed == null ? quote : withDailyConsumed(quote, consumed.longValue());
    out.append('{');
    numberField(out, "schemaVersion", effective.schemaVersion(), true);
    numberField(out, "canonicalEncodingVersion", effective.canonicalEncodingVersion(), true);
    field(out, "instrumentId", effective.instrumentId(), true);
    numberField(out, "tick", effective.tick(), true);
    numberField(out, "dayId", effective.dayId(), true);
    field(out, "generationId", effective.generationId(), true);
    numberField(out, "cleanMark", effective.cleanMark().raw(), true);
    numberField(out, "bid", effective.bid().raw(), true);
    numberField(out, "ask", effective.ask().raw(), true);
    numberField(out, "spreadBps", effective.spreadBps().minorUnits(), true);
    numberField(out, "effectiveSpreadBps", effective.effectiveSpreadBps().minorUnits(), true);
    numberField(out, "lotSizeUnits", effective.lotSizeUnits().units(), true);
    numberField(out, "baseVolumeAtOpen", effective.baseVolumeAtOpen().units(), true);
    numberField(out, "tickBudget", effective.tickBudget().units(), true);
    numberField(out, "dailyPlayerBudget", effective.dailyPlayerBudget().units(), true);
    numberField(out, "dailyPlayerConsumed", effective.dailyPlayerConsumed().units(), true);
    numberField(out, "permanentImpact", effective.permanentImpact().minorUnits(), true);
    numberField(out, "temporaryImpactCapBps", effective.temporaryImpactCapBps().minorUnits(), true);
    numberField(out, "permanentImpactCapBps", effective.permanentImpactCapBps().minorUnits(), true);
    numberField(out, "inventoryPressureBps", effective.inventoryPressureBps().minorUnits(), true);
    numberField(
        out, "inventoryPressureCapBps", effective.inventoryPressureCapBps().minorUnits(), true);
    numberField(out, "impactStateVersion", effective.impactStateVersion(), true);
    field(out, "impactStateHash", effective.impactStateHash(), true);
    numberField(out, "liquidityPolicyVersion", effective.liquidityPolicyVersion(), true);
    field(out, "liquidityPolicyHash", effective.liquidityPolicyHash(), true);
    field(out, "marketBaseSnapshotHash", effective.marketBaseSnapshotHash(), true);
    field(out, "participantOpenInputId", effective.participantOpenInputId(), true);
    field(out, "participantOpenInputHash", effective.participantOpenInputHash(), true);
    field(out, "participantLiquidityInputId", effective.participantLiquidityInputId(), true);
    field(out, "participantLiquidityInputHash", effective.participantLiquidityInputHash(), true);
    numberField(out, "stateVersion", effective.stateVersion(), true);
    field(out, "snapshotHash", effective.snapshotHash(), false);
    out.append('}');
  }

  /** 写入不包含 Rust 权威日消耗和规范快照哈希的外部报价。 */
  private static void appendExternalQuote(StringBuilder out, LiquiditySnapshot quote) {
    out.append('{');
    numberField(out, "schemaVersion", quote.schemaVersion(), true);
    numberField(out, "canonicalEncodingVersion", quote.canonicalEncodingVersion(), true);
    field(out, "instrumentId", quote.instrumentId(), true);
    numberField(out, "tick", quote.tick(), true);
    numberField(out, "dayId", quote.dayId(), true);
    field(out, "generationId", quote.generationId(), true);
    numberField(out, "cleanMark", quote.cleanMark().raw(), true);
    numberField(out, "bid", quote.bid().raw(), true);
    numberField(out, "ask", quote.ask().raw(), true);
    numberField(out, "spreadBps", quote.spreadBps().minorUnits(), true);
    numberField(out, "effectiveSpreadBps", quote.effectiveSpreadBps().minorUnits(), true);
    numberField(out, "lotSizeUnits", quote.lotSizeUnits().units(), true);
    numberField(out, "baseVolumeAtOpen", quote.baseVolumeAtOpen().units(), true);
    numberField(out, "tickBudget", quote.tickBudget().units(), true);
    numberField(out, "dailyPlayerBudget", quote.dailyPlayerBudget().units(), true);
    numberField(out, "permanentImpact", quote.permanentImpact().minorUnits(), true);
    numberField(out, "temporaryImpactCapBps", quote.temporaryImpactCapBps().minorUnits(), true);
    numberField(out, "permanentImpactCapBps", quote.permanentImpactCapBps().minorUnits(), true);
    numberField(out, "inventoryPressureBps", quote.inventoryPressureBps().minorUnits(), true);
    numberField(out, "inventoryPressureCapBps", quote.inventoryPressureCapBps().minorUnits(), true);
    numberField(out, "impactStateVersion", quote.impactStateVersion(), true);
    field(out, "impactStateHash", quote.impactStateHash(), true);
    numberField(out, "liquidityPolicyVersion", quote.liquidityPolicyVersion(), true);
    field(out, "liquidityPolicyHash", quote.liquidityPolicyHash(), true);
    field(out, "marketBaseSnapshotHash", quote.marketBaseSnapshotHash(), true);
    field(out, "participantOpenInputId", quote.participantOpenInputId(), true);
    field(out, "participantOpenInputHash", quote.participantOpenInputHash(), true);
    field(out, "participantLiquidityInputId", quote.participantLiquidityInputId(), true);
    field(out, "participantLiquidityInputHash", quote.participantLiquidityInputHash(), true);
    numberField(out, "stateVersion", quote.stateVersion(), false);
    out.append('}');
  }

  /** 以同一规范字段重新计算一个带 Rust 日消耗的流动性快照。 */
  private static LiquiditySnapshot withDailyConsumed(
      LiquiditySnapshot quote, long dailyPlayerConsumed) {
    return LiquiditySnapshot.create(
        quote.schemaVersion(),
        quote.canonicalEncodingVersion(),
        quote.instrumentId(),
        quote.tick(),
        quote.dayId(),
        quote.generationId(),
        quote.cleanMark(),
        quote.bid(),
        quote.ask(),
        quote.spreadBps(),
        quote.effectiveSpreadBps(),
        quote.lotSizeUnits(),
        quote.baseVolumeAtOpen(),
        quote.tickBudget(),
        quote.dailyPlayerBudget(),
        Quantity.ofUnits(dailyPlayerConsumed),
        quote.permanentImpact(),
        quote.temporaryImpactCapBps(),
        quote.permanentImpactCapBps(),
        quote.inventoryPressureBps(),
        quote.inventoryPressureCapBps(),
        quote.impactStateVersion(),
        quote.impactStateHash(),
        quote.liquidityPolicyVersion(),
        quote.liquidityPolicyHash(),
        quote.marketBaseSnapshotHash(),
        quote.participantOpenInputId(),
        quote.participantOpenInputHash(),
        quote.participantLiquidityInputId(),
        quote.participantLiquidityInputHash(),
        quote.stateVersion());
  }

  /** 写入账户持仓批次。 */
  private static void appendPositions(
      StringBuilder out, CoreSessionRuntimeReadSnapshotV1 snapshot) {
    out.append('[');
    boolean first = true;
    for (PositionLotV1 position : snapshot.positions()) {
      if (!first) {
        out.append(',');
      }
      first = false;
      out.append('{');
      field(out, "lotId", position.lotId(), true);
      field(out, "instrumentId", position.instrumentId(), true);
      numberField(out, "signedQuantityUnits", position.signedQuantity(), true);
      numberField(out, "openedTick", position.openedTick(), true);
      numberField(out, "costPerUnitMinorUnits", position.costPerUnit().minorUnits(), true);
      field(out, "sourceFillId", position.sourceFillId(), false);
      out.append('}');
    }
    out.append(']');
  }

  /** 写入一个带引号的 JSON 字段。 */
  private static void field(StringBuilder out, String name, String value, boolean commaAfter) {
    key(out, name, true);
    appendQuoted(out, value);
    if (commaAfter) {
      out.append(',');
    }
  }

  /** 写入一个数字字段。 */
  private static void numberField(StringBuilder out, String name, long value, boolean commaAfter) {
    key(out, name, true);
    out.append(value);
    if (commaAfter) {
      out.append(',');
    }
  }

  /** 写入 JSON 键。 */
  private static void key(StringBuilder out, String name, boolean colon) {
    appendQuoted(out, name);
    if (colon) {
      out.append(':');
    }
  }

  /** 写入最小 JSON 字符串转义。 */
  private static void appendQuoted(StringBuilder out, String value) {
    String required = requireText(value, "JSON value");
    out.append('"');
    for (int index = 0; index < required.length(); index++) {
      char character = required.charAt(index);
      switch (character) {
        case '"':
          out.append("\\\"");
          break;
        case '\\':
          out.append("\\\\");
          break;
        case '\b':
          out.append("\\b");
          break;
        case '\f':
          out.append("\\f");
          break;
        case '\n':
          out.append("\\n");
          break;
        case '\r':
          out.append("\\r");
          break;
        case '\t':
          out.append("\\t");
          break;
        default:
          if (character < 0x20) {
            out.append("\\u00");
            out.append(Character.forDigit((character >>> 4) & 0xF, 16));
            out.append(Character.forDigit(character & 0xF, 16));
          } else {
            out.append(character);
          }
          break;
      }
    }
    out.append('"');
  }

  /** 校验 JSON 中的文本不是空值。 */
  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }
}
