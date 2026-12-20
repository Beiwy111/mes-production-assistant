package com.upc.computer.service;

import com.upc.computer.entity.CustomerOrder;
import com.upc.computer.entity.Role;
import com.upc.computer.entity.User;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CustomerCatalogTest {
    @Test void emptyDatabaseHasNoCustomers() {
        assertTrue(CustomerCatalog.buildList(List.of(), List.of(), List.of(), List.of(), List.of()).isEmpty());
    }

    @Test void usesActiveCustomerProfileAndFillsMissingFieldsFromOrders() {
        Role role = new Role();
        role.setRoleId(9L);
        role.setRoleCode("CUSTOMER");
        role.setStatus(1);
        User profile = new User();
        profile.setRoleId(9L);
        profile.setStatus(1);
        profile.setCustomerName(" 云屏数字 ");
        profile.setRealName("林清远");
        User staff = new User();
        staff.setRoleId(1L);
        staff.setStatus(1);
        staff.setCustomerName("内部部门");
        CustomerOrder order = new CustomerOrder();
        order.setCustomerName("云屏数字");
        order.setCustomerContact("前任联系人");
        order.setCustomerPhone("010-00000000");
        var users = List.of(staff, profile);
        var customers = CustomerCatalog.buildList(users, List.of(role), List.of(order), List.of(), List.of());
        assertEquals(1, customers.size());
        var row = customers.get(0);
        assertEquals("林清远", row.get("contact"));
        assertEquals("", row.get("phone"));
        order.setCustomerContact(profile.getRealName());
        var matching = CustomerCatalog.buildList(users, List.of(role), List.of(order), List.of(), List.of());
        assertEquals(order.getCustomerPhone(), matching.get(0).get("phone"));
        assertEquals("云屏数字", CustomerCatalog.resolveName((int)row.get("id"), users, List.of(role),
                List.of(order), List.of(), List.of()));
        profile.setStatus(0);
        assertTrue(CustomerCatalog.buildList(users, List.of(role), List.of(), List.of(), List.of()).isEmpty());
    }
}
