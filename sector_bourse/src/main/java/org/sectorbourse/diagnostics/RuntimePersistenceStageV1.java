/*
 * 职责：定义游戏内持久化性能采样的五个稳定阶段及紧凑阶段码。
 * 边界：只作为诊断枚举，不读取存档、不包含状态或游戏适配器依赖。
 * 失败语义：未知阶段码直接拒绝，调用方只传入内部固定阶段码。
 */
package org.sectorbourse.diagnostics;

/** 游戏内保存、恢复与钱包 checkpoint 的稳定性能阶段。 */
public enum RuntimePersistenceStageV1 {
  STATE_LOAD("LOD"),
  RUNTIME_RESTORE("RST"),
  BOOTSTRAP("BOT"),
  SAVE("SAV"),
  WALLET_CHECKPOINT("WAL");

  private final String code;

  RuntimePersistenceStageV1(String code) {
    this.code = code;
  }

  /** 返回用于日志、JSON 和验收报告的紧凑阶段码。 */
  public String code() {
    return code;
  }

  /** 从紧凑阶段码恢复阶段，不创建中间对象。 */
  public static RuntimePersistenceStageV1 fromCode(String code) {
    if ("LOD".equals(code)) {
      return STATE_LOAD;
    }
    if ("RST".equals(code)) {
      return RUNTIME_RESTORE;
    }
    if ("BOT".equals(code)) {
      return BOOTSTRAP;
    }
    if ("SAV".equals(code)) {
      return SAVE;
    }
    if ("WAL".equals(code)) {
      return WALLET_CHECKPOINT;
    }
    throw new IllegalArgumentException("unknown persistence stage code: " + code);
  }
}
