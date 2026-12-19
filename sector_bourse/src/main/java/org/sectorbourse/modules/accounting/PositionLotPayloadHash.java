/*
 * 职责：一个提交的位置批次有效负载的确定性内部哈希。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import java.util.List;
import org.sectorbourse.contracts.account.PositionLotPayloadHashVerifier;
import org.sectorbourse.contracts.account.PositionLotV1;

/** 一个提交的位置批次有效负载的确定性内部哈希。 */
final class PositionLotPayloadHash {
  /** 创建一个无状态助手。 */
  private PositionLotPayloadHash() {}

  /** 在完整的帐户/版本有效负载上计算小写的 SHA-256 哈希值。 */
  static String compute(String accountId, long version, List<PositionLotV1> lots) {
    return PositionLotPayloadHashVerifier.recompute(accountId, version, lots);
  }
}
