package com.devicelens.intelligence;

import com.devicelens.intelligence.reports.ReportCatalog;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class ReportsUnitTest {

    static Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = Class.forName("com.devicelens.intelligence.reports.ReportService").getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    @Test
    void everyReportBuildsSqlWithFiltersQuoted() {
        ReportCatalog.Params p = new ReportCatalog.Params("lab", 7, 50, "00f1100001", "O'Neil", "SMARTPHONE", 30);
        assertThat(ReportCatalog.ALL).hasSizeGreaterThanOrEqualTo(31);
        ReportCatalog.ALL.values().forEach(r -> {
            String sql = r.sql().apply(p);
            assertThat(sql).as(r.id()).startsWith(sql.startsWith("WITH") ? "WITH" : "SELECT");
            assertThat(sql.chars().filter(c -> c == '(').count()).as(r.id() + " parentheses").isEqualTo(sql.chars().filter(c -> c == ')').count());
            assertThat(sql).doesNotContain("O'Neil'");
            r.columns().forEach(c -> assertThat(c.label()).isNotBlank());
        });
    }

    @Test
    void chartsOnlyReferToDeclaredColumns() {
        ReportCatalog.ALL.values().stream().filter(r -> !r.columns().isEmpty()).forEach(r -> {
            var keys = r.columns().stream().map(ReportCatalog.Column::key).toList();
            assertThat(keys).as(r.id() + " column keys").doesNotHaveDuplicates();
            if (r.chart() != null && !"none".equals(r.chart().type())) {
                assertThat(keys).as(r.id() + " chart x").contains(r.chart().x());
                assertThat(keys).as(r.id() + " chart y").containsAll(r.chart().y());
            }
        });
    }

    @Test
    void schedulesLandOnTheNextSlot() throws Exception {
        LocalDateTime mon10 = LocalDateTime.of(2026, 11, 16, 10, 0);   // a Monday
        Class<?>[] t = {String.class, int.class, LocalDateTime.class};
        assertThat(call("next", t, "DAILY", 6, mon10)).isEqualTo(LocalDateTime.of(2026, 11, 17, 6, 0));
        assertThat(call("next", t, "DAILY", 12, mon10)).isEqualTo(LocalDateTime.of(2026, 11, 16, 12, 0));
        assertThat(call("next", t, "WEEKLY", 6, mon10)).isEqualTo(LocalDateTime.of(2026, 11, 23, 6, 0));
        assertThat(call("next", t, "MONTHLY", 6, mon10)).isEqualTo(LocalDateTime.of(2026, 12, 1, 6, 0));
    }

    @Test
    void csvCellsCannotBecomeFormulas() throws Exception {
        Class<?>[] t = {String.class};
        assertThat(call("esc", t, "=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(call("esc", t, "-12.5")).isEqualTo("-12.5");
        assertThat(call("esc", t, "@cmd")).isEqualTo("'@cmd");
        assertThat(call("esc", t, "a,b")).isEqualTo("\"a,b\"");
    }
}
