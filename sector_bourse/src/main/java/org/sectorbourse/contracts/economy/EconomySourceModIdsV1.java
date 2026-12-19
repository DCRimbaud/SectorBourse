// 一次经济读取中观察到的源模组标识符集合的规范化值对象。
// 不变量：内部列表按字典序排序、去重、不可变，剔除 null、空白及 unknown 值。

package org.sectorbourse.contracts.economy;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 在一次经济读取中观察到的稳定源模组标识符。 */
public final class EconomySourceModIdsV1 {
  private static final String UNKNOWN = "unknown";

  private final List<String> values;

  private EconomySourceModIdsV1(List<String> values) {
    this.values = values;
  }

  /**
   * 规范化源模组标识符。
   *
   * @param sourceModIds 来自行业和商品规范的原始标识符
   * @return 不可变的已排序去重标识符，不含 null、空白或未知值
   * @throws NullPointerException 如果集合为 {@code null}
   */
  public static EconomySourceModIdsV1 of(Collection<String> sourceModIds) {
    Objects.requireNonNull(sourceModIds, "sourceModIds");
    Set<String> normalized = new TreeSet<String>();
    for (String value : sourceModIds) {
      if (value == null) {
        continue;
      }
      String trimmed = value.trim();
      if (trimmed.isEmpty() || UNKNOWN.equals(trimmed.toLowerCase(Locale.ROOT))) {
        continue;
      }
      normalized.add(trimmed);
    }
    return new EconomySourceModIdsV1(
        Collections.unmodifiableList(new ArrayList<String>(normalized)));
  }

  /**
   * 返回规范化后的源模组标识符。
   *
   * @return 不可变的已排序标识符
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is normalized, copied, and unmodifiable.")
  public List<String> values() {
    return values;
  }

  /**
   * 返回规范化标识符的数量。
   *
   * @return 不同源模组的数量
   */
  public int count() {
    return values.size();
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof EconomySourceModIdsV1
            && values.equals(((EconomySourceModIdsV1) other).values));
  }

  @Override
  public int hashCode() {
    return values.hashCode();
  }
}
