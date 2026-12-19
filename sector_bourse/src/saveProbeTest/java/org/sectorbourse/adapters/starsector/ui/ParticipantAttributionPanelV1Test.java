/*
 * 测试职责：验证 NPC 归因诊断在共享只读文字块中保持有界玩家文本且不泄露内部来源 hash。
 * 边界：使用内存参与模型和块集合，不启动战役、TooltipMakerAPI 或 OpenGL。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;

/** NPC 归因诊断共享文字块测试。 */
class ParticipantAttributionPanelV1Test {
  @Test
  void diagnosticBlocksStayBoundedReadableAndOmitInternalSourceHash() {
    StarsectorParticipantAttributionProjectionV1.ViewV1 model =
        StarsectorParticipantAttributionProjectionV1.parseResponse(projectedResponse());
    ParticipantAttributionPanelV1 panel =
        new ParticipantAttributionPanelV1(labels(), Optional.empty());
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();

    panel.appendDiagnosticContextBlock(blocks, model);
    panel.appendDiagnosticSourceBlocks(blocks, model);

    List<String> lines = new ArrayList<String>();
    for (ReadOnlyDataContentV1.BlockV1 block : blocks) {
      assertTrue(block instanceof ReadOnlyDataContentV1.TextV1);
      lines.add(((ReadOnlyDataContentV1.TextV1) block).text());
    }
    assertEquals(2, lines.size());
    String text = String.join(" | ", lines);
    assertTrue(text.contains("CONTEXT"));
    assertTrue(text.contains("ACTIVE"));
    assertTrue(text.contains("DRIVER"));
    assertTrue(text.contains("PRESSURE"));
    assertFalse(text.contains("CONF"));
    assertFalse(text.matches("(?s).*[0-9a-f]{32,}.*"));
  }

  private static String projectedResponse() {
    return "{"
        + "\"schemaVersion\":1,"
        + "\"status\":\"PROJECTED\","
        + "\"model\":{"
        + "\"instrumentId\":\"equity:a\","
        + "\"gameDay\":10,"
        + "\"retailFlowPpm\":10000,"
        + "\"institutionFlowPpm\":20000,"
        + "\"factionFlowPpm\":30000,"
        + "\"retailParticipationPpm\":100000,"
        + "\"institutionParticipationPpm\":200000,"
        + "\"factionParticipationPpm\":300000,"
        + "\"externalFlowPressureBps\":40000,"
        + "\"attentionPpm\":500000,"
        + "\"liquidityStressPpm\":100000,"
        + "\"borrowSupplyHintUnits\":2,"
        + "\"retailSentimentPpm\":50000,"
        + "\"institutionValuationGapPpm\":-25000,"
        + "\"institutionTargetExposurePpm\":400000,"
        + "\"factionStrategicPressureBps\":30000,"
        + "\"warIntensityPpm\":100000,"
        + "\"expectedWarRiskBps\":20000,"
        + "\"warAdaptationPpm\":30000,"
        + "\"warFatiguePpm\":40000,"
        + "\"materialDamageSurpriseBps\":10000,"
        + "\"activeSourceCount\":1,"
        + "\"sources\":[{"
        + "\"kind\":\"INDUSTRY_DISRUPTION\","
        + "\"sourceDay\":10,"
        + "\"marketId\":\"market-a\","
        + "\"relatedCommodityId\":\"vanilla:ore\","
        + "\"pressureDeltaBps\":-2000000,"
        + "\"effectivePressureDeltaBps\":-1600000,"
        + "\"attentionDeltaPpm\":100000,"
        + "\"sourceWeightPpm\":800000,"
        + "\"expiresAfterDays\":7"
        + "}]},"
        + "\"diagnosticCode\":null"
        + "}";
  }

  private static ParticipantAttributionPanelV1.Labels labels() {
    return new ParticipantAttributionPanelV1.Labels() {
      @Override
      public String requestedLocale() {
        return "en-US";
      }

      @Override
      public String text(String key, String fallback) {
        return fallback;
      }
    };
  }
}
