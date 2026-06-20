package com.ll.ticketrush.domain.waitingqueue.dto;

/**
 * 대기열 상태 응답.
 * @param rank     대기열 내 순번(1-based). 입장 완료 상태면 0.
 * @param admitted 입장(예매 가능) 자격 보유 여부.
 */
public record QueueStatusResponse(long rank, boolean admitted) {
}
