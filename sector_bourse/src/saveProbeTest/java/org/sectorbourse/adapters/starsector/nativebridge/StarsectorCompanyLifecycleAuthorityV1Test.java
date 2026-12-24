/*
 * 职责：验证公司生命周期 ABI100 的 typed 目录条目编码，覆盖完整字段与空目录。
 * 边界：只使用纯值目录对象，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import sxb.protocol.SxbCompanyLifecycleCompanyCatalogEntryRequestV1T;

class StarsectorCompanyLifecycleAuthorityV1Test {
  @Test
  void encodesGeneratedCatalogEntriesAndDisplayNameOverride() {
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
                "company.catalog",
                "profile-a",
                "source",
                "hegemony",
                "industry",
                "天工集团",
                "Tiangong",
                "TG01",
                "builtin",
                "active")
            .withDisplayNameOverride("天工新名");

    SxbCompanyLifecycleCompanyCatalogEntryRequestV1T[] encoded =
        StarsectorCompanyLifecycleAuthorityV1.encodeCatalogEntries(
            CompanyCatalogV1.of(Collections.singletonList(entry)));

    assertEquals(1, encoded.length);
    assertEquals("company.catalog", encoded[0].getCompanyId());
    assertEquals("profile-a", encoded[0].getProfileId());
    assertEquals("source", encoded[0].getSourceModId());
    assertEquals("hegemony", encoded[0].getFactionId());
    assertEquals("industry", encoded[0].getCategoryId());
    assertEquals("天工集团", encoded[0].getChineseName());
    assertEquals("Tiangong", encoded[0].getEnglishName());
    assertEquals("TG01", encoded[0].getTicker());
    assertEquals("builtin", encoded[0].getCatalogSource());
    assertEquals("active", encoded[0].getRuntimeState());
    assertEquals("天工新名", encoded[0].getDisplayNameOverride());
  }

  @Test
  void emptyCatalogProducesEmptyGeneratedArray() {
    SxbCompanyLifecycleCompanyCatalogEntryRequestV1T[] encoded =
        StarsectorCompanyLifecycleAuthorityV1.encodeCatalogEntries(CompanyCatalogV1.empty());

    assertEquals(0, encoded.length);
  }
}
