package com.ll.ticketrush.global.web;

import com.ll.ticketrush.domain.waitingqueue.service.WaitingQueueService;
import com.ll.ticketrush.global.exceptions.CodeMsg;
import com.ll.ticketrush.global.exceptions.GlobalException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;

/**
 * Phase 4B — 예매 요청이 "대기열을 통과해 입장한 회원"인지 검증하는 인터셉터.
 *
 * <p>{@code /api/v1/performances/{performanceId}/reservations} 에만 적용(WebConfig).
 * 입장 자격이 없으면 429 로 막아, 대기열을 건너뛴 직접 호출(폭주)을 차단한다.
 * 요청이 끝나면 입장 슬롯을 반납(leave)해 다음 사람에게 자리를 넘긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdmissionInterceptor implements HandlerInterceptor {

    private final WaitingQueueService queue;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long performanceId = pathVar(request, "performanceId");
        Long memberId = longParam(request, "memberId");
        if (performanceId == null || memberId == null) {
            throw GlobalException.badRequest("performanceId(경로)와 memberId(파라미터)가 필요합니다.");
        }
        if (!queue.isAdmitted(performanceId, memberId)) {
            // 대기열을 통과(입장)하지 않은 요청 → 거부. (GlobalExceptionHandler 가 429 RsData 로 변환)
            throw new GlobalException(CodeMsg.QUEUE_NOT_ADMITTED);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        // 예매 처리(성공/실패 무관)가 끝났으니 입장 슬롯 반납 → 뒤 사람 입장 가능.
        Long performanceId = pathVar(request, "performanceId");
        Long memberId = longParam(request, "memberId");
        if (performanceId != null && memberId != null) {
            queue.leave(performanceId, memberId);
        }
    }

    @SuppressWarnings("unchecked")
    private Long pathVar(HttpServletRequest request, String name) {
        Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!(attr instanceof Map<?, ?> vars)) return null;
        return parseLong(((Map<String, String>) vars).get(name));
    }

    private Long longParam(HttpServletRequest request, String name) {
        return parseLong(request.getParameter(name));
    }

    private Long parseLong(String s) {
        if (s == null) return null;
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
