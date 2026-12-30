/*
 * 职责：把一组枚举页签收口为唯一顺序、标识索引、本地化标题和路由前缀来源。
 * 边界：只做不可变描述校验与文本解析，不读取游戏状态、不决定当前选中页签、不执行命令。
 * 失败语义：空集合、重复标识/本地化键、非法路由标识或空回退文案在构造期立即拒绝。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

/**
 * 共享本地化页签的单一描述入口；新增页签先改描述，再由编译和门禁推动全部接线。
 *
 * @param <T> 实现稳定页签描述的枚举类型
 */
public final class UiLocalizedTabSetV1<T extends Enum<T> & UiLocalizedTabV1> {
  private static final Pattern TAB_ID = Pattern.compile("^[a-z][a-z0-9_]*$");

  private final List<T> tabs;
  private final Map<String, T> byId;

  private UiLocalizedTabSetV1(T[] rawTabs) {
    Objects.requireNonNull(rawTabs, "tabs");
    if (rawTabs.length == 0) {
      throw new IllegalArgumentException("localized tab set must not be empty");
    }
    List<T> copiedTabs = new ArrayList<T>(rawTabs.length);
    Map<String, T> indexed = new LinkedHashMap<String, T>();
    Map<String, T> byLabelKey = new LinkedHashMap<String, T>();
    for (T rawTab : rawTabs) {
      T tab = Objects.requireNonNull(rawTab, "tab");
      String id = requireTabId(tab.id(), tab);
      if (indexed.put(id, tab) != null) {
        throw new IllegalArgumentException("duplicate localized tab id: " + id);
      }
      String labelKey = UiResourceKey.require(tab.labelKey());
      if (byLabelKey.put(labelKey, tab) != null) {
        throw new IllegalArgumentException("duplicate localized tab key: " + labelKey);
      }
      requireFallback(tab.fallbackLabel(), tab);
      copiedTabs.add(tab);
    }
    tabs = Collections.unmodifiableList(copiedTabs);
    byId = Collections.unmodifiableMap(indexed);
  }

  /** 从枚举的声明顺序建立不可变页签集合；声明顺序就是玩家可见顺序。 */
  public static <T extends Enum<T> & UiLocalizedTabV1> UiLocalizedTabSetV1<T> of(T[] tabs) {
    return new UiLocalizedTabSetV1<T>(tabs);
  }

  /** 返回不可变的声明顺序列表，调用方不得依赖外部可变集合维护第二份顺序。 */
  public List<T> tabs() {
    return tabs;
  }

  /**
   * 通过终端本地化入口解析每个页签标题。
   *
   * <p>解析结果必须非空，避免资源缺键或损坏时把空白按钮带进 retained 树；实际回退文本由各描述提供。
   */
  public List<String> labels(BiFunction<String, String, String> localizer) {
    Objects.requireNonNull(localizer, "localizer");
    List<String> labels = new ArrayList<String>(tabs.size());
    for (T tab : tabs) {
      String label = localizer.apply(tab.labelKey(), tab.fallbackLabel());
      String checked = label == null ? "" : label.trim();
      if (checked.isEmpty()) {
        throw new IllegalStateException("localized tab label resolved blank: " + tab.labelKey());
      }
      labels.add(label);
    }
    return Collections.unmodifiableList(labels);
  }

  /** 返回当前页签的稳定索引；集合外值立即拒绝，禁止静默回落到第一项。 */
  public int selectedIndex(T selected) {
    int index = tabs.indexOf(Objects.requireNonNull(selected, "selected"));
    if (index < 0) {
      throw new IllegalArgumentException("selected tab is outside this localized tab set");
    }
    return index;
  }

  /** 从动作后缀恢复页签；未知标识返回 {@code null}，由输入层拒绝且不改变当前状态。 */
  public T fromIdOrNull(String id) {
    if (id == null) {
      return null;
    }
    return byId.get(id.trim().toLowerCase(Locale.ROOT));
  }

  /** 构造页签切换动作的稳定路由；前缀与页签必须属于同一契约。 */
  public String routeId(String prefix, T tab) {
    String checkedPrefix = Objects.requireNonNull(prefix, "prefix").trim();
    if (checkedPrefix.isEmpty()) {
      throw new IllegalArgumentException("tab route prefix must not be blank");
    }
    T checkedTab = Objects.requireNonNull(tab, "tab");
    if (!tabs.contains(checkedTab)) {
      throw new IllegalArgumentException("tab is outside this localized tab set: " + checkedTab);
    }
    return checkedPrefix + checkedTab.id();
  }

  private static String requireTabId(String value, Object tab) {
    String checked = value == null ? "" : value.trim();
    if (!TAB_ID.matcher(checked).matches()) {
      throw new IllegalArgumentException("invalid localized tab id for " + tab + ": " + value);
    }
    return checked;
  }

  private static String requireFallback(String value, Object tab) {
    String checked = value == null ? "" : value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("localized tab fallback must not be blank: " + tab);
    }
    return checked;
  }
}
