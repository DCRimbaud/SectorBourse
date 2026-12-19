/*
 * 职责：定义交易终端可发出的稳定呈现意图及其本地化标签键。
 * 边界：意图名称不是业务授权；实际权限、幂等和提交结果由应用端口与内核决定。
 */
package org.sectorbourse.ui;

/** 命令意图只表达呈现层动作，不实现业务逻辑。 */
public enum CommandIntent {
  /** 预览当前订单票据。 */
  PREVIEW("sxb.ui.command.preview"),
  /** 提交一次已复核的订单意图。 */
  SUBMIT("sxb.ui.command.submit"),
  /** 取消选中订单或本地对话框。 */
  CANCEL("sxb.ui.command.cancel"),
  /** 切换到另一个工作区。 */
  NAVIGATE("sxb.ui.command.navigate"),
  /** 重新加载已提交快照。 */
  REFRESH("sxb.ui.command.refresh"),
  /** 导出本地诊断摘要。 */
  EXPORT_DIAGNOSTICS("sxb.ui.command.export_diagnostics");

  private final String labelKey;

  CommandIntent(String labelKey) {
    this.labelKey = UiResourceKey.require(labelKey);
  }

  public String labelKey() {
    return labelKey;
  }

  public String accessibilityKey() {
    return labelKey + ".accessibility";
  }
}
