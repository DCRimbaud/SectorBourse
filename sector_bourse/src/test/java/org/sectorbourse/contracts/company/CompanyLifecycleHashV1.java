// 公司生命周期证据的稳定派生哈希门面，仅暴露事件标识、事件幂等键、覆盖市场指纹集与所有权证据四类派生。
// 不变量：所有派生键以固定域分隔常量（如 COMPANY_EVENT_ID_V1）绑定，输入标识经长度与字符校验，输出恒为小写 SHA-256。
// 指纹集与所有权证据哈希对观测列表排序后拼接，与输入顺序无关；空集与含空元素均被拒绝。
// 失败语义：空指针或非法标识直接抛出异常，不产生部分哈希；该类不暴露通用规范化编码器，防止跨契约复用导致哈希漂移。

package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 面向公司生命周期证据的类型化派生哈希 API。
 *
 * <p>该 API 仅暴露稳定的事件键和市场指纹集派生。它不 暴露不可变公司契约所使用的通用规范化编码器。
 */
public final class CompanyLifecycleHashV1 {
  private CompanyLifecycleHashV1() {}

  /**
   * 从批次键和公司身份派生稳定的事件标识。
   *
   * @param batchIdempotencyKey 批次幂等键
   * @param companyId 公司身份
   * @return 小写 SHA-256 事件标识
   */
  public static String eventId(String batchIdempotencyKey, String companyId) {
    return CompanyCanonicalHash.derivedKey(
        "COMPANY_EVENT_ID_V1",
        CompanyContractText.requireIdentifier(batchIdempotencyKey, "batchIdempotencyKey", 128),
        CompanyContractText.requireIdentifier(companyId, "companyId", 128));
  }

  /**
   * 从批次键和公司身份派生稳定的事件幂等键。
   *
   * @param batchIdempotencyKey 批次幂等键
   * @param companyId 公司身份
   * @return 小写 SHA-256 事件幂等键
   */
  public static String eventKey(String batchIdempotencyKey, String companyId) {
    return CompanyCanonicalHash.derivedKey(
        "COMPANY_EVENT_KEY_V1",
        CompanyContractText.requireIdentifier(batchIdempotencyKey, "batchIdempotencyKey", 128),
        CompanyContractText.requireIdentifier(companyId, "companyId", 128));
  }

  /**
   * 派生规范化的覆盖市场指纹集哈希。
   *
   * @param observations 规范化观测集
   * @return 小写 SHA-256 指纹集哈希
   */
  public static String fingerprintSetHash(List<CompanyMarketObservationV1> observations) {
    Objects.requireNonNull(observations, "observations");
    List<String> values = new ArrayList<String>();
    for (CompanyMarketObservationV1 observation : observations) {
      CompanyMarketObservationV1 checked = Objects.requireNonNull(observation, "observation");
      values.add(
          checked.marketId()
              + ":"
              + checked.marketInstanceId()
              + ":"
              + checked.marketFingerprintHash()
              + ":"
              + checked.marketGeneration());
    }
    Collections.sort(values);
    StringBuilder payload = new StringBuilder();
    for (String value : values) {
      payload.append(value).append('|');
    }
    return CompanyCanonicalHash.derivedKey(
        "COMPANY_MARKET_FINGERPRINT_SET_V1", "", payload.toString());
  }

  /**
   * 为规范化观测集派生规范化的所有权证据哈希。
   *
   * <p>该哈希将每个覆盖市场与其所有权类别及可选的所有者派系绑定。它是 独立于显示文本的，且不替代公司身份。
   *
   * @param observations 规范化观测集
   * @return 小写 SHA-256 所有权证据哈希
   */
  public static String ownershipEvidenceHash(List<CompanyMarketObservationV1> observations) {
    Objects.requireNonNull(observations, "observations");
    List<String> values = new ArrayList<String>();
    for (CompanyMarketObservationV1 observation : observations) {
      CompanyMarketObservationV1 checked = Objects.requireNonNull(observation, "observation");
      values.add(
          checked.marketId()
              + ":"
              + checked.ownership().name()
              + ":"
              + (checked.ownerFactionId().isPresent() ? checked.ownerFactionId().get() : ""));
    }
    Collections.sort(values);
    StringBuilder payload = new StringBuilder();
    for (String value : values) {
      payload.append(value).append('|');
    }
    return CompanyCanonicalHash.derivedKey("COMPANY_OWNERSHIP_EVIDENCE_V1", "", payload.toString());
  }
}
