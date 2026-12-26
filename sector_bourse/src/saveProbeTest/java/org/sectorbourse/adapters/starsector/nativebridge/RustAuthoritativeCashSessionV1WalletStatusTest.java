/*
 * 测试职责：验证钱包 STATUS 空待恢复列表在 typed 协议中按正常空状态解析。
 * 边界：只构造内存生成 DTO，不加载原生库、不启动游戏、不修改钱包或存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import sxb.protocol.SxbOp125WalletShortTransactionResultV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionPlanViewV1T;
import sxb.protocol.SxbWalletShortTransactionWalletShortTransactionStatusViewV1T;

class RustAuthoritativeCashSessionV1WalletStatusTest {
  @Test
  void absentStatusesFromRustEmptyListNormalizesToNoRecoveryItems() {
    SxbOp125WalletShortTransactionResultV1T body = statusBody();

    SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[] values =
        RustAuthoritativeCashSessionV1.walletStatusPayload(body, "wallet status");

    assertEquals(0, values.length);
  }

  @Test
  void explicitEmptyStatusesIsAccepted() {
    SxbOp125WalletShortTransactionResultV1T body = statusBody();
    body.setStatuses(new SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[0]);

    SxbWalletShortTransactionWalletShortTransactionStatusViewV1T[] values =
        RustAuthoritativeCashSessionV1.walletStatusPayload(body, "wallet status");

    assertEquals(0, values.length);
  }

  @Test
  void statusPhaseRejectsPlanPayload() {
    SxbOp125WalletShortTransactionResultV1T body = statusBody();
    body.setPlan(new SxbWalletShortTransactionWalletShortTransactionPlanViewV1T());

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> RustAuthoritativeCashSessionV1.walletStatusPayload(body, "wallet status"));

    assertTrue(failure.getMessage().contains("wallet status phase payload is inconsistent"));
  }

  private static SxbOp125WalletShortTransactionResultV1T statusBody() {
    SxbOp125WalletShortTransactionResultV1T body = new SxbOp125WalletShortTransactionResultV1T();
    body.setPhase("STATUS");
    return body;
  }
}
