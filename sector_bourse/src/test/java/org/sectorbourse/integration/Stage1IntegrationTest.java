/*
 * 职责：组合 Rust 冻结的预检向量、钱包 saga、账本、规范 part 和内存 StateStore 做离线端到端保存/加载。
 * 边界：不解析或映射 v3，不访问正式存档；验证哈希、引用和钱包幂等，任何路径都不得写入旧版状态键。
 * 最近修改：2026-12-19
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sectorbourse.integration.Stage1IntegrationFixtures.ACCOUNT_ID;
import static org.sectorbourse.integration.Stage1IntegrationFixtures.SAVE_ATTEMPT_ID;
import static org.sectorbourse.integration.Stage1IntegrationFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.integration.Stage1IntegrationFixtures.credits;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.InMemoryStateStore;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.LedgerSnapshot;
import org.sectorbourse.modules.accounting.wallet.InMemoryLedgerWalletPort;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletPort;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletSagaJournal;
import org.sectorbourse.modules.accounting.wallet.WalletSagaService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/**
 * 已提交 Stage 1 组件的离线端到端门禁。
 *
 * <p>测试组合 Rust 冻结的只读预检向量、钱包 saga、账本、规范 generation part 和内存 StateStore，验证保存/加载后的
 * 哈希、引用与幂等行为一致；全程不访问正式存档，也不得写入旧版状态键。
 */
class Stage1IntegrationTest {
  @Test
  void fullStage1FlowRoundTripsExactStateAndReplaysWalletCommandIdempotently() throws Exception {
    Stage1IntegrationFixtures.GuardedStorage storage = Stage1IntegrationFixtures.guardedStorage();
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryWalletPort wallet =
        new InMemoryWalletPort(Collections.singletonMap(ACCOUNT_ID, credits(100L)));
    InMemoryWalletSagaJournal journal = new InMemoryWalletSagaJournal();
    WalletSagaService service = service(wallet, journal, ledger);

    String ledgerHashBefore = ledger.ledgerHash(ACCOUNT_ID);
    List<WalletIntent> journalBefore = journal.findAll();

    Stage1LegacyImportVector preview = Stage1LegacyImportVector.load();

    assertEquals(1, preview.schemaVersion());
    assertEquals("legacy-v3-stage1-state-v1", preview.fixture());
    assertEquals("PREVIEW_READY", preview.status());
    assertFalse(preview.isBlocked());
    assertEquals("legacy_external_state", preview.sourceKey());
    assertTrue(preview.sourceHash().startsWith("sha256:"));
    assertEquals(71, preview.sourceHash().length());
    assertEquals(1386L, preview.sourceJavaChars());
    assertEquals(1386L, preview.sourceUtf8Bytes());
    assertEquals(3, preview.sourceVersion());
    assertEquals(424242L, preview.seed());
    assertEquals(17, preview.day());
    assertEquals(123456789L, preview.moment());
    assertEquals(1, preview.listedCount());
    assertEquals(0, preview.blockerCount());
    assertEquals("1234.5", preview.accountCash());
    assertEquals("10", preview.accountDebt());
    assertEquals("3.5", preview.accountFees());
    assertEquals(ledgerHashBefore, ledger.ledgerHash(ACCOUNT_ID));
    assertEquals(journalBefore, journal.findAll());
    assertFalse(storage.attemptedLegacyWrite());
    assertFalse(storage.containsKey(StateStore.LEGACY_STATE_KEY));

    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(25L), 3L);
    WalletSagaResult firstResult = service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, firstResult.outcome());
    assertEquals(SagaState.COMPLETED, firstResult.intent().get().state());
    assertEquals(credits(75L), wallet.observe(ACCOUNT_ID).balance());
    assertEquals(1, ledger.snapshot(ACCOUNT_ID).transactionCount());
    LedgerTransaction depositTransaction = ledger.snapshot(ACCOUNT_ID).transactions().get(0);
    assertEquals(ACCOUNT_ID, depositTransaction.accountId());
    assertEquals(3L, depositTransaction.tick());
    assertEquals(LedgerTransactionKind.DEPOSIT, depositTransaction.kind());
    assertEquals(
        credits(25L),
        ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());

    LedgerSnapshot ledgerSnapshot = ledger.snapshot(ACCOUNT_ID);
    WalletIntent intent = firstResult.intent().get();
    Map<GenerationDomain, String> parts =
        Stage1PersistenceSnapshot.create(preview, ledgerSnapshot, intent);
    assertTrue(Stage1PersistenceSnapshot.verify(parts, preview, ledgerSnapshot, intent).isEmpty());
    assertEquals(
        intent.walletIntentId(),
        StateStoreFieldReader.read(parts, GenerationDomain.HISTORY, "walletIntentId"));
    assertEquals(
        ledgerSnapshot.ledgerHash(),
        StateStoreFieldReader.read(parts, GenerationDomain.ACCOUNTS, "ledgerHash"));

    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveAttemptResult saveResult =
        store.save(
            new SaveRequest(SAVE_ATTEMPT_ID, parts, null, Stage1IntegrationFixtures.metadata(17L)));
    assertEquals(SaveAttemptPhase.CONFIRMED, saveResult.phase());
    assertTrue(saveResult.confirmed());
    assertFalse(storage.attemptedLegacyWrite());
    assertFalse(storage.containsKey(StateStore.LEGACY_STATE_KEY));

    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertTrue(loaded.writeAllowed());
    assertEquals(parts, loaded.selectedPartTexts());
    assertEquals(
        loaded.root().get().activeGeneration().get().generationId(),
        loaded.selectedGeneration().get().generationId());
    assertTrue(
        Stage1PersistenceSnapshot.verify(
                loaded.selectedPartTexts(), preview, ledgerSnapshot, intent)
            .isEmpty());

    Stage1ColdStartCodec.LoadedState coldStart =
        Stage1ColdStartCodec.decode(loaded.selectedPartTexts());
    assertEquals(credits(75L), coldStart.wallet().observe(ACCOUNT_ID).balance());
    assertEquals(1, coldStart.journal().findAll().size());
    WalletIntent restoredIntent = coldStart.journal().find(WALLET_INTENT_ID).get();
    assertEquals(SagaState.COMPLETED, restoredIntent.state());
    assertEquals(intent.depositTransactionId(), restoredIntent.depositTransactionId());
    assertEquals(intent.ledgerTick(), restoredIntent.ledgerTick());
    assertEquals(ledgerSnapshot.ledgerHash(), coldStart.ledger().ledgerHash(ACCOUNT_ID));

    WalletSagaService reloadedService =
        service(coldStart.wallet(), coldStart.journal(), coldStart.ledger());
    WalletSagaResult replay = reloadedService.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, replay.outcome());
    assertEquals(SagaState.COMPLETED, replay.intent().get().state());
    assertEquals(credits(75L), coldStart.wallet().observe(ACCOUNT_ID).balance());
    assertEquals(1, coldStart.ledger().snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(
        firstResult.intent().get().depositTransactionId(),
        coldStart
            .ledger()
            .findByTransactionId(ACCOUNT_ID, intent.depositTransactionId())
            .get()
            .transactionId());
    assertTrue(
        Stage1PersistenceSnapshot.verify(
                loaded.selectedPartTexts(),
                preview,
                coldStart.ledger().snapshot(ACCOUNT_ID),
                restoredIntent)
            .isEmpty());
    assertFalse(storage.attemptedLegacyWrite());
  }

  @Test
  void rejectsLedgerAndIntentFromDifferentAccountsDespiteSameTransactionId() throws Exception {
    Stage1Context firstAccount = committedContext();
    String secondAccountId = "player-fleet-stage1-secondary";
    InMemoryLedgerService secondLedger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryWalletPort secondWallet =
        new InMemoryWalletPort(Collections.singletonMap(secondAccountId, credits(100L)));
    InMemoryWalletSagaJournal secondJournal = new InMemoryWalletSagaJournal();
    WalletSagaResult secondResult =
        service(secondWallet, secondJournal, secondLedger, secondAccountId)
            .execute(
                WalletSagaCommand.deposit(WALLET_INTENT_ID, secondAccountId, credits(25L), 3L));
    assertTrue(secondResult.successful());
    WalletIntent secondIntent = secondResult.intent().get();
    assertEquals(firstAccount.intent.depositTransactionId(), secondIntent.depositTransactionId());

    Map<GenerationDomain, String> parts =
        Stage1PersistenceSnapshot.create(
            firstAccount.preview, firstAccount.ledger.snapshot(ACCOUNT_ID), secondIntent);
    List<String> errors =
        Stage1PersistenceSnapshot.verify(
            parts, firstAccount.preview, firstAccount.ledger.snapshot(ACCOUNT_ID), secondIntent);

    assertTrue(errors.contains("ledger-intent-account-mismatch"));
    assertTrue(errors.contains("wallet-deposit-transaction-account-mismatch"));
  }

  @Test
  void stage1WalletHistoryIsRequiredForColdStart() throws Exception {
    Stage1Context context = committedContext();
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.putAll(context.parts);
    parts.remove(GenerationDomain.HISTORY);

    List<String> errors =
        Stage1PersistenceSnapshot.verify(
            parts, context.preview, context.ledger.snapshot(ACCOUNT_ID), context.intent);

    assertTrue(errors.contains("missing-domain-history"));
    assertThrows(IllegalArgumentException.class, () -> Stage1ColdStartCodec.decode(parts));
  }

  @Test
  void rejectsOneCharacterLegacyHashTamper() throws Exception {
    Stage1Context context = committedContext();
    String original = preview(context).sourceHash();
    Map<GenerationDomain, String> tampered =
        replaceField(
            context.parts,
            GenerationDomain.COMPANIES,
            "legacySourceHash",
            original,
            flipLastHexCharacter(original));

    List<String> errors =
        Stage1PersistenceSnapshot.verify(
            tampered, context.preview, context.ledger.snapshot(ACCOUNT_ID), context.intent);

    assertTrue(errors.contains("legacy-source-hash-mismatch"));
    assertEquals(
        context.parts.get(GenerationDomain.ACCOUNTS), tampered.get(GenerationDomain.ACCOUNTS));
  }

  @Test
  void rejectsOneCharacterLedgerHashTamper() throws Exception {
    Stage1Context context = committedContext();
    String original = context.ledger.snapshot(ACCOUNT_ID).ledgerHash();
    Map<GenerationDomain, String> tampered =
        replaceField(
            context.parts,
            GenerationDomain.ACCOUNTS,
            "ledgerHash",
            original,
            flipLastHexCharacter(original));

    List<String> errors =
        Stage1PersistenceSnapshot.verify(
            tampered, context.preview, context.ledger.snapshot(ACCOUNT_ID), context.intent);

    assertTrue(errors.contains("ledger-hash-mismatch"));
    assertEquals(
        context.parts.get(GenerationDomain.JOURNAL), tampered.get(GenerationDomain.JOURNAL));
  }

  @Test
  void rejectsOneCharacterWalletIntentIdTamper() throws Exception {
    Stage1Context context = committedContext();
    String original = context.intent.walletIntentId();
    Map<GenerationDomain, String> tampered =
        replaceField(
            context.parts,
            GenerationDomain.HISTORY,
            "walletIntentId",
            original,
            original.substring(0, original.length() - 1) + 'x');

    List<String> errors =
        Stage1PersistenceSnapshot.verify(
            tampered, context.preview, context.ledger.snapshot(ACCOUNT_ID), context.intent);

    assertTrue(errors.contains("wallet-intent-id-mismatch"));
    assertEquals(
        context.parts.get(GenerationDomain.ACCOUNTS), tampered.get(GenerationDomain.ACCOUNTS));
  }

  private static WalletSagaService service(
      InMemoryWalletPort wallet, InMemoryWalletSagaJournal journal, InMemoryLedgerService ledger) {
    return service(wallet, journal, ledger, ACCOUNT_ID);
  }

  private static WalletSagaService service(
      InMemoryWalletPort wallet,
      InMemoryWalletSagaJournal journal,
      InMemoryLedgerService ledger,
      String accountId) {
    return new WalletSagaService(
        wallet,
        journal,
        new InMemoryLedgerWalletPort(ledger, accountId),
        Stage1IntegrationFixtures.zeroObligations(),
        accountId);
  }

  private static Stage1Context committedContext() throws Exception {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryWalletPort wallet =
        new InMemoryWalletPort(Collections.singletonMap(ACCOUNT_ID, credits(100L)));
    InMemoryWalletSagaJournal journal = new InMemoryWalletSagaJournal();
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(25L), 3L);
    WalletSagaResult result = service(wallet, journal, ledger).execute(command);
    if (!result.successful()) {
      throw new IllegalStateException("Stage 1 fixture deposit did not complete");
    }
    Stage1LegacyImportVector preview = Stage1LegacyImportVector.load();
    LedgerSnapshot ledgerSnapshot = ledger.snapshot(ACCOUNT_ID);
    return new Stage1Context(
        ledger,
        preview,
        result.intent().get(),
        Stage1PersistenceSnapshot.create(preview, ledgerSnapshot, result.intent().get()));
  }

  private static Stage1LegacyImportVector preview(Stage1Context context) {
    return context.preview;
  }

  private static Map<GenerationDomain, String> replaceField(
      Map<GenerationDomain, String> original,
      GenerationDomain domain,
      String field,
      String oldValue,
      String newValue) {
    EnumMap<GenerationDomain, String> replacement =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    replacement.putAll(original);
    String text = original.get(domain);
    String oldField = "\"" + field + "\":\"" + oldValue + "\"";
    String newField = "\"" + field + "\":\"" + newValue + "\"";
    int offset = text.indexOf(oldField);
    assertEquals(1, occurrences(text, oldField));
    replacement.put(
        domain, text.substring(0, offset) + newField + text.substring(offset + oldField.length()));
    return Collections.unmodifiableMap(replacement);
  }

  private static int occurrences(String text, String value) {
    int count = 0;
    int offset = 0;
    while ((offset = text.indexOf(value, offset)) >= 0) {
      count++;
      offset += value.length();
    }
    return count;
  }

  private static String flipLastHexCharacter(String value) {
    for (int index = value.length() - 1; index >= 0; index--) {
      char character = value.charAt(index);
      if (Character.digit(character, 16) >= 0) {
        char replacement = character == '0' ? '1' : '0';
        return value.substring(0, index) + replacement + value.substring(index + 1);
      }
    }
    throw new IllegalArgumentException("No hexadecimal character to tamper");
  }

  private static final class Stage1Context {
    private final InMemoryLedgerService ledger;
    private final Stage1LegacyImportVector preview;
    private final WalletIntent intent;
    private final Map<GenerationDomain, String> parts;

    private Stage1Context(
        InMemoryLedgerService ledger,
        Stage1LegacyImportVector preview,
        WalletIntent intent,
        Map<GenerationDomain, String> parts) {
      this.ledger = ledger;
      this.preview = preview;
      this.intent = intent;
      this.parts = parts;
    }
  }

  private static final class StateStoreFieldReader {
    private StateStoreFieldReader() {}

    private static String read(
        Map<GenerationDomain, String> parts, GenerationDomain domain, String field) {
      String text = parts.get(domain);
      String marker = "\"" + field + "\":\"";
      int start = text.indexOf(marker);
      if (start < 0) {
        throw new IllegalArgumentException("Missing test snapshot field: " + field);
      }
      int valueStart = start + marker.length();
      int end = text.indexOf('"', valueStart);
      if (end < 0) {
        throw new IllegalArgumentException("Unterminated test snapshot field: " + field);
      }
      return text.substring(valueStart, end);
    }
  }
}
