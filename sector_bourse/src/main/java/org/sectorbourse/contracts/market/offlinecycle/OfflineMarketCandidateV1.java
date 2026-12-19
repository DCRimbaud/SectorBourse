// 不可变的单条离线市场命令交易候选，绑定提交头、提议根、回执核心与幂等条目。
// 构造时仅校验版本与必需子对象非空并推导候选哈希，子对象间哈希与序列号一致性由后续 DAG 校验器证明。
// equals/hashCode 覆盖全部字段及候选哈希值。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 不可变的、完全哈希的单条离线市场命令交易候选。
 *
 * <p>该候选绑定提交头、提议根、回执核心和幂等条目。 构造时仅检查必需的类型化子对象并推导候选哈希。后续的 DAG 校验器会证明所有子对象的标识、哈希和序列号一致。
 */
public final class OfflineMarketCandidateV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final OfflineMarketCommitHeaderV1 header;
  private final OfflineMarketRootV1 root;
  private final OfflineMarketCommandReceiptV1 receipt;
  private final OfflineMarketIdempotencyEntryV1 entry;
  private final NonGenesisHashRefV1 candidateHash;

  private OfflineMarketCandidateV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommitHeaderV1 header,
      OfflineMarketRootV1 root,
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketIdempotencyEntryV1 entry) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.header = Objects.requireNonNull(header, "header");
    this.root = Objects.requireNonNull(root, "root");
    this.receipt = Objects.requireNonNull(receipt, "receipt");
    this.entry = Objects.requireNonNull(entry, "entry");
    this.candidateHash = OfflineCanonicalHash.candidate(this);
  }

  /**
   * 创建经过校验的不可变候选并推导其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param header 不可变的提交头
   * @param root 不可变的提议根
   * @param receipt 不可变的命令回执核心
   * @param entry 不可变的幂等条目
   * @return 带有推导出的规范哈希的不可变候选
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果模式版本或规范编码版本无效
   */
  public static OfflineMarketCandidateV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommitHeaderV1 header,
      OfflineMarketRootV1 root,
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketIdempotencyEntryV1 entry) {
    return new OfflineMarketCandidateV1(
        schemaVersion, canonicalEncodingVersion, header, root, receipt, entry);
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
   * 返回不可变的提交头。
   *
   * @return 完全哈希的提交头
   */
  public OfflineMarketCommitHeaderV1 header() {
    return header;
  }

  /**
   * 返回不可变的提议根。
   *
   * @return 完全哈希的提议根
   */
  public OfflineMarketRootV1 root() {
    return root;
  }

  /**
   * 返回不可变的回执核心。
   *
   * @return 完全哈希的回执核心
   */
  public OfflineMarketCommandReceiptV1 receipt() {
    return receipt;
  }

  /**
   * 返回不可变的幂等条目。
   *
   * @return 完全哈希的幂等条目
   */
  public OfflineMarketIdempotencyEntryV1 entry() {
    return entry;
  }

  /**
   * 返回推导出的规范候选哈希。
   *
   * @return 非创世的规范候选哈希
   */
  public NonGenesisHashRefV1 candidateHash() {
    return candidateHash;
  }

  /**
   * 比较每一个规范候选字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketCandidateV1)) {
      return false;
    }
    OfflineMarketCandidateV1 that = (OfflineMarketCandidateV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && header.equals(that.header)
        && root.equals(that.root)
        && receipt.equals(that.receipt)
        && entry.equals(that.entry)
        && candidateHash.value().equals(that.candidateHash.value());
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
        header,
        root,
        receipt,
        entry,
        candidateHash.value());
  }
}
