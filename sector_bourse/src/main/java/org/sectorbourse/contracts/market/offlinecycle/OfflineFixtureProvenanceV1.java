// 单个非生产环境离线市场测试固件的不可变来源审计元数据。
// 仅记录固件与生成器标识、版本、来源类型及内容哈希，不读取固件文件也不授权生产执行。
// 不变量：sourceKind 必须为 NON_PRODUCTION_OFFLINE，productionEligible 强制为 false。
// 构造时推导非创世规范来源哈希，equals/hashCode 覆盖全部来源字段。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/**
 * 单个非生产环境离线市场测试固件的不可变来源信息。
 *
 * <p>该类型刻意仅限于审计元数据。它不会读取固件文件、证明 固件内容源自游戏，或授权生产环境执行。
 */
public final class OfflineFixtureProvenanceV1 {
  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String fixtureId;
  private final long fixtureVersion;
  private final String generatorId;
  private final long generatorVersion;
  private final OfflineFixtureSourceKindV1 sourceKind;
  private final boolean productionEligible;
  private final NonGenesisHashRefV1 fixtureContentHash;
  private final NonGenesisHashRefV1 provenanceHash;

  private OfflineFixtureProvenanceV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureId,
      long fixtureVersion,
      String generatorId,
      long generatorVersion,
      OfflineFixtureSourceKindV1 sourceKind,
      boolean productionEligible,
      NonGenesisHashRefV1 fixtureContentHash) {
    requireVersions(schemaVersion, canonicalEncodingVersion);
    requireNonNegative(fixtureVersion, "fixtureVersion");
    requireNonNegative(generatorVersion, "generatorVersion");
    Objects.requireNonNull(sourceKind, "sourceKind");
    if (sourceKind != OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE) {
      throw new IllegalArgumentException(
          "sourceKind must be NON_PRODUCTION_OFFLINE for the offline MVS");
    }
    if (productionEligible) {
      throw new IllegalArgumentException("productionEligible must be false");
    }

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.fixtureId = requireStableId(fixtureId, "fixtureId");
    this.fixtureVersion = fixtureVersion;
    this.generatorId = requireStableId(generatorId, "generatorId");
    this.generatorVersion = generatorVersion;
    this.sourceKind = sourceKind;
    this.productionEligible = false;
    this.fixtureContentHash = Objects.requireNonNull(fixtureContentHash, "fixtureContentHash");
    this.provenanceHash = OfflineCanonicalHash.fixtureProvenance(this);
  }

  /**
   * 创建经过校验的不可变固件来源信息，并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param fixtureId 通用稳定固件标识符
   * @param fixtureVersion 非负固件版本
   * @param generatorId 通用稳定生成器标识符
   * @param generatorVersion 非负生成器版本
   * @param sourceKind 固件来源类型，必须为非生产环境离线
   * @param productionEligible 生产环境资格，必须为 {@code false}
   * @param fixtureContentHash 对不可变固件内容的非创世承诺
   * @return 带有推导出的规范哈希的不可变固件来源信息
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本为负或任何字段违反本契约
   */
  public static OfflineFixtureProvenanceV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureId,
      long fixtureVersion,
      String generatorId,
      long generatorVersion,
      OfflineFixtureSourceKindV1 sourceKind,
      boolean productionEligible,
      NonGenesisHashRefV1 fixtureContentHash) {
    return new OfflineFixtureProvenanceV1(
        schemaVersion,
        canonicalEncodingVersion,
        fixtureId,
        fixtureVersion,
        generatorId,
        generatorVersion,
        sourceKind,
        productionEligible,
        fixtureContentHash);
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
   * 返回稳定的固件标识符。
   *
   * @return 通用稳定固件 ID
   */
  public String fixtureId() {
    return fixtureId;
  }

  /**
   * 返回固件版本。
   *
   * @return 非负固件版本
   */
  public long fixtureVersion() {
    return fixtureVersion;
  }

  /**
   * 返回稳定的生成器标识符。
   *
   * @return 通用稳定生成器 ID
   */
  public String generatorId() {
    return generatorId;
  }

  /**
   * 返回生成器版本。
   *
   * @return 非负生成器版本
   */
  public long generatorVersion() {
    return generatorVersion;
  }

  /**
   * 返回固件来源类型。
   *
   * @return 非生产环境离线来源类型
   */
  public OfflineFixtureSourceKindV1 sourceKind() {
    return sourceKind;
  }

  /**
   * 报告此固件是否可进入生产环境执行。
   *
   * @return 在本契约中始终为 {@code false}
   */
  public boolean productionEligible() {
    return productionEligible;
  }

  /**
   * 返回非创世的固件内容承诺。
   *
   * @return 不可变的非创世哈希引用
   */
  public NonGenesisHashRefV1 fixtureContentHash() {
    return fixtureContentHash;
  }

  /**
   * 返回推导出的规范来源哈希。
   *
   * @return 非创世规范来源哈希
   */
  public NonGenesisHashRefV1 provenanceHash() {
    return provenanceHash;
  }

  /**
   * 比较每一个规范来源字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineFixtureProvenanceV1)) {
      return false;
    }
    OfflineFixtureProvenanceV1 that = (OfflineFixtureProvenanceV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && fixtureVersion == that.fixtureVersion
        && generatorVersion == that.generatorVersion
        && productionEligible == that.productionEligible
        && fixtureId.equals(that.fixtureId)
        && generatorId.equals(that.generatorId)
        && sourceKind == that.sourceKind
        && fixtureContentHash.value().equals(that.fixtureContentHash.value())
        && provenanceHash.value().equals(that.provenanceHash.value());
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
        fixtureId,
        fixtureVersion,
        generatorId,
        generatorVersion,
        sourceKind,
        productionEligible,
        fixtureContentHash.value(),
        provenanceHash.value());
  }

  private static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical generic stable ID");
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
