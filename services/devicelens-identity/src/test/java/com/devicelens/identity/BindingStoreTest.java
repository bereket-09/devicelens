package com.devicelens.identity;

import com.devicelens.identity.store.BindingStore;
import com.devicelens.identity.vault.TokenVault;
import com.devicelens.proto.v1.Binding;
import com.devicelens.proto.v1.BindingSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class BindingStoreTest {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    static JdbcTemplate jdbc;
    static BindingStore store;
    static IdentityProperties props = new IdentityProperties(30, Map.of("campaigns", 30), 60, "test-key",
            new IdentityProperties.Lookup(false, "SLH", "", 10, 0, 0, List.of("00101"), 7, 30, 2000));

    static final long DAY = 86_400_000L;
    static final long T0 = System.currentTimeMillis() - 100 * DAY;

    @BeforeAll
    static void init() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(pg.getJdbcUrl());
        ds.setUser(pg.getUsername());
        ds.setPassword(pg.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        store = new BindingStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)), new ObjectMapper(), props,
                new SimpleMeterRegistry());
    }

    static Binding b(String imsi, String msisdn, long from, long confirmed, String src, String iccid) {
        return Binding.newBuilder().setTenant("t").setImsi(imsi).setMsisdn(msisdn).setIccid(iccid).setValidFromMs(from)
                .setFirstSeenMs(from).setLastConfirmedMs(confirmed)
                .addSources(BindingSource.newBuilder().setKind(src).setCount(1).setLastMs(confirmed)).build();
    }

    @Test
    void refreshKeepsOnePeriodAndMergesSources() {
        long now = System.currentTimeMillis();
        store.apply(List.of(b("001010000000001", "999911000001", now - 2 * DAY, now - 2 * DAY, "S6A_ULA", ""),
                b("001010000000001", "999911000001", now - 2 * DAY, now, "MAP_SRI_SM", ""),
                b("001010000000001", "999911000001", now - 2 * DAY, now, "MAP_SRI_SM", "")));
        var h = store.history("t", "IMSI", "001010000000001", 10);
        assertThat(h).hasSize(1);
        assertThat(h.get(0).state()).isEqualTo("CONFIRMED");
        assertThat(h.get(0).sources()).containsKeys("S6A_ULA", "MAP_SRI_SM");
        assertThat(h.get(0).sources().get("MAP_SRI_SM").count()).isEqualTo(2);
    }

    @Test
    void newNumberClosesOldPeriodAndPointInTimeLookupFindsBoth() {
        store.apply(List.of(b("001010000000002", "999911000002", T0, T0 + DAY, "PROVISIONING", "")));
        store.apply(List.of(b("001010000000002", "999911000099", T0 + 10 * DAY, System.currentTimeMillis(), "S6A_ULA", "")));
        assertThat(store.byImsi("t", "001010000000002", null, null).get(0).msisdn()).isEqualTo("999911000099");
        assertThat(store.byImsi("t", "001010000000002", Instant.ofEpochMilli(T0 + 5 * DAY), null).get(0).msisdn()).isEqualTo("999911000002");
        assertThat(store.history("t", "IMSI", "001010000000002", 10).get(1).closedReason()).isEqualTo("MSISDN_CHANGED");
    }

    @Test
    void numberMovingToNewSimClosesItOnTheOldImsiUnlessSameIccid() {
        long now = System.currentTimeMillis();
        store.apply(List.of(b("001010000000003", "999911000003", now - 3 * DAY, now - DAY, "S6A_ULA", "8925100003")));
        store.apply(List.of(b("001010000000004", "999911000003", now - 1000, now, "PROVISIONING", "8925100004")));
        assertThat(store.byMsisdn("t", "999911000003", null, null)).extracting(BindingStore.BindingView::imsi).containsExactly("001010000000004");
        // multi-IMSI SIM: same ICCID keeps both open
        store.apply(List.of(b("001010000000005", "999911000005", now - 3 * DAY, now - DAY, "PROVISIONING", "8925100005")));
        store.apply(List.of(b("001010000000006", "999911000005", now - 1000, now, "PROVISIONING", "8925100005")));
        assertThat(store.byMsisdn("t", "999911000005", null, null)).hasSize(2);
    }

    @Test
    void overlappingDisagreementIsConflictNotAFlip() {
        long now = System.currentTimeMillis();
        store.apply(List.of(b("001010000000007", "999911000007", now - DAY, now, "S6A_ULA", "")));
        store.apply(List.of(b("001010000000007", "999911000777", now - 10_000, now - 10_000, "MAP_INSERT_SUBSCRIBER_DATA", "")));
        var cur = store.byImsi("t", "001010000000007", null, null);
        assertThat(cur.get(0).state()).isEqualTo("CONFLICT");
        assertThat(cur.get(0).msisdn()).isEqualTo("999911000007");
        assertThat(jdbc.queryForObject("SELECT conflict_msisdn FROM binding WHERE imsi='001010000000007' AND valid_to IS NULL", String.class)).isEqualTo("999911000777");
        assertThat(store.resolveMsisdns("t", List.of("001010000000007"), "campaigns")).isEmpty();
        // confirmed again well after the conflict window: usable again
        store.apply(List.of(b("001010000000007", "999911000007", now - DAY, now + 3_600_000, "S6A_ULA", "")));
        assertThat(store.byImsi("t", "001010000000007", null, null).get(0).state()).isEqualTo("CONFIRMED");
    }

    @Test
    void staleEvidenceForAnOldSimNeverTakesTheNumberBack() {
        long now = System.currentTimeMillis();
        store.apply(List.of(b("001010000000040", "999911000040", now - 5 * DAY, now - 5 * DAY, "S6A_ULA", "")));
        store.apply(List.of(b("001010000000041", "999911000040", now - DAY, now, "PROVISIONING", "")));   // swap to new SIM
        store.apply(List.of(b("001010000000042", "999911000040", now - 3 * DAY, now - 3 * DAY, "S6A_ULA", "")));   // late, older evidence elsewhere
        assertThat(store.byMsisdn("t", "999911000040", null, null)).extracting(BindingStore.BindingView::imsi).containsExactly("001010000000041");
    }

    @Test
    void oldEvidenceIsStaleAndSkippedByCampaigns() {
        store.apply(List.of(b("001010000000008", "999911000008", T0, T0, "PROVISIONING", "")));
        store.apply(List.of(b("001010000000009", "999911000009", T0, System.currentTimeMillis(), "S6A_ULA", "")));
        assertThat(store.byImsi("t", "001010000000008", null, null).get(0).state()).isEqualTo("STALE");
        assertThat(store.resolveMsisdns("t", List.of("001010000000008", "001010000000009"), "campaigns"))
                .containsOnlyKeys("001010000000009");
        assertThat(store.readiness("t")).containsKeys("confirmed", "stale", "conflict", "bySource");
    }

    @Test
    void tokensAreStableAndRevealable() throws Exception {
        TokenVault v = new TokenVault(jdbc, props, true);
        Map<String, String> t = v.tokenize("t", "MSISDN", List.of("999911000001", "999911000001", "999911000002"));
        assertThat(t).hasSize(2);
        assertThat(v.token("t", "MSISDN", "999911000001")).isEqualTo(t.get("999911000001")).startsWith("tk_ms_");
        assertThat(v.token("other", "MSISDN", "999911000001")).isNotEqualTo(t.get("999911000001"));
        assertThat(v.reveal("t", List.of(t.get("999911000002")))).containsValue("999911000002");
        assertThat(v.reveal("other", List.of(t.get("999911000002")))).isEmpty();
    }

    @Test
    void persistentlyConfirmedNewNumberResolvesTheConflict() {
        long now = System.currentTimeMillis();
        String imsi = "001010000000017";
        store.apply(List.of(b(imsi, "999911000017", now - DAY, now - 7_200_000, "S6A_ULA", "")));
        // the new number arrives with a validFrom inside the window: conflict
        store.apply(List.of(b(imsi, "999911000717", now - 7_230_000, now - 7_230_000, "PROVISIONING", "")));
        assertThat(store.byImsi("t", imsi, null, null).get(0).state()).isEqualTo("CONFLICT");
        // the detector's daily refresh re-sends the same validFrom, now confirmed for hours while the old number is silent
        store.apply(List.of(b(imsi, "999911000717", now - 7_230_000, now, "PROVISIONING", "")));
        var cur = store.byImsi("t", imsi, null, null);
        assertThat(cur.get(0).msisdn()).isEqualTo("999911000717");
        assertThat(cur.get(0).state()).isEqualTo("CONFIRMED");
    }
}
