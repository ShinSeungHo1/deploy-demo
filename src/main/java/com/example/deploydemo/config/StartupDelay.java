package com.example.deploydemo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 기동이 느린 앱을 흉내 낸다.
 * 빈 생성 단계에서 잠들기 때문에, 이 시간 동안은 8080 포트가 아예 열리지 않는다.
 * → startupProbe 실습용 (STARTUP_DELAY_SECONDS 환경변수로 조절)
 */
@Component
public class StartupDelay implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(StartupDelay.class);

    private final int seconds;

    public StartupDelay(@Value("${app.startup-delay-seconds:0}") int seconds) {
        this.seconds = seconds;
    }

    @Override
    public void afterPropertiesSet() throws InterruptedException {
        if (seconds > 0) {
            log.info("일부러 {}초 동안 기동을 늦춥니다 (STARTUP_DELAY_SECONDS)", seconds);
            Thread.sleep(seconds * 1000L);
            log.info("기동 지연 끝");
        }
    }
}
