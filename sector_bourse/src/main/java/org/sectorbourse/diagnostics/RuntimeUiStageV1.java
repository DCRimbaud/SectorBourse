/*
 * 职责：定义终端主线程业务阶段的稳定性能采样标识及紧凑阶段码。
 * 边界：只作为诊断枚举，不读取游戏对象、业务状态或宿主持有量。
 * 失败语义：未知阶段码直接拒绝，调用方只能传入内部固定阶段。
 */
package org.sectorbourse.diagnostics;

/** 主线程业务阶段的稳定性能采样标识。 */
public enum RuntimeUiStageV1 {
  DAY_ADVANCE("DAY"),
  ECONOMY_REFRESH("ECO"),
  REGION_REBUILD("RGN");

  private final String code;

  RuntimeUiStageV1(String code) {
    this.code = code;
  }

  /** 返回用于日志、JSON 和验收报告的紧凑阶段码。 */
  public String code() {
    return code;
  }

  /** 从紧凑阶段码恢复阶段，不创建中间对象。 */
  public static RuntimeUiStageV1 fromCode(String code) {
    if ("DAY".equals(code)) {
      return DAY_ADVANCE;
    }
    if ("ECO".equals(code)) {
      return ECONOMY_REFRESH;
    }
    if ("RGN".equals(code)) {
      return REGION_REBUILD;
    }
    throw new IllegalArgumentException("unknown UI stage code: " + code);
  }
}
