package com.upc.computer.mapper;

import com.upc.computer.entity.QualityInspection;
import org.apache.ibatis.annotations.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Mapper
public interface QualityInspectionMapper {

    @Select("SELECT * FROM quality_inspection WHERE inspection_no = #{inspectionNo} FOR UPDATE")
    QualityInspection lockByNo(String inspectionNo);

    /** OPENED captured the submitted batch before the inspector edited the sample size. */
    @Select("SELECT r.sample_quantity FROM quality_inspection_round r JOIN quality_inspection q " +
            "ON q.inspection_id=r.inspection_id AND q.inspection_no=r.inspection_no " +
            "WHERE q.inspection_no=#{inspectionNo} AND q.work_report_id IS NOT NULL AND q.inspection_category IN ('FINISHED_PRODUCT','SEMI_FINISHED') AND r.event_type='OPENED' ORDER BY r.round_id LIMIT 1")
    java.math.BigDecimal openedBatchQuantity(String inspectionNo);
    @Select("""
        <script>
        SELECT q.inspection_no AS inspectionNo,r.sample_quantity AS batchQuantity
        FROM quality_inspection q JOIN quality_inspection_round r
          ON r.inspection_id=q.inspection_id AND r.inspection_no=q.inspection_no
        WHERE r.event_type='OPENED' AND q.work_report_id IS NOT NULL AND q.inspection_category IN ('FINISHED_PRODUCT','SEMI_FINISHED') AND q.inspection_no IN
        <foreach collection="inspectionNos" item="number" open="(" separator="," close=")">#{number}</foreach>
        AND r.round_id=(SELECT MIN(first_round.round_id) FROM quality_inspection_round first_round
          WHERE first_round.inspection_id=q.inspection_id AND first_round.inspection_no=q.inspection_no
            AND first_round.event_type='OPENED')
        </script>
        """)
    List<Map<String,Object>> openedBatchQuantities(@Param("inspectionNos") java.util.Collection<String> inspectionNos);

    @Select("SELECT inspection_id, inspection_no, work_order_id, work_report_id, material_id, batch_no, inspection_type, sample_quantity, qualified_quantity, unqualified_quantity, inspection_result, inspection_status, inspection_category, inspector_id, inspected_at, remark, created_at, updated_at FROM quality_inspection ORDER BY created_at DESC")
    ArrayList<QualityInspection> inspectionList();

    @Select("SELECT inspection_id, inspection_no, work_order_id, work_report_id, material_id, batch_no, inspection_type, sample_quantity, qualified_quantity, unqualified_quantity, inspection_result, inspection_status, inspection_category, inspector_id, inspected_at, remark, created_at, updated_at FROM quality_inspection WHERE inspection_id = #{inspectionId}")
    QualityInspection getInspectionById(Long inspectionId);

    @Insert("INSERT INTO quality_inspection (inspection_no, work_order_id, work_report_id, material_id, batch_no, inspection_type, sample_quantity, qualified_quantity, unqualified_quantity, inspection_result, inspection_status, inspection_category, inspector_id, inspected_at, remark, created_at, updated_at) VALUES (#{inspectionNo}, #{workOrderId}, #{workReportId}, #{materialId}, #{batchNo}, #{inspectionType}, #{sampleQuantity}, #{qualifiedQuantity}, #{unqualifiedQuantity}, #{inspectionResult}, #{inspectionStatus}, #{inspectionCategory}, #{inspectorId}, #{inspectedAt}, #{remark}, #{createdAt}, #{updatedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "inspectionId")
    void insertInspection(QualityInspection inspection);

    @Update("UPDATE quality_inspection SET inspection_no=#{inspectionNo}, work_order_id=#{workOrderId}, work_report_id=#{workReportId}, material_id=#{materialId}, batch_no=#{batchNo}, inspection_type=#{inspectionType}, sample_quantity=#{sampleQuantity}, qualified_quantity=#{qualifiedQuantity}, unqualified_quantity=#{unqualifiedQuantity}, inspection_result=#{inspectionResult}, inspection_status=#{inspectionStatus}, inspection_category=#{inspectionCategory}, inspector_id=#{inspectorId}, inspected_at=#{inspectedAt}, remark=#{remark}, updated_at=#{updatedAt} WHERE inspection_id = #{inspectionId}")
    void updateInspection(QualityInspection inspection);

    @Delete("DELETE FROM quality_inspection WHERE inspection_id = #{inspectionId}")
    void deleteInspection(Long inspectionId);

    // 列表视图 —— 用子查询避免 JOIN user 表权限问题，inspectorName 在 Service 层组装
    String VIEW_COLUMNS = """
            SELECT inspection_id AS inspectionId, inspection_no AS inspectionNo, work_order_id AS workOrderId,
                   work_report_id AS workReportId, material_id AS materialId, batch_no AS batchNo,
                   inspection_type AS inspectionType, inspection_status AS inspectionStatus, inspection_category AS inspectionCategory,
                   sample_quantity AS sampleQuantity, qualified_quantity AS qualifiedQuantity, unqualified_quantity AS unqualifiedQuantity,
                   inspection_result AS inspectionResult, inspector_id AS inspectorId, inspected_at AS inspectedAt, remark AS remark
            """;
    String LIST_VIEW = VIEW_COLUMNS + ", created_at AS createdAt, updated_at AS updatedAt FROM quality_inspection ";
    String DETAIL_VIEW = VIEW_COLUMNS + ", updated_at AS updatedAt FROM quality_inspection ";
    String HISTORY_SCOPE = " WHERE inspection_category=#{category} AND inspection_status IN ('PASSED','FAILED','CLOSED') ";

    @Select(LIST_VIEW + "ORDER BY created_at DESC")
    List<Map<String, Object>> listInspectionViews();

    @Select(LIST_VIEW + HISTORY_SCOPE + "ORDER BY created_at DESC, inspection_id DESC")
    List<Map<String, Object>> listHistoricalInspectionViews(@Param("category") String category);

    @Select("SELECT inspection_id AS inspectionId, inspection_no AS inspectionNo, work_order_id AS workOrderId, work_report_id AS workReportId, material_id AS materialId, batch_no AS batchNo, inspection_type AS inspectionType, inspection_status AS inspectionStatus, inspection_category AS inspectionCategory, sample_quantity AS sampleQuantity, qualified_quantity AS qualifiedQuantity, unqualified_quantity AS unqualifiedQuantity, inspection_result AS inspectionResult, inspector_id AS inspectorId, inspected_at AS inspectedAt, remark AS remark, updated_at AS updatedAt FROM quality_inspection WHERE inspection_status = 'RECHECK_REQUIRED' ORDER BY updated_at DESC")
    List<Map<String, Object>> listRecheckViews();

    @Select(DETAIL_VIEW + "WHERE inspection_id = #{inspectionId}")
    Map<String, Object> getInspectionDetailView(Long inspectionId);

    @Select(DETAIL_VIEW + HISTORY_SCOPE + "AND inspection_id=#{id}")
    Map<String, Object> getHistoricalInspectionDetail(@Param("category") String category, @Param("id") long id);

    @Select("SELECT COUNT(*) AS total, SUM(CASE WHEN inspection_status='PENDING' THEN 1 ELSE 0 END) AS pending, SUM(CASE WHEN inspection_status='PASSED' THEN 1 ELSE 0 END) AS passed, SUM(CASE WHEN inspection_status='FAILED' THEN 1 ELSE 0 END) AS failed, SUM(CASE WHEN inspection_status='RECHECK_REQUIRED' THEN 1 ELSE 0 END) AS recheck, SUM(CASE WHEN inspection_category='SEMI_FINISHED' THEN 1 ELSE 0 END) AS semiFinished, SUM(CASE WHEN inspection_category='RAW_MATERIAL' THEN 1 ELSE 0 END) AS rawMaterial, SUM(CASE WHEN inspection_category='FINISHED_PRODUCT' THEN 1 ELSE 0 END) AS finishedProduct, SUM(CASE WHEN inspection_status IN ('PENDING','RECHECK_REQUIRED') AND inspection_category='FINISHED_PRODUCT' THEN 1 ELSE 0 END) AS pendingFinishedProduct, SUM(CASE WHEN inspection_status IN ('PENDING','RECHECK_REQUIRED') AND inspection_category='RAW_MATERIAL' THEN 1 ELSE 0 END) AS pendingRawMaterial FROM quality_inspection")
    Map<String, Object> inspectionKpi();
}
