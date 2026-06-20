package com.ll.ticketrush.global.exceptions;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 에러 응답 코드/메시지. (code 형식: "{httpStatus}-{seq}")
 */
@Getter
@RequiredArgsConstructor
public enum CodeMsg {

    BAD_REQUEST("400-1", "잘못된 요청입니다."),
    VALIDATION_FAILED("400-2", "입력값이 올바르지 않습니다."),
    UNAUTHORIZED("401-1", "로그인이 필요합니다."),
    FORBIDDEN("403-1", "권한이 없습니다."),
    NOT_FOUND("404-1", "대상을 찾을 수 없습니다."),
    DUPLICATED("409-1", "이미 존재합니다."),
    // ── 예매 도메인 전용 ───────────────────────────
    SEAT_NOT_AVAILABLE("409-2", "이미 선택되었거나 판매된 좌석입니다."),
    RESERVATION_EXPIRED("409-3", "예매 점유 시간이 만료되었습니다."),
    ALREADY_PAID("409-4", "이미 결제된 예매입니다."),
    // ── Phase 4B 대기열 ───────────────────────────
    QUEUE_NOT_ADMITTED("429-1", "대기열 입장 차례가 아닙니다. 순번을 기다려 주세요."),
    INTERNAL_ERROR("500-1", "서버 내부 오류가 발생했습니다.");

    private final String code;
    private final String msg;
}
