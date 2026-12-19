// 请求开启一个离线市场交易日的不可变命令，携带完整日开盘输入。
// 围栏不变式：expectedRootSequence 为 -1（首次发布）时 expectedRootHash 必须为空，
// 序列非负时哈希必须存在；构造时校验版本与稳定 commandId 并派生规范 commandHash。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/** 不可变命令，请求开启一个离线市场交易日。 */
public final class OfflineMarketDayOpenCommandV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String commandId;
  private final long expectedRootSequence;
  private final Optional<HashRefV1> expectedRootHash;
  private final OfflineMarketDayOpenInputV1 openDayInput;
  private final NonGenesisHashRefV1 commandHash;

  private OfflineMarketDayOpenCommandV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketDayOpenInputV1 openDayInput) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    if (expectedRootSequence < -1L) {
      throw new IllegalArgumentException("expectedRootSequence must be at least -1");
    }
    Optional<HashRefV1> checkedExpectedRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            expectedRootHash, "expectedRootHash");
    if (expectedRootSequence == -1L && checkedExpectedRootHash.isPresent()) {
      throw new IllegalArgumentException("expectedRootHash must be empty for first publication");
    }
    if (expectedRootSequence >= 0L && !checkedExpectedRootHash.isPresent()) {
      throw new IllegalArgumentException("expectedRootHash must be present after genesis");
    }

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.commandId = OfflineContractValidation.requireStableId(commandId, "commandId");
    this.expectedRootSequence = expectedRootSequence;
    this.expectedRootHash = checkedExpectedRootHash;
    this.openDayInput = Objects.requireNonNull(openDayInput, "openDayInput");
    this.commandHash = OfflineCanonicalHash.dayOpenCommand(this);
  }

  /**
   * 创建经过校验的不可变日开启命令，并推导其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commandId 通用稳定命令标识符
   * @param expectedRootSequence 期望的根序列，仅首次发布时可为 {@code -1} 发布
   * @param expectedRootHash 可选的非创世期望根哈希；仅在开启首个根时为空 首个根
   * @param openDayInput 完整的日开启输入
   * @return 带有推导规范哈希的不可变日开启命令
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、序列或根围栏无效
   */
  public static OfflineMarketDayOpenCommandV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketDayOpenInputV1 openDayInput) {
    return new OfflineMarketDayOpenCommandV1(
        schemaVersion,
        canonicalEncodingVersion,
        commandId,
        expectedRootSequence,
        expectedRootHash,
        openDayInput);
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
   * 返回期望的根序列。
   *
   * @return 期望的序列，首次发布时为 {@code -1}
   */
  public long expectedRootSequence() {
    return expectedRootSequence;
  }

  /**
   * 返回可选的期望根哈希。
   *
   * @return 可选的非创世期望根哈希
   */
  public Optional<HashRefV1> expectedRootHash() {
    return expectedRootHash;
  }

  /**
   * 返回完整的日开启输入。
   *
   * @return 不可变的日开启输入
   */
  public OfflineMarketDayOpenInputV1 openDayInput() {
    return openDayInput;
  }

  /**
   * 返回推导的规范命令哈希。
   *
   * @return 非创世规范命令哈希
   */
  public NonGenesisHashRefV1 commandHash() {
    return commandHash;
  }

  /**
   * 比较每个规范命令字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketDayOpenCommandV1)) {
      return false;
    }
    OfflineMarketDayOpenCommandV1 that = (OfflineMarketDayOpenCommandV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && expectedRootSequence == that.expectedRootSequence
        && commandId.equals(that.commandId)
        && optionalHashEquals(expectedRootHash, that.expectedRootHash)
        && openDayInput.equals(that.openDayInput)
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
        openDayInput,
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
