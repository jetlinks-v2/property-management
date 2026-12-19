package org.jetlinks.pro.property.base.service;

import static org.jetlinks.pro.property.base.excel.ArchiveExcel.*;

import org.jetlinks.pro.property.base.customer.CustomerRequests;
import org.jetlinks.pro.property.base.service.PropertyHouseService.HouseView;

import java.util.*;
import java.util.stream.Collectors;

/** 模板和导入共用显示名称与业务值，车位按最近的上级车场分组。 */
final class CustomerImportOptions {
    private final Map<String, Map<String, Object>> choices = new LinkedHashMap<>();
    private final Map<String, List<HouseView>> garages = new TreeMap<>();
    private final Map<String, Map<String, List<HouseView>>> slots = new HashMap<>();

    CustomerImportOptions(String type, List<HouseView> spaces) {
        boolean person = "person".equals(type);
        if (person) {
            choice("gender", "男", "male", "女", "female");
            choice("customerStatus", "正常", "normal", "已迁出", "moved", "停用", "inactive");
            choice("resident", "是", true, "否", false);
            indexParking(spaces);
        } else {
            choice("customerStatus", "在营", "operating", "退租", "terminated", "已迁出", "moved");
        }
        choice("ownerVerification", "已认证", "verified", "未绑定", "unbound");
        choice("invoiceType", "电子普票", "electronic", "增值税专票", "special", "无需开票", "none");
        choice("primaryPayer", "是", true, "否", false);
    }

    private void choice(String key, Object... pairs) {
        var values = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) values.put((String) pairs[i], pairs[i + 1]);
        choices.put(key, values);
    }

    private void indexParking(List<HouseView> spaces) {
        var nodes = new HashMap<String, HouseView>();
        for (var node : spaces) {
            if (node.getSpaceId() == null) continue;
            nodes.put(node.getSpaceId(), node);
            if ("space-parking-area".equals(node.getSpaceKind())) {
                String label = node.getFullName() == null ? node.getName() : node.getFullName();
                garages.computeIfAbsent(label.trim(), k -> new ArrayList<>()).add(node);
                slots.put(node.getSpaceId(), new TreeMap<>());
            }
        }
        for (var node : spaces) {
            if (!"space-parking-space".equals(node.getSpaceKind())) continue;
            var path = new ArrayDeque<String>();
            var seen = new HashSet<String>();
            var current = node;
            while (current != null && seen.add(current.getSpaceId())) {
                var group = slots.get(current.getSpaceId());
                if (group != null) {
                    group.computeIfAbsent(String.join(" / ", path), k -> new ArrayList<>()).add(node);
                    break;
                }
                path.addFirst(current.getName().trim());
                current = nodes.get(current.getParentId());
            }
        }
    }

    void addOptions(Map<String, List<String>> options) {
        choices.forEach((field, values) -> options.put(field, List.copyOf(values.keySet())));
        if (!choices.containsKey("gender")) return;
        var labels = garages.keySet().stream().filter(k -> garages.get(k).size() == 1).toList();
        options.put("parkingArea", labels);
        options.put("_parking_0", List.of());
        int index = 0;
        for (var label : labels) {
            var group = slots.get(garages.get(label).get(0).getSpaceId());
            options.put("_parking_" + (++index),
                    group.keySet().stream().filter(k -> group.get(k).size() == 1).toList());
        }
    }

    void convert(Map<String, Object> row, int line) {
        choices.forEach((field, values) -> {
            if (!row.containsKey(field)) return;
            var value = values.get(row.get(field));
            if (value == null) throw cell(line, field);
            row.put(field, value);
        });
        if (row.containsKey("parkingArea") || row.containsKey("parkingSpace")) {
            var garage = ArchiveImportMatcher.unique(garages, row, line, "parkingArea");
            var slot = ArchiveImportMatcher.unique(slots.get(garage.getSpaceId()), row, line, "parkingSpace");
            row.put("parkingAreaId", garage.getSpaceId());
            row.put("parkingSpaceId", slot.getSpaceId());
        }
        date(row, "company".equals(row.get("customerType")) ? "entryDate" : "moveInDate", line, true);
        for (var key : List.of("birthDate", "leaseStart", "leaseEnd")) {
            if (row.containsKey(key)) date(row, key, line, true);
        }
        if ("company".equals(row.get("customerType"))) text(row, "companyTelephone", line, true);
        rename(row, "companyTelephone", "telephone");
        rename(row, "companyEmergencyPhone", "emergencyPhone");
        rename(row, "emergencyPerson", "emergencyName");
        rename(row, "businessAddress", "address");
        rename(row, "companyInvoiceTitle", "invoiceTitle");
        rename(row, "entryDate", "moveInDate");
        rename(row, "personalPlates", "plateNumbers");
        if (row.containsKey("plateNumbers")) {
            var plates = Arrays.stream(row.get("plateNumbers").toString().split("[,，]"))
                    .map(String::trim).filter(s -> !s.isEmpty()).map(s -> s.toUpperCase(Locale.ROOT))
                    .distinct().collect(Collectors.joining(","));
            if (plates.isEmpty()) throw cell(line, row.containsKey("personName") ? "personalPlates" : "plateNumbers");
            row.put("plateNumbers", plates);
        }
    }

    static CustomerRequests.Account account(Map<String, Object> row, int line) {
        boolean company = "company".equals(row.get("customerType"));
        if (company) text(row, "contactName", line, true);
        String phone = text(row, company ? "contactMobile" : "telephone", line, true);
        var account = new CustomerRequests.Account();
        account.setUsername(Objects.requireNonNullElse(text(row, "loginName", line, false), phone));
        String password = text(row, "initialPassword", line, true);
        if (!password.equals(text(row, "confirmPassword", line, true))) {
            String key = "error.property_excel_password_mismatch";
            throw new org.hswebframework.web.exception.BusinessException.NoStackTrace(key, key, 400, line);
        }
        account.setPassword(password);
        return account;
    }

    private static void rename(Map<String, Object> row, String from, String to) {
        if (row.containsKey(from)) row.put(to, row.remove(from));
    }
}
