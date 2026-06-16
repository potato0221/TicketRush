package com.ll.ticketrush.domain.concert.concert.repository;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConcertRepository extends JpaRepository<Concert, Long> {
}
