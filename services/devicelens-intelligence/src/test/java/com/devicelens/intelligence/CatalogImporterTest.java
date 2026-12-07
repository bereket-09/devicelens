package com.devicelens.intelligence;

import com.devicelens.intelligence.catalog.CatalogImporter;
import com.devicelens.intelligence.catalog.CatalogImporter.Device;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogImporterTest {

    final CatalogImporter imp = new CatalogImporter(new ObjectMapper());

    List<Device> read(String text, String format) throws Exception {
        List<Device> out = new ArrayList<>();
        imp.read(new BufferedReader(new StringReader(text)), format, out::add);
        return out;
    }

    @Test
    void labJsonlTagsBecomeCapabilities() throws Exception {
        List<Device> d = read("""
                {"tac": "35123456", "brand": "SAMSUNG", "name": "SAMSUNG GALAXY A34", "model_code": "SM-A346B", "year": 2023, "sources": {"tac": "moazeb"}, "model": "smartphone:samsung:galaxy-a34", "evidence": "inferred-third-party", "tags": ["5g", "volte", "nfc", "dual-sim", "android-14", "5g-band:n78", "5g-band:n1", "wifi-6"]}
                {"tac": "86932300", "brand": "XIAOMI", "name": "XIAOMI MI-ONE", "model_code": "MI-ONE", "year": null, "sources": {}, "bands": {"value": {"gsm": [900, 1800], "umts": [1], "lte": [], "nr": []}}, "radio": {"net_2g": {"value": true}, "net_3g": {"value": true}}}
                {"tac": "123", "brand": "X", "name": "bad"}
                """, "lab");
        assertThat(d).hasSize(2);
        Device a34 = d.get(0);
        assertThat(a34.brand()).isEqualTo("Samsung");
        assertThat(a34.net5g()).isTrue();
        assertThat(a34.nrBands()).containsExactly("n1", "n78");
        assertThat(a34.os()).isEqualTo("Android 14");
        assertThat(a34.volte()).isTrue();
        assertThat(a34.wifi()).isEqualTo("Wi-Fi 6");
        assertThat(a34.evidence()).isEqualTo("inferred");
        Device mi = d.get(1);
        assertThat(mi.net2g()).isTrue();
        assertThat(mi.net4g()).isNull();   // unknown, not "no"
    }

    @Test
    void gsmaPipeExportWithAliasHeaders() throws Exception {
        List<Device> d = read("""
                TAC|Marketing Name|Model Name|Brand Name|Allocation Date|Device Type|Operating System|Bands|5G Bands|NFC|VoLTE|Removable eUICC|Number of SIM|Some Extra
                35123456|Galaxy A34 5G|SM-A346B|SAMSUNG|05-Jan-2023|Smartphone|Android|GSM 900,GSM1800,WCDMA FDD Band I,LTE FDD BAND 3,LTE FDD BAND 20|n1,n78|Y|Y|N|2|x
                1234567|Router X|RX1|ACME|2021|Router|||||||1|
                """, "gsma");
        assertThat(d).hasSize(2);
        Device a = d.get(0);
        assertThat(a.evidence()).isEqualTo("confirmed");
        assertThat(a.origin()).isEqualTo("gsma");
        assertThat(a.name()).isEqualTo("Galaxy A34 5G");
        assertThat(a.deviceType()).isEqualTo("SMARTPHONE");
        assertThat(a.releaseYear()).isEqualTo(2023);
        assertThat(a.net2g()).isTrue();
        assertThat(a.net3g()).isTrue();
        assertThat(a.lteBands()).containsExactly(3, 20);
        assertThat(a.nrBands()).containsExactly("n1", "n78");
        assertThat(a.esim()).isFalse();
        assertThat(a.dualSim()).isTrue();
        assertThat(d.get(1).tac()).isEqualTo("01234567");
        assertThat(d.get(1).deviceType()).isEqualTo("ROUTER");
    }
}
