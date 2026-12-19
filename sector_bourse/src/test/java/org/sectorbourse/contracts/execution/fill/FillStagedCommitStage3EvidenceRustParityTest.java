// 验证第三阶段成交暂存提交证据的哈希与共享 Rust fixture 完全一致。
// 保护不变量：证据哈希计算符合冻结跨语言兼容向量，持仓批次消耗数量正确。
// 失败诊断方向：哈希不匹配说明规范化编码或字段顺序在某一侧发生漂移。

package org.sectorbourse.contracts.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.Money;

class FillStagedCommitStage3EvidenceRustParityTest {
  @Test
  void evidenceHashMatchesSharedRustFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/market/fill-stage3-evidence-v1.properties");
    PositionLotV1 first =
        new PositionLotV1("lot-1", "equity:aaa", 5L, 1L, Money.ofMinorUnits(100_000L), "fill-1");
    PositionLotV1 second =
        new PositionLotV1("lot-2", "equity:aaa", 3L, 2L, Money.ofMinorUnits(110_000L), "fill-2");
    FillStagedCommitStage3EvidenceV1 evidence =
        new FillStagedCommitStage3EvidenceV1(
            "acct-cash-1",
            1L,
            repeat('a', 64),
            Arrays.asList(first, second),
            Arrays.asList(first),
            Money.ofMinorUnits(500_000L),
            "equity:aaa");

    assertEquals(fixture.getProperty("evidenceHash"), evidence.evidenceHash());
    assertEquals(5L, evidence.consumedQuantity());
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
