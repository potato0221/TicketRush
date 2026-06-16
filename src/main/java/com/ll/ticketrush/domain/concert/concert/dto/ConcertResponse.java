package com.ll.ticketrush.domain.concert.concert.dto;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;

public record ConcertResponse(
        Long id,
        String title,
        String artist,
        String posterUrl
) {
    public static ConcertResponse from(Concert c) {
        return new ConcertResponse(c.getId(), c.getTitle(), c.getArtist(), c.getPosterUrl());
    }
}
