package com.devicelens.campaigns.campaigns;

import com.devicelens.campaigns.segments.SegmentQuery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CampaignRulesTest {

    @Test
    void moNumbersAreNormalisedToTheIdentityFormat() {
        assertThat(CampaignService.normaliseMsisdn("+999 911-000001", "999")).isEqualTo("999911000001");
        assertThat(CampaignService.normaliseMsisdn("00999911000001", "999")).isEqualTo("999911000001");
        assertThat(CampaignService.normaliseMsisdn("0911000001", "999")).isEqualTo("999911000001");
        assertThat(CampaignService.normaliseMsisdn("0911000001", "")).isEqualTo("0911000001");   // no country code configured
    }

    @Test
    void stopKeywordToleratesCaseAndPunctuation() {
        assertThat(CampaignService.keyword(" Stop. ")).isEqualTo("STOP");
        assertThat(CampaignService.keyword("stop please")).isEqualTo("STOP");
        assertThat(CampaignService.keyword("ቁም!")).isEqualTo("ቁም");
        assertThat(CampaignService.keyword("unstoppable")).isEqualTo("UNSTOPPABLE");
    }

    @Test
    void campaignNumbersAreRangeChecked() {
        assertThat(CampaignService.range(Map.of("quietFromHour", "22"), "quietFromHour", 21, 0, 23)).isEqualTo(22);
        assertThat(CampaignService.range(Map.of(), "quietFromHour", 21, 0, 23)).isEqualTo(21);
        assertThatThrownBy(() -> CampaignService.range(Map.of("quietFromHour", 25), "quietFromHour", 21, 0, 23)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CampaignService.range(Map.of("frequencyCapDays", -1), "frequencyCapDays", 7, 0, 365)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CampaignService.range(Map.of("throttlePerSec", "fast"), "throttlePerSec", 50, 1, 2000)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void segmentFiltersFailClosed() {
        // each of these used to be dropped silently, widening the audience to the whole active base
        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of("brands", "Samsung"), Map.of("brands", List.of()), Map.of("roaming", "false"), Map.of("releaseYearMax", "2018"),
                Map.of("brand", List.of("Samsung")), Map.of("capabilities", Map.of()), Map.of("eventWithinDays", Map.of("type", "SIM_SWAP", "days", "7")))) {
            assertThatThrownBy(() -> SegmentQuery.where(bad, "lab")).as(bad.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(SegmentQuery.constraints(Map.of("lastSeenDays", 30))).isZero();
        assertThat(SegmentQuery.constraints(Map.of("lastSeenDays", 30, "brands", List.of("Samsung")))).isEqualTo(1);
        assertThat(SegmentQuery.where(Map.of("ratUsed", Map.of("NR", false)), "lab")).contains("s.rat_mask != 0");   // never-observed is not "not on 5G"
    }
}
