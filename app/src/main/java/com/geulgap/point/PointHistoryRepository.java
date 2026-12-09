package com.geulgap.point;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface PointHistoryRepository extends JpaRepository<PointHistory, Long> {

	// keyset 목록. 커서가 가리키는 포인트 내역이 있는지는 보지 않는다.
	List<PointHistory> findByMemberIdAndIdLessThanOrderByIdDesc(long memberId, long cursor, Limit limit);

}
