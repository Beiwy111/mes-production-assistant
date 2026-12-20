package com.upc.computer.service;

import com.upc.computer.entity.AfterSalesCase;
import com.upc.computer.entity.CustomerOrder;
import com.upc.computer.entity.DeliveryOrder;
import com.upc.computer.entity.Role;
import com.upc.computer.entity.User;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户主数据：从在用客户档案和业务单据合并，供快照与下单共用。
 */
public final class CustomerCatalog {

    private CustomerCatalog() {
    }

    public static List<Map<String, Object>> buildList(
            List<User> users, List<Role> roles,
            List<CustomerOrder> orders,
            List<DeliveryOrder> deliveries,
            List<AfterSalesCase> afterSalesCases) {
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        int nextId = 1;
        var customerRoles = roles.stream()
                .filter(r -> "CUSTOMER".equalsIgnoreCase(r.getRoleCode()) && Integer.valueOf(1).equals(r.getStatus()))
                .map(Role::getRoleId).toList();
        for (User user : users) {
            if (Integer.valueOf(1).equals(user.getStatus()) && customerRoles.contains(user.getRoleId())) {
                nextId = merge(byName, user.getCustomerName(), user.getRealName(), user.getPhone(), nextId);
            }
        }
        if (orders != null) {
            for (CustomerOrder o : orders) {
                nextId = merge(byName, o.getCustomerName(), o.getCustomerContact(), o.getCustomerPhone(), nextId);
            }
        }
        if (deliveries != null) {
            for (DeliveryOrder d : deliveries) {
                nextId = merge(byName, d.getCustomerName(), d.getReceiverName(), d.getReceiverPhone(), nextId);
            }
        }
        if (afterSalesCases != null) {
            for (AfterSalesCase a : afterSalesCases) {
                nextId = merge(byName, a.getCustomerName(), a.getContactName(), a.getContactPhone(), nextId);
            }
        }
        return new ArrayList<>(byName.values());
    }

    public static String resolveName(
            int customerId,
            List<User> users, List<Role> roles,
            List<CustomerOrder> orders,
            List<DeliveryOrder> deliveries,
            List<AfterSalesCase> afterSalesCases) {
        if (customerId <= 0) {
            return "";
        }
        for (Map<String, Object> c : buildList(users, roles, orders, deliveries, afterSalesCases)) {
            if (customerId == toInt(c.get("id"))) {
                return String.valueOf(c.get("name"));
            }
        }
        return "";
    }

    private static int merge(
            Map<String, Map<String, Object>> byName,
            String name,
            String contact,
            String phone,
            int nextId) {
        if (name == null || name.isBlank()) {
            return nextId;
        }
        name = name.trim();
        Map<String, Object> existing = byName.get(name);
        if (existing != null) {
            if (isBlank(existing.get("contact")) && !isBlank(contact)) {
                existing.put("contact", contact);
            }
            if (isBlank(existing.get("phone")) && !isBlank(phone) && contact != null && contact.equals(existing.get("contact"))) {
                existing.put("phone", phone);
            }
            return nextId;
        }
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("id", nextId);
        c.put("name", name);
        c.put("contact", contact != null ? contact : "");
        c.put("phone", phone != null ? phone : "");
        byName.put(name, c);
        return nextId + 1;
    }

    private static boolean isBlank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static int toInt(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
