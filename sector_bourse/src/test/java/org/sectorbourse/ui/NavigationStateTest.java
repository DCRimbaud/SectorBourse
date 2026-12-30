/*
 * 职责：验证工作区导航、后退历史和重复目标不新增历史。
 * 失败诊断：优先检查历史深度、顺序和空历史后退拒绝。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class NavigationStateTest {
  @Test
  void initialNavigationUsesFixedWorkspaceOrder() {
    NavigationState state = NavigationState.initial();

    assertEquals(WorkspaceId.INSTRUMENT, state.current());
    assertFalse(state.canGoBack());
    assertEquals(
        Arrays.asList(
            WorkspaceId.OVERVIEW,
            WorkspaceId.MARKETS,
            WorkspaceId.INSTRUMENT,
            WorkspaceId.ORDERS,
            WorkspaceId.ACCOUNT,
            WorkspaceId.COMPANY_RESEARCH,
            WorkspaceId.PORTHOLE,
            WorkspaceId.DIAGNOSTICS),
        WorkspaceId.navigationOrder());
  }

  @Test
  void selectAndBackPreserveHistory() {
    NavigationState state =
        NavigationState.initial().select(WorkspaceId.MARKETS).select(WorkspaceId.ORDERS);

    assertEquals(WorkspaceId.ORDERS, state.current());
    assertTrue(state.canGoBack());
    assertEquals(Arrays.asList(WorkspaceId.INSTRUMENT, WorkspaceId.MARKETS), state.history());

    NavigationState back = state.back();
    assertEquals(WorkspaceId.MARKETS, back.current());
    assertEquals(Arrays.asList(WorkspaceId.INSTRUMENT), back.history());
  }

  @Test
  void selectingCurrentWorkspaceDoesNotDuplicateHistory() {
    NavigationState initial = NavigationState.initial();
    assertTrue(initial == initial.select(WorkspaceId.OVERVIEW));
    assertEquals(WorkspaceId.INSTRUMENT, NavigationState.initial(WorkspaceId.OVERVIEW).current());
  }

  @Test
  void backWithoutHistoryIsRejected() {
    assertThrows(
        IllegalStateException.class,
        () -> {
          NavigationState ignored = NavigationState.initial().back();
          assertNotNull(ignored);
        });
  }

  @Test
  void companyResearchSectionsKeepStableFiveTabOrder() {
    assertEquals(
        Arrays.asList(
            CompanyResearchSectionV1.OVERVIEW,
            CompanyResearchSectionV1.OPERATIONS_ASSETS,
            CompanyResearchSectionV1.FINANCIALS,
            CompanyResearchSectionV1.OWNERSHIP,
            CompanyResearchSectionV1.NEWS),
        CompanyResearchSectionV1.ordered());
    assertEquals("overview", CompanyResearchSectionV1.OVERVIEW.id());
    assertEquals(CompanyResearchSectionV1.NEWS, CompanyResearchSectionV1.fromIndex(4));
    assertThrows(IllegalArgumentException.class, () -> CompanyResearchSectionV1.fromIndex(5));
  }
}
