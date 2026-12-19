// 请求关闭一个离线市场交易日的不可变命令，携带完整日收盘输入。
// 围栏字段：非负 expectedRootSequence 与必须存在的非创世 expectedRootHash，以及非负 eventTick。
// 构造时校验版本、稳定 commandId 与围栏约束，并派生规范 commandHash。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/** 请求关闭一个离线市场交易日的不可变命令。 */
public final class OfflineMarketDayCloseCommandV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String commandId;
  private final long expectedRootSequence;
  private final Optional<HashRefV1> expectedRootHash;
  private final long eventTick;
  private final OfflineMarketDayCloseInputV1 closeDayInput;
  private final NonGenesisHashRefV1 commandHash;

  private OfflineMarketDayCloseCommandV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      long eventTick,
      OfflineMarketDayCloseInputV1 closeDayInput) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(expectedRootSequence, "expectedRootSequence");
    OfflineContractValidation.requireNonNegative(eventTick, "eventTick");
    Optional<HashRefV1> checkedExpectedRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            expectedRootHash, "expectedRootHash");
    if (!checkedExpectedRootHash.isPresent()) {
      throw new IllegalArgumentException("expectedRootHash must be present");
    }

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.commandId = OfflineContractValidation.requireStableId(commandId, "commandId");
    this.expectedRootSequence = expectedRootSequence;
    this.expectedRootHash = checkedExpectedRootHash;
    this.eventTick = eventTick;
    this.closeDayInput = Objects.requireNonNull(closeDayInput, "closeDayInput");
    this.commandHash = OfflineCanonicalHash.dayCloseCommand(this);
  }

  /**
   * 创建经过校验的不可变日收盘命令并推导其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commandId 通用稳定命令标识符
   * @param expectedRootSequence 非负的期望根序列
   * @param expectedRootHash 存在的非创世期望根哈希
   * @param eventTick 非负的显式收盘事件 tick
   * @param closeDayInput 完整的日收盘输入
   * @return 带有推导出的规范哈希的不可变日收盘命令
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、序列、事件 tick 或围栏 无效
   */
  public static OfflineMarketDayCloseCommandV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      long eventTick,
      OfflineMarketDayCloseInputV1 closeDayInput) {
    return new OfflineMarketDayCloseCommandV1(
        schemaVersion,
        canonicalEncodingVersion,
        commandId,
        expectedRootSequence,
        expectedRootHash,
        eventTick,
        closeDayInput);
  }

  /**
   * 返回模式版本。
   *
   * @return 当前市场模式版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回稳定命令标识符。
   *
   * @return 通用稳定命令 ID
   */
  public String commandId() {
    return commandId;
  }

  /**
   * 返回期望根序列。
   *
   * @return 非负的期望序列
   */
  public long expectedRootSequence() {
    return expectedRootSequence;
  }

  /**
   * 返回期望根哈希。
   *
   * @return 存在的非创世期望根哈希
   */
  public Optional<HashRefV1> expectedRootHash() {
    return expectedRootHash;
  }

  /**
   * 返回显式收盘事件 tick。
   *
   * @return 非负的事件 tick
   */
  public long eventTick() {
    return eventTick;
  }

  /**
   * 返回完整的日收盘输入。
   *
   * @return 不可变的日收盘输入
   */
  public OfflineMarketDayCloseInputV1 closeDayInput() {
    return closeDayInput;
  }

  /**
   * 返回推导出的规范命令哈希。
   *
   * @return 非创世的规范命令哈希
   */
  public NonGenesisHashRefV1 commandHash() {
    return commandHash;
  }

  /**
   * 比较每个规范命令字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketDayCloseCommandV1)) {
      return false;
    }
    OfflineMarketDayCloseCommandV1 that = (OfflineMarketDayCloseCommandV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && expectedRootSequence == that.expectedRootSequence
        && eventTick == that.eventTick
        && commandId.equals(that.commandId)
        && optionalHashEquals(expectedRootHash, that.expectedRootHash)
        && closeDayInput.equals(that.closeDayInput)
        && commandHash.value().equals(that.commandHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        commandId,
        expectedRootSequence,
        optionalHashValue(expectedRootHash),
        eventTick,
        closeDayInput,
        commandHash.value());
  }

  private static boolean optionalHashEquals(Optional<HashRefV1> first, Optional<HashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }

  private static String optionalHashValue(Optional<HashRefV1> value) {
    return value.isPresent() ? value.get().value() : "";
  }
}
