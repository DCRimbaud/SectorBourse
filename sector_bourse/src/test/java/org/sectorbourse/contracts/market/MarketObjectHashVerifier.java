// 对单个 Stage 2A 市场对象做对象本地的规范哈希验证：重算哈希并与已存储哈希比对。
// 覆盖七类对象（instrument spec、基础快照、两种参与者输入、impact state、两种流动性状态），
// 每个方法返回含 MATCH/MISMATCH 状态、对象 kind 与两个哈希的不可变结果。
// 有意不遍历嵌套市场关系、不处理创世哨兵、不暴露规范编码器；
// 内嵌 HashRefV1/NonGenesisHashRefV1 校验 64 位小写十六进制并排除全零创世值。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 每次验证一个 Stage 2A 市场对象的已存储规范哈希。
 *
 * <p>此类型有意只暴露对象本地的验证。它不会遍历嵌套的 市场关系、修复对象、规范化哈希前缀，也不会暴露包私有的 规范编码器。
 */
public final class MarketObjectHashVerifier {
  /** 阻止实例化。 */
  private MarketObjectHashVerifier() {}

  /**
   * 针对已存储的规范哈希验证一个 instrument specification。
   *
   * @param value 要验证的 instrument specification
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyInstrumentSpec(InstrumentSpec value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.INSTRUMENT_SPEC,
        value.instrumentSpecHash(),
        CanonicalMarketHash.instrumentSpec(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 market base snapshot。
   *
   * @param value 要验证的 market base snapshot
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyMarketBaseSnapshot(
      MarketBaseSnapshot value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.MARKET_BASE_SNAPSHOT,
        value.marketBaseSnapshotHash(),
        CanonicalMarketHash.marketBaseSnapshot(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 participant open input。
   *
   * @param value 要验证的 participant open input
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyParticipantOpenInput(
      ParticipantOpenInput value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.PARTICIPANT_OPEN_INPUT,
        value.inputHash(),
        CanonicalMarketHash.participantOpenInput(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 participant liquidity input。
   *
   * @param value 要验证的 participant liquidity input
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyParticipantLiquidityInput(
      ParticipantLiquidityInput value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT,
        value.inputHash(),
        CanonicalMarketHash.participantLiquidityInput(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 impact state。
   *
   * @param value 要验证的 impact state
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyImpactState(ImpactState value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.IMPACT_STATE,
        value.impactStateHash(),
        CanonicalMarketHash.impactState(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 liquidity snapshot。
   *
   * @param value 要验证的 liquidity snapshot
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyLiquiditySnapshot(
      LiquiditySnapshot value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.LIQUIDITY_SNAPSHOT,
        value.snapshotHash(),
        CanonicalMarketHash.liquiditySnapshot(value));
  }

  /**
   * 针对已存储的规范哈希验证一个 liquidity day state。
   *
   * @param value 要验证的 liquidity day state
   * @return 不可变的验证结果
   * @throws NullPointerException 如果 {@code value} 为 null
   * @throws IllegalArgumentException 如果已存储或重新计算的哈希违反了哈希引用 契约
   */
  public static MarketObjectHashVerificationResultV1 verifyLiquidityDayState(
      LiquidityDayState value) {
    Objects.requireNonNull(value, "value");
    return verify(
        MarketObjectKindV1.LIQUIDITY_DAY_STATE,
        value.liquidityDayStateHash(),
        CanonicalMarketHash.liquidityDayState(value));
  }

  private static MarketObjectHashVerificationResultV1 verify(
      MarketObjectKindV1 objectKind, String storedHash, String recomputedHash) {
    NonGenesisHashRefV1 checkedStoredHash = new NonGenesisHashRefV1(storedHash);
    NonGenesisHashRefV1 checkedRecomputedHash = new NonGenesisHashRefV1(recomputedHash);
    OfflineMarketVerificationStatusV1 status =
        checkedStoredHash.value().equals(checkedRecomputedHash.value())
            ? OfflineMarketVerificationStatusV1.MATCH
            : OfflineMarketVerificationStatusV1.MISMATCH;
    return new MarketObjectHashVerificationResultV1(
        status, objectKind, checkedStoredHash, checkedRecomputedHash);
  }

  /** 不可变的规范哈希引用，要求恰好 64 个小写十六进制字符。 */
  public static final class HashRefV1 {
    private final String value;

    /**
     * 创建一个经过验证的哈希引用。
     *
     * @param value 恰好 64 个小写十六进制字符
     * @throws NullPointerException 如果 {@code value} 为 null
     * @throws IllegalArgumentException 如果 {@code value} 不是恰好 64 个小写十六进制 字符
     */
    public HashRefV1(String value) {
      this.value = MarketSnapshotHashes.requireHashRef(value, "value");
    }

    /**
     * 返回经过验证的哈希文本。
     *
     * @return 恰好 64 个小写十六进制字符
     */
    public String value() {
      return value;
    }
  }

  /** 不可变的非创世（non-genesis）哈希引用。 */
  public static final class NonGenesisHashRefV1 {
    private final HashRefV1 hashRef;

    /**
     * 创建一个经过验证的非创世哈希引用。
     *
     * @param value 恰好 64 个小写十六进制字符，且不是全零哨兵值
     * @throws NullPointerException 如果 {@code value} 为 null
     * @throws IllegalArgumentException 如果 {@code value} 无效或是全零创世 哨兵值
     */
    public NonGenesisHashRefV1(String value) {
      this.hashRef = new HashRefV1(MarketSnapshotHashes.requireNonGenesisHashRef(value, "value"));
    }

    /**
     * 返回经过验证的非创世哈希文本。
     *
     * @return 恰好 64 个小写十六进制字符，且不是全零哨兵值
     */
    public String value() {
      return hashRef.value();
    }
  }

  /** 一个 Stage 2A 市场对象的稳定、机器可读的 kind。 */
  public enum MarketObjectKindV1 {
    /** Instrument specification 对象。 */
    INSTRUMENT_SPEC,

    /** Market base snapshot 对象。 */
    MARKET_BASE_SNAPSHOT,

    /** Participant open input 对象。 */
    PARTICIPANT_OPEN_INPUT,

    /** Participant liquidity input 对象。 */
    PARTICIPANT_LIQUIDITY_INPUT,

    /** Impact state 对象。 */
    IMPACT_STATE,

    /** Liquidity snapshot 对象。 */
    LIQUIDITY_SNAPSHOT,

    /** Liquidity day state 对象。 */
    LIQUIDITY_DAY_STATE
  }

  /** 一次对象本地哈希验证的结果状态。 */
  public enum OfflineMarketVerificationStatusV1 {
    /** 已存储哈希与重新计算的哈希相等。 */
    MATCH,

    /** 已存储哈希与重新计算的哈希不同。 */
    MISMATCH
  }

  /** 验证一个市场对象已存储规范哈希的不可变结果。 */
  public static final class MarketObjectHashVerificationResultV1 {
    private final OfflineMarketVerificationStatusV1 status;
    private final MarketObjectKindV1 objectKind;
    private final NonGenesisHashRefV1 storedHash;
    private final NonGenesisHashRefV1 recomputedHash;

    MarketObjectHashVerificationResultV1(
        OfflineMarketVerificationStatusV1 status,
        MarketObjectKindV1 objectKind,
        NonGenesisHashRefV1 storedHash,
        NonGenesisHashRefV1 recomputedHash) {
      this.status = Objects.requireNonNull(status, "status");
      this.objectKind = Objects.requireNonNull(objectKind, "objectKind");
      this.storedHash = Objects.requireNonNull(storedHash, "storedHash");
      this.recomputedHash = Objects.requireNonNull(recomputedHash, "recomputedHash");
    }

    /**
     * 返回验证状态。
     *
     * @return 验证状态
     */
    public OfflineMarketVerificationStatusV1 status() {
      return status;
    }

    /**
     * 返回被验证的对象 kind。
     *
     * @return 被验证的对象 kind
     */
    public MarketObjectKindV1 objectKind() {
      return objectKind;
    }

    /**
     * 返回对象存储的哈希。
     *
     * @return 已存储的哈希
     */
    public NonGenesisHashRefV1 storedHash() {
      return storedHash;
    }

    /**
     * 返回通过规范编码器重新计算的哈希。
     *
     * @return 重新计算的哈希
     */
    public NonGenesisHashRefV1 recomputedHash() {
      return recomputedHash;
    }
  }
}
