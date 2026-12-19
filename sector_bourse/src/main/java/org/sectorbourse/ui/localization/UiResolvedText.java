/*
 * 职责：记录请求 locale、实际提供文本的 locale、回退深度和最终消息。
 * 边界：精确命中与回退证据必须一致；该结果不参与业务哈希。
 */
package org.sectorbourse.ui.localization;

import java.util.Objects;

/** 带有请求区域、实际区域和回退深度证据的单条本地化消息。 */
public final class UiResolvedText {
  /** 调用方最初请求的规范化区域。 */
  private final String requestedLocale;

  /** 最终提供文本的区域。 */
  private final String resolvedLocale;

  /** 零表示精确命中，正数表示经过回退。 */
  private final int fallbackDepth;

  /** 实际命中的不可变本地化消息。 */
  private final UiMessage message;

  /** 创建解析结果；请求区域与实际区域必须和回退深度保持一致。 */
  public UiResolvedText(
      String requestedLocale, String resolvedLocale, int fallbackDepth, UiMessage message) {
    this.requestedLocale = Objects.requireNonNull(requestedLocale, "requestedLocale");
    this.resolvedLocale = Objects.requireNonNull(resolvedLocale, "resolvedLocale");
    if (fallbackDepth < 0) {
      throw new IllegalArgumentException("fallbackDepth must be non-negative");
    }
    if (fallbackDepth == 0 && !requestedLocale.equals(resolvedLocale)) {
      throw new IllegalArgumentException("exact lookup requires matching locales");
    }
    if (fallbackDepth > 0 && requestedLocale.equals(resolvedLocale)) {
      throw new IllegalArgumentException("fallback lookup requires different locales");
    }
    this.fallbackDepth = fallbackDepth;
    this.message = Objects.requireNonNull(message, "message");
  }

  public String requestedLocale() {
    return requestedLocale;
  }

  public String resolvedLocale() {
    return resolvedLocale;
  }

  public int fallbackDepth() {
    return fallbackDepth;
  }

  /** 判断请求区域是否未直接提供文本。 */
  public boolean usedFallback() {
    return fallbackDepth > 0;
  }

  public UiMessage message() {
    return message;
  }

  public String text() {
    return message.text();
  }
}
