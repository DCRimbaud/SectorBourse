/*
 * 职责：为陈旧数据状态的生产证据场景与离线预览提供 ReadOnlyDataContentV1 唯一共享夹具。
 * 数据流：翻译函数把样例文案转为目标语言；本类输出包含行情、账户、持仓、活动订单和最近成交的只读块树。
 * 不变量：区块顺序与生产 staleInspectorContent 的快照语义一致；警告标题和说明使用 WARNING/MUTED，不放可执行动作。
 * 边界：只表示最后一份已提交快照仍可读、写入已暂停的展示状态，不读取真实会话、订单或存档。
 * 失败语义：空翻译函数立即拒绝；夹具不提供动作或分页按钮，避免陈旧状态伪装成可交易页面。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 陈旧数据检查器共享夹具；生产证据场景和预览消费同一区块树。 */
public final class StaleInspectorFixtureContentV1 {
  private static final String DEFAULT_COMPANY = "科尔文材料集团";

  private StaleInspectorFixtureContentV1() {}

  /**
   * 构造与生产陈旧检查器同结构的确定性内容。
   *
   * <p>区块顺序先说明“只读最后快照、交易暂停”，再依次展示当前标的、报价、账户资金、持仓、活动订单与成交。 生产 Presenter
   * 依赖真实快照决定空缺分支；证据夹具固定覆盖所有常用分支，使预览与生产共享同一 {@link ReadOnlyDataViewV1} 排版、滚动和颜色规则，而不是维护一套手写警告页。
   */
  public static ReadOnlyDataContentV1 create(Function<String, String> copy) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>(12);
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "数据暂不可用 / 已暂停交易"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "实时数据暂不可用，交易已暂停。"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            text.apply(DEFAULT_COMPANY),
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "参考价 1367.70  买价 1367.10  卖价 1368.30"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "账户  现金余额 824.20K cr  订单预占 126.40K cr"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "持仓价值 136.77K cr  持仓批次 2  活动订单 2"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "持仓  100  持仓均价 1326.00"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "活动订单"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "活动中  限价 买入 40"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "等待触发  止损 卖出 25"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "最近成交"));
    blocks.add(
        block(
            text,
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "买入 20 @ 1353.00"));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static ReadOnlyDataContentV1.BlockV1 block(
      Function<String, String> copy,
      ReadOnlyDataContentV1.TextRoleV1 role,
      ReadOnlyDataContentV1.ToneV1 tone,
      String source) {
    return ReadOnlyDataContentV1.text(role, tone, copy.apply(source));
  }
}
