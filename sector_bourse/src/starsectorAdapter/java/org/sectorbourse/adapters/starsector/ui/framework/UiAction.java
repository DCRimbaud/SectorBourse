/*
 * 职责：携带类型化 UI 意图、schema 版本、已提交上下文和稳定幂等键。
 * 输入/输出：页面意图值输出不可变 Action；宿主 dispatcher 负责后续路由。
 * 边界：Action 不执行权限、余额或订单校验，也不修改内核状态。
 * 失败语义：非法 actionType、幂等键或上下文在构造时拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 跨 UI 边界提交的不可变 Action，携带已提交上下文和幂等键。
 *
 * @param <T> 页面意图载荷类型
 */
public final class UiAction<T> {
  private static final Pattern STABLE_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,96}$");
  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

  private final int schemaVersion;
  private final String actionType;
  private final String idempotencyKey;
  private final UiViewContext context;
  private final Optional<T> payload;

  private UiAction(
      int schemaVersion,
      String actionType,
      String idempotencyKey,
      UiViewContext context,
      Optional<T> payload) {
    if (schemaVersion <= 0) {
      throw new IllegalArgumentException("schemaVersion must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.actionType = requireStableId(actionType, "actionType");
    Objects.requireNonNull(idempotencyKey, "idempotencyKey");
    if (!IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
      throw new IllegalArgumentException("invalid idempotencyKey");
    }
    this.idempotencyKey = idempotencyKey;
    this.context = Objects.requireNonNull(context, "context");
    this.payload = Objects.requireNonNull(payload, "payload");
  }

  /** 创建带类型化载荷的 Action；载荷不可为空。 */
  public static <T> UiAction<T> of(
      int schemaVersion,
      String actionType,
      String idempotencyKey,
      UiViewContext context,
      T payload) {
    return new UiAction<T>(
        schemaVersion,
        actionType,
        idempotencyKey,
        context,
        Optional.of(Objects.requireNonNull(payload, "payload")));
  }

  /** 创建不带载荷的 Action。 */
  public static <T> UiAction<T> withoutPayload(
      int schemaVersion, String actionType, String idempotencyKey, UiViewContext context) {
    return new UiAction<T>(schemaVersion, actionType, idempotencyKey, context, Optional.<T>empty());
  }

  static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid " + label + ": " + value);
    }
    return value;
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public String actionType() {
    return actionType;
  }

  public String idempotencyKey() {
    return idempotencyKey;
  }

  public UiViewContext context() {
    return context;
  }

  public Optional<T> payload() {
    return payload;
  }
}
