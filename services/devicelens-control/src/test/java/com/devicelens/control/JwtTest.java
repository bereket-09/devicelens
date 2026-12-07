package com.devicelens.control;

import com.devicelens.control.auth.Jwt;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTest {

    @Test
    void issuesAndVerifiesAndRejectsTampering() throws Exception {
        Jwt jwt = new Jwt(new ObjectMapper(), "a-test-secret-of-length", 1, false);
        String t = jwt.issue("selam", "Selam T.", List.of("fraud"), "lab");
        Jwt.Claims c = jwt.verify(t);
        assertThat(c.username()).isEqualTo("selam");
        assertThat(c.roles()).containsExactly("fraud");
        String[] p = t.split("\\.");
        String forged = p[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sub\":\"selam\",\"roles\":[\"admin\"],\"exp\":9999999999}".getBytes()) + "." + p[2];
        assertThat(jwt.verify(forged)).isNull();
        assertThat(new Jwt(new ObjectMapper(), "another-secret-0000", 1, false).verify(t)).isNull();
        assertThatThrownBy(() -> new Jwt(new ObjectMapper(), "short", 1, false)).isInstanceOf(IllegalStateException.class);
    }
}
