package com.upc.computer.service;

import com.upc.computer.common.BusinessException;
import com.upc.computer.mapper.ProcessStepMapper;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Uses real H2 receipts and dispatch/inspection SQL; never reads development services. */
class LegacyInspectionQuotaTest {
    CoreProductionReliabilityTest f;
    @BeforeEach void fixture() {
        f = new CoreProductionReliabilityTest(); f.fixture();
        f.db.execute("ALTER TABLE quality_inspection_round ADD COLUMN remark VARCHAR(500)");
        f.db.execute("ALTER TABLE quality_inspection_round ADD COLUMN inspection_type VARCHAR(60)");
        f.db.execute("CREATE TABLE quality_inspection_lot(inspection_id BIGINT, inspection_no VARCHAR(60), lot_quantity DECIMAL(18,4), source_type VARCHAR(24))");
        f.db.execute("CREATE TABLE quality_repair_link(repair_id BIGINT, target_id BIGINT, target_no VARCHAR(60))");
        var evidence = spy(new QualityTraceEvidence(f.db));
        doReturn(true).when(evidence).installed();
        f.bind("qualityTraceEvidence", evidence);
        f.bind("inspectionHistory", mock(InspectionRoundHistory.class));
        ((ProcessStepMapper)ReflectionTestUtils.getField(f.workflow,"processStepMapper")).getStepById(1L).setStepName("支架底座装配");
        f.db.update("UPDATE work_order SET planned_quantity=100,completed_quantity=100 WHERE work_order_id=3");
        f.db.update("UPDATE dispatch_task SET assigned_quantity=100,completed_quantity=100,status='PRODUCING' WHERE dispatch_no='DT-CORE'");
        f.db.update("INSERT INTO quality_inspection(inspection_id,inspection_no,work_order_id,work_report_id,material_id,inspection_type,inspection_category,inspection_status,sample_quantity,qualified_quantity,unqualified_quantity) VALUES(200,'QI-OLD',3,99,7,'FINAL','FINISHED_PRODUCT','PASSED',5,5,0)");
    }
    @AfterEach void close() { f.close(); }

    @Test void legacyOpenedBatchConsumes100DespiteSampleOf5AndRejectsAnotherSubmission() {
        opened(200,"QI-OLD",100);
        assertThat(f.workflow.inspectionSubmitQty("QI-OLD")).isEqualTo(100);
        assertThat(charged()).isEqualTo(100);
        assertThat(remaining()).isZero();
        assertThatThrownBy(this::submit).isInstanceOf(BusinessException.class).hasMessageContaining("上限");
        assertThat(f.db.queryForObject("SELECT COUNT(*) FROM quality_inspection",Integer.class)).isOne();
    }
    @Test void failedBatchRemainsConsumedWhileClosedBatchReleasesQuota() {
        opened(200,"QI-OLD",100);
        f.db.update("UPDATE quality_inspection SET inspection_status='FAILED'");
        assertThat(charged()).isEqualTo(100);
        f.db.update("UPDATE quality_inspection SET inspection_status='CLOSED'");
        assertThat(charged()).isZero();
        assertThat(remaining()).isEqualTo(100);
    }
    @Test void typedBatchWithNewZeroOpenedSnapshotConsumesLot() {
        opened(200,"QI-OLD",0); typed(200,"QI-OLD",100,"PRODUCTION");
        assertThat(charged()).isEqualTo(100);
        f.db.update("UPDATE quality_inspection SET inspection_status='PENDING',sample_quantity=0,qualified_quantity=0");
        assertThat(charged()).isEqualTo(100);
        f.db.update("UPDATE quality_inspection SET inspection_status='RECHECK_REQUIRED'");
        assertThat(charged()).isEqualTo(100);
    }
    @Test void legacyOpenedProofAlsoWorksBeforeTypedTablesAreInstalled() {
        doReturn(false).when((QualityTraceEvidence)ReflectionTestUtils.getField(f.workflow,"qualityTraceEvidence")).installed();
        opened(200,"QI-OLD",100);
        assertThat(charged()).isEqualTo(100);
    }
    @Test void missingEvidenceNeverFallsBackToSampleOrRuntimeQuantity() {
        f.state.getExtras().put("inspection:QI-OLD",Map.of("submitQty",5));
        assertReview();
    }
    @Test void openedEvidenceMustMatchBothInspectionIdAndNumber() {
        opened(201,"QI-OLD",100); opened(200,"QI-OTHER",100);
        assertReview();
    }
    @Test void conflictingTypedAndOpenedQuantitiesRequireReview() {
        opened(200,"QI-OLD",100); typed(200,"QI-OLD",5,"PRODUCTION");
        assertReview();
    }
    @Test void conflictingOpenedQuantitiesRequireReview() {
        opened(200,"QI-OLD",100); opened(200,"QI-OLD",5);
        assertReview();
    }
    @Test void typedReceiptWithWrongIdentityRequiresReview() {
        typed(201,"QI-OLD",100,"PRODUCTION");
        assertReview();
    }
    @Test void repairAndNonfinishedInspectionsDoNotConsumeNormalQuota() {
        typed(200,"QI-OLD",100,"REWORK");
        assertThat(charged()).isZero();
        f.db.update("UPDATE quality_inspection SET inspection_category='SEMI_FINISHED'");
        assertThat(charged()).isZero();
    }
    @Test void legacyExplicitRepairExcludesItsOpenedBatch() {
        opened(200,"QI-OLD",100);
        f.state.getExtras().put("inspection:QI-OLD",Map.of("defectId","NC-OLD"));
        assertThat(charged()).isZero();
    }
    void assertReview() {
        assertThatThrownBy(this::submit).isInstanceOf(BusinessException.class).hasMessageContaining("核对");
        assertThat(f.db.queryForObject("SELECT COUNT(*) FROM quality_inspection",Integer.class)).isOne();
    }
    int charged() { f.sql.clearCache(); return ReflectionTestUtils.invokeMethod(f.workflow,"normalInspectionSubmittedQty",3L); }
    int remaining() { f.sql.clearCache(); return ReflectionTestUtils.invokeMethod(f.workflow,"finalInspectionSubmitQty",f.dispatches.lockByNo("DT-CORE")); }
    Object submit() { f.sql.clearCache(); return ReflectionTestUtils.invokeMethod(f.workflow,"submitToInspection",Map.of("dispatchId","DT-CORE"),"li_operator","operator"); }
    void opened(long id,String no,int qty) { f.db.update("INSERT INTO quality_inspection_round(inspection_id,inspection_no,event_type,sample_quantity) VALUES(?,?,'OPENED',?)",id,no,qty); }
    void typed(long id,String no,int qty,String source) { f.db.update("INSERT INTO quality_inspection_lot VALUES(?,?,?,?)",id,no,qty,source); }
}
