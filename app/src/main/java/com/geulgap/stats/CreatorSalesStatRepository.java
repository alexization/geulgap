package com.geulgap.stats;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface CreatorSalesStatRepository extends JpaRepository<CreatorSalesStat, Long> {

	// 줄을 읽어 Java에서 더한 뒤 저장하지 않는다. 두 구매가 같은 값을 읽고 각자 +1을 저장하면 한 건이 사라진다.
	// 한 문장으로 올리면 DB가 그 줄을 잠근 채 지금 값에 더한다. 줄이 없으면 건수 1, 금액 가격으로 만든다.
	@Modifying
	@Query(value = """
			insert into creator_sales_stat (creator_id, purchase_count, amount) values (:creatorId, 1, :price)
			on duplicate key update purchase_count = purchase_count + 1, amount = amount + :price""", nativeQuery = true)
	void increment(long creatorId, long price);

}
