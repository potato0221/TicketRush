package com.ll.ticketrush.global.exceptions;

import lombok.Getter;

/**
 * 비즈니스 예외. CodeMsg 를 담아 GlobalExceptionHandler 에서 RsData 로 변환된다.
 */
@Getter
public class GlobalException extends RuntimeException {

    private final CodeMsg codeMsg;
    private final String detail;

    public GlobalException(CodeMsg codeMsg) {
        this(codeMsg, codeMsg.getMsg());
    }

    public GlobalException(CodeMsg codeMsg, String detail) {
        super(detail);
        this.codeMsg = codeMsg;
        this.detail = detail;
    }

    // 자주 쓰는 단축 팩토리
    public static GlobalException notFound() {
        return new GlobalException(CodeMsg.NOT_FOUND);
    }

    public static GlobalException notFound(String detail) {
        return new GlobalException(CodeMsg.NOT_FOUND, detail);
    }

    public static GlobalException badRequest(String detail) {
        return new GlobalException(CodeMsg.BAD_REQUEST, detail);
    }

    public static GlobalException seatNotAvailable() {
        return new GlobalException(CodeMsg.SEAT_NOT_AVAILABLE);
    }
}
