/*
 * 测试专用独立 oracle：为冻结向量和工具链接契约测试生成 NPC 公司工具链接。
 * 边界：位于测试源码集，不进入生产 JAR，也不得被生产代码引用。
 */
package org.sectorbourse.modules.equity;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.equity.EquityCanonicalHash;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.SettlementMode;

/** 测试专用 NPC 公司工具工厂 oracle。 */
public final class NpcEquityInstrumentFactory {
  private static final String MARGIN_POLICY = "cash-equity-v1";
  private static final String LIQUIDITY_POLICY = "npc-equity-depth-v1";
  private static final String TEST_INSTRUMENT_SPEC_HASH = repeat('a');
  private static final int MAX_SECTOR_CODE_LENGTH = 11;

  private final long lotSizeUnits;

  /** 创建使用一股一手的测试工厂。 */
  public NpcEquityInstrumentFactory() {
    this(1L);
  }

  /** 创建使用显式 board lot 的测试工厂。 */
  public NpcEquityInstrumentFactory(long lotSizeUnits) {
    if (lotSizeUnits <= 0L) {
      throw new IllegalArgumentException("lotSizeUnits must be positive");
    }
    this.lotSizeUnits = lotSizeUnits;
  }

  /** 创建一个确定性的公司到工具链接。 */
  public EquityInstrumentLinkV1 create(CompanyIdentityV1 company, long listingGameDay) {
    Objects.requireNonNull(company, "company");
    String companyId = company.companyId();
    String instrumentId = EquityInstrumentIdentityV1.forCompany(company);
    String code = code(company, companyId);
    InstrumentSpec spec =
        InstrumentSpec.fromCanonicalFields(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            InstrumentKind.STOCK,
            code,
            Quantity.ofUnits(lotSizeUnits),
            Price.ofRaw(100L),
            OptionalLong.empty(),
            SettlementMode.NONE,
            MARGIN_POLICY,
            LIQUIDITY_POLICY,
            company.aggregationKind() == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY
                ? "sxb.company.equity." + companyId.replace('.', '_')
                : "sxb.company.equity.c" + companyId.substring(0, 24),
            InstrumentStatus.ACTIVE,
            Optional.<String>empty(),
            TEST_INSTRUMENT_SPEC_HASH);
    return new EquityInstrumentLinkV1(
        company, spec, listingGameDay, EquityCanonicalHash.link(company, spec, listingGameDay));
  }

  private static String code(CompanyIdentityV1 company, String companyId) {
    String raw = company.normalizedSector().toUpperCase(Locale.ROOT);
    StringBuilder normalized = new StringBuilder(MAX_SECTOR_CODE_LENGTH);
    for (int index = 0;
        index < raw.length() && normalized.length() < MAX_SECTOR_CODE_LENGTH;
        index++) {
      char value = raw.charAt(index);
      if (value >= 'A' && value <= 'Z' || value >= '0' && value <= '9') {
        normalized.append(value);
      }
    }
    if (normalized.length() == 0 || normalized.charAt(0) < 'A' || normalized.charAt(0) > 'Z') {
      normalized.insert(0, 'S');
      if (normalized.length() > MAX_SECTOR_CODE_LENGTH) {
        normalized.setLength(MAX_SECTOR_CODE_LENGTH);
      }
    }
    return normalized.toString() + "-" + companyId.substring(0, 4).toUpperCase(Locale.ROOT);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
