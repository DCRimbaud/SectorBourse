// 锁定 NPC 权益工具链接契约：同一公司确定性生成相同工具与链接哈希。
// 派系与板块变化改变工具身份；公司世代变化改变链接哈希但不改变公司身份。
// 工具代码必须以板块派生前缀开头且长度不超过十六字符。
// 失败诊断方向：标识不确定性或世代绑定缺失时立即报错，防止跨世代权益混同。

package org.sectorbourse.contracts.equity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.modules.equity.NpcEquityInstrumentFactory;

/** 针对 NPC 权益工具链接的确定性标识与生命周期检查。 */
class EquityInstrumentLinkTest {
  @Test
  void sameCompanyProducesSameInstrumentAndLinkHash() {
    CompanyIdentityV1 company = company("hegemony", "heavy_industry");
    NpcEquityInstrumentFactory factory = new NpcEquityInstrumentFactory();

    EquityInstrumentLinkV1 first = factory.create(company, 12L);
    EquityInstrumentLinkV1 second = factory.create(company, 12L);

    assertEquals(first, second);
    assertEquals(
        first.instrumentSpec().instrumentSpecHash(), second.instrumentSpec().instrumentSpecHash());
    assertEquals(first.linkHash(), second.linkHash());
    assertEquals(InstrumentKind.STOCK, first.instrumentSpec().kind());
    assertTrue(first.instrumentSpec().code().startsWith("HEAVYINDUST-"));
    assertTrue(first.instrumentSpec().code().length() <= 16);
  }

  @Test
  void factionAndSectorChangeInstrumentIdentity() {
    NpcEquityInstrumentFactory factory = new NpcEquityInstrumentFactory();
    EquityInstrumentLinkV1 hegemony = factory.create(company("hegemony", "heavy_industry"), 1L);
    EquityInstrumentLinkV1 otherFaction = factory.create(company("persean", "heavy_industry"), 1L);
    EquityInstrumentLinkV1 refining = factory.create(company("hegemony", "refining"), 1L);

    assertNotEquals(
        hegemony.instrumentSpec().instrumentId(), otherFaction.instrumentSpec().instrumentId());
    assertNotEquals(
        hegemony.instrumentSpec().instrumentId(), refining.instrumentSpec().instrumentId());
    assertNotEquals(hegemony.linkHash(), otherFaction.linkHash());
  }

  @Test
  void companyGenerationChangesLinkHashWithoutChangingCompanyIdentity() {
    NpcEquityInstrumentFactory factory = new NpcEquityInstrumentFactory();
    CompanyIdentityV1 firstGeneration = company("hegemony", "heavy_industry");
    CompanyIdentityV1 nextGeneration = firstGeneration.withGeneration(1L);

    EquityInstrumentLinkV1 first = factory.create(firstGeneration, 1L);
    EquityInstrumentLinkV1 next = factory.create(nextGeneration, 1L);

    assertEquals(firstGeneration.companyId(), nextGeneration.companyId());
    assertEquals(first.instrumentSpec(), next.instrumentSpec());
    assertNotEquals(first.linkHash(), next.linkHash());
  }

  private static CompanyIdentityV1 company(String faction, String sector) {
    return new CompanyIdentityV1(
        CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
        faction,
        sector,
        Optional.<String>empty(),
        0L,
        "sxb.company." + faction + "." + sector);
  }
}
