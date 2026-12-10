package com.geulgap.purchase;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface PurchaseRepository extends JpaRepository<Purchase, Long> {

	Optional<Purchase> findByReaderIdAndPostId(long readerId, long postId);

	// 보관함의 keyset 목록. 커서가 가리키는 구매가 있는지, 누구의 것인지는 보지 않는다. 이 독자의 구매만 읽으므로 남의 구매 id도 그냥 경계다.
	List<Purchase> findByReaderIdAndIdLessThanOrderByIdDesc(long readerId, long cursor, Limit limit);

}
