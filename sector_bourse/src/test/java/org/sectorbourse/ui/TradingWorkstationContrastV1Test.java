/*
 * 职责：验证最终合成对比度算法、最坏 Campaign 背景、严格阈值和工作台全部审计用例。
 * 失败诊断：先检查 sRGB 亮度锚点与 SrcOver，再检查具体失败的稳定用例 ID。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TradingWorkstationContrastV1Test {
  @Test
  void relativeLuminanceAndContrastUseWcagAnchors() {
    assertEquals(0.0d, TradingWorkstationContrastV1.relativeLuminance(0xff000000), 1e-12d);
    assertEquals(1.0d, TradingWorkstationContrastV1.relativeLuminance(0xffffffff), 1e-12d);
    assertEquals(21.0d, TradingWorkstationContrastV1.contrastRatio(0xff000000, 0xffffffff), 1e-12d);
    assertEquals(1.0d, TradingWorkstationContrastV1.contrastRatio(0xff777777, 0xff777777), 1e-12d);
  }

  @Test
  void sourceOverCompositesRgbAndAlphaDeterministically() {
    int midpoint = TradingWorkstationContrastV1.sourceOver(0xff000000, 0xffffffff, 0.5d);
    assertEquals(0xff808080, midpoint);
    int red = TradingWorkstationContrastV1.sourceOver(0xff102030, 0x80ff0000, 1.0d);
    assertEquals(0xff881018, red);
    assertThrows(
        IllegalArgumentException.class,
        () -> TradingWorkstationContrastV1.sourceOver(0xff000000, 0xffffffff, 1.01d));
  }

  @Test
  void caseTakesWorstOfBlackAndWhiteCampaignBackgroundsAfterEveryLayer() {
    List<TradingWorkstationContrastV1.LayerV1> layers =
        Arrays.asList(
            new TradingWorkstationContrastV1.LayerV1(TradingWorkstationPaletteV1.NAV, 0.61d),
            new TradingWorkstationContrastV1.LayerV1(TradingWorkstationPaletteV1.PANEL, 0.37d));
    TradingWorkstationContrastV1.CaseV1 item =
        new TradingWorkstationContrastV1.CaseV1(
            "test.worst-case",
            TradingWorkstationContrastV1.RequirementV1.TEXT,
            TradingWorkstationPaletteV1.INFO,
            1.0d,
            layers);
    double expected = Math.min(onCampaign(0x000000, layers), onCampaign(0xffffff, layers));
    assertEquals(expected, item.worstCaseContrast(), 1e-12d);
    assertTrue(Double.isFinite(item.worstCaseContrast()));
    assertTrue(item.worstCaseContrast() >= 1.0d);
  }

  @Test
  void thresholdsAreStrictAndNeverRoundedForPassing() {
    assertTrue(
        TradingWorkstationContrastV1.passes(4.5d, TradingWorkstationContrastV1.RequirementV1.TEXT));
    assertFalse(
        TradingWorkstationContrastV1.passes(
            4.499d, TradingWorkstationContrastV1.RequirementV1.TEXT));
    assertTrue(
        TradingWorkstationContrastV1.passes(
            3.0d, TradingWorkstationContrastV1.RequirementV1.NON_TEXT));
    assertFalse(
        TradingWorkstationContrastV1.passes(
            2.999d, TradingWorkstationContrastV1.RequirementV1.NON_TEXT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            TradingWorkstationContrastV1.passes(
                Double.NaN, TradingWorkstationContrastV1.RequirementV1.TEXT));
  }

  @Test
  void fullWorkstationAuditCoversTextAndNonTextAndPasses() {
    TradingWorkstationContrastV1.AuditV1 audit = TradingWorkstationContrastV1.audit();
    List<TradingWorkstationContrastV1.CaseV1> cases = TradingWorkstationContrastV1.cases();

    Set<String> ids = new HashSet<String>();
    int textCases = 0;
    int nonTextCases = 0;
    for (TradingWorkstationContrastV1.CaseV1 item : cases) {
      assertTrue(ids.add(item.id()), "duplicate contrast case: " + item.id());
      if (item.requirement() == TradingWorkstationContrastV1.RequirementV1.TEXT) {
        textCases++;
      } else {
        nonTextCases++;
      }
    }
    assertTrue(cases.size() >= 100);
    assertTrue(textCases >= 80);
    assertTrue(nonTextCases >= 15);
    assertTrue(audit.passed(), audit.failureReport());
    assertTrue(audit.minimumText() >= TradingWorkstationContrastV1.TEXT_MINIMUM);
    assertTrue(audit.minimumNonText() >= TradingWorkstationContrastV1.NON_TEXT_MINIMUM);
    assertTrue(audit.summary().contains("contrast-evidence"));
    assertTrue(audit.summary().contains("passed=true"));
  }

  private static double onCampaign(
      int campaignRgb, List<TradingWorkstationContrastV1.LayerV1> layers) {
    int background = 0xff000000 | campaignRgb;
    for (TradingWorkstationContrastV1.LayerV1 layer : layers) {
      background =
          TradingWorkstationContrastV1.sourceOver(
              background, 0xff000000 | layer.rgb(), layer.opacity());
    }
    int foreground =
        TradingWorkstationContrastV1.sourceOver(background, TradingWorkstationPaletteV1.INFO, 1.0d);
    double lighter =
        Math.max(
            TradingWorkstationContrastV1.relativeLuminance(background),
            TradingWorkstationContrastV1.relativeLuminance(foreground));
    double darker =
        Math.min(
            TradingWorkstationContrastV1.relativeLuminance(background),
            TradingWorkstationContrastV1.relativeLuminance(foreground));
    return (lighter + 0.05d) / (darker + 0.05d);
  }
}
