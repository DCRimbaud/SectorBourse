/*
 * 职责：承载 Rust committed account snapshot 已计算的逐工具持仓估值和账户浮动盈亏摘要。
 * 边界：只保存并校验 Rust 输出字段，不在 Java 中聚合批次、计算市值、盈亏或收益率。
 * 失败语义：缺失、溢出或 Rust 标记不完整时保持显式不可用，绝不伪造零值。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeSet;

/** Rust 已提交账户估值摘要的不可变 Java 只读载体。 */
public final class AccountUnrealizedPnlReadViewV1 {
  /** 总浮动盈亏相对成本的方向。 */
  public enum DirectionV1 {
    POSITIVE,
    NEGATIVE,
    FLAT,
    UNAVAILABLE
  }

  /** 单个工具的 Rust 已计算持仓估值字段。 */
  public static final class PositionV1 {
    private final String instrumentId;
    private final Long signedUnits;
    private final Long signedCostMinorUnits;
    private final Long lastMarkRaw;
    private final Long marketValueMinorUnits;
    private final Long unrealizedPnlMinorUnits;
    private final boolean complete;

    /**
     * 创建逐工具估值载体。
     *
     * @param instrumentId 稳定工具身份
     * @param signedUnits 带符号聚合数量；不可用时为 null
     * @param signedCostMinorUnits 带符号聚合成本；不可用时为 null
     * @param lastMarkRaw 同快照 clean mark；缺失时为 null
     * @param marketValueMinorUnits 已计算市值；不可用时为 null
     * @param unrealizedPnlMinorUnits 已计算未实现盈亏；不可用时为 null
     * @param complete 该工具全部字段是否完整可用
     */
    public PositionV1(
        String instrumentId,
        Long signedUnits,
        Long signedCostMinorUnits,
        Long lastMarkRaw,
        Long marketValueMinorUnits,
        Long unrealizedPnlMinorUnits,
        boolean complete) {
      this.instrumentId = requireText(instrumentId, "instrumentId");
      if (complete
          && (signedUnits == null
              || signedCostMinorUnits == null
              || lastMarkRaw == null
              || marketValueMinorUnits == null
              || unrealizedPnlMinorUnits == null)) {
        throw new IllegalArgumentException("complete position valuation requires every field");
      }
      this.signedUnits = signedUnits;
      this.signedCostMinorUnits = signedCostMinorUnits;
      this.lastMarkRaw = lastMarkRaw;
      this.marketValueMinorUnits = marketValueMinorUnits;
      this.unrealizedPnlMinorUnits = unrealizedPnlMinorUnits;
      this.complete = complete;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public OptionalLong signedUnits() {
      return optional(signedUnits);
    }

    public OptionalLong signedCostMinorUnits() {
      return optional(signedCostMinorUnits);
    }

    public OptionalLong lastMarkRaw() {
      return optional(lastMarkRaw);
    }

    public OptionalLong marketValueMinorUnits() {
      return optional(marketValueMinorUnits);
    }

    public OptionalLong unrealizedPnlMinorUnits() {
      return optional(unrealizedPnlMinorUnits);
    }

    public boolean isComplete() {
      return complete;
    }
  }

  private final List<PositionV1> positions;
  private final Long totalUnrealizedPnlMinorUnits;
  private final Long totalCostBasisMinorUnits;
  private final DirectionV1 direction;
  private final boolean complete;
  private final String returnPercentText;

  /** 返回旧快照或输入未携带 Rust 估值时的显式不可用值。 */
  public static AccountUnrealizedPnlReadViewV1 unavailable() {
    return new AccountUnrealizedPnlReadViewV1(
        Collections.<PositionV1>emptyList(), null, null, DirectionV1.UNAVAILABLE, false, "-");
  }

  /**
   * 创建已由 Rust 计算的账户估值摘要。
   *
   * @param positions 按工具身份升序的逐工具估值
   * @param totalUnrealizedPnlMinorUnits 总未实现盈亏；摘要不可用时为 null
   * @param totalCostBasisMinorUnits 总绝对成本；摘要不可用时为 null
   * @param direction 总浮动盈亏方向
   * @param complete 摘要是否完整可用
   * @param returnPercentText Rust 生成的两位小数成本收益率或短横线
   */
  public AccountUnrealizedPnlReadViewV1(
      List<PositionV1> positions,
      Long totalUnrealizedPnlMinorUnits,
      Long totalCostBasisMinorUnits,
      DirectionV1 direction,
      boolean complete,
      String returnPercentText) {
    Objects.requireNonNull(positions, "positions");
    List<PositionV1> copied = new ArrayList<PositionV1>(positions.size());
    TreeSet<String> instruments = new TreeSet<String>();
    for (PositionV1 position : positions) {
      PositionV1 checked = Objects.requireNonNull(position, "position");
      if (!instruments.add(checked.instrumentId())) {
        throw new IllegalArgumentException("valuation positions must have unique instruments");
      }
      copied.add(checked);
    }
    this.positions = Collections.unmodifiableList(copied);
    this.direction = Objects.requireNonNull(direction, "direction");
    this.complete = complete;
    this.returnPercentText = Objects.requireNonNull(returnPercentText, "returnPercentText");
    if (complete) {
      if (totalUnrealizedPnlMinorUnits == null || totalCostBasisMinorUnits == null) {
        throw new IllegalArgumentException("complete valuation requires totals");
      }
      if (totalCostBasisMinorUnits.longValue() < 0L || direction == DirectionV1.UNAVAILABLE) {
        throw new IllegalArgumentException("complete valuation totals or direction are invalid");
      }
      DirectionV1 expectedDirection =
          totalUnrealizedPnlMinorUnits.longValue() > 0L
              ? DirectionV1.POSITIVE
              : totalUnrealizedPnlMinorUnits.longValue() < 0L
                  ? DirectionV1.NEGATIVE
                  : DirectionV1.FLAT;
      if (direction != expectedDirection) {
        throw new IllegalArgumentException("complete valuation direction differs from total PnL");
      }
      for (PositionV1 position : this.positions) {
        if (!position.isComplete()) {
          throw new IllegalArgumentException(
              "complete valuation cannot contain incomplete position");
        }
      }
      if (!returnPercentText.matches("\\+?(?:0|[1-9][0-9]*)\\.[0-9]{2}%")
          && !returnPercentText.matches("-(?:0|[1-9][0-9]*)\\.[0-9]{2}%")) {
        throw new IllegalArgumentException("complete valuation return percent is invalid");
      }
    } else if (totalUnrealizedPnlMinorUnits != null
        || totalCostBasisMinorUnits != null
        || direction != DirectionV1.UNAVAILABLE
        || !"-".equals(returnPercentText)) {
      throw new IllegalArgumentException("unavailable valuation must carry no partial totals");
    }
    this.totalUnrealizedPnlMinorUnits = totalUnrealizedPnlMinorUnits;
    this.totalCostBasisMinorUnits = totalCostBasisMinorUnits;
  }

  public List<PositionV1> positions() {
    return positions;
  }

  public OptionalLong totalUnrealizedPnlMinorUnits() {
    return optional(totalUnrealizedPnlMinorUnits);
  }

  public OptionalLong totalCostBasisMinorUnits() {
    return optional(totalCostBasisMinorUnits);
  }

  public DirectionV1 direction() {
    return direction;
  }

  public boolean isComplete() {
    return complete;
  }

  public String returnPercentText() {
    return returnPercentText;
  }

  private static OptionalLong optional(Long value) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(value.longValue());
  }

  private static String requireText(String value, String field) {
    Objects.requireNonNull(value, field);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return value;
  }
}
