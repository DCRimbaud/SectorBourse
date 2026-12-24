//! 直接字节缓冲上的 typed FlatBuffers 协议入口。

use std::cell::RefCell;
use std::collections::VecDeque;
use sxb_protocol::{
    decode_envelope, encode_handshake, encode_operation_frames, validate_payload_fragment,
    Envelope, FragmentAssembler, FrameDirection, LiveOperation, PayloadFragment, ProtocolError,
    ReassemblyLimits, SmallFrame, MAX_FRAGMENT_CHUNK_BYTES,
};

use crate::buffer_bridge;

const REQUIRED_LENGTH_BYTES: usize = 4;

struct PendingFrames {
    owner: std::thread::ThreadId,
    handle_id: u64,
    frames: VecDeque<Vec<u8>>,
}

struct InboundFragments {
    owner: std::thread::ThreadId,
    handle_id: u64,
    assembler: FragmentAssembler,
    operation: LiveOperation,
}

thread_local! {
    static PENDING_FRAMES: RefCell<Option<PendingFrames>> = const { RefCell::new(None) };
    static INBOUND_FRAGMENTS: RefCell<Option<InboundFragments>> = const { RefCell::new(None) };
}

/// 处理一个完整握手、小帧或逻辑帧分片，返回响应 envelope 序列。
pub(crate) fn invoke_envelopes(
    handle_id: u64,
    source: &[u8],
    max_logical_bytes: usize,
) -> Result<Option<Vec<Vec<u8>>>, ProtocolError> {
    let envelope = match decode_envelope(source) {
        Ok(envelope) => envelope,
        Err(error) => {
            clear_any_inbound_fragments();
            return Err(error);
        }
    };
    match envelope {
        Envelope::Handshake(handshake) => {
            clear_any_inbound_fragments();
            sxb_protocol::validate_handshake(&handshake)?;
            Ok(Some(vec![encode_handshake(&handshake)?]))
        }
        Envelope::SmallFrame(frame) => {
            clear_any_inbound_fragments();
            if frame.direction != FrameDirection::Request {
                return Err(ProtocolError::SmallFrameBodyDirectionMismatch);
            }
            let request = frame.request.ok_or(ProtocolError::MissingUnionBody)?;
            let operation = frame.operation.0;
            let response =
                crate::live_runtime_handle::live_protocol_dispatch::dispatch(handle_id, *request);
            let output = SmallFrame {
                message_id: frame.message_id.wrapping_add(1),
                correlation_id: frame.message_id,
                kind: frame.kind,
                flags: 0,
                operation: frame.operation,
                direction: FrameDirection::Response,
                schema_version: frame.schema_version,
                request: None,
                response: Some(Box::new(response)),
            };
            let transfer_id = format!("response-{operation}-{}", output.message_id);
            encode_operation_frames(&output, max_logical_bytes, &transfer_id).map(Some)
        }
        Envelope::PayloadFragment(fragment) => {
            assemble_inbound_fragment(handle_id, fragment, max_logical_bytes)
        }
        Envelope::ReadOnlyMarketQuote(_) => {
            clear_any_inbound_fragments();
            Err(ProtocolError::EnvelopeBodyMismatch {
                expected: "request handshake or small frame",
                actual: 0,
            })
        }
    }
}

fn clear_any_inbound_fragments() {
    INBOUND_FRAGMENTS.with(|pending| {
        *pending.borrow_mut() = None;
    });
}

fn reassembly_limits(max_logical_bytes: usize) -> ReassemblyLimits {
    let max_chunks = max_logical_bytes
        .div_ceil(MAX_FRAGMENT_CHUNK_BYTES)
        .clamp(1, usize::try_from(u32::MAX).unwrap_or(usize::MAX));
    ReassemblyLimits::new(
        u64::try_from(max_logical_bytes).unwrap_or(u64::MAX),
        MAX_FRAGMENT_CHUNK_BYTES,
        u32::try_from(max_chunks).unwrap_or(u32::MAX),
    )
}

fn assemble_inbound_fragment(
    handle_id: u64,
    fragment: PayloadFragment,
    max_logical_bytes: usize,
) -> Result<Option<Vec<Vec<u8>>>, ProtocolError> {
    if fragment.direction != FrameDirection::Request {
        clear_any_inbound_fragments();
        return Err(ProtocolError::SmallFrameBodyDirectionMismatch);
    }
    if let Err(error) = validate_payload_fragment(&fragment) {
        clear_any_inbound_fragments();
        return Err(error);
    }
    let completed = INBOUND_FRAGMENTS.with(|pending| {
        let mut pending = pending.borrow_mut();
        let owner = std::thread::current().id();
        if let Some(state) = pending.as_ref() {
            if state.owner != owner || state.handle_id != handle_id {
                *pending = None;
                return Err(ProtocolError::FragmentMetadataMismatch("owner or handle"));
            }
        } else {
            *pending = Some(InboundFragments {
                owner,
                handle_id,
                assembler: FragmentAssembler::new(reassembly_limits(max_logical_bytes)),
                operation: fragment.operation,
            });
        }
        let state = pending
            .as_mut()
            .ok_or(ProtocolError::FragmentMetadataMismatch("assembler"))?;
        if state.operation != fragment.operation {
            *pending = None;
            return Err(ProtocolError::FragmentMetadataMismatch("operation"));
        }
        let result = state.assembler.accept(&fragment);
        if result.is_err() || result.as_ref().is_ok_and(Option::is_some) {
            *pending = None;
        }
        result
    })?;
    let Some(encoded) = completed else {
        return Ok(None);
    };
    let decoded = match decode_envelope(&encoded) {
        Ok(decoded) => decoded,
        Err(error) => {
            clear_any_inbound_fragments();
            return Err(error);
        }
    };
    let Envelope::SmallFrame(frame) = decoded else {
        clear_any_inbound_fragments();
        return Err(ProtocolError::EnvelopeBodyMismatch {
            expected: "SmallFrameV1",
            actual: 0,
        });
    };
    if frame.direction != FrameDirection::Request {
        clear_any_inbound_fragments();
        return Err(ProtocolError::SmallFrameBodyDirectionMismatch);
    }
    let operation = frame.operation;
    let request = match frame.request {
        Some(request) => request,
        None => {
            clear_any_inbound_fragments();
            return Err(ProtocolError::MissingUnionBody);
        }
    };
    let response =
        crate::live_runtime_handle::live_protocol_dispatch::dispatch(handle_id, *request);
    let output = SmallFrame {
        message_id: frame.message_id.wrapping_add(1),
        correlation_id: frame.message_id,
        kind: frame.kind,
        flags: 0,
        operation,
        direction: FrameDirection::Response,
        schema_version: frame.schema_version,
        request: None,
        response: Some(Box::new(response)),
    };
    let transfer_id = format!("response-{}-{}", operation.0, output.message_id);
    encode_operation_frames(&output, max_logical_bytes, &transfer_id).map(Some)
}

/// 将单个响应帧写入调用方缓冲；容量不足时写入 4 字节大端所需长度并返回稳定状态。
pub(crate) fn write_frame(output: &[u8], response: &mut [u8]) -> i32 {
    if response.len() < output.len() {
        if response.len() >= REQUIRED_LENGTH_BYTES {
            let required = u32::try_from(output.len()).unwrap_or(u32::MAX);
            response[..REQUIRED_LENGTH_BYTES].copy_from_slice(&required.to_be_bytes());
        }
        return buffer_bridge::STATUS_RESPONSE_TOO_SMALL;
    }
    response[..output.len()].copy_from_slice(output);
    i32::try_from(output.len()).unwrap_or(buffer_bridge::STATUS_RESPONSE_TOO_LARGE)
}

pub(crate) fn invoke_to_buffer(
    handle_id: u64,
    source: &[u8],
    max_logical_bytes: usize,
    response: &mut [u8],
) -> i32 {
    if PENDING_FRAMES.with(|pending| pending.borrow().is_some()) {
        clear_any_inbound_fragments();
        return buffer_bridge::STATUS_INVALID_REQUEST;
    }
    if handle_id == u64::MAX {
        clear_any_inbound_fragments();
        return buffer_bridge::STATUS_INVALID_REQUEST;
    }
    let frames = match invoke_envelopes(handle_id, source, max_logical_bytes) {
        Ok(Some(frames)) if !frames.is_empty() => frames,
        Ok(Some(_)) => return buffer_bridge::STATUS_INVALID_REQUEST,
        Ok(None) => return 0,
        Err(_) => return buffer_bridge::STATUS_INVALID_REQUEST,
    };
    if frames.len() == 1 {
        return write_frame(&frames[0], response);
    }
    PENDING_FRAMES.with(|pending| {
        *pending.borrow_mut() = Some(PendingFrames {
            owner: std::thread::current().id(),
            handle_id,
            frames: frames.into(),
        });
    });
    pull_to_buffer(handle_id, response)
}

pub(crate) fn pull_to_buffer(handle_id: u64, response: &mut [u8]) -> i32 {
    PENDING_FRAMES.with(|pending| {
        let mut pending = pending.borrow_mut();
        let Some(state) = pending.as_mut() else {
            return 0;
        };
        if state.owner != std::thread::current().id() || state.handle_id != handle_id {
            return buffer_bridge::STATUS_INVALID_REQUEST;
        }
        let Some(frame) = state.frames.front() else {
            *pending = None;
            return 0;
        };
        let status = write_frame(frame, response);
        if status >= 0 {
            state.frames.pop_front();
            if state.frames.is_empty() {
                *pending = None;
            }
        }
        status
    })
}

pub(crate) fn clear_pending(handle_id: u64) {
    PENDING_FRAMES.with(|pending| {
        let mut pending = pending.borrow_mut();
        if pending.as_ref().is_some_and(|state| {
            state.owner == std::thread::current().id() && state.handle_id == handle_id
        }) {
            *pending = None;
        }
    });
    clear_any_inbound_fragments();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn credit_amount_frame() -> SmallFrame {
        let mut request =
            sxb_protocol::generated::sxb::protocol::SxbOp063FormatCreditAmountRequestV1T::default();
        request.minor_units = 21_500_000_000_000;
        request.abbreviate_large_amounts = true;
        request.mode = Some("COMPACT_CREDITS".to_owned());
        let mut envelope = sxb_protocol::RequestEnvelopeV1T::default();
        envelope.operation = sxb_protocol::LiveOperation(63);
        envelope.body = sxb_protocol::OperationRequestLowT::SxbOp063FormatCreditAmountRequestV1(
            Box::new(request),
        );
        SmallFrame {
            message_id: 1,
            correlation_id: 0,
            kind: 1,
            flags: 0,
            operation: sxb_protocol::LiveOperation(63),
            direction: FrameDirection::Request,
            schema_version: 1,
            request: Some(Box::new(envelope)),
            response: None,
        }
    }

    #[test]
    fn protocol_operation_063_roundtrips_without_json() {
        let frame = credit_amount_frame();
        let encoded = sxb_protocol::encode_small_frame(&frame).expect("encode");
        let mut output = vec![0u8; 64 * 1024];
        let written = invoke_to_buffer(0, &encoded, 1024 * 1024, &mut output);
        assert!(written > 0);
        let decoded =
            sxb_protocol::decode_small_frame(&output[..written as usize]).expect("decode");
        assert_eq!(decoded.direction, FrameDirection::Response);
        assert!(matches!(
            decoded.response.expect("response").result,
            sxb_protocol::OperationResultLowT::SxbOp063FormatCreditAmountResultV1(_)
        ));
    }

    #[test]
    fn protocol_fragmented_request_reassembles_without_json() {
        let encoded = sxb_protocol::encode_small_frame(&credit_amount_frame()).expect("encode");
        let fragments = sxb_protocol::fragment_frame_payload(
            "request-063",
            LiveOperation(63),
            FrameDirection::Request,
            &encoded,
            32,
        )
        .expect("fragment");
        assert!(fragments.len() > 1);
        let mut output = vec![0u8; 64 * 1024];
        for (index, fragment) in fragments.iter().enumerate() {
            let wire = sxb_protocol::encode_payload_fragment(fragment).expect("encode fragment");
            let written = invoke_to_buffer(0, &wire, 1024 * 1024, &mut output);
            if index + 1 == fragments.len() {
                assert!(written > 0);
                let decoded =
                    sxb_protocol::decode_small_frame(&output[..written as usize]).expect("decode");
                assert_eq!(decoded.direction, FrameDirection::Response);
                assert!(matches!(
                    decoded.response.expect("response").result,
                    sxb_protocol::OperationResultLowT::SxbOp063FormatCreditAmountResultV1(_)
                ));
            } else {
                assert_eq!(written, 0);
            }
        }
    }

    #[test]
    fn protocol_fragment_error_clears_partial_transfer() {
        let encoded = sxb_protocol::encode_small_frame(&credit_amount_frame()).expect("encode");
        let fragments = sxb_protocol::fragment_frame_payload(
            "request-063-retry",
            LiveOperation(63),
            FrameDirection::Request,
            &encoded,
            32,
        )
        .expect("fragment");
        let first = sxb_protocol::encode_payload_fragment(&fragments[0]).expect("first");
        let mut output = vec![0u8; 64 * 1024];
        assert_eq!(invoke_to_buffer(0, &first, 1024 * 1024, &mut output), 0);

        let mut changed = fragments[0].clone();
        changed.operation = LiveOperation(64);
        let changed = sxb_protocol::encode_payload_fragment(&changed).expect("changed");
        assert_eq!(
            invoke_to_buffer(0, &changed, 1024 * 1024, &mut output),
            buffer_bridge::STATUS_INVALID_REQUEST
        );

        for (index, fragment) in fragments.iter().enumerate() {
            let wire = sxb_protocol::encode_payload_fragment(fragment).expect("encode fragment");
            let written = invoke_to_buffer(0, &wire, 1024 * 1024, &mut output);
            if index + 1 == fragments.len() {
                assert!(written > 0);
            } else {
                assert_eq!(written, 0);
            }
        }
    }

    #[test]
    fn protocol_complete_frame_clears_stale_partial_transfer() {
        let encoded = sxb_protocol::encode_small_frame(&credit_amount_frame()).expect("encode");
        let fragments = sxb_protocol::fragment_frame_payload(
            "request-063-stale",
            LiveOperation(63),
            FrameDirection::Request,
            &encoded,
            32,
        )
        .expect("fragment");
        let first = sxb_protocol::encode_payload_fragment(&fragments[0]).expect("first");
        let mut output = vec![0u8; 64 * 1024];
        assert_eq!(invoke_to_buffer(0, &first, 1024 * 1024, &mut output), 0);
        assert!(INBOUND_FRAGMENTS.with(|pending| pending.borrow().is_some()));

        let written = invoke_to_buffer(0, &encoded, 1024 * 1024, &mut output);
        assert!(written > 0);
        let decoded =
            sxb_protocol::decode_small_frame(&output[..written as usize]).expect("decode");
        assert!(matches!(
            decoded.response.expect("response").result,
            sxb_protocol::OperationResultLowT::SxbOp063FormatCreditAmountResultV1(_)
        ));
        assert!(INBOUND_FRAGMENTS.with(|pending| pending.borrow().is_none()));
    }

    #[test]
    fn protocol_fragment_handle_mismatch_clears_partial_transfer() {
        let encoded = sxb_protocol::encode_small_frame(&credit_amount_frame()).expect("encode");
        let fragments = sxb_protocol::fragment_frame_payload(
            "request-063-handle",
            LiveOperation(63),
            FrameDirection::Request,
            &encoded,
            32,
        )
        .expect("fragment");
        let first = sxb_protocol::encode_payload_fragment(&fragments[0]).expect("first");
        let mut output = vec![0u8; 64 * 1024];
        assert_eq!(invoke_to_buffer(0, &first, 1024 * 1024, &mut output), 0);

        let second = sxb_protocol::encode_payload_fragment(&fragments[1]).expect("second");
        assert_eq!(
            invoke_to_buffer(1, &second, 1024 * 1024, &mut output),
            buffer_bridge::STATUS_INVALID_REQUEST
        );
        assert!(INBOUND_FRAGMENTS.with(|pending| pending.borrow().is_none()));

        for (index, fragment) in fragments.iter().enumerate() {
            let wire = sxb_protocol::encode_payload_fragment(fragment).expect("encode fragment");
            let written = invoke_to_buffer(0, &wire, 1024 * 1024, &mut output);
            if index + 1 == fragments.len() {
                assert!(written > 0);
            } else {
                assert_eq!(written, 0);
            }
        }
    }

    #[test]
    fn protocol_reassembly_limits_follow_shared_logical_frame_boundary() {
        let limits = reassembly_limits(sxb_protocol::MAX_LOGICAL_FRAME_BYTES);
        assert_eq!(
            limits.max_transfer_bytes,
            u64::try_from(sxb_protocol::MAX_LOGICAL_FRAME_BYTES).unwrap_or(u64::MAX)
        );
        assert_eq!(
            limits.max_chunks,
            u32::try_from(sxb_protocol::MAX_LOGICAL_FRAME_BYTES.div_ceil(MAX_FRAGMENT_CHUNK_BYTES))
                .unwrap_or(u32::MAX)
        );
    }

    #[test]
    fn protocol_pending_response_rejects_new_request_without_dropping_frames() {
        let mut output = vec![0u8; 64 * 1024];
        let encoded = sxb_protocol::encode_small_frame(&credit_amount_frame()).expect("encode");
        let fragments = sxb_protocol::fragment_frame_payload(
            "request-063-pending",
            LiveOperation(63),
            FrameDirection::Request,
            &encoded,
            32,
        )
        .expect("fragment");
        let first = sxb_protocol::encode_payload_fragment(&fragments[0]).expect("first");
        assert_eq!(invoke_to_buffer(0, &first, 1024 * 1024, &mut output), 0);
        PENDING_FRAMES.with(|pending| {
            *pending.borrow_mut() = Some(PendingFrames {
                owner: std::thread::current().id(),
                handle_id: 7,
                frames: VecDeque::from(vec![vec![1], vec![2]]),
            });
        });
        assert_eq!(
            invoke_to_buffer(0, &encoded, 1024 * 1024, &mut output),
            buffer_bridge::STATUS_INVALID_REQUEST
        );
        assert!(INBOUND_FRAGMENTS.with(|pending| pending.borrow().is_none()));
        assert_eq!(pull_to_buffer(7, &mut output), 1);
        assert_eq!(output[0], 1);
        assert_eq!(pull_to_buffer(7, &mut output), 1);
        assert_eq!(output[0], 2);
        assert_eq!(pull_to_buffer(7, &mut output), 0);
    }
}
