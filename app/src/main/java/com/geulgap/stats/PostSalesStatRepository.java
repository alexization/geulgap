package com.geulgap.stats;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface PostSalesStatRepository extends JpaRepository<PostSalesStat, Long> {

	// 줄을 읽어 Java에서 더한 뒤 저장하지 않는다. 두 구매가 같은 값을 읽고 각자 +1을 저장하면 한 건이 사라진다.
	// 한 문장으로 올리면 DB가 그 줄을 잠근 채 지금 값에 더한다. 줄이 없으면 건수 1, 금액 가격으로 만든다.
	@Modifying
	@Query(value = """
			insert into post_sales_stat (post_id, creator_id, purchase_count, amount) values (:postId, :creatorId, 1, :price)
			on duplicate key update purchase_count = purchase_count + 1, amount = amount + :price""", nativeQuery = true)
	void increment(long postId, long creatorId, long price);

	// 글별 통계의 keyset 목록. 커서가 가리키는 글이 있는지, 누구의 것인지는 보지 않는다.
	List<PostSalesStat> findByCreatorIdAndPostIdLessThanOrderByPostIdDesc(long creatorId, long cursor, Limit limit);

}
