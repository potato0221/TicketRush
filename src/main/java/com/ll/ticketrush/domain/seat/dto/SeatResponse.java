package com.ll.ticketrush.domain.seat.dto;

import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;

public record SeatResponse(
        Long id,
        String section,
        int rowNo,
        int seatNo,
        SeatGrade grade,
        int price,
        SeatStatus status
) {
    public static SeatResponse from(Seat s) {
        return new SeatResponse(
                s.getId(), s.getSection(), s.getRowNo(), s.getSeatNo(),
                s.getGrade(), s.getPrice(), s.getStatus()
        );
    }
}
