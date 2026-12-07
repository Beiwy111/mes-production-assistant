package com.upc.computer.service;

import com.upc.computer.entity.QualityInspection;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QualityExceptionRulesTest {
    private boolean released(String status,String result) {
        var inspection=new QualityInspection();
        inspection.setInspectionStatus(status);
        inspection.setInspectionResult(result);
        return MesWorkflowService.qualityReleased(inspection);
    }
    @Test void statusAndDecisionMustBothAuthorizeRelease() {
        assertFalse(released("FAILED","QUALIFIED"));
        assertFalse(released("PASSED","UNQUALIFIED"));
        assertFalse(released("RECHECK_REQUIRED","QUALIFIED"));
        assertFalse(released("CLOSED","UNQUALIFIED"));
        assertFalse(released("PASSED",null));
    }
    @Test void existingExplicitAcceptanceDecisionsRemainRecognized() {
        assertTrue(released("PASSED","QUALIFIED"));
        assertTrue(released("PASSED","CONCESSION"));
    }
    @Test void batchSizeCannotBeInferredFromSamplesOrFromAnUnresolvedCount() {
        assertEquals(0,MesWorkflowService.authorizedUnits("PASSED","QUALIFIED",0,5,5,0));
        assertEquals(0,MesWorkflowService.authorizedUnits("PASSED","QUALIFIED",100,5,3,1));
        assertEquals(0,MesWorkflowService.authorizedUnits("FAILED","UNQUALIFIED",100,5,4,1));
        assertEquals(100,MesWorkflowService.authorizedUnits("PASSED","QUALIFIED",100,5,5,0));
    }
}
