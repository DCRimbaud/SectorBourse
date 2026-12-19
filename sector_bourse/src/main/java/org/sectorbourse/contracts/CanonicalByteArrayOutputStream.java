// 确定性规范编码器使用的最小可增长字节缓冲区，仅支持按字节与切片追加。
// 容量按倍增扩展，溢出时抛出 IllegalStateException；write(int) 仅保留低八位，切片越界抛出 IndexOutOfBoundsException。
// toByteArray 返回已写入字节的独立快照，不暴露内部缓冲区。

package org.sectorbourse.contracts;

/** 确定性规范编码器使用的最小可增长字节缓冲区。 */
public final class CanonicalByteArrayOutputStream {
  private byte[] buffer;
  private int size;

  /** 创建一个具有较小默认容量的空缓冲区。 */
  public CanonicalByteArrayOutputStream() {
    this(32);
  }

  /**
   * 创建一个空缓冲区。
   *
   * @param initialCapacity 非负的初始容量（字节）
   * @throws IllegalArgumentException 当容量为负数时
   */
  public CanonicalByteArrayOutputStream(int initialCapacity) {
    if (initialCapacity < 0) {
      throw new IllegalArgumentException("initialCapacity must be non-negative");
    }
    buffer = new byte[initialCapacity == 0 ? 1 : initialCapacity];
  }

  /**
   * 追加一个字节。
   *
   * @param value 字节值；仅保留低八位
   */
  public void write(int value) {
    ensureCapacity(size + 1);
    buffer[size++] = (byte) value;
  }

  /**
   * 追加一个字节数组。
   *
   * @param value 源字节
   * @throws NullPointerException 当 {@code value} 为 {@code null} 时
   */
  public void write(byte[] value) {
    if (value == null) {
      throw new NullPointerException("value");
    }
    write(value, 0, value.length);
  }

  /**
   * 追加字节数组的一个切片。
   *
   * @param value 源字节
   * @param offset 源起始索引
   * @param length 要追加的字节数
   * @throws NullPointerException 当 {@code value} 为 {@code null} 时
   * @throws IndexOutOfBoundsException 当请求的切片无效时
   */
  public void write(byte[] value, int offset, int length) {
    if (value == null) {
      throw new NullPointerException("value");
    }
    if (offset < 0 || length < 0 || offset > value.length - length) {
      throw new IndexOutOfBoundsException("invalid byte slice");
    }
    ensureCapacity(size + length);
    System.arraycopy(value, offset, buffer, size, length);
    size += length;
  }

  /**
   * 返回当前的字节计数。
   *
   * @return 已追加的字节数
   */
  public int size() {
    return size;
  }

  /**
   * 返回已追加字节的一个独立快照。
   *
   * @return 字节快照
   */
  public byte[] toByteArray() {
    byte[] result = new byte[size];
    System.arraycopy(buffer, 0, result, 0, size);
    return result;
  }

  private void ensureCapacity(int required) {
    if (required <= buffer.length) {
      return;
    }
    int capacity = buffer.length;
    while (capacity < required) {
      int next = capacity << 1;
      if (next <= capacity) {
        throw new IllegalStateException("canonical byte buffer is too large");
      }
      capacity = next;
    }
    byte[] expanded = new byte[capacity];
    System.arraycopy(buffer, 0, expanded, 0, size);
    buffer = expanded;
  }
}
