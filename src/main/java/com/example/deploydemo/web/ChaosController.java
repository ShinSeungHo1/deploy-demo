package com.example.deploydemo.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 일부러 장애를 내서 쿠버네티스가 어떻게 반응하는지 보는 실습용 API.
 * 운영 환경에서는 CHAOS_ENABLED=false 로 꺼 둔다.
 */
@RestController
@RequestMapping("/api/chaos")
@ConditionalOnProperty(name = "app.chaos.enabled", havingValue = "true", matchIfMissing = true)
public class ChaosController {

    private final ApplicationEventPublisher publisher;

    public ChaosController(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    /** livenessProbe가 실패하기 시작 → kubelet이 컨테이너를 재시작 (RESTARTS 증가) */
    @PostMapping("/liveness/broken")
    public Map<String, Object> breakLiveness() {
        AvailabilityChangeEvent.publish(publisher, this, LivenessState.BROKEN);
        return result("liveness", "BROKEN");
    }

    /** readinessProbe가 실패 → 재시작은 없고 Service 트래픽 대상에서만 빠짐 (Endpoints에서 제외) */
    @PostMapping("/readiness/off")
    public Map<String, Object> readinessOff() {
        AvailabilityChangeEvent.publish(publisher, this, ReadinessState.REFUSING_TRAFFIC);
        return result("readiness", "REFUSING_TRAFFIC");
    }

    /** readiness를 다시 정상으로 → Endpoints에 복귀 */
    @PostMapping("/readiness/on")
    public Map<String, Object> readinessOn() {
        AvailabilityChangeEvent.publish(publisher, this, ReadinessState.ACCEPTING_TRAFFIC);
        return result("readiness", "ACCEPTING_TRAFFIC");
    }

    /** CPU를 일정 시간 바쁘게 만들기 → HPA 스케일 아웃 실습 (최대 300초, 4스레드) */
    @PostMapping("/cpu-load")
    public Map<String, Object> cpuLoad(@RequestParam(defaultValue = "60") int seconds,
                                       @RequestParam(defaultValue = "1") int threads) {
        int safeSeconds = Math.min(Math.max(seconds, 1), 300);
        int safeThreads = Math.min(Math.max(threads, 1), 4);
        long until = System.currentTimeMillis() + safeSeconds * 1000L;

        for (int i = 0; i < safeThreads; i++) {
            Thread worker = new Thread(() -> {
                double x = 0;
                while (System.currentTimeMillis() < until) {
                    x += Math.sqrt(x + 1);
                }
            }, "cpu-load-" + i);
            worker.setDaemon(true);
            worker.start();
        }

        Map<String, Object> body = result("cpuLoad", "STARTED");
        body.put("seconds", safeSeconds);
        body.put("threads", safeThreads);
        return body;
    }

    private static Map<String, Object> result(String key, String value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(key, value);
        body.put("pod", System.getenv().getOrDefault("HOSTNAME", "local"));
        return body;
    }
}
