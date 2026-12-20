package com.example.deploydemo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.db-password=test-secret-1234")
class DeployDemoApplicationTests {

    @Autowired
    TestRestTemplate rest;

    @Test
    void helloResponds() {
        ResponseEntity<String> res = rest.getForEntity("/api/hello", String.class);
        assertThat(res.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(res.getBody()).contains("Hello from deploy-demo");
    }

    @Test
    void probesAreUp() {
        assertThat(rest.getForEntity("/actuator/health/liveness", String.class).getBody()).contains("UP");
        assertThat(rest.getForEntity("/actuator/health/readiness", String.class).getBody()).contains("UP");
    }

    @Test
    void configNeverShowsPassword() {
        String body = rest.getForEntity("/api/config", String.class).getBody();
        assertThat(body).contains("\"dbPasswordConfigured\":true");
        assertThat(body).doesNotContain("test-secret-1234");
    }
}
