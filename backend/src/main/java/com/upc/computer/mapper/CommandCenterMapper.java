package com.upc.computer.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface CommandCenterMapper {
    // Aggregate items before joining the header: quantities cannot multiply header amounts.
    @Select("""
        SELECT o.order_id AS orderId, o.order_no AS orderNo, o.customer_name AS customerName,
               o.order_date AS orderDate, o.audit_status AS status, o.order_amount AS amount,
               COALESCE(i.quantity,0) AS quantity, i.productNames,
               CASE WHEN o.remark LIKE '[NAT-20261130]%' OR o.remark LIKE '[PLAN-20261126-%'
                      OR o.remark LIKE '[PLAN-20261127-%' THEN 1 ELSE 0 END AS generatedBatch
        FROM customer_order o
        LEFT JOIN (SELECT order_id, SUM(quantity) AS quantity,
                   GROUP_CONCAT(DISTINCT product_name SEPARATOR ' / ') AS productNames
                   FROM customer_order_item GROUP BY order_id) i ON i.order_id=o.order_id
        ORDER BY o.order_date DESC, o.order_id DESC
        """)
    List<Map<String,Object>> orders();

    @Select("""
        SELECT u.customer_name AS customerName, u.shipping_address AS address
        FROM `user` u JOIN role r ON r.role_id=u.role_id
        WHERE UPPER(r.role_code)='CUSTOMER' AND u.status=1 AND r.status=1
        """)
    List<Map<String,Object>> customers();

    @Select("""
        SELECT delivery_id AS deliveryId, order_id AS orderId, receiver_address AS address,
               delivery_quantity AS quantity, delivery_status AS status
        FROM delivery_order ORDER BY delivery_id DESC
        """)
    List<Map<String,Object>> deliveries();

    @Select("""
        SELECT (SELECT COUNT(*) FROM dispatch_task
                 WHERE assigned_at >= #{start} AND assigned_at < #{end}) AS dispatched,
               (SELECT COUNT(*) FROM work_report
                 WHERE created_at >= #{start} AND created_at < #{end}) AS reported,
               (SELECT COUNT(*) FROM quality_inspection
                 WHERE inspected_at >= #{start} AND inspected_at < #{end}
                   AND inspection_result = 'QUALIFIED') AS qualified,
               (SELECT COUNT(*) FROM inventory_transaction
                 WHERE handled_at >= #{start} AND handled_at < #{end}
                   AND transaction_type = 'PRODUCT_IN') AS received
        """)
    Map<String,Object> todayHandoffs(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
