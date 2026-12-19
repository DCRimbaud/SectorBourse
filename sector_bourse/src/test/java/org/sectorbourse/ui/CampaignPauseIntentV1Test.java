/*
 * 职责：验证终端暂停意图不会自动变化，只有显式 toggle 才推进。
 * 边界：不加载 Starsector，不访问真实 Campaign 时钟。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CampaignPauseIntentV1Test {
  @Test
  void captureDoesNotImplicitlyResumeOrPause() {
    CampaignPauseIntentV1 paused = new CampaignPauseIntentV1(true);
    CampaignPauseIntentV1 running = new CampaignPauseIntentV1(false);

    assertTrue(paused.initialPaused());
    assertTrue(paused.paused());
    assertFalse(running.initialPaused());
    assertFalse(running.paused());
  }

  @Test
  void onlyExplicitToggleAdvancesIntentAndKeepsPlayerChoice() {
    CampaignPauseIntentV1 intent = new CampaignPauseIntentV1(true);

    assertFalse(intent.toggle());
    assertFalse(intent.paused());
    assertTrue(intent.toggle());
    assertTrue(intent.paused());
  }
}
