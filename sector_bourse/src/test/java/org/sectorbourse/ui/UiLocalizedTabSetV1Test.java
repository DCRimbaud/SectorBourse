/*
 * 测试职责：锁定共享本地化页签的声明顺序、路由标识、标题解析和非法描述拒绝语义。
 * 边界：纯 UI 描述单元测试，不读取游戏时钟、存档或本地化资源文件。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

final class UiLocalizedTabSetV1Test {
  private enum ExampleTab implements UiLocalizedTabV1 {
    FIRST("first", "sxb.test.tab.first", "First"),
    SECOND("second", "sxb.test.tab.second", "Second");

    private final String id;
    private final String labelKey;
    private final String fallback;

    ExampleTab(String id, String labelKey, String fallback) {
      this.id = id;
      this.labelKey = labelKey;
      this.fallback = fallback;
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public String labelKey() {
      return labelKey;
    }

    @Override
    public String fallbackLabel() {
      return fallback;
    }
  }

  private enum DuplicateIds implements UiLocalizedTabV1 {
    FIRST("same", "sxb.test.tab.duplicate_first", "First"),
    SECOND("same", "sxb.test.tab.duplicate_second", "Second");

    private final String id;
    private final String labelKey;
    private final String fallback;

    DuplicateIds(String id, String labelKey, String fallback) {
      this.id = id;
      this.labelKey = labelKey;
      this.fallback = fallback;
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public String labelKey() {
      return labelKey;
    }

    @Override
    public String fallbackLabel() {
      return fallback;
    }
  }

  @Test
  void tabSetIsSingleSourceForOrderLabelsSelectionAndRoutes() {
    UiLocalizedTabSetV1<ExampleTab> tabs = UiLocalizedTabSetV1.of(ExampleTab.values());

    assertEquals(Arrays.asList(ExampleTab.FIRST, ExampleTab.SECOND), tabs.tabs());
    assertEquals(
        Arrays.asList("First localized", "Second localized"),
        tabs.labels((key, fallback) -> fallback + " localized"));
    assertEquals(1, tabs.selectedIndex(ExampleTab.SECOND));
    assertEquals(ExampleTab.SECOND, tabs.fromIdOrNull(" SECOND "));
    assertNull(tabs.fromIdOrNull("missing"));
    assertEquals(
        "sxb.account.activity:second", tabs.routeId("sxb.account.activity:", ExampleTab.SECOND));
    assertThrows(
        UnsupportedOperationException.class,
        () -> tabs.tabs().add(ExampleTab.FIRST));
  }

  @Test
  void blankResolvedLabelsAndDuplicateIdsFailBeforeEnteringRetainedTree() {
    UiLocalizedTabSetV1<ExampleTab> tabs = UiLocalizedTabSetV1.of(ExampleTab.values());
    assertThrows(
        IllegalStateException.class,
        () -> tabs.labels((key, fallback) -> "   "));
    assertThrows(
        IllegalArgumentException.class,
        () -> UiLocalizedTabSetV1.of(DuplicateIds.values()));
  }

  @Test
  void accountActivityDescriptorOwnsOrderAndPagingPolicy() {
    List<AccountActivityModeV1> modes = AccountActivityModeV1.ordered();
    assertEquals(
        Arrays.asList(
            AccountActivityModeV1.LEDGER,
            AccountActivityModeV1.CALENDAR,
            AccountActivityModeV1.FILLS,
            AccountActivityModeV1.RISK),
        modes);
    assertTrue(AccountActivityModeV1.CALENDAR.index() == 1);
    assertFalse(AccountActivityModeV1.CALENDAR.paged());
    assertEquals(1, AccountActivityModeV1.CALENDAR.maximumRows(17));
    assertEquals(17, AccountActivityModeV1.FILLS.maximumRows(17));
    assertEquals(8, AccountActivityModeV1.RISK.maximumRows(17));
    assertEquals(AccountActivityModeV1.CALENDAR, AccountActivityModeV1.fromId("CALENDAR"));
  }
}
