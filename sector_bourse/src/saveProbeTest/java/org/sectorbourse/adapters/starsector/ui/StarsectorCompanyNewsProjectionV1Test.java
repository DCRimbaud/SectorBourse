/*
 * 职责：验证公司资讯投影的生产请求类型能进入 ABI78/79 生成绑定。
 * 边界：只构造空观察请求并调用纯生成绑定，不访问游戏、文件或原生运行库。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.RequestEnvelopeV1T;
import sxb.protocol.SxbOp078ProjectCompanyConditionNewsRowsRequestV1T;
import sxb.protocol.SxbOp079ProjectCompanyNewsFeedRequestV1T;

class StarsectorCompanyNewsProjectionV1Test {
  @Test
  void encodesGeneratedRequestsForConditionRowsAndFeed() {
    SxbOp078ProjectCompanyConditionNewsRowsRequestV1T conditions =
        StarsectorCompanyNewsProjectionV1.encodeConditionRequest(
            Collections.emptyList(), Collections.emptyList(), 1L, 20, true);
    SxbOp079ProjectCompanyNewsFeedRequestV1T feed =
        StarsectorCompanyNewsProjectionV1.encodeFeedRequest(
            Collections.emptyList(), Collections.emptyList(), 1L, null, null);

    RequestEnvelopeV1T conditionEnvelope =
        GeneratedLiveOperationBindingsV1.request(
            LiveOperation.PROJECT_COMPANY_CONDITION_NEWS_ROWS, conditions, null, 0L);
    RequestEnvelopeV1T feedEnvelope =
        GeneratedLiveOperationBindingsV1.request(
            LiveOperation.PROJECT_COMPANY_NEWS_FEED, feed, null, 0L);

    assertEquals(
        LiveOperation.PROJECT_COMPANY_CONDITION_NEWS_ROWS, conditionEnvelope.getOperation());
    assertEquals(LiveOperation.PROJECT_COMPANY_NEWS_FEED, feedEnvelope.getOperation());
  }
}
