// 不可变的根发布请求：在进入仓库单写者发布区之前冻结预期的当前根围栏（expectedRootSequence/expectedRootHash）与候选身份（commitId + 完整哈希候选）。
// 构造时校验版本与根围栏规则：空仓库时 expectedRootSequence 为 -1 且 expectedRootHash 为空，否则为非负序列加非创世哈希。
// requestHash 在构造时由 OfflineCanonicalHash.rootPublishRequest 派生；equals/hashCode
// 覆盖全部规范字段，可选哈希按存在性与值比较。
// 不与仓库比较、不重算任何子哈希；围栏比对由仓库发布路径完成。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 用于发布一个完全哈希的离线市场候选的不可变请求。
 *
 * <p>该请求在进入存储库的单写者发布区域之前，冻结预期的当前根围栏和候选身份。 它不会将候选与存储库进行比较， 也不会重新计算任何子哈希。
 */
public final class OfflineMarketRootPublishRequestV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final NonGenesisHashRefV1 commitId;
  private final long expectedRootSequence;
  private final Optional<HashRefV1> expectedRootHash;
  private final OfflineMarketCandidateV1 candidate;
  private final NonGenesisHashRefV1 requestHash;

  private OfflineMarketRootPublishRequestV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketCandidateV1 candidate) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requirePreviousRootReference(
        expectedRootSequence, expectedRootHash, "expectedRootSequence");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.commitId = Objects.requireNonNull(commitId, "commitId");
    this.expectedRootSequence = expectedRootSequence;
    this.expectedRootHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            expectedRootHash, "expectedRootHash");
    this.candidate = Objects.requireNonNull(candidate, "candidate");
    this.requestHash = OfflineCanonicalHash.rootPublishRequest(this);
  }

  /**
   * 创建一个经过校验的不可变根发布请求，并派生其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param commitId 非创世确定性命令身份
   * @param expectedRootSequence 预期的存储库序列，为空时为 {@code -1}
   * @param expectedRootHash 可选的非创世预期存储库根哈希
   * @param candidate 完全哈希的不可变候选
   * @return 带有派生规范哈希的不可变发布请求
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果预期根围栏无效
   */
  public static OfflineMarketRootPublishRequestV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 commitId,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketCandidateV1 candidate) {
    return new OfflineMarketRootPublishRequestV1(
        schemaVersion,
        canonicalEncodingVersion,
        commitId,
        expectedRootSequence,
        expectedRootHash,
        candidate);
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
   * 返回确定性命令身份。
   *
   * @return 非创世提交标识符
   */
  public NonGenesisHashRefV1 commitId() {
    return commitId;
  }

  /**
   * 返回预期的存储库根序列。
   *
   * @return 空存储库时为 {@code -1}，否则为非负序列
   */
  public long expectedRootSequence() {
    return expectedRootSequence;
  }

  /**
   * 返回可选的预期存储库根哈希。
   *
   * @return 空存储库时为空，否则为非创世哈希
   */
  public Optional<HashRefV1> expectedRootHash() {
    return expectedRootHash;
  }

  /**
   * 返回完全哈希的候选。
   *
   * @return 不可变候选
   */
  public OfflineMarketCandidateV1 candidate() {
    return candidate;
  }

  /**
   * 返回派生的规范发布请求哈希。
   *
   * @return 非创世规范请求哈希
   */
  public NonGenesisHashRefV1 requestHash() {
    return requestHash;
  }

  /**
   * 比较每个规范发布请求字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketRootPublishRequestV1)) {
      return false;
    }
    OfflineMarketRootPublishRequestV1 that = (OfflineMarketRootPublishRequestV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && expectedRootSequence == that.expectedRootSequence
        && commitId.value().equals(that.commitId.value())
        && optionalHashEquals(expectedRootHash, that.expectedRootHash)
        && candidate.equals(that.candidate)
        && requestHash.value().equals(that.requestHash.value());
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
        commitId.value(),
        expectedRootSequence,
        optionalHashValue(expectedRootHash),
        candidate,
        requestHash.value());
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
