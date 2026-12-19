/*
 * 职责：编解码独立 wallet-saga 意图 journal。
 * 边界：保留重建意图所需证据但不读取活动钱包；schema、枚举或哈希不一致时拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSagaMode;
import org.sectorbourse.contracts.wallet.WalletSnapshot;

/**
 * 独立 wallet-saga 意图 journal 的严格 canonical codec。
 *
 * <p>codec 保留在不读取活动钱包时重建 wallet intent 所需的全部字段。它当前不把 journal 嵌入 save generation；后续接入必须把结果文本加入
 * canonical generation journal，且不得创建第二状态源。
 */
public final class WalletIntentJournalCodec {
  private static final String SCHEMA = "sector_bourse.wallet_saga_journal.v1";
  private static final int MAX_CANONICAL_CHARS = 16 * 1024 * 1024;

  private static final Set<String> ROOT_KEYS = keys("schema", "intents", "snapshot_hash");
  private static final Set<String> INTENT_KEYS =
      keys(
          "wallet_intent_id",
          "account_id",
          "repayment_intent_id",
          "requested_wallet_debit_minor_units",
          "expected_wallet_delta_minor_units",
          "expected_deposit_minor_units",
          "observed_delta_minor_units",
          "action_id",
          "deposit_transaction_id",
          "repayment_transaction_id",
          "loan_repayment_transaction_id",
          "compensation_id",
          "pre_wallet_snapshot",
          "post_wallet_snapshot",
          "ledger_tick",
          "mode",
          "unfunded_mandatory_obligation_minor_units",
          "state",
          "ledger_rejection_code",
          "recovery_diagnostic_code");
  private static final Set<String> SNAPSHOT_KEYS = keys("account_id", "balance_minor_units");

  private WalletIntentJournalCodec() {}

  /**
   * 编码一份不可变 wallet-saga journal 快照。
   *
   * @param snapshot 钱包 journal 快照
   * @return canonical JSON 文本
   * @throws NullPointerException {@code snapshot} 为 {@code null} 时抛出
   */
  public static String encode(WalletSagaJournalSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    String body = encodeBody(snapshot);
    StringBuilder result = new StringBuilder(body.length() + 96);
    result
        .append(body, 0, body.length() - 1)
        .append(",\"snapshot_hash\":")
        .append('"')
        .append(CanonicalPersistenceCodec.hashText(body))
        .append('"')
        .append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical wallet-saga journal。
   *
   * @param source canonical JSON 文本
   * @return 已验证不可变快照
   * @throws IllegalArgumentException schema、key、哈希、enum 或意图证据非法时抛出
   */
  public static WalletSagaJournalSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "wallet journal");
    if (!SCHEMA.equals(CanonicalSnapshotJson.requireString(root.get("schema"), "schema"))) {
      throw new IllegalArgumentException("wallet journal schema mismatch");
    }
    List<Object> encodedIntents =
        CanonicalSnapshotJson.requireArray(root.get("intents"), "intents");
    if (encodedIntents.size() > WalletSagaJournalSnapshotV1.MAX_INTENTS) {
      throw new IllegalArgumentException("wallet journal has too many intents");
    }
    List<WalletIntent> intents = new ArrayList<WalletIntent>(encodedIntents.size());
    for (Object encodedIntent : encodedIntents) {
      intents.add(
          decodeIntent(CanonicalSnapshotJson.requireObject(encodedIntent, "wallet intent")));
    }
    WalletSagaJournalSnapshotV1 snapshot = new WalletSagaJournalSnapshotV1(intents);
    String storedHash =
        CanonicalSnapshotJson.requireString(root.get("snapshot_hash"), "snapshot_hash");
    if (!storedHash.equals(CanonicalPersistenceCodec.hashText(encodeBody(snapshot)))) {
      throw new IllegalArgumentException("wallet journal snapshot hash mismatch");
    }
    if (!encode(snapshot).equals(source)) {
      throw new IllegalArgumentException("wallet journal is not canonical");
    }
    return snapshot;
  }

  private static String encodeBody(WalletSagaJournalSnapshotV1 snapshot) {
    StringBuilder result = new StringBuilder(2048);
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "schema", SCHEMA, true);
    result.append(",\"intents\":[");
    boolean first = true;
    for (WalletIntent intent : snapshot.intents()) {
      if (!first) {
        result.append(',');
      }
      appendIntent(result, intent);
      first = false;
    }
    result.append("]}");
    checkSize(result);
    return result.toString();
  }

  private static void appendIntent(StringBuilder result, WalletIntent intent) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "wallet_intent_id", intent.walletIntentId(), true);
    CanonicalSnapshotJson.appendString(result, "account_id", intent.accountId(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "repayment_intent_id", intent.repaymentIntentId().orElse(null), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "requested_wallet_debit_minor_units",
        intent.requestedWalletDebit().minorUnits(),
        false);
    CanonicalSnapshotJson.appendLong(
        result,
        "expected_wallet_delta_minor_units",
        intent.expectedWalletDelta().minorUnits(),
        false);
    CanonicalSnapshotJson.appendLong(
        result, "expected_deposit_minor_units", intent.expectedDeposit().minorUnits(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "observed_delta_minor_units",
        optionalLong(intent.observedDelta().orElse(null)),
        false);
    CanonicalSnapshotJson.appendString(result, "action_id", intent.actionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "deposit_transaction_id", intent.depositTransactionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "repayment_transaction_id", intent.repaymentTransactionId(), false);
    CanonicalSnapshotJson.appendString(
        result, "loan_repayment_transaction_id", intent.loanRepaymentTransactionId(), false);
    CanonicalSnapshotJson.appendString(result, "compensation_id", intent.compensationId(), false);
    CanonicalSnapshotJson.appendKey(result, "pre_wallet_snapshot", false);
    appendWalletSnapshot(result, intent.preWalletSnapshot());
    CanonicalSnapshotJson.appendKey(result, "post_wallet_snapshot", false);
    appendWalletSnapshot(result, intent.postWalletSnapshot());
    CanonicalSnapshotJson.appendLong(result, "ledger_tick", intent.ledgerTick(), false);
    CanonicalSnapshotJson.appendString(result, "mode", intent.mode().name(), false);
    CanonicalSnapshotJson.appendLong(
        result,
        "unfunded_mandatory_obligation_minor_units",
        intent.unfundedMandatoryObligation().minorUnits(),
        false);
    CanonicalSnapshotJson.appendString(result, "state", intent.state().name(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "ledger_rejection_code",
        optionalEnumName(intent.ledgerRejectionCode().orElse(null)),
        false);
    CanonicalSnapshotJson.appendNullableString(
        result, "recovery_diagnostic_code", intent.recoveryDiagnosticCode().orElse(null), false);
    result.append('}');
  }

  private static void appendWalletSnapshot(StringBuilder result, WalletSnapshot snapshot) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", snapshot.accountId(), true);
    CanonicalSnapshotJson.appendLong(
        result, "balance_minor_units", snapshot.balance().minorUnits(), false);
    result.append('}');
  }

  private static WalletIntent decodeIntent(Map<String, Object> object) {
    CanonicalSnapshotJson.requireExactKeys(object, INTENT_KEYS, "wallet intent");
    String walletIntentId =
        CanonicalSnapshotJson.requireString(object.get("wallet_intent_id"), "wallet_intent_id");
    String accountId = CanonicalSnapshotJson.requireString(object.get("account_id"), "account_id");
    String repaymentIntentId =
        CanonicalSnapshotJson.optionalString(
            object.get("repayment_intent_id"), "repayment_intent_id");
    Money requested =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("requested_wallet_debit_minor_units"),
                "requested_wallet_debit_minor_units"));
    Money expectedDeposit =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("expected_deposit_minor_units"), "expected_deposit_minor_units"));
    Money expectedWalletDelta =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("expected_wallet_delta_minor_units"),
                "expected_wallet_delta_minor_units"));
    Long observedMinor =
        CanonicalSnapshotJson.optionalLong(
            object.get("observed_delta_minor_units"), "observed_delta_minor_units");
    String actionId = CanonicalSnapshotJson.requireString(object.get("action_id"), "action_id");
    String depositId =
        CanonicalSnapshotJson.requireString(
            object.get("deposit_transaction_id"), "deposit_transaction_id");
    String repaymentId =
        CanonicalSnapshotJson.requireString(
            object.get("repayment_transaction_id"), "repayment_transaction_id");
    String loanRepaymentId =
        CanonicalSnapshotJson.requireString(
            object.get("loan_repayment_transaction_id"), "loan_repayment_transaction_id");
    String compensationId =
        CanonicalSnapshotJson.requireString(object.get("compensation_id"), "compensation_id");
    WalletSnapshot pre =
        decodeWalletSnapshot(
            CanonicalSnapshotJson.requireObject(
                object.get("pre_wallet_snapshot"), "pre_wallet_snapshot"));
    WalletSnapshot post =
        decodeWalletSnapshot(
            CanonicalSnapshotJson.requireObject(
                object.get("post_wallet_snapshot"), "post_wallet_snapshot"));
    long ledgerTick = CanonicalSnapshotJson.requireLong(object.get("ledger_tick"), "ledger_tick");
    WalletSagaMode mode = enumValue(WalletSagaMode.class, object.get("mode"), "wallet saga mode");
    Money mandatory =
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("unfunded_mandatory_obligation_minor_units"),
                "unfunded_mandatory_obligation_minor_units"));
    SagaState state = enumValue(SagaState.class, object.get("state"), "wallet saga state");
    LedgerErrorCode rejection =
        optionalEnumValue(
            LedgerErrorCode.class, object.get("ledger_rejection_code"), "ledger rejection code");
    String recovery =
        CanonicalSnapshotJson.optionalString(
            object.get("recovery_diagnostic_code"), "recovery_diagnostic_code");

    WalletSagaCommand command;
    if (mode == WalletSagaMode.DEPOSIT) {
      command = WalletSagaCommand.deposit(walletIntentId, accountId, requested, ledgerTick);
    } else if (mode == WalletSagaMode.WITHDRAW) {
      command = WalletSagaCommand.withdraw(walletIntentId, accountId, requested, ledgerTick);
    } else {
      command =
          WalletSagaCommand.repayLiabilities(
              walletIntentId, accountId, repaymentIntentId, requested, ledgerTick);
    }
    WalletIntent base = WalletIntent.prepared(command, expectedDeposit, pre, mandatory);
    if (!base.expectedWalletDelta().equals(expectedWalletDelta)
        || !base.postWalletSnapshot().equals(post)) {
      throw new IllegalArgumentException("wallet intent expected boundary mismatch");
    }
    WalletIntent reconstructed = reconstruct(base, state, observedMinor, rejection, recovery);
    requireSame("action_id", actionId, reconstructed.actionId());
    requireSame("deposit_transaction_id", depositId, reconstructed.depositTransactionId());
    requireSame("repayment_transaction_id", repaymentId, reconstructed.repaymentTransactionId());
    requireSame(
        "loan_repayment_transaction_id",
        loanRepaymentId,
        reconstructed.loanRepaymentTransactionId());
    requireSame("compensation_id", compensationId, reconstructed.compensationId());
    return reconstructed;
  }

  private static WalletSnapshot decodeWalletSnapshot(Map<String, Object> object) {
    CanonicalSnapshotJson.requireExactKeys(object, SNAPSHOT_KEYS, "wallet snapshot");
    return new WalletSnapshot(
        CanonicalSnapshotJson.requireString(object.get("account_id"), "wallet snapshot account"),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("balance_minor_units"), "wallet snapshot balance")));
  }

  private static WalletIntent reconstruct(
      WalletIntent base,
      SagaState state,
      Long observedMinor,
      LedgerErrorCode rejection,
      String recovery) {
    Money observed = observedMinor == null ? null : Money.ofMinorUnits(observedMinor.longValue());
    switch (state) {
      case PREPARED:
        return base;
      case WITHDRAWAL_DEBITED:
        return base.withState(SagaState.WITHDRAWAL_DEBITED);
      case FAILED_NO_SIDE_EFFECT:
        return base.withState(SagaState.FAILED_NO_SIDE_EFFECT);
      case WALLET_APPLIED:
        return base.withObservedDelta(requireObserved(observed));
      case DEPOSIT_COMMITTED:
        return base.withObservedDelta(requireObserved(observed))
            .withState(SagaState.DEPOSIT_COMMITTED);
      case WITHDRAWAL_COMMITTED:
        return base.withObservedDelta(requireObserved(observed))
            .withState(SagaState.WITHDRAWAL_COMMITTED);
      case REPAYMENT_COMMITTED:
        return base.withObservedDelta(requireObserved(observed))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.REPAYMENT_COMMITTED);
      case COMPLETED:
      case PARTIALLY_APPLIED:
        return completeOrPartial(base, state, observed);
      case RECOVERY_REQUIRED:
        return recoveryIntent(base, observed, rejection, recovery);
      default:
        throw new AssertionError("unreachable wallet state");
    }
  }

  private static WalletIntent completeOrPartial(
      WalletIntent base, SagaState state, Money observed) {
    WalletIntent applied = base.withObservedDelta(requireObserved(observed));
    WalletIntent committed;
    if (base.mode() == WalletSagaMode.DEPOSIT) {
      committed = applied.withState(SagaState.DEPOSIT_COMMITTED);
    } else if (base.mode() == WalletSagaMode.WITHDRAW) {
      committed = applied.withState(SagaState.WITHDRAWAL_COMMITTED);
    } else {
      committed =
          applied.withState(SagaState.DEPOSIT_COMMITTED).withState(SagaState.REPAYMENT_COMMITTED);
    }
    return committed.withState(state);
  }

  private static WalletIntent recoveryIntent(
      WalletIntent base, Money observed, LedgerErrorCode rejection, String recovery) {
    if (recovery == null) {
      throw new IllegalArgumentException("recovery intent requires diagnostic");
    }
    if (observed == null) {
      if (rejection != null) {
        if (base.mode() != WalletSagaMode.WITHDRAW) {
          throw new IllegalArgumentException(
              "pre-observation ledger rejection is only valid for withdrawal");
        }
        return base.withLedgerRejection(rejection, recovery);
      }
      return base.withRecoveryRequired(recovery);
    }
    WalletIntent applied = base.withObservedDelta(observed);
    return rejection == null
        ? applied.withRecoveryRequired(recovery)
        : applied.withLedgerRejection(rejection, recovery);
  }

  private static Money requireObserved(Money observed) {
    if (observed == null) {
      throw new IllegalArgumentException("wallet state requires observed delta");
    }
    return observed;
  }

  private static void requireSame(String label, String expected, String actual) {
    if (!Objects.equals(expected, actual)) {
      throw new IllegalArgumentException(label + " does not match reconstructed intent");
    }
  }

  private static Long optionalLong(Money value) {
    return value == null ? null : Long.valueOf(value.minorUnits());
  }

  private static String optionalEnumName(Enum<?> value) {
    return value == null ? null : value.name();
  }

  private static <T extends Enum<T>> T enumValue(Class<T> type, Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    try {
      return Enum.valueOf(type, (String) value);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException(label + " is invalid", exception);
    }
  }

  private static <T extends Enum<T>> T optionalEnumValue(
      Class<T> type, Object value, String label) {
    return value == null ? null : enumValue(type, value, label);
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("wallet journal exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("wallet journal exceeds the character limit");
    }
  }

  private static Set<String> keys(String... values) {
    Set<String> result = new HashSet<String>();
    Collections.addAll(result, values);
    return Collections.unmodifiableSet(result);
  }
}
