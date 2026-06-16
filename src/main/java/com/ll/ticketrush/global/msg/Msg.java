package com.ll.ticketrush.global.msg;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 성공 응답 코드/메시지. (resultCode 형식: "{httpStatus}-{seq}")
 */
@Getter
@RequiredArgsConstructor
public enum Msg {

    OK("200-0", "성공"),
    CREATED("201-0", "생성되었습니다"),
    UPDATED("200-1", "수정되었습니다"),
    DELETED("200-2", "삭제되었습니다");

    private final String code;
    private final String msg;
}
