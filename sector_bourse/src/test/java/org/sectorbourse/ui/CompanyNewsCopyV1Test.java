/*
 * 测试职责：验证新闻标题、正文和周期报告只从统一语言包解析，并能按稳定身份产生多套文案。
 * 不变量：同一事件重复解析结果一致；中英文均覆盖全部模板且不残留占位符；长正文达到新闻卡片目标长度。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiLocalizationLoader;

class CompanyNewsCopyV1Test {
  private static final UiLocalizationCatalog CATALOG = UiLocalizationLoader.loadDefault();

  @Test
  void eventTemplatesVaryDeterministicallyInBothLocales() {
    assertEquals(12, CompanyNewsCopyV1.VARIANT_COUNT);
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      Set<String> titles = new LinkedHashSet<String>();
      Set<String> bodies = new LinkedHashSet<String>();
      for (int index = 0; index < 72; index++) {
        CompanyNewsCopyV1.RequestV1 request =
            new CompanyNewsCopyV1.RequestV1(
                CompanyNewsCopyV1.CategoryV1.RISK,
                "signal-" + index,
                "Corvin Materials",
                "Deep Anchor",
                "Industry disruption",
                locale.equals("en-US") ? "Bearish" : "偏空",
                "-0.0125%");
        CompanyNewsCopyV1.CopyV1 first = CompanyNewsCopyV1.resolve(request, lookup(locale));
        CompanyNewsCopyV1.CopyV1 second = CompanyNewsCopyV1.resolve(request, lookup(locale));
        assertEquals(first.title(), second.title());
        assertEquals(first.body(), second.body());
        // 列表摘要必须直接来自正文首段；详情弹窗用同一前缀去重，不能出现列表无摘要
        // 或详情重复导语两种偏差。
        assertFalse(first.summary().isEmpty());
        assertTrue(first.body().startsWith(first.summary() + "\n\n"));
        assertTrue(first.title().contains("Corvin Materials"));
        assertTrue(first.body().contains("Deep Anchor"));
        assertFalse(first.body().contains("{"));
        assertFalse(first.body().contains("}"));
        // 新闻正文由“主体报道 + 背景解读”两段组成，必须达到完整新闻稿长度；
        // 中文按汉字与标点计码点，英文按字符计，避免用简短摘要冒充可读新闻。
        int minimumLength = locale.equals("en-US") ? 850 : 260;
        assertTrue(
            first.body().codePointCount(0, first.body().length()) >= minimumLength,
            "locale " + locale + " produced an unexpectedly short article: " + first.body());
        titles.add(first.title());
        bodies.add(first.body());
      }
      assertTrue(titles.size() >= 12, "locale " + locale + " produced too few title variants");
      assertTrue(bodies.size() >= 12, "locale " + locale + " produced too few body variants");
    }
  }

  @Test
  void reportTemplatesCoverQuarterHalfAndAnnualWithLocalizedFacts() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      for (CompanyNewsCopyV1.ReportPeriodV1 periodType :
          CompanyNewsCopyV1.ReportPeriodV1.values()) {
        Set<String> titles = new LinkedHashSet<String>();
        Set<String> bodies = new LinkedHashSet<String>();
        for (int index = 0; index < 72; index++) {
          String period = locale.equals("en-US") ? "206 Q1" : "206 年第一季度";
          String status = locale.equals("en-US") ? "Profitable" : "盈利";
          CompanyNewsCopyV1.ReportRequestV1 request =
              new CompanyNewsCopyV1.ReportRequestV1(
                  periodType,
                  "company-a|" + periodType.keySegment() + "|206Q1|" + index,
                  "Corvin Materials",
                  period,
                  status,
                  locale.equals("en-US") ? "Markets covered: 6" : "覆盖市场：6",
                  "92.4%",
                  locale.equals("en-US") ? "Market cap 16.9B cr" : "市值 16.9B cr",
                  locale.equals("en-US") ? "Operating income 513M cr" : "经营收入 513M cr",
                  locale.equals("en-US")
                      ? "As of 206-03-26; unaudited snapshot."
                      : "截至 206-03-26；未经审计的快照。");
          CompanyNewsCopyV1.CopyV1 copy = CompanyNewsCopyV1.resolveReport(request, lookup(locale));
          assertTrue(copy.title().contains(period));
          assertFalse(copy.summary().isEmpty());
          assertTrue(copy.body().startsWith(copy.summary() + "\n\n"));
          assertTrue(copy.body().contains("92.4%"));
          assertFalse(copy.body().contains("{"));
          assertFalse(copy.body().contains("}"));
          // 报告正文同样应具备完整解释，不能只剩一行事实拼接，也不应把市场标签重复成病句。
          int minimumLength = locale.equals("en-US") ? 800 : 280;
          assertTrue(copy.body().codePointCount(0, copy.body().length()) >= minimumLength);
          assertFalse(copy.body().contains("covers Markets covered"));
          assertFalse(copy.body().contains("covers 覆盖市场"));
          titles.add(copy.title());
          bodies.add(copy.body());
        }
        assertTrue(
            titles.size() >= 12,
            "locale " + locale + " report " + periodType + " produced too few titles");
        assertTrue(
            bodies.size() >= 12,
            "locale " + locale + " report " + periodType + " produced too few bodies");
      }
    }
  }

  @Test
  void everyDynamicTemplateKeyExistsInEachCatalogLocale() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      for (int index = 0; index < CompanyNewsCopyV1.VARIANT_COUNT; index++) {
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.headline." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.body." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.context." + index));
        assertTrue(
            CATALOG.contains(locale, "sxb.ui.company.news_template.report.headline." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.report.body." + index));
        assertTrue(
            CATALOG.contains(locale, "sxb.ui.company.news_template.report.context." + index));
      }
    }
  }

  private static CompanyNewsCopyV1.LookupV1 lookup(String locale) {
    return (key, fallback) -> CATALOG.resolve(locale, key).text();
  }
}
