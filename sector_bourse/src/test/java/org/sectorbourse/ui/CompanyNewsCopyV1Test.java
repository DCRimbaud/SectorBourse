/*
 * 测试职责：验证新闻标题、正文和周期报告只从统一语言包解析，并能按稳定身份产生多套文案。
 * 不变量：同一事件重复解析结果一致；中英文均覆盖全部模板且不残留占位符；长正文达到新闻卡片目标长度。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.localization.UiLocalizationCatalog;
import org.sectorbourse.ui.localization.UiLocalizationLoader;

class CompanyNewsCopyV1Test {
  private static final UiLocalizationCatalog CATALOG = UiLocalizationLoader.loadDefault();

  @Test
  void eventTemplatesVaryDeterministicallyInBothLocales() {
    assertEquals(24, CompanyNewsCopyV1.VARIANT_COUNT);
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      Set<String> titles = new LinkedHashSet<String>();
      Set<String> bodies = new LinkedHashSet<String>();
      // 24 个完整成稿槽位需要足够多的稳定身份样本才能覆盖；72 个样本在哈希取模下
      // 有概率漏掉一个槽位，256 个样本只验证模板覆盖，不改变生产选槽逻辑。
      for (int index = 0; index < 256; index++) {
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
        int minimumLength = locale.equals("en-US") ? 1100 : 400;
        assertTrue(
            first.body().codePointCount(0, first.body().length()) >= minimumLength,
            "locale " + locale + " produced an unexpectedly short article: " + first.body());
        titles.add(first.title());
        bodies.add(first.body());
      }
      assertTrue(titles.size() >= 24, "locale " + locale + " produced too few title variants");
      assertTrue(bodies.size() >= 24, "locale " + locale + " produced too few body variants");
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
          int minimumLength = locale.equals("en-US") ? 1200 : 430;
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
  void matchedNewsAndReportSectionsAlwaysUseTheSameVariantIndex() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      CompanyNewsCopyV1.LookupV1 templates = lookup(locale);
      for (String eventCode :
          new String[] {
            "", "takeover", "blockade", "intel_pirate_activity", "intel_luddic_path_cells"
          }) {
        List<String> keys = new ArrayList<String>();
        CompanyNewsCopyV1.CopyV1 news =
            CompanyNewsCopyV1.resolve(
                new CompanyNewsCopyV1.RequestV1(
                    CompanyNewsCopyV1.CategoryV1.RISK,
                    "matched-" + eventCode,
                    "Corvin Materials",
                    "Deep Anchor",
                    "Military movement",
                    "Bearish",
                    "-0.01%",
                    eventCode,
                    "Pirates",
                    "Preparing to deploy",
                    CompanyNewsCopyV1.ImportanceV1.BRIEF),
                (key, fallback) -> {
                  keys.add(key);
                  return templates.text(key, fallback);
                });
        assertFalse(news.title().isEmpty());
        assertEquals(4, keys.size(), "category + matched headline/body/context keys");
        assertTrue(keys.get(0).startsWith("sxb.ui.company.news_category."));
        String prefix = eventCode.isEmpty() ? "" : "war.";
        assertTrue(keys.get(1).contains("." + prefix + "headline."));
        assertTrue(keys.get(2).contains("." + prefix + "body."));
        assertTrue(keys.get(3).contains("." + prefix + "context."));
        String titleIndex = keys.get(1).substring(keys.get(1).lastIndexOf('.') + 1);
        String bodyIndex = keys.get(2).substring(keys.get(2).lastIndexOf('.') + 1);
        String contextIndex = keys.get(3).substring(keys.get(3).lastIndexOf('.') + 1);
        assertEquals(titleIndex, bodyIndex);
        assertEquals(titleIndex, contextIndex);

        keys.clear();
        CompanyNewsCopyV1.resolveReport(
            new CompanyNewsCopyV1.ReportRequestV1(
                CompanyNewsCopyV1.ReportPeriodV1.QUARTER,
                "matched-report-" + eventCode,
                "Corvin Materials",
                "206 Q1",
                "Profitable",
                "Markets covered: 6",
                "92.4%",
                "Market cap 16.9B cr",
                "Operating income 513M cr",
                "As of 206-03-30; unaudited."),
            (key, fallback) -> {
              keys.add(key);
              return templates.text(key, fallback);
            });
        assertEquals(5, keys.size(), "category + matched report blocks + background");
        String reportTitleIndex = keys.get(1).substring(keys.get(1).lastIndexOf('.') + 1);
        String reportBodyIndex = keys.get(2).substring(keys.get(2).lastIndexOf('.') + 1);
        String reportContextIndex = keys.get(3).substring(keys.get(3).lastIndexOf('.') + 1);
        assertEquals(reportTitleIndex, reportBodyIndex);
        assertEquals(reportTitleIndex, reportContextIndex);
        assertTrue(keys.get(4).contains(".background."));
      }
    }
  }

  @Test
  void importanceAddsBackgroundParagraphsWithoutBreakingMatchedStory() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      String[] bodies = new String[3];
      CompanyNewsCopyV1.ImportanceV1[] levels = {
        CompanyNewsCopyV1.ImportanceV1.BRIEF,
        CompanyNewsCopyV1.ImportanceV1.NORMAL,
        CompanyNewsCopyV1.ImportanceV1.MAJOR
      };
      for (int level = 0; level < levels.length; level++) {
        CompanyNewsCopyV1.CopyV1 copy =
            CompanyNewsCopyV1.resolve(
                new CompanyNewsCopyV1.RequestV1(
                    CompanyNewsCopyV1.CategoryV1.RISK,
                    "importance-stable",
                    "Corvin Materials",
                    "Deep Anchor",
                    "Industry disruption",
                    locale.equals("en-US") ? "Bearish" : "偏空",
                    "-0.01%",
                    "",
                    "",
                    "",
                    levels[level]),
                lookup(locale));
        bodies[level] = copy.body();
      }
      int briefParagraphs = bodies[0].split("\n\n", -1).length;
      int normalParagraphs = bodies[1].split("\n\n", -1).length;
      int majorParagraphs = bodies[2].split("\n\n", -1).length;
      assertEquals(2, briefParagraphs);
      assertEquals(3, normalParagraphs);
      assertEquals(5, majorParagraphs);
      assertTrue(bodies[0].length() < bodies[1].length());
      assertTrue(bodies[1].length() < bodies[2].length());
    }
  }

  @Test
  void majorMilitaryNewsReachesLongFormLengthInBothLocales() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      CompanyNewsCopyV1.CopyV1 copy =
          CompanyNewsCopyV1.resolve(
              new CompanyNewsCopyV1.RequestV1(
                  CompanyNewsCopyV1.CategoryV1.RISK,
                  "major-war-1",
                  "Corvin Materials",
                  "Deep Anchor",
                  locale.equals("en-US") ? "takeover operation" : "接管行动",
                  locale.equals("en-US") ? "Bearish" : "偏空",
                  "-0.02%",
                  "intel_invasion_takeover",
                  locale.equals("en-US") ? "Pirates" : "海盗",
                  locale.equals("en-US") ? "Preparing to deploy" : "准备部署",
                  CompanyNewsCopyV1.ImportanceV1.MAJOR),
              lookup(locale));
      int paragraphs = copy.body().split("\n\n", -1).length;
      assertEquals(5, paragraphs);
      int minimumLength = locale.equals("en-US") ? 1500 : 600;
      assertTrue(
          copy.body().codePointCount(0, copy.body().length()) >= minimumLength,
          "major military story is too short in " + locale + ": " + copy.body().length());
      assertTrue(copy.title().contains("Deep Anchor") || copy.title().contains("Corvin Materials"));
    }
  }

  @Test
  void everyDynamicTemplateKeyExistsInEachCatalogLocale() {
    for (String locale : new String[] {"en-US", "zh-Hans"}) {
      for (int index = 0; index < CompanyNewsCopyV1.VARIANT_COUNT; index++) {
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.headline." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.body." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.context." + index));
      }
      for (int index = 0; index < CompanyNewsCopyV1.REPORT_VARIANT_COUNT; index++) {
        assertTrue(
            CATALOG.contains(locale, "sxb.ui.company.news_template.report.headline." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.report.body." + index));
        assertTrue(
            CATALOG.contains(locale, "sxb.ui.company.news_template.report.context." + index));
      }
      for (int index = 0; index < CompanyNewsCopyV1.WAR_VARIANT_COUNT; index++) {
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.war.headline." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.war.body." + index));
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.war.context." + index));
      }
      for (int index = 0; index < 12; index++) {
        assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_template.background." + index));
      }
      assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_event.pirate"));
      assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_event.luddic"));
      assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_stage.dormant"));
      assertTrue(CATALOG.contains(locale, "sxb.ui.company.news_stage.entrenched"));
    }
  }

  private static CompanyNewsCopyV1.LookupV1 lookup(String locale) {
    return (key, fallback) -> CATALOG.resolve(locale, key).text();
  }
}
