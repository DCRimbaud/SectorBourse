/*
 * 测试职责：验证只读页面与公司正文的舷窗由真实内容测量决定，稀疏内容出现、密集内容隐藏。
 * 边界：只布局 retained 视图并检查几何，不启动游戏、不读取资源或正式存档。
 * 最近修改：2026-12-16。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

class PortholeViewTest {
  @Test
  void readOnlyViewSparseContentExposesPortholeAndDenseContentHidesIt() {
    ReadOnlyDataViewV1 sparse = new ReadOnlyDataViewV1(900, 720, readOnlyContent(2), true);
    layout(sparse, 900, 720);
    UiRect porthole = sparse.portholeBounds();
    assertTrue(porthole.isPositive());
    UiRect viewport = sparse.scrollView().contentViewport();
    assertTrue(porthole.x() >= viewport.x());
    assertTrue(porthole.right() <= viewport.right());
    assertTrue(porthole.y() >= viewport.y());
    assertTrue(porthole.bottom() <= viewport.bottom());
    float measuredContentBottom = viewport.y() + sparse.scrollView().contentHeight() - 5f * 2f;
    float expectedTop = measuredContentBottom + TradingWorkstationPortholeV1.CONTENT_GAP;
    float expectedBottom = viewport.bottom() - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    assertEquals(expectedTop, porthole.y(), 0.01f);
    assertEquals(
        viewport.width() - TradingWorkstationPortholeV1.SIDE_MARGIN * 2f, porthole.width(), 0.01f);
    assertEquals(expectedBottom - expectedTop, porthole.height(), 0.01f);
    assertEquals(expectedBottom, porthole.bottom(), 0.01f);

    ReadOnlyDataViewV1 dense = new ReadOnlyDataViewV1(900, 720, readOnlyContent(60), true);
    layout(dense, 900, 720);
    assertTrue(dense.scrollView().contentHeight() > dense.scrollView().viewportBounds().height());
    assertFalse(dense.portholeBounds().isPositive());

    int tightHeight = sparse.scrollView().contentHeight() + 88;
    ReadOnlyDataViewV1 tight = new ReadOnlyDataViewV1(900, tightHeight, readOnlyContent(2), true);
    layout(tight, 900, tightHeight);
    assertFalse(tight.portholeBounds().isPositive());

    ReadOnlyDataViewV1 disabled = new ReadOnlyDataViewV1(900, 720, readOnlyContent(2));
    layout(disabled, 900, 720);
    assertFalse(disabled.portholeBounds().isPositive());
  }

  @Test
  void companyViewPortholeTracksMeasuredContentAndDisappearsWhenFilled() {
    CompanyResearchViewV1 sparse =
        new CompanyResearchViewV1(
            950,
            760,
            companyContent(2),
            index -> {
              return;
            });
    layout(sparse, 950, 760);
    UiRect porthole = sparse.portholeBounds();
    assertTrue(porthole.isPositive());
    UiRect viewport = sparse.scrollView().contentViewport();
    float measuredContentBottom = viewport.y() + sparse.scrollView().contentHeight() - 6f * 2f;
    float expectedTop = measuredContentBottom + TradingWorkstationPortholeV1.CONTENT_GAP;
    float expectedBottom = viewport.bottom() - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    assertTrue(porthole.y() >= expectedTop - 0.01f);
    assertEquals(expectedBottom, porthole.bottom(), 0.01f);
    assertEquals(
        viewport.width() - TradingWorkstationPortholeV1.SIDE_MARGIN * 2f, porthole.width(), 0.01f);
    assertEquals(viewport.x() + TradingWorkstationPortholeV1.SIDE_MARGIN, porthole.x(), 0.01f);

    CompanyResearchViewV1 dense =
        new CompanyResearchViewV1(
            950,
            760,
            companyContent(60),
            index -> {
              return;
            });
    layout(dense, 950, 760);
    assertTrue(dense.scrollView().contentHeight() > dense.scrollView().viewportBounds().height());
    assertFalse(dense.portholeBounds().isPositive());
  }

  @Test
  void tradingPanelAndTicketPortholeFollowMeasuredFormHeight() {
    TradingPanelViewV1 sparsePanel = new TradingPanelViewV1(360, 600, formContent(2), 8, 5);
    layout(sparsePanel, 360, 600);
    assertTrue(sparsePanel.portholeBounds().isPositive());
    assertEquals(
        sparsePanel.scrollView().contentViewport().bottom()
            - TradingWorkstationPortholeV1.BOTTOM_MARGIN,
        sparsePanel.portholeBounds().bottom(),
        0.01f);
    TradingPanelViewV1 densePanel = new TradingPanelViewV1(360, 600, formContent(60), 8, 5);
    layout(densePanel, 360, 600);
    assertFalse(densePanel.portholeBounds().isPositive());

    TradingTicketViewV1 sparseTicket =
        new TradingTicketViewV1(360, 600, new TradingTicketViewV1.Content(formContent(2), null, 0));
    layout(sparseTicket, 360, 600);
    assertTrue(sparseTicket.portholeBounds().isPositive());
    assertEquals(
        sparseTicket.scrollView().contentViewport().bottom()
            - TradingWorkstationPortholeV1.BOTTOM_MARGIN,
        sparseTicket.portholeBounds().bottom(),
        0.01f);
    TradingTicketViewV1 denseTicket =
        new TradingTicketViewV1(
            360, 600, new TradingTicketViewV1.Content(formContent(60), null, 0));
    layout(denseTicket, 360, 600);
    assertFalse(denseTicket.portholeBounds().isPositive());
  }

  @Test
  void companyRailPortholeFillsRemainingHeightInsteadOfStoppingAtLegacyCap() {
    CompanyRailContentV1 content =
        CompanyRailFixtureContentV1.create(
            false, 10, 900, false, false, text -> text, ignored -> {});
    CompanyRailViewV1 view = new CompanyRailViewV1(280, 900, content);
    layout(view, 280, 900);

    UiRect porthole = view.portholeBounds();
    assertTrue(porthole.isPositive());
    UiRect lastVisibleRow = UiRect.EMPTY;
    for (int index = 0; index < view.rowPoolSize(); index++) {
      UiRect row = view.rowButton(index).bounds();
      if (row.isPositive()) {
        lastVisibleRow = row;
      }
    }
    assertTrue(lastVisibleRow.isPositive());
    assertEquals(view.bounds().x() + TradingWorkstationPortholeV1.SIDE_MARGIN, porthole.x(), 0.01f);
    assertEquals(
        view.bounds().right() - TradingWorkstationPortholeV1.SIDE_MARGIN, porthole.right(), 0.01f);
    assertTrue(
        porthole.y() >= lastVisibleRow.bottom() + TradingWorkstationPortholeV1.CONTENT_GAP - 0.01f,
        "porthole must remain below every visible company row");
    assertEquals(
        view.bounds().bottom() - TradingWorkstationPortholeV1.BOTTOM_MARGIN,
        porthole.bottom(),
        0.01f,
        "porthole must consume the full remaining safe height instead of leaving blank space below");
  }

  private static void layout(UiNode node, int width, int height) {
    UiRoot root = new UiRoot(node);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(width, height), context);
    root.paint(context);
  }

  private static ReadOnlyDataContentV1 readOnlyContent(int rows) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "活动委托"));
    for (int index = 0; index < rows; index++) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.TEXT,
              "row " + index + " 科尔文材料 40/100 91.20 活动中"));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        index -> {
          return;
        },
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static CompanyResearchContentV1 companyContent(int rows) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        CompanyResearchContentV1.text(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            "公司详情"));
    for (int index = 0; index < rows; index++) {
      blocks.add(
          CompanyResearchContentV1.text(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.TEXT,
              "经营规模 3,150K cr 资产规模 8,420K cr 覆盖市场 6 游戏日 126"));
    }
    return new CompanyResearchContentV1(
        Arrays.asList("概览", "经营资产", "财务", "股东股本", "资讯"), 0, blocks, null);
  }

  private static TradingFormContentV1 formContent(int rows) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    for (int index = 0; index < rows; index++) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              "行 " + index + " 数量 100 价格 91.20 可用 824,200 cr"));
    }
    return new TradingFormContentV1(blocks);
  }
}
