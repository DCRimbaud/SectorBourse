/*
 * 职责：为共享迷你趋势组件复制并校验真实数值序列，统一所有页面允许的输入点数。
 * 数据流：Presenter/Content 提供只读浮点历史，本工具只复制有限值，不生成、插值或推断缺失样本。
 * 不变量：空数组表示无走势；非空序列必须为 2..720 个有限点；返回值与输入数组不共享可变存储。
 * 边界：不读取主题、快照、存档或时钟，也不执行平滑；平滑与降采样由 MetricStripViewV1 统一处理。
 * 失败语义：非法长度或 NaN/Infinity 直接抛 IllegalArgumentException，调用方不得把坏数据包装成趋势。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 迷你趋势输入的唯一复制与范围契约。 */
final class UiSparklineDataV1 {
  /**
   * 两游戏年的日样本上限。
   *
   * <p>60 天只能看一个季度，无法识别跨年的长期趋势；720 天覆盖两年同时仍有固定上限，避免调用方把 数千个原始 tick 直接塞进 retained
   * 节点。源序列更长时生产者应先按游戏日聚合并截取最近窗口。
   */
  static final int MAX_INPUT_POINTS = 720;

  private UiSparklineDataV1() {}

  /**
   * 深复制业务层交来的真实趋势数组，并拒绝无法构成曲线或超出展示预算的数据。
   *
   * <p>空数组表示“当前没有可绘制趋势”，每次返回独立空数组，避免调用方意外共享可变存储。 单点样本虽然可能来自真实的开户首日，但不能构成折线，而且会被误标成有方向的走势；因此 与超过 720
   * 点的输入一样拒绝。生产者应当在窗口内只有一个观察点时主动传空数组，而不是 依赖视图吞掉异常。这里先校验再返回副本，非法输入直接抛错，不留下半截可绘制状态。
   */
  static float[] copy(float[] source, String label) {
    String checkedLabel = Objects.requireNonNull(label, "label");
    if (source == null || source.length == 0) {
      return new float[0];
    }
    // 历史故障：账户曲线曾把“今天首次观察”缩成单点数组传入，若在这里静默接受，后续颜色
    // 判断和归一化会把单点当成有效序列；统一门禁必须与 2..720 的公开内容契约完全一致。
    if (source.length < 2 || source.length > MAX_INPUT_POINTS) {
      throw new IllegalArgumentException(
          checkedLabel + " must contain 2 to " + MAX_INPUT_POINTS + " points");
    }
    float[] copy = new float[source.length];
    for (int index = 0; index < source.length; index++) {
      float value = source[index];
      // NaN/Infinity 来自损坏的 ABI 或错误投影；继续绘制会污染几何与方向判断，因此整段丢弃。
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException(checkedLabel + " contains a non-finite value");
      }
      copy[index] = value;
    }
    return copy;
  }
}
