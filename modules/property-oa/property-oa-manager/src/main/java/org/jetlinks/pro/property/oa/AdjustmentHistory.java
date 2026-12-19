package org.jetlinks.pro.property.oa;

import java.util.*;
import reactor.core.publisher.Mono;
import static org.jetlinks.pro.property.oa.Office.*;

final class AdjustmentHistory {
    private AdjustmentHistory() {}

    static AdjustmentInfo snapshot(Staff person, String operator, Ticket approval, String reason) {
        return new AdjustmentInfo(person == null ? null : person.name(),person == null ? null : person.code(),
            person == null ? null : person.department(),person == null ? null : person.job(),
            operator,approval == null ? null : approval.number(),approval == null ? reason : approval.note());
    }

    static Mono<List<Adjustment>> list(OfficeStore store, OfficeAccess.Context context, String project) {
        var scope = context.scope();
        return store.list(scope,"change",Change.class)
            .filter(c -> "adjust".equals(c.action()) && project.equals(c.project()))
            .sort(Comparator.comparingLong(Change::at).reversed()).collectList().flatMap(rows -> {
                if (rows.stream().allMatch(c -> c.adjustment() != null))
                    return Mono.just(rows.stream().map(c -> row(c,c.adjustment())).toList());
                // 旧记录只有操作人 ID 和备注。按账号关联本小区已有姓名，审批来源需核实终审单。
                return Mono.zip(store.list(scope,"staff",Staff.class).filter(e -> e.projects().contains(project))
                        .collectMap(Staff::id),
                    store.list(scope,"ticket",Ticket.class).filter(t -> project.equals(t.project())
                        && "shift".equals(t.flow().kind()) && "approved".equals(t.status())).collectMap(Ticket::number))
                    .map(data -> {
                        var people = data.getT1();
                        var operators = new HashMap<String,String>();
                        people.values().forEach(e -> { if (present(e.userId())) operators.put(e.userId(),e.name()); });
                        for (var c : rows) {
                            if (c.adjustment() != null && present(c.adjustment().operator()))
                                operators.putIfAbsent(c.user(),c.adjustment().operator());
                        }
                        String current = context.actor().auth().getUser().getName();
                        if (present(current)) operators.put(context.actor().user(),current);
                        return rows.stream().map(c -> {
                            if (c.adjustment() != null) return row(c,c.adjustment());
                            var ticket = data.getT2().get(c.note());
                            if (ticket != null && (!c.employee().equals(ticket.employee())
                                || !c.day().equals(ticket.values().get("day")))) ticket = null;
                            return row(c,snapshot(people.get(c.employee()),operators.get(c.user()),ticket,c.note()));
                        }).toList();
                    });
            });
    }
    private static Adjustment row(Change change, AdjustmentInfo info) {
        return new Adjustment(change.id(),change.day(),change.before(),change.after(),change.at(),info);
    }
}
