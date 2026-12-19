/*
 * 职责：表示本地化资源格式错误、缺失 canonical 文本或资源读取失败。
 * 边界：异常只用于资源加载/校验边界，不承载业务拒绝或交易结果。
 */
package org.sectorbourse.ui.localization;

/** 本地化资源格式错误或缺少 canonical 文本时抛出。 */
public final class UiLocalizationException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** 创建本地化失败，并保留稳定机器描述。 */
  public UiLocalizationException(String message) {
    super(message);
  }

  /** 创建携带原始原因的本地化失败。 */
  public UiLocalizationException(String message, Throwable cause) {
    super(message, cause);
  }
}
