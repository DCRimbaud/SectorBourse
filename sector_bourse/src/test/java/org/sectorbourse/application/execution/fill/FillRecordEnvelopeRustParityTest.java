/*
 * 测试职责：校验 fill record envelope 的跨语言规范 fixture 字段与哈希。
 * 边界：不提交成交或写持久化状态。
 */
package org.sectorbourse.application.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;

class FillRecordEnvelopeRustParityTest {
  @Test
  void issuedRecordMatchesSharedRustEnvelopeFixture() throws IOException {
    Properties fixture = loadFixture("rust/fixtures/fill/fill-record-envelope-v1.properties");
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitResultV1 result = scenario.coordinator().commit(scenario.context);
    assertEquals(FillStagedCommitStatusV1.COMMITTED, result.status());
    FillStagedCommitRecordV1 record =
        result.record().orElseThrow(() -> new IllegalStateException("record is missing"));
    RuntimeFillSnapshotV1 snapshot =
        new RuntimeFillSnapshotV1(
            Arrays.asList(scenario.beforeMarket, record.afterMarketState()),
            Collections.singletonList(record),
            record.impactTransitionPolicy());
    RuntimeFillPortfolioSnapshotV1 portfolio =
        new RuntimeFillPortfolioSnapshotV1(
            record.beforeMarketState().snapshot().instrumentId(),
            Collections.singletonMap(
                record.beforeMarketState().snapshot().instrumentId(), snapshot));

    assertEquals(fixture.getProperty("FillId"), record.fillId());
    assertEquals(fixture.getProperty("AccountId"), record.accountId());
    assertEquals(fixture.getProperty("GenerationId"), record.generationId().value());
    assertEquals(
        fixture.getProperty("BeforeSnapshotHash"),
        record.beforeMarketState().snapshot().snapshotHash());
    assertEquals(
        fixture.getProperty("AfterSnapshotHash"),
        record.afterMarketState().snapshot().snapshotHash());
    assertEquals(
        fixture.getProperty("BeforeDayStateHash"),
        record.beforeMarketState().dayState().liquidityDayStateHash());
    assertEquals(
        fixture.getProperty("AfterDayStateHash"),
        record.afterMarketState().dayState().liquidityDayStateHash());
    assertEquals(
        fixture.getProperty("BeforeImpactStateHash"),
        record.beforeMarketState().impactState().impactStateHash());
    assertEquals(
        fixture.getProperty("AfterImpactStateHash"),
        record.afterMarketState().impactState().impactStateHash());
    assertEquals(fixture.getProperty("IntentId"), record.intent().intentId());
    assertEquals(fixture.getProperty("ProposalId"), record.proposal().proposalId());
    assertEquals(
        fixture.getProperty("LedgerTransactionId"), record.ledgerTransaction().transactionId());
    assertEquals(
        fixture.getProperty("AttributionId"),
        record.attributionRecord().participantImpactRecordId());
    assertEquals(
        fixture.getProperty("JournalIdempotencyKey"),
        record.journalEntry().journalIdempotencyKey());
    assertEquals(fixture.getProperty("LedgerStagingTokenId"), record.ledgerStagingTokenId());
    assertEquals(fixture.getProperty("ImpactPolicyHash"), record.impactTransitionPolicyHash());
    assertFalse(record.stage3Evidence().isPresent());
    assertEquals(fixture.getProperty("SnapshotStateHash"), snapshot.stateHash());
    assertEquals(fixture.getProperty("PortfolioStateHash"), portfolio.stateHash());
  }

  private static Properties loadFixture(String path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(path))) {
      properties.load(input);
    }
    return properties;
  }
}
