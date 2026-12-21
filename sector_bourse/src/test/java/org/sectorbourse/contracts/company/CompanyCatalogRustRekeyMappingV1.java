/*
 * 职责：保存 Java Core 到 Rust HISTORY 公司目录重键的完整不可变映射集。
 * 边界：只描述旧键到目标键的一次迁移，不读取存档、不调用原生层、不修改运行时。
 * 失败语义：空标识、非法 SHA-256、链式映射、重复目标或目标占用旧键时拒绝构造。
 */
package org.sectorbourse.contracts.company;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Rust live HISTORY 公司目录重键所需的完整显式映射。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification = "Every returned map is an unmodifiable copy of a private TreeMap.")
public final class CompanyCatalogRustRekeyMappingV1 {
  private final Map<String, String> instrumentIds;
  private final Map<String, String> companyIds;
  private final Map<String, String> impactStateHashes;
  private final Map<String, String> participantOpenInputHashes;
  private final Map<String, String> positionPayloadHashes;
  private final Map<String, String> terminationPlanIds;
  private final Map<String, String> terminationQuoteIds;
  private final Map<String, String> terminationQuoteHashes;
  private final Map<String, String> terminationCompanyStateHashes;
  private final Map<String, String> terminationMarketEvidenceHashes;
  private final Map<String, String> terminationBatchIdentityHashes;

  /**
   * 创建经过完整词法、目标唯一性和链式冲突校验的映射集。
   *
   * @param instrumentIds 旧股票工具主键到目标主键的完整映射
   * @param companyIds 旧公司主键到目标公司主键的完整映射
   * @param impactStateHashes 旧 impact-state 哈希到目标哈希的完整映射
   * @param participantOpenInputHashes 旧参与者开日输入哈希到目标哈希的完整映射
   * @param positionPayloadHashes 可重算旧持仓载荷哈希到目标哈希的映射
   * @param terminationPlanIds 终止计划身份的完整映射
   * @param terminationQuoteIds 终止报价身份的完整映射
   * @param terminationQuoteHashes 终止报价哈希的完整映射
   * @param terminationCompanyStateHashes 终止公司状态哈希的完整映射
   * @param terminationMarketEvidenceHashes 终止市场证据哈希的完整映射
   * @param terminationBatchIdentityHashes 终止批次身份的完整映射
   */
  public CompanyCatalogRustRekeyMappingV1(
      Map<String, String> instrumentIds,
      Map<String, String> companyIds,
      Map<String, String> impactStateHashes,
      Map<String, String> participantOpenInputHashes,
      Map<String, String> positionPayloadHashes,
      Map<String, String> terminationPlanIds,
      Map<String, String> terminationQuoteIds,
      Map<String, String> terminationQuoteHashes,
      Map<String, String> terminationCompanyStateHashes,
      Map<String, String> terminationMarketEvidenceHashes,
      Map<String, String> terminationBatchIdentityHashes) {
    this.instrumentIds = validate(instrumentIds, false, "instrumentIds");
    this.companyIds = validate(companyIds, false, "companyIds");
    this.impactStateHashes = validate(impactStateHashes, true, "impactStateHashes");
    this.participantOpenInputHashes =
        validate(participantOpenInputHashes, true, "participantOpenInputHashes");
    this.positionPayloadHashes = validate(positionPayloadHashes, true, "positionPayloadHashes");
    this.terminationPlanIds = validate(terminationPlanIds, false, "terminationPlanIds");
    this.terminationQuoteIds = validate(terminationQuoteIds, false, "terminationQuoteIds");
    this.terminationQuoteHashes = validate(terminationQuoteHashes, true, "terminationQuoteHashes");
    this.terminationCompanyStateHashes =
        validate(terminationCompanyStateHashes, true, "terminationCompanyStateHashes");
    this.terminationMarketEvidenceHashes =
        validate(terminationMarketEvidenceHashes, true, "terminationMarketEvidenceHashes");
    this.terminationBatchIdentityHashes =
        validate(terminationBatchIdentityHashes, true, "terminationBatchIdentityHashes");
  }

  public Map<String, String> instrumentIds() {
    return instrumentIds;
  }

  public Map<String, String> companyIds() {
    return companyIds;
  }

  public Map<String, String> impactStateHashes() {
    return impactStateHashes;
  }

  public Map<String, String> participantOpenInputHashes() {
    return participantOpenInputHashes;
  }

  public Map<String, String> positionPayloadHashes() {
    return positionPayloadHashes;
  }

  public Map<String, String> terminationPlanIds() {
    return terminationPlanIds;
  }

  public Map<String, String> terminationQuoteIds() {
    return terminationQuoteIds;
  }

  public Map<String, String> terminationQuoteHashes() {
    return terminationQuoteHashes;
  }

  public Map<String, String> terminationCompanyStateHashes() {
    return terminationCompanyStateHashes;
  }

  public Map<String, String> terminationMarketEvidenceHashes() {
    return terminationMarketEvidenceHashes;
  }

  public Map<String, String> terminationBatchIdentityHashes() {
    return terminationBatchIdentityHashes;
  }

  public boolean isEmpty() {
    return instrumentIds.isEmpty()
        && companyIds.isEmpty()
        && impactStateHashes.isEmpty()
        && participantOpenInputHashes.isEmpty()
        && positionPayloadHashes.isEmpty()
        && terminationPlanIds.isEmpty()
        && terminationQuoteIds.isEmpty()
        && terminationQuoteHashes.isEmpty()
        && terminationCompanyStateHashes.isEmpty()
        && terminationMarketEvidenceHashes.isEmpty()
        && terminationBatchIdentityHashes.isEmpty();
  }

  private static Map<String, String> validate(
      Map<String, String> source, boolean sha256, String field) {
    Objects.requireNonNull(source, field);
    TreeMap<String, String> checked = new TreeMap<String, String>();
    TreeMap<String, String> targets = new TreeMap<String, String>();
    for (Map.Entry<String, String> entry : source.entrySet()) {
      String legacy = requireValue(entry.getKey(), sha256, field);
      String target = requireValue(entry.getValue(), sha256, field);
      String previousSource = targets.put(target, legacy);
      if (previousSource != null) {
        throw new IllegalArgumentException(field + " contains duplicate migration targets");
      }
      checked.put(legacy, target);
    }
    for (Map.Entry<String, String> entry : checked.entrySet()) {
      String next = checked.get(entry.getValue());
      if (next != null && !next.equals(entry.getValue())) {
        throw new IllegalArgumentException(field + " contains a chained migration mapping");
      }
    }
    return Collections.unmodifiableMap(checked);
  }

  private static String requireValue(String value, boolean sha256, String field) {
    Objects.requireNonNull(value, field);
    if (sha256) {
      if (value.length() != 64) {
        throw new IllegalArgumentException(field + " contains an invalid SHA-256");
      }
      for (int index = 0; index < value.length(); index++) {
        char character = value.charAt(index);
        if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
          throw new IllegalArgumentException(field + " contains an invalid SHA-256");
        }
      }
      return value;
    }
    if (value.isEmpty() || value.length() > 128) {
      throw new IllegalArgumentException(field + " contains an invalid identifier");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(field + " contains an invalid identifier");
      }
    }
    return value;
  }
}
