package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.smartpark.repair.api.RepairActionRequest;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RepairCommerceRulesTest {
    private RepairOrderEntity order() {
        var order=new RepairOrderEntity();order.setStatus(1);order.setAssignedUserId("worker");return order;
    }
    @Test void paidWorkCannotFinishBeforeRecordedSignature() {
        var order=order();order.setPaid(true);
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"finish","worker",new RepairActionRequest(),false));
        order.setSigned(true);assertEquals(5,RepairFlowRules.nextStatus(order,"finish","worker",new RepairActionRequest(),false));
    }
    @Test void quoteAndSignatureHaveDistinctGates() {
        var order=order();order.setPaid(true);
        assertEquals(1,RepairFlowRules.nextStatus(order,"quote","worker",new RepairActionRequest(),false));
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"sign","registrar",new RepairActionRequest(),false));
        order.setSignatureRequested(true);
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"quote","worker",new RepairActionRequest(),false));
        assertEquals(1,RepairFlowRules.nextStatus(order,"sign","registrar",new RepairActionRequest(),false));
        order.setSigned(true);assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"sign","registrar",new RepairActionRequest(),false));
    }
    @Test void commissionPreservesLegacyRateRoundingWithoutPrematureCentRounding() {
        var rates=Map.of("person",new BigDecimal("33.335"),"provider",new BigDecimal("33.33"),"property",new BigDecimal("33.335"));
        Map<String,Object> configuration=Map.of("materialVo",rates,"artificialVo",rates);
        RepairCommerceService.validateCommission(configuration);
        var order=order();var input=new RepairActionRequest();input.setMaterialAmount(new BigDecimal("0.01"));input.setArtificialAmount(new BigDecimal("0.02"));
        RepairCommerceService.applyQuote(order,input,configuration);
        assertEquals(0,new BigDecimal("0.03").compareTo(order.getTotalAmount()));
        assertEquals(0,new BigDecimal("0.010002").compareTo(order.getPersonAmount()));
        assertFalse(order.getSigned());assertTrue(order.getSignatureRequested());
    }
    @Test void disabledOrAbsentCommissionHasZeroAllocations() {
        assertEquals(0,BigDecimal.ZERO.compareTo(RepairCommerceService.commission(BigDecimal.TEN,BigDecimal.ONE,Map.of(),"person")));
    }
    @Test void invalidCommissionIsRejectedBeforeSave() {
        assertThrows(BusinessException.class,()->RepairCommerceService.validateCommission(Map.of()));
        var excess=Map.of("person",60,"provider",30,"property",20);
        assertThrows(BusinessException.class,()->RepairCommerceService.validateCommission(Map.of("materialVo",excess,"artificialVo",excess)));
    }
    @Test void ownerAndEmployeeEvaluationsAreIndependent() {
        var order=order();order.setStatus(5);order.setStaffEvaluated(true);
        assertEquals(5,RepairFlowRules.nextStatus(order,"ownerEvaluate","registrar",new RepairActionRequest(),false));
        order.setOwnerEvaluated(true);assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"ownerEvaluate","registrar",new RepairActionRequest(),false));
    }

    @Test void cashRequiresSignedExactPositiveAmountAndCannotBeRecordedTwice() {
        var order=new RepairOrderEntity();order.setStatus(5);order.setPaid(true);order.setTotalAmount(new BigDecimal("18.50"));
        var input=new RepairActionRequest();input.setCashAmount(new BigDecimal("18.50"));
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"collectCash","staff",input,false));
        order.setSigned(true);
        for(String amount:java.util.List.of("0","-1","18.49","18.51")) {
            input.setCashAmount(new BigDecimal(amount));
            assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"collectCash","staff",input,false));
        }
        input.setCashAmount(new BigDecimal("18.5"));
        assertEquals(5,RepairFlowRules.nextStatus(order,"collectCash","staff",input,false));
        order.setCashTime(9L);
        assertThrows(BusinessException.class,()->RepairFlowRules.nextStatus(order,"collectCash","staff",input,false));
    }

    @Test void priceIsValidatedAndCopiedFromServerOnly() {
        var price=new org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity();
        price.setKind("repairPrice");price.setName("换锁");
        price.setConfiguration(Map.of("unit","次","repairKind","门锁","materialAmount",25,"artificialAmount",10));
        RepairConfigurationRules.validate(price);
        var order=new RepairOrderEntity();var input=new RepairActionRequest();
        input.setMaterialAmount(BigDecimal.ZERO);input.setArtificialAmount(BigDecimal.TEN);
        assertThrows(BusinessException.class,()->RepairCommerceService.applyPrice(order,input,price));
        input.setMaterialAmount(new BigDecimal("25.00"));RepairCommerceService.applyPrice(order,input,price);
        price.setName("新名称");assertEquals("换锁",order.getRepairItemName());assertEquals("次",order.getRepairUnit());
        for(Object value:java.util.List.of(-1,0.001,"100",100000000))assertThrows(BusinessException.class,()->RepairConfigurationRules.price(value));
    }
}
