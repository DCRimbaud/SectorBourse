/*
 * 测试职责：锁定跨机器公司编号的规范字段顺序、UTF-8 长度编码和固定 SHA-256 向量。
 * 失败不变量：相同稳定键必须得到同一编号，任何身份字段变化都必须改变编号。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CompanyPortableIdV1Test {
  @Test
  void producesTheLockedCrossMachineVector() {
    assertEquals(
        "company.v1.c8a7cf95111db2ad985f9449998de3b8c5f8b9460a28624f7d91d16266369aa2",
        CompanyPortableIdV1.derive(
            "BlueSeaFisher", "BlueSeaFisher", "civil", "blue_current_fisheries"));
  }

  @Test
  void everyIdentityFieldIsPartOfTheNamespace() {
    String baseline =
        CompanyPortableIdV1.derive("BlueSeaFisher", "BlueSeaFisher", "civil", "civil_owner");

    assertNotEquals(
        baseline,
        CompanyPortableIdV1.derive("BlueSeaFisher2", "BlueSeaFisher", "civil", "civil_owner"));
    assertNotEquals(
        baseline,
        CompanyPortableIdV1.derive("BlueSeaFisher", "BlueSeaFisher2", "civil", "civil_owner"));
    assertNotEquals(
        baseline,
        CompanyPortableIdV1.derive("BlueSeaFisher", "BlueSeaFisher", "industry", "civil_owner"));
    assertNotEquals(
        baseline,
        CompanyPortableIdV1.derive("BlueSeaFisher", "BlueSeaFisher", "civil", "industry_owner"));
  }

  @Test
  void rejectsKeysThatCannotBeStable() {
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyPortableIdV1.derive("", "BlueSeaFisher", "civil", "civil_owner"));
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyPortableIdV1.derive("BlueSeaFisher", "Blue\nSeaFisher", "civil", "owner"));
  }
}
