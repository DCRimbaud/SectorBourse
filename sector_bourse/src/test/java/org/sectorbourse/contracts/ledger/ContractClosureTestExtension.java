/*
 * 测试职责：在每个 JUnit 测试类前绑定 ABI156 测试路由，并在每个测试后恢复默认 responder。
 * 边界：仅服务离线 JVM 测试，不进入生产 JAR。
 */
package org.sectorbourse.contracts.ledger;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** ABI156 测试传输的进程级生命周期扩展。 */
public final class ContractClosureTestExtension implements BeforeAllCallback, AfterEachCallback {
  @Override
  public void beforeAll(ExtensionContext context) {
    ContractClosureTestTransportV1.bindDefault();
  }

  @Override
  public void afterEach(ExtensionContext context) {
    ContractClosureTestTransportV1.restoreDefault();
  }
}
