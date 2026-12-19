// 请求一个有序离线市场 tick 的不可变命令，携带稳定 commandId 与完整 tick 输入。
// 不变量：expectedRootSequence 非负且 expectedRootHash 必须存在（非创世），构成发布围栏。
// commandHash 在构造时由 OfflineCanonicalHash.tickCommand 派生，equals/hashCode 与其保持一致。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/** 不可变命令，请求一个有序的离线市场 tick。 */
public final class OfflineMarketTickCommandV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String commandId;
  private final long expectedRootSequence;
  private final Optional<HashRefV1> expectedRootHash;
  private final OfflineMarketTickInputV1 tickInput;
  private final NonGenesisHashRefV1 commandHash;

  private OfflineMarketTickCommandV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketTickInputV1 tickInput) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(expectedRootSequence, "expectedRootSequence");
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
    this.tickInput = Objects.requireNonNull(tickInput, "tickInput");
    this.commandHash = OfflineCanonicalHash.tickCommand(this);
  }

  /**
   * 创建经过校验的不可变 tick 命令并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commandId 通用稳定命令标识符
   * @param expectedRootSequence 非负的预期根序列
   * @param expectedRootHash 存在的非创世预期根哈希
   * @param tickInput 完整的 tick 输入
   * @return 带有推导出的规范哈希的不可变 tick 命令
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、序列或根围栏无效
   */
  public static OfflineMarketTickCommandV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String commandId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketTickInputV1 tickInput) {
    return new OfflineMarketTickCommandV1(
        schemaVersion,
        canonicalEncodingVersion,
        commandId,
        expectedRootSequence,
        expectedRootHash,
        tickInput);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前市场 schema 版本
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
   * 返回预期根序列。
   *
   * @return 非负的预期序列
   */
  public long expectedRootSequence() {
    return expectedRootSequence;
  }

  /**
   * 返回预期根哈希。
   *
   * @return 存在的非创世预期根哈希
   */
  public Optional<HashRefV1> expectedRootHash() {
    return expectedRootHash;
  }

  /**
   * 返回完整的 tick 输入。
   *
   * @return 不可变的 tick 输入
   */
  public OfflineMarketTickInputV1 tickInput() {
    return tickInput;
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
   * 比较每一个规范命令字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketTickCommandV1)) {
      return false;
    }
    OfflineMarketTickCommandV1 that = (OfflineMarketTickCommandV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && expectedRootSequence == that.expectedRootSequence
        && commandId.equals(that.commandId)
        && optionalHashEquals(expectedRootHash, that.expectedRootHash)
        && tickInput.equals(that.tickInput)
        && commandHash.value().equals(that.commandHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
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
        tickInput,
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
