/*
 * 职责：保存一个浮层节点、层级、请求边界和打开者引用。
 * 边界：浮层只拥有视觉节点和焦点恢复引用，不拥有业务命令或窗口生命周期。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;

/** 单个 retained 浮层描述。 */
public final class UiLayerV1 {
  private final UiLayerKindV1 kind;
  private final UiNode node;
  private UiRect requestedBounds;
  private final UiNode opener;
  private final boolean dismissOnOutsideClick;

  private UiLayerV1(
      UiLayerKindV1 kind,
      UiNode node,
      UiRect requestedBounds,
      UiNode opener,
      boolean dismissOnOutsideClick) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.node = Objects.requireNonNull(node, "node");
    this.requestedBounds = Objects.requireNonNull(requestedBounds, "requestedBounds");
    this.opener = opener;
    this.dismissOnOutsideClick = dismissOnOutsideClick;
  }

  public static UiLayerV1 of(
      UiLayerKindV1 kind, UiNode node, UiRect requestedBounds, UiNode opener) {
    return new UiLayerV1(
        kind,
        node,
        requestedBounds,
        opener,
        kind != UiLayerKindV1.MODAL
            && kind != UiLayerKindV1.TOAST
            && kind != UiLayerKindV1.TOOLTIP
            && kind != UiLayerKindV1.FLOATING_WINDOW
            && kind != UiLayerKindV1.HOVER_CARD);
  }

  public UiLayerKindV1 kind() {
    return kind;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The retained node is intentionally owned by the layer host.")
  public UiNode node() {
    return node;
  }

  public UiRect requestedBounds() {
    return requestedBounds;
  }

  void requestedBounds(UiRect nextBounds) {
    requestedBounds = Objects.requireNonNull(nextBounds, "nextBounds");
  }

  public Optional<UiNode> opener() {
    return Optional.ofNullable(opener);
  }

  public boolean dismissOnOutsideClick() {
    return dismissOnOutsideClick;
  }
}
