package com.ll.ticketrush.domain.waitingqueue.controller;

import com.ll.ticketrush.domain.waitingqueue.dto.QueueStatusResponse;
import com.ll.ticketrush.domain.waitingqueue.service.WaitingQueueService;
import com.ll.ticketrush.global.rsData.RsData;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Phase 4B — 대기열 API. 예매 전 "줄 서기 → 순번 확인 → 차례되면 입장" 흐름.
 *
 * <p>흐름:
 * <ol>
 *   <li>POST queue — 줄 선다(순번 부여).</li>
 *   <li>GET queue/status — 폴링. 내 차례 + 자리 있으면 입장 처리되어 admitted=true.</li>
 *   <li>admitted=true 면 예매 API(POST /performances/{id}/reservations) 호출 → 인터셉터가 자격 검증.</li>
 * </ol>
 */
@Tag(name = "WaitingQueue", description = "예매 대기열(입장 제어)")
@RestController
@RequestMapping("/api/v1/performances/{performanceId}/queue")
@RequiredArgsConstructor
public class ApiV1WaitingQueueController {

    private final WaitingQueueService queue;

    @Operation(summary = "줄 서기 — 대기열 등록 후 내 순번 반환")
    @PostMapping
    public RsData<QueueStatusResponse> enqueue(@PathVariable Long performanceId,
                                               @RequestParam Long memberId) {
        long rank = queue.enqueue(performanceId, memberId);
        boolean admitted = queue.isAdmitted(performanceId, memberId);
        return RsData.success(new QueueStatusResponse(rank, admitted));
    }

    @Operation(summary = "순번 확인(폴링) — 내 차례+자리 있으면 입장 처리하고 admitted=true")
    @GetMapping("/status")
    public RsData<QueueStatusResponse> status(@PathVariable Long performanceId,
                                              @RequestParam Long memberId) {
        boolean admitted = queue.isAdmitted(performanceId, memberId)
                || queue.tryEnter(performanceId, memberId);   // 이미 입장했거나, 지금 차례면 입장 시도
        long rank = admitted ? 0 : queue.rank(performanceId, memberId);
        return RsData.success(new QueueStatusResponse(rank, admitted));
    }
}
