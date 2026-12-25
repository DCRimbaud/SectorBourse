// 保护钱包观测证据的不可变性：原始浮点位模式、规范文本与最小单位金额必须可往返核对。
// 验证来源哈希覆盖全部证据字段，任一字段变化都应产生不同哈希以支撑审计追溯。
// 锁定无效转换的分类语义：负值、非有限与溢出各自映射到明确的无效状态且不得伪造金额。
// 验证不可用观测不得虚构钱包证据，且钱包量子与观测战役时间必须通过前置校验。
// 失败诊断方向：若往返或哈希断言失败，优先检查浮点转换与证据字段序列化。

package org.sectorbourse.contracts.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 保护不可变钱包证据、来源身份以及显式的无效状态。 */
class GameWalletObservationTest {
  private static final long GAME_DAY = 12_345L;
  private static final String GAME_DATE = "218-3-14";

  static {
    WalletObservationTestSupportV1.bind();
  }

  @Test
  void preservesObservedWalletEvidenceAndRoundTripProof() {
    WalletFloatConversion conversion = WalletFloatConverter.convert(1234.5678f);
    GameWalletObservation observation =
        GameWalletObservation.fromConversion(
            conversion,
            GameWalletObservation.DEFAULT_WALLET_QUANTUM_MINOR_UNITS,
            GAME_DAY,
            GAME_DATE);

    assertEquals(GameWalletObservation.Status.OBSERVED, observation.status());
    assertEquals(GameWalletObservation.Issue.NONE, observation.issue());
    assertTrue(observation.isObserved());
    assertEquals("1234.5677", observation.rawCreditsText().get());
    assertEquals(Float.floatToIntBits(1234.5678f), observation.rawCreditsBits().getAsInt());
    assertTrue(observation.rawFloatRoundTripsExactly());
    assertEquals(12_345_677L, observation.requireMinorUnits());
    assertEquals(10_000L, observation.walletQuantum());
    assertEquals(GAME_DAY, observation.gameDay().getAsLong());
    assertEquals(GAME_DATE, observation.gameDate());
    assertTrue(observation.sourceHash().matches("[0-9a-f]{64}"));
  }

  @Test
  void sourceHashCoversEveryEvidenceField() {
    GameWalletObservation baseline = observed(1.25f, 10_000L, GAME_DAY, GAME_DATE);

    assertEquals(baseline, observed(1.25f, 10_000L, GAME_DAY, GAME_DATE));
    assertNotEquals(
        baseline.sourceHash(), observed(1.5f, 10_000L, GAME_DAY, GAME_DATE).sourceHash());
    assertNotEquals(
        baseline.sourceHash(), observed(1.25f, 20_000L, GAME_DAY, GAME_DATE).sourceHash());
    assertNotEquals(
        baseline.sourceHash(), observed(1.25f, 10_000L, GAME_DAY + 1L, GAME_DATE).sourceHash());
    assertNotEquals(
        baseline.sourceHash(), observed(1.25f, 10_000L, GAME_DAY, "218-3-15").sourceHash());
  }

  @Test
  void mapsInvalidConversionWithoutLedgerAmount() {
    GameWalletObservation negative =
        GameWalletObservation.fromConversion(
            WalletFloatConverter.convert(-1.0f), 10_000L, GAME_DAY, GAME_DATE);
    GameWalletObservation nonFinite =
        GameWalletObservation.fromConversion(
            WalletFloatConverter.convert(Float.NaN), 10_000L, GAME_DAY, GAME_DATE);
    GameWalletObservation overflow =
        GameWalletObservation.fromConversion(
            WalletFloatConverter.convert(Float.MAX_VALUE), 10_000L, GAME_DAY, GAME_DATE);

    assertInvalid(negative, GameWalletObservation.Issue.NEGATIVE);
    assertInvalid(nonFinite, GameWalletObservation.Issue.NON_FINITE);
    assertInvalid(overflow, GameWalletObservation.Issue.OUT_OF_RANGE);
  }

  @Test
  void unavailableObservationDoesNotInventWalletEvidence() {
    GameWalletObservation observation =
        GameWalletObservation.unavailable(
            GameWalletObservation.Issue.WALLET_UNAVAILABLE, 10_000L, GAME_DAY, GAME_DATE);

    assertEquals(GameWalletObservation.Status.UNAVAILABLE, observation.status());
    assertFalse(observation.isObserved());
    assertFalse(observation.rawCreditsText().isPresent());
    assertFalse(observation.rawCreditsBits().isPresent());
    assertFalse(observation.minorUnits().isPresent());
    assertThrows(IllegalStateException.class, observation::requireMinorUnits);
  }

  @Test
  void validatesWalletQuantumAndObservedCampaignTime() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            GameWalletObservation.fromConversion(
                WalletFloatConverter.convert(1.0f), 0L, GAME_DAY, GAME_DATE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            GameWalletObservation.unavailable(
                GameWalletObservation.Issue.WALLET_UNAVAILABLE, -1L, GAME_DAY, GAME_DATE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            GameWalletObservation.fromConversion(
                WalletFloatConverter.convert(1.0f), 10_000L, GAME_DAY, " "));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            GameWalletObservation.fromConversion(
                WalletFloatConverter.convert(1.0f), 10_000L, -1L, GAME_DATE));
  }

  private static GameWalletObservation observed(
      float raw, long walletQuantum, long gameDay, String gameDate) {
    return GameWalletObservation.fromConversion(
        WalletFloatConverter.convert(raw), walletQuantum, gameDay, gameDate);
  }

  private static void assertInvalid(
      GameWalletObservation observation, GameWalletObservation.Issue expectedIssue) {
    assertEquals(GameWalletObservation.Status.INVALID, observation.status());
    assertEquals(expectedIssue, observation.issue());
    assertFalse(observation.isObserved());
    assertFalse(observation.minorUnits().isPresent());
    assertThrows(IllegalStateException.class, observation::requireMinorUnits);
  }
}
