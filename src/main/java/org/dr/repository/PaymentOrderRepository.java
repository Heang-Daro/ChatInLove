package org.dr.repository;

import org.dr.model.PaymentOrder;
import org.dr.model.enums.PaymentOrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, String> {
    List<PaymentOrder> findByUserIdOrderByCreatedAtDesc(String userId);
    Optional<PaymentOrder> findByIdAndUserId(String id, String userId);
    Page<PaymentOrder> findByStatusOrderByCreatedAtDesc(PaymentOrderStatus status, Pageable pageable);
    Page<PaymentOrder> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
