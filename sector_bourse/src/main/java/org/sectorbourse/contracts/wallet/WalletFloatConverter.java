/*
 * 职责：把游戏 binary32 值转交 Rust ABI152 投影规范文本、位模式和固定精度金额。
 * 边界：Java 不执行 Float.toString 复现、十进制缩放或 HALF_UP 舍入。
 */
package org.sectorbourse.contracts.wallet;

import sxb.protocol.SxbOp152ProjectWalletObservationRequestV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationResultV1T;

/** 通过 ABI152 获取 binary32 规范文本、原始位模式和万分之一信用点金额。 */
public final class WalletFloatConverter {
  /** 阻止实例化这个无状态转换器。 */
  private WalletFloatConverter() {}

  /**
   * 将一个观测到的钱包值转换为万分之一的信用。
   *
   * @param value 由 Starsector 的可变钱包值返回的原始值
   * @return 不可变的转换结果；无效输入不携带任何账本金额
   */
  public static WalletFloatConversion convert(float value) {
    SxbOp152ProjectWalletObservationRequestV1T request =
        WalletObservationProtocolV1.request("CONVERT_FLOAT");
    request.setHasObservedValue(true);
    request.setObservedValue(value);
    SxbOp152ProjectWalletObservationResultV1T result = WalletObservationProtocolV1.invoke(request);
    return WalletFloatConversion.fromWire(result);
  }
}
