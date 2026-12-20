package com.example.deploydemo.web;

import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 배포가 제대로 됐는지 확인하는 API.
 * - /api/hello   : 어느 Pod가 응답했는지 (Service 로드밸런싱 확인)
 * - /api/version : 어떤 버전, 어떤 이미지 태그가 떠 있는지 (롤링 업데이트 확인)
 * - /api/config  : ConfigMap, Secret 값이 들어왔는지 (Secret 값 자체는 절대 보여주지 않음)
 */
@RestController
@RequestMapping("/api")
public class InfoController {

    private final Environment env;
    private final BuildProperties build;
    private final String greeting;
    private final String dbPassword;
    private final String imageTag;

    public InfoController(Environment env,
                          ObjectProvider<BuildProperties> buildProvider,
                          @Value("${app.greeting}") String greeting,
                          @Value("${app.db-password:}") String dbPassword,
                          @Value("${app.image-tag:unknown}") String imageTag) {
        this.env = env;
        this.build = buildProvider.getIfAvailable();
        this.greeting = greeting;
        this.dbPassword = dbPassword;
        this.imageTag = imageTag;
    }

    @GetMapping("/hello")
    public Map<String, Object> hello() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", greeting);
        body.put("pod", hostname());
        return body;
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appVersion", build != null ? build.getVersion() : "unknown");
        body.put("buildTime", build != null && build.getTime() != null ? build.getTime().toString() : "unknown");
        body.put("imageTag", imageTag);
        body.put("pod", hostname());
        return body;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        String[] profiles = env.getActiveProfiles();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profiles", profiles.length == 0 ? "default" : String.join(",", profiles));
        body.put("greeting", greeting);
        // 비밀번호는 "들어왔는지"만 알려준다. 값을 응답에 싣는 순간 Secret을 쓴 의미가 없어진다.
        body.put("dbPasswordConfigured", !dbPassword.isBlank());
        return body;
    }

    private static String hostname() {
        // 쿠버네티스는 컨테이너의 HOSTNAME 환경변수에 Pod 이름을 넣어 준다
        String h = System.getenv("HOSTNAME");
        if (h != null && !h.isBlank()) {
            return h;
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
