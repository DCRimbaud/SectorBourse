/*
 * 职责：把页面自有的不可变 ViewModel 包装为带 revision 和提交上下文的 binding。
 * 输入/输出：页面 ViewModel、viewId、revision、UiViewContext 输出不可变 UiViewModel。
 * 边界：不创建第二套业务字段；读取结果的所有权仍属于页面/应用读模型。
 * 失败语义：viewId 非法、revision 为负、上下文或值缺失时拒绝构造。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/**
 * 页面自有不可变 ViewModel 的版本化绑定包装，不创建第二套业务状态。
 *
 * @param <T> 页面不可变 ViewModel 类型
 */
public final class UiViewModel<T> {
  private final String viewId;
  private final long revision;
  private final UiViewContext context;
  private final T value;

  private UiViewModel(String viewId, long revision, UiViewContext context, T value) {
    this.viewId = UiAction.requireStableId(viewId, "viewId");
    if (revision < 0L) {
      throw new IllegalArgumentException("revision must be non-negative");
    }
    this.revision = revision;
    this.context = Objects.requireNonNull(context, "context");
    this.value = Objects.requireNonNull(value, "value");
  }

  /** 使用页面标识、修订号、已提交上下文和页面 ViewModel 创建绑定。 */
  public static <T> UiViewModel<T> of(
      String viewId, long revision, UiViewContext context, T value) {
    return new UiViewModel<T>(viewId, revision, context, value);
  }

  public String viewId() {
    return viewId;
  }

  public long revision() {
    return revision;
  }

  public UiViewContext context() {
    return context;
  }

  public T value() {
    return value;
  }

  /** 判断另一个绑定是否具有相同页面、修订号和已提交上下文。 */
  public boolean sameBindingVersion(UiViewModel<?> other) {
    return other != null
        && revision == other.revision
        && viewId.equals(other.viewId)
        && context.matches(other.context);
  }
}
