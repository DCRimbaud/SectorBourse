// 单条已提交离线市场命令的不可变幂等记录，保存原始回执与各哈希承诺，构造时推导规范条目哈希。
// 不变量：entrySequence 非负，eventTick 非负，业务输入哈希对 close 命令必须为空；候选与根的等价性由 DAG 校验器负责。
// 失败条件：必需引用为 null 或命令本地绑定无效时，create 抛出 NullPointerException 或 IllegalArgumentException。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 针对单条已提交离线市场命令的不可变幂等记录。
 *
 * <p>该条目保存原始回执对象，以便重放时能返回完全相同的回执核心。它 校验命令本地业务键的存在性以及回执身份。候选与根的完整 等价性仍由 DAG 校验器负责。
 */
public final class OfflineMarketIdempotencyEntryV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long entrySequence;
  private final NonGenesisHashRefV1 commitId;
  private final Optional<NonGenesisHashRefV1> businessInputKeyHash;
  private final Optional<NonGenesisHashRefV1> businessInputHash;
  private final NonGenesisHashRefV1 requestKeyHash;
  private final NonGenesisHashRefV1 payloadHash;
  private final NonGenesisHashRefV1 headerHash;
  private final OfflineMarketCommandReceiptV1 receipt;
  private final OfflineMarketCommandKindV1 commandKind;
  private final OptionalLong eventTick;
  private final NonGenesisHashRefV1 entryHash;

  private OfflineMarketIdempotencyEntryV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long entrySequence,
      NonGenesisHashRefV1 commitId,
      Optional<NonGenesisHashRefV1> businessInputKeyHash,
      Optional<NonGenesisHashRefV1> businessInputHash,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 headerHash,
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketCommandKindV1 commandKind,
      OptionalLong eventTick) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(entrySequence, "entrySequence");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.entrySequence = entrySequence;
    this.commitId = Objects.requireNonNull(commitId, "commitId");
    this.businessInputKeyHash =
        OfflineContractValidation.requireOptionalNonGenesisHashRef(
            businessInputKeyHash, "businessInputKeyHash");
    this.businessInputHash =
        OfflineContractValidation.requireOptionalNonGenesisHashRef(
            businessInputHash, "businessInputHash");
    this.requestKeyHash = Objects.requireNonNull(requestKeyHash, "requestKeyHash");
    this.payloadHash = Objects.requireNonNull(payloadHash, "payloadHash");
    this.headerHash = Objects.requireNonNull(headerHash, "headerHash");
    this.receipt = Objects.requireNonNull(receipt, "receipt");
    this.commandKind = Objects.requireNonNull(commandKind, "commandKind");
    this.eventTick =
        OfflineContractValidation.requireOptionalLongNonNegative(eventTick, "eventTick");
    validateCommandFields();
    this.entryHash = OfflineCanonicalHash.idempotencyEntry(this);
  }

  /**
   * 创建一个经过校验的不可变幂等条目，并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param entrySequence 非负的根对齐条目序列号
   * @param commitId 非创世的确定性命令身份
   * @param businessInputKeyHash 可选的非创世业务输入键哈希
   * @param businessInputHash 可选的非创世业务输入哈希
   * @param requestKeyHash 非创世请求键承诺
   * @param payloadHash 非创世命令载荷承诺
   * @param headerHash 非创世提交头哈希
   * @param receipt 不可变的原始命令回执
   * @param commandKind 被接受的离线命令种类
   * @param eventTick 可选的非负事件 tick
   * @return 带有推导出的规范哈希的不可变幂等条目
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果某个绑定、命令本地字段或回执身份 无效
   */
  public static OfflineMarketIdempotencyEntryV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long entrySequence,
      NonGenesisHashRefV1 commitId,
      Optional<NonGenesisHashRefV1> businessInputKeyHash,
      Optional<NonGenesisHashRefV1> businessInputHash,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 headerHash,
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketCommandKindV1 commandKind,
      OptionalLong eventTick) {
    return new OfflineMarketIdempotencyEntryV1(
        schemaVersion,
        canonicalEncodingVersion,
        entrySequence,
        commitId,
        businessInputKeyHash,
        businessInputHash,
        requestKeyHash,
        payloadHash,
        headerHash,
        receipt,
        commandKind,
        eventTick);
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
   * 返回根对齐的条目序列号。
   *
   * @return 非负的条目序列号
   */
  public long entrySequence() {
    return entrySequence;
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
   * 返回可选的业务输入键哈希。
   *
   * @return 对 open 和 tick 命令存在，对 close 命令为空
   */
  public Optional<NonGenesisHashRefV1> businessInputKeyHash() {
    return businessInputKeyHash;
  }

  /**
   * 返回可选的业务输入哈希。
   *
   * @return 对 open 和 tick 命令存在，对 close 命令为空
   */
  public Optional<NonGenesisHashRefV1> businessInputHash() {
    return businessInputHash;
  }

  /**
   * 返回请求键承诺。
   *
   * @return 非创世请求键哈希
   */
  public NonGenesisHashRefV1 requestKeyHash() {
    return requestKeyHash;
  }

  /**
   * 返回命令载荷承诺。
   *
   * @return 非创世载荷哈希
   */
  public NonGenesisHashRefV1 payloadHash() {
    return payloadHash;
  }

  /**
   * 返回提案头承诺。
   *
   * @return 非创世头哈希
   */
  public NonGenesisHashRefV1 headerHash() {
    return headerHash;
  }

  /**
   * 返回原始的不可变命令回执。
   *
   * @return 已提交的回执核心
   */
  public OfflineMarketCommandReceiptV1 receipt() {
    return receipt;
  }

  /**
   * 返回命令种类。
   *
   * @return 被接受的离线命令种类
   */
  public OfflineMarketCommandKindV1 commandKind() {
    return commandKind;
  }

  /**
   * 返回可选的事件 tick。
   *
   * @return 对日开盘为空，否则为非负 tick
   */
  public OptionalLong eventTick() {
    return eventTick;
  }

  /**
   * 返回推导出的规范条目哈希。
   *
   * @return 非创世规范条目哈希
   */
  public NonGenesisHashRefV1 entryHash() {
    return entryHash;
  }

  /**
   * 比较每一个规范条目字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketIdempotencyEntryV1)) {
      return false;
    }
    OfflineMarketIdempotencyEntryV1 that = (OfflineMarketIdempotencyEntryV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && entrySequence == that.entrySequence
        && commitId.value().equals(that.commitId.value())
        && optionalNonGenesisEquals(businessInputKeyHash, that.businessInputKeyHash)
        && optionalNonGenesisEquals(businessInputHash, that.businessInputHash)
        && requestKeyHash.value().equals(that.requestKeyHash.value())
        && payloadHash.value().equals(that.payloadHash.value())
        && headerHash.value().equals(that.headerHash.value())
        && receipt.equals(that.receipt)
        && commandKind == that.commandKind
        && eventTick.equals(that.eventTick)
        && entryHash.value().equals(that.entryHash.value());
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
        entrySequence,
        commitId.value(),
        optionalNonGenesisValue(businessInputKeyHash),
        optionalNonGenesisValue(businessInputHash),
        requestKeyHash.value(),
        payloadHash.value(),
        headerHash.value(),
        receipt,
        commandKind,
        eventTick,
        entryHash.value());
  }

  private void validateCommandFields() {
    boolean businessKeyPresent = businessInputKeyHash.isPresent();
    boolean businessInputPresent = businessInputHash.isPresent();
    if (businessKeyPresent != businessInputPresent) {
      throw new IllegalArgumentException(
          "businessInputKeyHash and businessInputHash must be both present or both empty");
    }
    if (commandKind == OfflineMarketCommandKindV1.CLOSE_DAY) {
      if (businessKeyPresent) {
        throw new IllegalArgumentException("close-day entry must not contain a business input");
      }
      if (!eventTick.isPresent()) {
        throw new IllegalArgumentException("close-day entry must contain an eventTick");
      }
    } else {
      if (!businessKeyPresent) {
        throw new IllegalArgumentException(
            "open-day and process-tick entries must contain a business input");
      }
      if (commandKind == OfflineMarketCommandKindV1.OPEN_DAY && eventTick.isPresent()) {
        throw new IllegalArgumentException("open-day entry must not contain an eventTick");
      }
      if (commandKind == OfflineMarketCommandKindV1.PROCESS_TICK && !eventTick.isPresent()) {
        throw new IllegalArgumentException("process-tick entry must contain an eventTick");
      }
    }
    if (entrySequence != receipt.committedRootSequence()) {
      throw new IllegalArgumentException("entrySequence must equal receipt.committedRootSequence");
    }
    if (!commitId.value().equals(receipt.commitId().value())
        || commandKind != receipt.commandKind()
        || !requestKeyHash.value().equals(receipt.requestKeyHash().value())
        || !payloadHash.value().equals(receipt.payloadHash().value())
        || !headerHash.value().equals(receipt.headerHash().value())
        || !eventTick.equals(receipt.eventTick())) {
      throw new IllegalArgumentException("entry identity must equal its receipt");
    }
  }

  private static boolean optionalNonGenesisEquals(
      Optional<NonGenesisHashRefV1> first, Optional<NonGenesisHashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }

  private static String optionalNonGenesisValue(Optional<NonGenesisHashRefV1> value) {
    return value.isPresent() ? value.get().value() : "";
  }
}
