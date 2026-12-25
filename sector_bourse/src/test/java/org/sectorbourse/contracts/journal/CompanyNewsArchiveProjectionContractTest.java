/*
 * 测试职责：锁定公司历史新闻档案排序、分页、entryId 与规范哈希位于 Rust ABI153 单源。
 * 边界：只读取源码与生成 DTO，不加载原生库、不启动游戏。
 */
package org.sectorbourse.contracts.journal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class CompanyNewsArchiveProjectionContractTest {
  @Test
  void journalContractsDelegateArchiveBusinessLogicToAbi153() throws Exception {
    String entry =
        read(
            "src/main/java/org/sectorbourse/contracts/journal/" + "CompanyNewsArchiveEntryV1.java");
    String snapshot =
        read(
            "src/main/java/org/sectorbourse/contracts/journal/"
                + "CompanyNewsArchiveSnapshotV1.java");
    String protocol =
        read(
            "src/main/java/org/sectorbourse/contracts/journal/"
                + "CompanyNewsArchiveProtocolV1.java");
    String transport =
        read(
            "src/main/java/org/sectorbourse/contracts/journal/"
                + "CompanyNewsArchiveTransportV1.java");
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String hostMapping =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainTypedMappingV1.java");
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorCompanyNewsProjectionV1.java");

    assertTrue(entry.contains("CompanyNewsArchiveProtocolV1.PROJECT_ENTRY"));
    assertTrue(entry.contains("fromHostSnapshotEntry("));
    assertTrue(protocol.contains("requireResultOp153("));
    assertTrue(protocol.contains("\"PROJECT_ARCHIVE\""));
    assertTrue(protocol.contains("\"PROJECT_COMPANY_ENTRIES\""));
    assertTrue(protocol.contains("\"PROJECT_PAGE\""));
    assertTrue(bridge.contains("PROJECT_COMPANY_NEWS_ARCHIVE"));
    assertTrue(bridge.contains("CompanyNewsArchiveTransportV1.bind("));
    assertTrue(hostMapping.contains("CompanyNewsArchiveSnapshotV1.fromHostSnapshot("));
    assertFalse(projection.contains("entriesForCompany("));

    assertFalse(entry.contains("Pattern"));
    assertFalse(entry.contains("MessageDigest"));
    assertFalse(entry.contains("STABLE_ID"));
    assertFalse(entry.contains("fromSignal("));
    assertFalse(entry.contains("fromLifecycleEvent("));
    assertFalse(snapshot.contains("Comparator"));
    assertFalse(snapshot.contains("TreeMap"));
    assertFalse(snapshot.contains("MessageDigest"));
    assertFalse(snapshot.contains("Collections.sort"));
    assertFalse(snapshot.contains("CompanyNewsArchiveCanonicalHash"));
    assertFalse(
        Files.exists(
            Paths.get(
                "src/main/java/org/sectorbourse/contracts/journal/"
                    + "CompanyNewsArchiveCanonicalHash.java")));
    assertTrue(transport.contains("nativeCall"));
  }

  @Test
  void generatedAbi153AndHostSnapshotCarryRustComputedFields() throws Exception {
    String result =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbOp153ProjectCompanyNewsArchiveResultV1T.java");
    String entry =
        read(
            "protocol/generated/java/sxb/protocol/" + "SxbCompanyNewsArchiveEntryResponseV1T.java");
    String hostEntry =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbHostSnapshotHostCompanyNewsEntryViewV1T.java");
    String hostCompanies =
        read("protocol/generated/java/sxb/protocol/" + "SxbHostSnapshotHostCompaniesViewV1T.java");

    assertTrue(result.contains("getStateHash()"));
    assertTrue(result.contains("getEntryCount()"));
    assertTrue(result.contains("getEntries()"));
    assertTrue(result.contains("getPageIndex()"));
    assertTrue(result.contains("getPageCount()"));
    assertTrue(result.contains("getTotalRows()"));
    assertTrue(result.contains("getRows()"));
    assertTrue(entry.contains("getEntryId()"));
    assertTrue(entry.contains("getHasEffectivePressureDeltaBps()"));
    assertTrue(hostEntry.contains("getEntryId()"));
    assertTrue(hostCompanies.contains("getNewsStateHash()"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
