package org.jetlinks.pro.property.oa;

import java.math.BigDecimal;
import java.util.*;
import static org.jetlinks.pro.property.oa.Office.*;

/** 发布时校验表单引用，提交时将角色和分支固化为具体账号。 */
final class Workflows {
    private Workflows() {}
    static final Set<String> BILLS = Set.of("purchase", "in", "dispatch", "out");
    private static Field field(String key, String name, String type) {
        return new Field(key, name, type, "");
    }
    private static Flow preset(String kind, String name, String category, String role, Field... fields) {
        return new Flow(kind, name, category, kind, List.of(), List.of(fields),
            List.of(new Node("approve", "role:" + role, null, null, null)), 1, 0);
    }
    static List<Flow> presets() {
        var flows = new ArrayList<>(List.of(
            preset("leave","请假申请","考勤","直属主管",
                new Field("type","请假类型","select","事假,病假,年假,调休"),
                field("start","开始时间","datetime"), field("end","结束时间","datetime"),
                field("hours","时长（小时）","number")),
            preset("correct","补卡申请","考勤","直属主管",field("day","排班日期","date"),
                new Field("side","补卡方向","select","上班,下班"),field("at","补卡时间","datetime")),
            preset("shift","调班申请","考勤","直属主管",field("day","排班日期","date"),field("shift","目标班次","shift")),
            preset("confirm","转正申请","人事","人事专员",field("effective","生效日期","date")),
            preset("depart","离职申请","人事","人事专员",field("effective","生效日期","date"))));
        Map.of("purchase","物资采购","in","物资入库","dispatch","物资出库","out","物资领用")
            .forEach((kind,name) -> flows.add(preset(kind,name,"仓库","purchase".equals(kind) ? "项目经理" : "仓库主管",
                field("quantity","数量","number"), field("amount","金额（元）","number"))));
        return flows;
    }
    static BigDecimal number(String value) {
        try { return new BigDecimal(text(value)); }
        catch (NumberFormatException ex) { throw error("field"); }
    }
    static Flow publish(Flow draft, List<Flow> latest) {
        String name = text(draft.name());
        require(!Set.of("入职","入职申请").contains(name) && latest.stream()
            .noneMatch(t -> t.name().equals(name) && !t.id().equals(draft.id())), "duplicate");
        var previous = latest.stream().filter(t -> t.id().equals(draft.id())).findFirst().orElse(null);
        require(previous == null ? !present(draft.id()) && draft.version() == 0 :
            previous.version() == draft.version(), "stale");
        String kind = previous == null ? "custom" : previous.kind();
        String category = draft.category() == null ? "" : draft.category().strip();
        require(!category.isEmpty() && category.length() <= 14 && !"全部".equals(category), "category");
        // 分类可由多个模板共用。预置模板的类型及分类由已发布版本决定。
        require("custom".equals(kind) || previous.category().equals(category), "preset_category");
        require(draft.fields() != null && draft.fields().size() <= 60 && draft.nodes() != null
            && !draft.nodes().isEmpty() && draft.nodes().size() <= 40 && !"cc".equals(draft.nodes().get(0).kind()), "flow");
        var keys = new HashSet<String>();
        var numeric = new HashSet<String>();
        for (var field : draft.fields()) {
            text(field.name());
            require(text(field.key()).matches("[a-zA-Z][a-zA-Z0-9_]*") && keys.add(field.key())
                && Set.of("text","textarea","number","date","datetime","select","shift").contains(field.type()),"field");
            if ("number".equals(field.type())) numeric.add(field.key());
            if ("select".equals(field.type())) text(field.options());
        }
        presets().stream().filter(p -> p.kind().equals(kind)).flatMap(p -> p.fields().stream())
            .forEach(f -> require(draft.fields().stream().anyMatch(d -> d.key().equals(f.key())
                && d.type().equals(f.type()) && (!"side".equals(f.key()) || f.options().equals(d.options()))), "field"));
        for (var node : draft.nodes()) {
            text(node.target());
            require(Set.of("approve","branch","cc").contains(node.kind()),"flow");
            if ("branch".equals(node.kind())) {
                require(numeric.contains(node.field()),"field");
                number(node.limit());
                text(node.other());
            }
        }
        return new Flow(previous == null ? id() : previous.id(), name, category, kind,
            draft.projects(), draft.fields(), draft.nodes(), draft.version()+1, System.currentTimeMillis());
    }
    static List<Step> route(Flow flow, Map<String,String> values, List<Staff> employees, String project) {
        for (var f : flow.fields()) {
            String value = values.get(f.key());
            require(present(value) && value.length() <= 2000,"field");
            switch (f.type()) {
                case "number" -> number(value);
                case "date" -> date(value);
                case "datetime" -> time(value);
                case "select" -> require(Arrays.asList(f.options().split("[,，]")).contains(value),"field");
            }
        }
        return flow.nodes().stream().map(n -> {
            String target = "branch".equals(n.kind()) && number(values.get(n.field())).compareTo(number(n.limit())) > 0
                ? n.other() : n.target();
            var matches = employees.stream().filter(e -> e.active(today()) && e.projects().contains(project)
                && present(e.userId()) && (target.startsWith("role:") ? target.substring(5).equals(e.job())
                : target.equals(e.id()))).toList();
            require(matches.size() == 1, "assignee");
            var chosen = matches.get(0);
            return new Step(n.kind(), chosen.userId(), chosen.name());
        }).toList();
    }
    static Ticket advance(Ticket t, Action action, String user) {
        require(t.pending() && t.step() == action.step(), "stale");
        var history = new ArrayList<>(t.history());
        var status = action.decision();
        int step = t.step();
        if ("revoked".equals(status)) {
            require(t.applicant().equals(user), "actor");
        } else {
            require(t.assigned(user) && Set.of("approved","rejected").contains(status), "actor");
            if ("rejected".equals(status)) require(present(action.note()),"required");
        }
        history.add(new Log(user,status,action.note(),System.currentTimeMillis()));
        if ("approved".equals(status)) {
            step++;
            while (step < t.route().size() && "cc".equals(t.route().get(step).kind())) {
                history.add(new Log(t.route().get(step++).userId(),"cc","",System.currentTimeMillis()));
            }
            if (step < t.route().size()) status = "pending";
        }
        return new Ticket(t.id(), t.number(), t.project(), t.employee(), t.applicant(), t.name(), t.flow(),
            t.values(), t.note(), t.reference(), t.route(), step, status, history, t.created());
    }
}
