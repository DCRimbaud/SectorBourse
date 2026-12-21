/*
 * 职责：投影 Rust owner 线程上唯一 pending/recovery 钱包短事务的只读证据，并在同一契约归属下
 * 承载短事务模式、结果与宿主窄端口。
 * 边界：不包含持久化意图状态或 journal；Java 不能据此续跑宿主动作。
 * 失败语义：任何恢复状态都禁止自动重试和新的钱包写入，只能保存并重新载入。
 */
package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/** 单个账户钱包短事务的只读阻断状态。 */
public final class WalletRecoveryStatusV1 {
  private final WalletShortTransactionStatusKindV1 kind;
  private final String requestId;
  private final String accountId;
  private final WalletShortTransactionModeV1 mode;
  private final Money requestedAmount;
  private final Money plannedTransfer;
  private final String operationId;
  private final String attemptId;
  private final String idempotencyToken;
  private final String requestFingerprint;
  private final String diagnosticCode;
  private final boolean compensationAllowed;
  private final boolean compensationApplied;

  /** 创建来自 Rust 响应的不可变恢复状态。 */
  public WalletRecoveryStatusV1(
      WalletShortTransactionStatusKindV1 kind,
      String requestId,
      String accountId,
      WalletShortTransactionModeV1 mode,
      Money requestedAmount,
      Money plannedTransfer,
      String operationId,
      String attemptId,
      String idempotencyToken,
      String requestFingerprint,
      String diagnosticCode,
      boolean compensationAllowed,
      boolean compensationApplied) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.requestId = Objects.requireNonNull(requestId, "requestId");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.mode = Objects.requireNonNull(mode, "mode");
    this.requestedAmount = Objects.requireNonNull(requestedAmount, "requestedAmount");
    this.plannedTransfer = Objects.requireNonNull(plannedTransfer, "plannedTransfer");
    this.operationId = Objects.requireNonNull(operationId, "operationId");
    this.attemptId = Objects.requireNonNull(attemptId, "attemptId");
    this.idempotencyToken = Objects.requireNonNull(idempotencyToken, "idempotencyToken");
    this.requestFingerprint = Objects.requireNonNull(requestFingerprint, "requestFingerprint");
    this.diagnosticCode = Objects.requireNonNull(diagnosticCode, "diagnosticCode");
    this.compensationAllowed = compensationAllowed;
    this.compensationApplied = compensationApplied;
  }

  /** 返回 pending/recovery 分类。 */
  public WalletShortTransactionStatusKindV1 kind() {
    return kind;
  }

  /** 返回稳定请求身份。 */
  public String requestId() {
    return requestId;
  }

  /** 返回账户身份。 */
  public String accountId() {
    return accountId;
  }

  /** 返回事务模式。 */
  public WalletShortTransactionModeV1 mode() {
    return mode;
  }

  /** 返回请求金额。 */
  public Money requestedAmount() {
    return requestedAmount;
  }

  /** 返回冻结的规划金额。 */
  public Money plannedTransfer() {
    return plannedTransfer;
  }

  /** 返回 Rust operationId。 */
  public String operationId() {
    return operationId;
  }

  /** 返回单次 attemptId。 */
  public String attemptId() {
    return attemptId;
  }

  /** 返回跨 attempt 稳定幂等 token。 */
  public String idempotencyToken() {
    return idempotencyToken;
  }

  /** 返回宿主动作载荷指纹。 */
  public String requestFingerprint() {
    return requestFingerprint;
  }

  /** 返回稳定诊断码。 */
  public String diagnosticCode() {
    return diagnosticCode;
  }

  /** 返回是否仍允许一次显式反向补偿。 */
  public boolean compensationAllowed() {
    return compensationAllowed;
  }

  /** 返回宿主是否已明确确认反向补偿。 */
  public boolean compensationApplied() {
    return compensationApplied;
  }

  /**
   * 外部玩家钱包的 observe-once/apply-once 端口。
   *
   * <p>该端口不规划金额、不持有余额或 saga，只按 Rust 冻结的前后余额边界执行一次精确变动。 NOT_APPLIED
   * 必须可证明当前余额等于前置边界且未写钱包；当前余额等于后置边界可证明同 token 已应用并重放；其他状态只能返回 UNKNOWN。
   */
  public interface WalletHostPortV1 {
    /** 观察精确、非负且可转换的当前余额。 */
    Money observeExactBalance() throws ObservationException;

    /**
     * 按 Rust 冻结的前后余额边界至多应用一次带符号精确变动。
     *
     * <p>当前余额等于 {@code expectedBalanceBefore} 时执行一次，等于 {@code expectedBalanceAfter} 时视为同 token
     * 已应用并幂等重放，其他余额或 token 载荷冲突必须返回 UNKNOWN 并保持 fail closed。该判定不得只依赖进程内 map。
     */
    ApplyResultV1 applyExactOnce(
        String accountId,
        Money expectedBalanceBefore,
        Money expectedBalanceAfter,
        Money expectedWalletDelta,
        String idempotencyToken,
        String attemptId);

    /** 钱包观察或宿主接口失败的稳定异常。 */
    final class ObservationException extends RuntimeException {
      private static final long serialVersionUID = 1L;
      private final String diagnosticCode;

      /** 创建带稳定诊断码的宿主观察失败。 */
      public ObservationException(String diagnosticCode, Throwable cause) {
        super(diagnosticCode, cause);
        this.diagnosticCode = Objects.requireNonNull(diagnosticCode, "diagnosticCode");
      }

      /** 返回稳定诊断码。 */
      public String diagnosticCode() {
        return diagnosticCode;
      }
    }

    /** 宿主动作结果分类。 */
    enum ApplyStatusV1 {
      /** 已精确证明前置执行或后置重放成功。 */
      APPLIED,
      /** 已明确证明钱包没有发生净变动。 */
      NOT_APPLIED,
      /** 无法证明是否发生变动，调用方必须 fail closed。 */
      UNKNOWN
    }

    /** 一次宿主动作的不可变结果。 */
    final class ApplyResultV1 {
      private final ApplyStatusV1 status;
      private final String diagnosticCode;
      private final boolean replayed;

      private ApplyResultV1(ApplyStatusV1 status, String diagnosticCode, boolean replayed) {
        this.status = Objects.requireNonNull(status, "status");
        this.diagnosticCode = diagnosticCode;
        this.replayed = replayed;
      }

      /** 创建宿主已应用结果。 */
      public static ApplyResultV1 applied(boolean replayed) {
        return new ApplyResultV1(ApplyStatusV1.APPLIED, null, replayed);
      }

      /** 创建宿主明确未应用结果。 */
      public static ApplyResultV1 notApplied(String diagnosticCode) {
        return new ApplyResultV1(
            ApplyStatusV1.NOT_APPLIED,
            Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
            false);
      }

      /** 创建无法证明结果的未知状态。 */
      public static ApplyResultV1 unknown(String diagnosticCode) {
        return new ApplyResultV1(
            ApplyStatusV1.UNKNOWN, Objects.requireNonNull(diagnosticCode, "diagnosticCode"), false);
      }

      /** 返回稳定结果分类。 */
      public ApplyStatusV1 status() {
        return status;
      }

      /** 返回可选稳定诊断码。 */
      public String diagnosticCode() {
        return diagnosticCode;
      }

      /** 返回是否由相同稳定 token 的既有宿主证据或余额后置边界幂等重放。 */
      public boolean replayed() {
        return replayed;
      }
    }
  }

  /** Rust owner 线程钱包短事务模式。 */
  public enum WalletShortTransactionModeV1 {
    /** 玩家外部钱包转入交易所现金。 */
    DEPOSIT,
    /** 交易所 CASH_FREE 转入玩家外部钱包。 */
    WITHDRAWAL,
    /** 玩家外部钱包偿还交易所强制义务和负债。 */
    REPAYMENT
  }

  /** 一次钱包短事务的不可变结果。 */
  public static final class WalletShortTransactionResultV1 {
    private final WalletSagaOutcome outcome;
    private final Money requestedAmount;
    private final Money plannedTransfer;
    private final Money ledgerAppliedAmount;
    private final boolean replayed;
    private final boolean recoveryRequired;
    private final boolean compensationAllowed;
    private final boolean compensationApplied;
    private final String diagnosticCode;

    /** 创建完整结果。 */
    public WalletShortTransactionResultV1(
        WalletSagaOutcome outcome,
        Money requestedAmount,
        Money plannedTransfer,
        Money ledgerAppliedAmount,
        boolean replayed,
        boolean recoveryRequired,
        boolean compensationAllowed,
        boolean compensationApplied,
        String diagnosticCode) {
      this.outcome = Objects.requireNonNull(outcome, "outcome");
      this.requestedAmount = Objects.requireNonNull(requestedAmount, "requestedAmount");
      this.plannedTransfer = Objects.requireNonNull(plannedTransfer, "plannedTransfer");
      this.ledgerAppliedAmount = Objects.requireNonNull(ledgerAppliedAmount, "ledgerAppliedAmount");
      this.replayed = replayed;
      this.recoveryRequired = recoveryRequired;
      this.compensationAllowed = compensationAllowed;
      this.compensationApplied = compensationApplied;
      this.diagnosticCode = diagnosticCode;
    }

    /** 报告 Java 在调用 Rust 前无法可靠观察宿主钱包。 */
    public static WalletShortTransactionResultV1 observationFailed(
        Money requestedAmount, String diagnosticCode) {
      return new WalletShortTransactionResultV1(
          WalletSagaOutcome.OBSERVATION_FAILED,
          Objects.requireNonNull(requestedAmount, "requestedAmount"),
          Money.zero(),
          Money.zero(),
          false,
          false,
          false,
          false,
          Objects.requireNonNull(diagnosticCode, "diagnosticCode"));
    }

    /** 返回稳定结果分类。 */
    public WalletSagaOutcome outcome() {
      return outcome;
    }

    /** 返回请求金额。 */
    public Money requestedAmount() {
      return requestedAmount;
    }

    /** 返回 Rust 规划的正数转移金额。 */
    public Money plannedTransfer() {
      return plannedTransfer;
    }

    /** 返回 Rust 已提交账本的应用金额；恢复态保持为零。 */
    public Money ledgerAppliedAmount() {
      return ledgerAppliedAmount;
    }

    /** 返回是否为已提交账本的幂等重放。 */
    public boolean replayed() {
      return replayed;
    }

    /** 返回是否必须 fail closed 并等待重新载入。 */
    public boolean recoveryRequired() {
      return recoveryRequired;
    }

    /** 返回是否允许一次显式反向补偿。 */
    public boolean compensationAllowed() {
      return compensationAllowed;
    }

    /** 返回反向补偿是否已经由宿主明确确认。 */
    public boolean compensationApplied() {
      return compensationApplied;
    }

    /** 返回可选稳定诊断码。 */
    public String diagnosticCode() {
      return diagnosticCode;
    }
  }

  /** Rust 钱包短事务的只读阻断分类。 */
  public enum WalletShortTransactionStatusKindV1 {
    /** 计划已经发出，宿主结果尚未明确回报。 */
    HOST_EFFECT_PENDING,
    /** 结果未知或提交拒绝，必须 fail closed 并等待重新载入。 */
    RECOVERY_REQUIRED
  }
}
