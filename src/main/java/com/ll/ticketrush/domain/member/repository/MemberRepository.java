package com.ll.ticketrush.domain.member.repository;

import com.ll.ticketrush.domain.member.entity.Member;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberRepository extends JpaRepository<Member, Long> {
}
