package com.upc.computer.service;

import com.upc.computer.modules.planning.OrderLineAllocationGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.upc.computer.mapper.*;
import com.upc.computer.common.BusinessException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlanningOrderLockProtocolTest {
    JdbcTemplate db;
    @BeforeEach void setup(){var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");db=spy(new JdbcTemplate(ds));db.execute("CREATE TABLE customer_order(order_id BIGINT PRIMARY KEY,order_no VARCHAR(80))");db.update("INSERT INTO customer_order VALUES(2,'CO-Z'),(9,'CO-A')");clearInvocations(db);}
    List<Object> parentKeys(){var keys=new ArrayList<Object>();mockingDetails(db).getInvocations().stream().filter(i->i.getMethod().getName().equals("queryForList")&&i.getArgument(0,String.class).contains("FOR UPDATE")).forEach(i->{for(int n=1;n<i.getArguments().length;n++){Object arg=i.getArguments()[n];if(arg instanceof Long||arg instanceof String)keys.add(arg);}});return keys;}
    @Test void reviewedOrderLocksUseNumericOwnerOrderDespiteReversedNames(){new CoreReviewVersions(db,new ObjectMapper()).lockOrders(List.of("CO-A","CO-Z"));assertThat(parentKeys()).containsExactly(2L,9L);}
    @Test void ordinaryAndCrudOrderLocksUseSameNumericOwnerOrder(){new OrderLineAllocationGuard(db).lockOrders(List.of("CO-A","CO-Z"));assertThat(parentKeys()).containsExactly(2L,9L);}
    @Test void portfolioLocksUseSameNumericOwnersBeforeStockAndPreview(){
        db.execute("CREATE TABLE inventory(inventory_id BIGINT)");
        var portfolio=spy(new ProductionPortfolioPlanner(mock(CustomerOrderMapper.class),mock(CustomerOrderItemMapper.class),mock(InventoryMapper.class),mock(BomMapper.class),mock(MaterialMapper.class),mock(ProductionPlanMapper.class),mock(MesPlannerSchedulingService.class),db));
        doThrow(new BusinessException(409,"after locks")).when(portfolio).preview(anyMap());
        assertThatThrownBy(()->portfolio.saveReviewed(Map.of("portfolioInputs",Map.of("orderIds","[\"CO-A\",\"CO-Z\"]")),"planner")).isInstanceOf(BusinessException.class).hasMessage("after locks");
        assertThat(parentKeys()).containsExactly(2L,9L);
    }
}
