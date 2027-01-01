/*
 * 测试职责：锁定无公司身份的市场通道在 ABI148 请求中仍输出非空展示元数据。
 * 边界：只构造最小 presenter 探针，不读取游戏对象、运行时不变量或正式存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.InstrumentMetadataV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;

class MarketInstrumentMetadataFallbackV1Test {
  @BeforeAll
  static void bindOfflineChartProjection() {
    PriceChartProjectionPreviewTransportV1.bind();
  }

  @Test
  void marketOnlyInstrumentUsesStableNeutralMetadataInsteadOfBlankStrings() {
    PresenterProbe probe = new PresenterProbe();
    TreeSet<String> visibleFactions = new TreeSet<String>();

    InstrumentMetadataV1 metadata = probe.marketInstrumentMetadata("market-only", visibleFactions);

    assertEquals("market-only", metadata.instrumentId);
    assertEquals("Raw market-only", metadata.displayName);
    assertEquals("SXB", metadata.sectorId);
    assertEquals("Unclassified sector", metadata.sectorDisplayName);
    assertEquals("SXB", metadata.factionId);
    assertEquals("Unclassified", metadata.factionDisplayName);
    assertFalse(metadata.factionId.trim().isEmpty());
    assertFalse(metadata.factionDisplayName.trim().isEmpty());
    assertEquals(0, visibleFactions.size());
  }

  @Test
  void marketMetadataSanitizesBlankDisplayAndSectorFieldsAtTheProtocolBoundary() {
    PresenterProbe probe =
        new PresenterProbe() {
          @Override
          String instrumentDisplayName(String instrumentId) {
            return "  ";
          }

          @Override
          String instrumentSectorKey(String instrumentId) {
            return "\t";
          }

          @Override
          String marketSectorDisplayName(String sectorId) {
            return "";
          }
        };

    InstrumentMetadataV1 metadata =
        probe.marketInstrumentMetadata("market-only", new TreeSet<String>());

    assertEquals("market-only", metadata.displayName);
    assertEquals("SXB", metadata.sectorId);
    assertEquals("SXB", metadata.sectorDisplayName);
    assertEquals("SXB", metadata.factionId);
    assertEquals("Unclassified", metadata.factionDisplayName);
  }

  private static class PresenterProbe extends TradingTerminalSessionPresenterV1 {
    @Override
    String instrumentDisplayName(String instrumentId) {
      return "Raw " + instrumentId;
    }

    @Override
    String instrumentSectorKey(String instrumentId) {
      return "SXB";
    }

    @Override
    String marketSectorDisplayName(String sectorId) {
      return "Unclassified sector";
    }

    @Override
    CompanyLifecycleStateV1 companyForInstrumentPresentation(String instrumentId) {
      return null;
    }

    @Override
    String label(String key, String fallback) {
      assertEquals("sxb.ui.sector.unclassified", key);
      return "Unclassified";
    }
  }
}
