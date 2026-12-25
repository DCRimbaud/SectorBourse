/*
 * 测试职责：在每个 JUnit 测试类前绑定 ABI155 测试路由。
 * 边界：仅服务离线 JVM 测试，不进入生产 JAR。
 */
package org.sectorbourse.contracts.company;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** ABI155 测试传输的进程级生命周期扩展。 */
public final class CompanyEconomyEquityContractTestExtension implements BeforeAllCallback {
  @Override
  public void beforeAll(ExtensionContext context) {
    CompanyEconomyEquityContractTestTransportV1.bindDefault();
  }
}
