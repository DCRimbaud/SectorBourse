// 单个发行人、上市系列与工具标识的不可变只读投影，非权威来源。
// 输入为模式版本、规范编码版本、三个稳定标识符、源链接版本与非创世源链接哈希；
// 标识符须匹配规范正则，版本须为当前市场版本且非负，否则抛出非法参数异常。
// 构造时通过 OfflineCanonicalHash 推导非创世规范投影哈希，equals/hashCode 覆盖全部字段。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/**
 * 单个发行人、上市系列与工具标识的不可变只读投影。
 *
 * <p>此投影并非发行人指派或上市生命周期的权威来源。未来的 生产解析器必须从与模组无关的经济合约中获取它，并独立验证源 链接。
 */
public final class IssuerInstrumentIdentityProjectionV1 {
  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");
  private static final Pattern INSTRUMENT_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,63}");

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String issuerId;
  private final String listingSeriesId;
  private final String instrumentId;
  private final long sourceLinkVersion;
  private final NonGenesisHashRefV1 sourceLinkHash;
  private final NonGenesisHashRefV1 projectionHash;

  private IssuerInstrumentIdentityProjectionV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String issuerId,
      String listingSeriesId,
      String instrumentId,
      long sourceLinkVersion,
      NonGenesisHashRefV1 sourceLinkHash) {
    requireVersions(schemaVersion, canonicalEncodingVersion);
    requireNonNegative(sourceLinkVersion, "sourceLinkVersion");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.issuerId = requireStableId(issuerId, "issuerId");
    this.listingSeriesId = requireStableId(listingSeriesId, "listingSeriesId");
    this.instrumentId = requireInstrumentId(instrumentId, "instrumentId");
    this.sourceLinkVersion = sourceLinkVersion;
    this.sourceLinkHash = Objects.requireNonNull(sourceLinkHash, "sourceLinkHash");
    this.projectionHash = OfflineCanonicalHash.issuerInstrumentIdentityProjection(this);
  }

  /**
   * 创建经过验证的不可变标识投影并推导其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param issuerId 通用稳定发行人标识符
   * @param listingSeriesId 通用稳定上市系列标识符
   * @param instrumentId 规范 Stage 2A 工具标识符
   * @param sourceLinkVersion 源标识链接的非负版本
   * @param sourceLinkHash 只读经济源链接的非创世哈希
   * @return 带有推导规范哈希的不可变标识投影
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本为负或任何标识符格式错误
   */
  public static IssuerInstrumentIdentityProjectionV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String issuerId,
      String listingSeriesId,
      String instrumentId,
      long sourceLinkVersion,
      NonGenesisHashRefV1 sourceLinkHash) {
    return new IssuerInstrumentIdentityProjectionV1(
        schemaVersion,
        canonicalEncodingVersion,
        issuerId,
        listingSeriesId,
        instrumentId,
        sourceLinkVersion,
        sourceLinkHash);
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
   * 返回稳定发行人标识符。
   *
   * @return 通用稳定发行人 ID
   */
  public String issuerId() {
    return issuerId;
  }

  /**
   * 返回稳定上市系列标识符。
   *
   * @return 通用稳定上市系列 ID
   */
  public String listingSeriesId() {
    return listingSeriesId;
  }

  /**
   * 返回规范工具标识符。
   *
   * @return 规范 Stage 2A 工具 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回源标识链接版本。
   *
   * @return 非负的源链接版本
   */
  public long sourceLinkVersion() {
    return sourceLinkVersion;
  }

  /**
   * 返回非创世源标识链接哈希。
   *
   * @return 不可变的非创世哈希引用
   */
  public NonGenesisHashRefV1 sourceLinkHash() {
    return sourceLinkHash;
  }

  /**
   * 返回推导出的规范投影哈希。
   *
   * @return 非创世规范投影哈希
   */
  public NonGenesisHashRefV1 projectionHash() {
    return projectionHash;
  }

  /**
   * 比较每个规范投影字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof IssuerInstrumentIdentityProjectionV1)) {
      return false;
    }
    IssuerInstrumentIdentityProjectionV1 that = (IssuerInstrumentIdentityProjectionV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && sourceLinkVersion == that.sourceLinkVersion
        && issuerId.equals(that.issuerId)
        && listingSeriesId.equals(that.listingSeriesId)
        && instrumentId.equals(that.instrumentId)
        && sourceLinkHash.value().equals(that.sourceLinkHash.value())
        && projectionHash.value().equals(that.projectionHash.value());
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
        issuerId,
        listingSeriesId,
        instrumentId,
        sourceLinkVersion,
        sourceLinkHash.value(),
        projectionHash.value());
  }

  private static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical generic stable ID");
    }
    return value;
  }

  private static String requireInstrumentId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!INSTRUMENT_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical instrument ID");
    }
    return value;
  }

  private static void requireVersions(int schemaVersion, int canonicalEncodingVersion) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
  }

  private static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }
}
