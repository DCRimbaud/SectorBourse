/*
 * 职责：统一交易终端主内容页视图在宿主层的安装契约。
 * 边界：只暴露焦点目标与可选嵌入式舷窗几何，不暴露具体页面类、业务数据或布局实现。
 * 不变量：实现必须返回稳定的 retained 节点树；不会拥有或修改交易会话状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Collections;
import java.util.List;

/** 订单、账户、行情、公司等主内容页与宿主之间共享的最小接口。 */
public interface RetainedPageViewV1 {
  /** 返回应按视觉顺序注册的焦点目标。 */
  List<UiNode> focusTargets();

  /** 返回当前内容测量后剩余的嵌入式舷窗；页面不显示舷窗时返回空矩形。 */
  default UiRect portholeBounds() {
    return UiRect.EMPTY;
  }

  /**
   * 返回页面当前需要挖空的全部舷窗开口。
   *
   * <p>单舷窗页面沿用 {@link #portholeBounds()}；订单页这类包含多个真实观察窗的页面覆盖本方法。 默认实现不额外分配集合，只有单开口为正面积时才返回单元素列表。
   */
  default List<UiRect> portholeBoundsList() {
    UiRect single = portholeBounds();
    return single != null && single.isPositive()
        ? Collections.singletonList(single)
        : Collections.<UiRect>emptyList();
  }
}
