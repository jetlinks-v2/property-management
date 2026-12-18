package org.jetlinks.pro.smartpark.repair.service;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.jetlinks.pro.smartpark.repair.api.RepairActionRequest;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairReviewEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairWorkflowRulesTest {
    private RepairOrderEntity order(int status){var order=new RepairOrderEntity();order.setStatus(status);order.setAssignedUserId("worker");return order;}
    private RepairReviewEntity review(String kind){var review=new RepairReviewEntity();review.setKind(kind);return review;}
    @Test void finishAndCallbackEnterArchiveAuditWhenLevelRequiresReview(){
        var order=order(1);order.setLevelAuditRequired(true);
        assertEquals(9,RepairFlowRules.nextStatus(order,"finish","worker",new RepairActionRequest(),false));
        assertEquals(8,RepairFlowRules.nextStatus(order,"finish","worker",new RepairActionRequest(),true));
        order.setStatus(8);
        assertEquals(9,RepairFlowRules.nextStatus(order,"callback","callback-role-user",new RepairActionRequest(),true));
    }
    @Test void rejectedArchiveReturnsToHandlingAndClearsFinishedTime(){
        var order=order(9);order.setFinishTime(1000L);order.setTimedOut(true);
        assertEquals(1,RepairWorkflowService.reviewResult(order,review("archive"),false));
        assertNull(order.getFinishTime());assertFalse(order.getTimedOut());
        assertEquals(5,RepairWorkflowService.reviewResult(order,review("archive"),true));
    }
    @Test void delayApprovalAloneChangesDeadline(){
        var order=order(1);order.setFinishDeadline(1000L);var review=review("delay");review.setDelayUntil(2000L);
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,false));assertEquals(1000L,order.getFinishDeadline());
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,true));assertEquals(2000L,order.getFinishDeadline());
    }
    @Test void abnormalClosureArchivesWhereasAbandonRemainsDistinct(){
        var order=order(1);assertEquals(5,RepairWorkflowService.reviewResult(order,review("close"),true));assertNotNull(order.getFinishTime());
        var abandon=review("abandon");abandon.setReason("重复报事");
        assertEquals(3,RepairWorkflowService.reviewResult(order,abandon,true));assertEquals("重复报事",order.getAbandonReason());
    }
    @Test void rejectedAbandonPreservesOriginalState(){
        for(int status:new int[]{0,1,6,7})assertEquals(status,RepairWorkflowService.reviewResult(order(status),review("abandon"),false));
    }
    @Test void downgradeApprovalUsesSubmittedLevelSnapshot(){
        var order=order(1);var review=review("levelChange");
        review.setTargetLevel(Map.of("id","normal","name","一般","coefficient",1,"auditRequired",false,"color","#333333"));
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,true));assertEquals("normal",order.getLevelId());
        assertEquals(1,order.getLevelCoefficient());assertFalse(order.getLevelAuditRequired());
        assertNull(order.getLevelSortIndex());
    }
    @Test void downgradeUsesConfiguredRankAndFlowReviewerForExistingOrders(){
        var context=new RepairContext("tenant","app","worker","员工");
        var order=order(1);order.setId("issue");order.setBusinessProjectId("project");
        order.setLevelId("urgent");order.setLevelCoefficient(1);order.setLevelSortIndex(1);
        var current=level("urgent",3,1);current.setEnabled(false);
        var target=level("normal",1,9);target.setEnabled(true);
        var configurations=mock(RepairConfigurationService.class);
        var query=mock(ReactiveQuery.class,RETURNS_SELF);
        doReturn(query).when(configurations).createQuery();
        when(query.fetch()).thenReturn(reactor.core.publisher.Flux.just(current,target));
        var directory=mock(RepairDirectory.class);
        when(directory.project("project")).thenReturn(Mono.just(new org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo()));
        var config=new RepairConfigurationManager(null,configurations,null,null,null,directory,null);
        var roles=mock(RepairRoleService.class);
        when(roles.assertAvailable("flow-reviewer","review",order,context)).thenReturn(Mono.empty());
        var reviews=mock(RepairReviewService.class);
        var pending=mock(ReactiveQuery.class,RETURNS_SELF);
        doReturn(pending).when(reviews).createQuery();
        when(pending.count()).thenReturn(Mono.just(0));
        when(reviews.insert(any(RepairReviewEntity.class))).thenReturn(Mono.just(1));
        var workflow=new RepairWorkflowService(reviews,roles,config);
        var input=new RepairActionRequest();input.setLevelId("normal");

        StepVerifier.create(workflow.prepare(order,context,"changeLevel",input,
            Map.of("levelChangeRoleId","flow-reviewer","closeRoleId","other-role"),1)).expectNext(1).verifyComplete();

        var inserted=ArgumentCaptor.forClass(RepairReviewEntity.class);
        verify(roles).assertAvailable("flow-reviewer","review",order,context);
        verify(reviews).insert(inserted.capture());
        var review=inserted.getValue();
        assertEquals(List.of("levelChange","flow-reviewer",1),List.of(review.getKind(),review.getRoleId(),review.getTargetLevel().get("sortIndex")));
        assertEquals("urgent",order.getLevelId());
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,false));
        assertEquals("urgent",order.getLevelId());
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,true));
        assertEquals("normal",order.getLevelId());
        assertEquals(1,order.getLevelSortIndex());
    }
    @Test void upgradeUsesRankAndAppliesWithoutCreatingReview(){
        var context=new RepairContext("tenant","app","worker","员工");
        var order=order(1);order.setBusinessProjectId("project");
        RepairWorkflowService.applyLevel(order,level("normal",1,9));
        var config=mock(RepairConfigurationManager.class);
        when(config.levelChange(order,"urgent",context)).thenReturn(Mono.just(
            new RepairConfigurationManager.LevelChange(level("urgent",3,1),1)));
        var roles=mock(RepairRoleService.class);
        var reviews=mock(RepairReviewService.class);
        var workflow=new RepairWorkflowService(reviews,roles,config);
        var input=new RepairActionRequest();input.setLevelId("urgent");

        StepVerifier.create(workflow.prepare(order,context,"changeLevel",input,Map.of(),1)).expectNext(1).verifyComplete();
        assertEquals("urgent",order.getLevelId());
        assertEquals(3,order.getLevelSortIndex());
        verifyNoInteractions(roles,reviews);
    }
    @Test void firstFollowDowngradeFromReportedUrgencyStartsHandlingAndKeepsLevelPendingApproval(){
        var context=new RepairContext("tenant","app","worker","员工");
        var order=order(7);order.setId("issue");order.setBusinessProjectId("project");order.setUrgency(2);
        var target=level("normal",1,9);target.setEnabled(true);
        var configurations=mock(RepairConfigurationService.class);
        var query=mock(ReactiveQuery.class,RETURNS_SELF);
        doReturn(query).when(configurations).createQuery();
        when(query.fetch()).thenReturn(reactor.core.publisher.Flux.just(target));
        var directory=mock(RepairDirectory.class);
        when(directory.project("project")).thenReturn(Mono.just(new org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo()));
        var config=new RepairConfigurationManager(null,configurations,null,null,null,directory,null);
        var roles=mock(RepairRoleService.class);
        when(roles.assertAvailable("reviewer","review",order,context)).thenReturn(Mono.empty());
        var reviews=mock(RepairReviewService.class);
        var pending=mock(ReactiveQuery.class,RETURNS_SELF);
        doReturn(pending).when(reviews).createQuery();
        when(pending.count()).thenReturn(Mono.just(0));
        when(reviews.insert(any(RepairReviewEntity.class))).thenReturn(Mono.just(1));
        var workflow=new RepairWorkflowService(reviews,roles,config);
        var input=new RepairActionRequest();input.setLevelId("normal");input.setDescription("已到场");input.setAttachmentIds(List.of("arrival"));
        var flow=Map.<String,Object>of("levelChangeRoleId","reviewer");

        int next=RepairFlowRules.nextStatus(order,"follow",context.userId(),input,false);
        StepVerifier.create(workflow.prepare(order,context,"follow",input,flow,next)).expectNext(1).verifyComplete();
        order.setStatus(next);
        var inserted=ArgumentCaptor.forClass(RepairReviewEntity.class);
        verify(reviews).insert(inserted.capture());
        var review=inserted.getValue();
        assertEquals("levelChange",review.getKind());
        assertEquals("reviewer",review.getRoleId());
        assertEquals("normal",review.getTargetLevel().get("id"));
        assertEquals("申请将报事等级调整为normal",review.getReason());
        assertEquals(2,order.getUrgency());
        assertNull(order.getLevelId());
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,false));
        assertNull(order.getLevelId());
        assertEquals(1,RepairWorkflowService.reviewResult(order,review,true));
        assertEquals("normal",order.getLevelId());
    }
    @Test void firstFollowAtSameLevelRecordsNoReview(){
        var context=new RepairContext("tenant","app","worker","员工");
        var order=order(7);
        var current=level("urgent",2,2);
        RepairWorkflowService.applyLevel(order,current);
        var config=mock(RepairConfigurationManager.class);
        when(config.levelChange(order,"urgent",context)).thenReturn(Mono.just(new RepairConfigurationManager.LevelChange(current,2)));
        var roles=mock(RepairRoleService.class);
        var reviews=mock(RepairReviewService.class);
        var input=new RepairActionRequest();input.setLevelId("urgent");input.setDescription("已到场");input.setAttachmentIds(List.of("arrival"));

        StepVerifier.create(new RepairWorkflowService(reviews,roles,config)
            .prepare(order,context,"follow",input,Map.of(),1)).expectNext(1).verifyComplete();
        assertEquals("urgent",order.getLevelId());
        verifyNoInteractions(roles,reviews);
    }
    @Test void pendingDowngradeBlocksCompletion(){
        var order=order(1);order.setId("issue");
        var reviews=mock(RepairReviewService.class);
        var query=mock(ReactiveQuery.class,RETURNS_SELF);
        doReturn(query).when(reviews).createQuery();
        when(query.count()).thenReturn(Mono.just(1));
        var workflow=new RepairWorkflowService(reviews,null,null);
        StepVerifier.create(workflow.guard(order,"finish"))
            .expectErrorMessage("error.repair.review_pending").verify();
        verify(query).and(any(org.hswebframework.ezorm.core.StaticMethodReferenceColumn.class),eq("levelChange"));
    }
    private RepairConfigurationEntity level(String id,int rank,int coefficient){
        var level=new RepairConfigurationEntity(); level.setId(id);level.setName(id);
        level.setKind("level");level.setBusinessProjectId("project");
        level.setExtension("tenantId","tenant");
        level.setSortIndex(rank);level.setConfiguration(Map.of("coefficient",coefficient));
        return level;
    }
    @Test void transferRequiresDifferentRecipientAndPostAcceptStateIsPreserved(){
        var input=new RepairActionRequest();input.setAssignedUserId("another-worker");
        assertEquals(6,RepairFlowRules.nextStatus(order(7),"transfer","dispatcher",input,false));
        input.setAssignedUserId("worker");assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order(1),"transfer","worker",input,false));
    }
    @Test void employeeEvaluationIsLimitedToFinishedStatesAndCannotRepeat(){
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order(1),"evaluate","staff",new RepairActionRequest(),false));
        var order=order(5);assertEquals(5,RepairFlowRules.nextStatus(order,"evaluate","staff",new RepairActionRequest(),false));
        order.setStaffEvaluated(true);assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"evaluate","staff",new RepairActionRequest(),false));
        assertNull(order.getOwnerEvaluated());
    }
}
