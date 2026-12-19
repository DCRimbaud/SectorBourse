/*
 * 职责：定义 Rust JNI 读取边界的五个稳定性能采样阶段及紧凑阶段码。
 * 边界：只作为诊断枚举，不携带调用结果、账户数据或游戏适配器依赖。
 * 失败语义：未知阶段码直接拒绝，调用方只传入内部固定阶段码。
 */
package org.sectorbourse.diagnostics;

/** Rust JNI 终端读取的稳定阶段标识。 */
public enum RuntimeJniStageV1 {
  OBSERVATION("OBS"),
  MARKET("MKT"),
  ACCOUNT("ACC"),
  ORDER("ORD"),
  RISK("RSK");

  private final String code;

  RuntimeJniStageV1(String code) {
    this.code = code;
  }

  /** 返回用于日志、JSON 和验收报告的紧凑阶段码。 */
  public String code() {
    return code;
  }

  /** 从紧凑阶段码恢复阶段，不创建中间对象。 */
  public static RuntimeJniStageV1 fromCode(String code) {
    if ("OBS".equals(code)) {
      return OBSERVATION;
    }
    if ("MKT".equals(code)) {
      return MARKET;
    }
    if ("ACC".equals(code)) {
      return ACCOUNT;
    }
    if ("ORD".equals(code)) {
      return ORDER;
    }
    if ("RSK".equals(code)) {
      return RISK;
    }
    throw new IllegalArgumentException("unknown JNI stage code: " + code);
  }
}
