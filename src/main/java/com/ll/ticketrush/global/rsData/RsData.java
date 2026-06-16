package com.ll.ticketrush.global.rsData;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ll.ticketrush.global.exceptions.CodeMsg;
import com.ll.ticketrush.global.msg.Msg;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 모든 API 의 표준 응답 래퍼. resultCode("200-0" 등)의 접두 숫자를 statusCode 로 해석한다.
 */
@Getter
@AllArgsConstructor
public class RsData<T> {

    private final String resultCode;
    private final int statusCode;
    private final String msg;
    private final T data;

    public RsData(String resultCode, String msg, T data) {
        this(resultCode, parseStatusCode(resultCode), msg, data);
    }

    // ===== 성공 =====
    public static <T> RsData<T> of(Msg msg, T data) {
        return new RsData<>(msg.getCode(), msg.getMsg(), data);
    }

    public static <T> RsData<T> of(Msg msg) {
        return of(msg, null);
    }

    public static <T> RsData<T> success(T data) {
        return of(Msg.OK, data);
    }

    // ===== 실패 =====
    public static <T> RsData<T> fail(CodeMsg codeMsg) {
        return new RsData<>(codeMsg.getCode(), codeMsg.getMsg(), null);
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 400;
    }

    @JsonIgnore
    public boolean isFail() {
        return !isSuccess();
    }

    private static int parseStatusCode(String resultCode) {
        try {
            return Integer.parseInt(resultCode.split("-", 2)[0]);
        } catch (NumberFormatException e) {
            return 200;
        }
    }
}
