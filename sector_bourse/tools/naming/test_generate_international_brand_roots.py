"""国际化品牌概念表的离线门禁。"""

from __future__ import annotations

import unittest

import generate_international_brand_roots as generator


class InternationalBrandRootsTest(unittest.TestCase):
    """验证国际化概念是双词英文语义组合与自然双字中文，而非音译表。"""

    def test_generated_concepts_cover_nine_sectors_without_duplicates(self) -> None:
        rows = generator.build_rows()
        self.assertEqual(630, len(rows))
        self.assertEqual(630, len({row[0] for row in rows}))
        self.assertEqual(630, len({row[1] for row in rows}))
        self.assertEqual(630, len({row[2].lower() for row in rows}))

    def test_generated_concepts_follow_modern_brand_shape(self) -> None:
        rows = generator.build_rows()
        forbidden = (
            "民生",
            "供应",
            "家居",
            "百货",
            "零售",
            "合作",
            "工坊",
            "诊所",
            "医院",
            "医疗",
            "诊疗",
            "疫苗",
            "祖传",
            "驿站",
        )
        for _, chinese, english, pattern, tags, categories, pinyin in rows:
            self.assertEqual("VALUE", pattern)
            self.assertEqual(2, len(chinese), chinese)
            self.assertNotEqual(chinese[0], chinese[1], chinese)
            self.assertRegex(english, r"^[A-Z][A-Za-z]+$")
            self.assertTrue(tags and categories)
            self.assertEqual(2, len(pinyin.split()), chinese)
            self.assertTrue(all(word not in chinese for word in forbidden), chinese)


if __name__ == "__main__":
    unittest.main()
