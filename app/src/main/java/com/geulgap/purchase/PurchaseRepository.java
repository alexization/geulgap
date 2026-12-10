package com.geulgap.purchase;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

interface PurchaseRepository extends JpaRepository<Purchase, Long> {

	Optional<Purchase> findByReaderIdAndPostId(long readerId, long postId);

}
