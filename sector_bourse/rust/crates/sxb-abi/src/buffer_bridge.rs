//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/buffer_bridge.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   实现 DirectByteBuffer 与 UTF-8 文本之间的桥接，并在小响应时缓存一次精确重试的已提交结果。
//!
//! 边界与不变量：
//!   响应过大时前四字节写入所需长度；缓存只允许同一所属线程、handle、operation 和请求文本消费一次。
//!
//! 生命周期：
//!   待重试响应只允许紧邻的精确请求消费；任何新变更请求都会先清除旧槽，避免已关闭会话或
//!   未重试大响应长期留在进程内。槽内只存文本，不持有句柄、指针、游戏对象或存档引用。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END
#[cfg(test)]
use std::sync::{Mutex, OnceLock};
#[cfg(test)]
use std::thread::ThreadId;

pub(crate) const STATUS_INVALID_BUFFER: i32 = -1;
pub(crate) const STATUS_INVALID_REQUEST: i32 = -2;
pub(crate) const STATUS_RESPONSE_TOO_SMALL: i32 = -3;
pub(crate) const STATUS_INVALID_OPERATION: i32 = -4;
pub(crate) const STATUS_RESPONSE_TOO_LARGE: i32 = -5;

const REQUIRED_LENGTH_PREFIX_BYTES: usize = 4;

#[cfg(test)]
struct PendingResponse {
    owner: ThreadId,
    handle_id: u64,
    operation: i32,
    request: String,
    output: String,
}

#[cfg(test)]
static PENDING_RESPONSE: OnceLock<Mutex<Option<PendingResponse>>> = OnceLock::new();

#[cfg(test)]
fn pending_response() -> &'static Mutex<Option<PendingResponse>> {
    PENDING_RESPONSE.get_or_init(|| Mutex::new(None))
}

/// 取出并删除为精确重试缓存的响应。
#[cfg(test)]
pub(crate) fn take_pending_live_response(
    owner: ThreadId,
    handle_id: u64,
    operation: i32,
    request: &str,
) -> Option<String> {
    let mut pending = match pending_response().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    let matches = pending.as_ref().is_some_and(|value| {
        value.owner == owner
            && value.handle_id == handle_id
            && value.operation == operation
            && value.request == request
    });
    if matches {
        pending.take().map(|value| value.output)
    } else {
        None
    }
}

/// 缓存缓冲区确定过小前已经提交的 live runtime 响应。
#[cfg(test)]
pub(crate) fn store_pending_live_response(
    owner: ThreadId,
    handle_id: u64,
    operation: i32,
    request: &str,
    output: &str,
) {
    let mut pending = match pending_response().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    *pending = Some(PendingResponse {
        owner,
        handle_id,
        operation,
        request: request.to_owned(),
        output: output.to_owned(),
    });
}

/// 丢弃当前请求线程尚未消费的旧响应；其他线程的失败绑定请求不得清掉 owner 的重试槽。
#[cfg(test)]
pub(crate) fn clear_pending_live_response(owner: ThreadId) {
    let mut pending = match pending_response().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    if pending.as_ref().is_some_and(|value| value.owner == owner) {
        *pending = None;
    }
}

/// 把直接缓冲请求转换为 UTF-8 文本，且不保留来源指针。
pub(crate) fn request_text(source: &[u8]) -> Result<&str, i32> {
    std::str::from_utf8(source).map_err(|_| STATUS_INVALID_REQUEST)
}

/// 把 UTF-8 响应复制到调用方缓冲区。
///
/// 返回 `STATUS_RESPONSE_TOO_SMALL` 时，如果目标缓冲区至少有四字节，前四字节按网络字节序写入
/// 所需响应长度；Java 适配器据此只扩容一次并重试。
pub(crate) fn write_utf8_response(source: &str, destination: &mut [u8]) -> i32 {
    let source = source.as_bytes();
    if source.len() > destination.len() {
        if destination.len() >= REQUIRED_LENGTH_PREFIX_BYTES {
            let required = u32::try_from(source.len()).unwrap_or(u32::MAX);
            destination[..REQUIRED_LENGTH_PREFIX_BYTES].copy_from_slice(&required.to_be_bytes());
        }
        return STATUS_RESPONSE_TOO_SMALL;
    }
    destination[..source.len()].copy_from_slice(source);
    i32::try_from(source.len()).unwrap_or(STATUS_RESPONSE_TOO_LARGE)
}

/// 读取 [`write_utf8_response`] 写入的所需响应长度。
#[cfg(test)]
pub(crate) fn required_response_length(source: &[u8]) -> Option<usize> {
    let bytes = source.get(..REQUIRED_LENGTH_PREFIX_BYTES)?;
    let length = u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
    usize::try_from(length).ok()
}

#[cfg(test)]
mod tests {
    use super::{
        clear_pending_live_response, request_text, required_response_length,
        store_pending_live_response, take_pending_live_response, write_utf8_response,
        STATUS_INVALID_REQUEST, STATUS_RESPONSE_TOO_SMALL,
    };
    use std::thread;

    #[test]
    fn utf8_request_requires_exact_valid_encoding() {
        let unicode_request = r#"{"value":"界"}"#;
        assert_eq!(
            request_text(unicode_request.as_bytes()),
            Ok(unicode_request)
        );
        assert_eq!(request_text(&[0xff]), Err(STATUS_INVALID_REQUEST));
    }

    #[test]
    fn small_response_reports_exact_required_length() {
        let mut destination = [0_u8; 4];
        assert_eq!(
            write_utf8_response("sixteen-byte-msg", &mut destination),
            STATUS_RESPONSE_TOO_SMALL
        );
        assert_eq!(required_response_length(&destination), Some(16));
    }

    #[test]
    fn exact_response_is_copied_without_trailing_mutation() {
        let mut destination = [0xa5_u8; 8];
        assert_eq!(write_utf8_response("abcdef", &mut destination), 6);
        assert_eq!(&destination[..6], b"abcdef");
        assert_eq!(&destination[6..], &[0xa5, 0xa5]);
    }

    #[test]
    fn pending_live_response_is_consumed_once_by_the_exact_retry() {
        let owner = thread::current().id();
        for operation in [6, 16, 17] {
            store_pending_live_response(owner, 7, operation, "request", "response");
            assert_eq!(
                take_pending_live_response(owner, 7, operation, "request"),
                Some("response".to_owned())
            );
            assert_eq!(
                take_pending_live_response(owner, 7, operation, "request"),
                None
            );
        }
    }

    #[test]
    fn replacing_request_clears_unconsumed_prior_response() {
        let owner = thread::current().id();
        let other = thread::spawn(|| thread::current().id())
            .join()
            .unwrap_or(owner);
        assert_ne!(owner, other);
        store_pending_live_response(owner, 7, 6, "old-request", "large-old-response");
        clear_pending_live_response(other);
        assert_eq!(
            take_pending_live_response(owner, 7, 6, "old-request").as_deref(),
            Some("large-old-response")
        );
        store_pending_live_response(owner, 7, 6, "old-request", "large-old-response");
        clear_pending_live_response(owner);
        assert_eq!(take_pending_live_response(owner, 7, 6, "old-request"), None);
        assert_eq!(take_pending_live_response(owner, 8, 6, "new-request"), None);
    }
}
