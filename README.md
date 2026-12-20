# deploy-demo

배포 파이프라인 연습용으로 만든 아주 작은 Spring Boot 앱입니다.
기능보다는 **"배포가 제대로 됐는지 눈으로 확인하는 것"**과 **"쿠버네티스가 장애에 어떻게 반응하는지 보는 것"**에 집중했습니다.

- Java 17, Spring Boot 3.5, Gradle Wrapper 8.14.3
- 결과물: `build/libs/app.jar` (이름 고정)

## API

| 메서드 | 경로 | 확인할 수 있는 것 |
|---|---|---|
| GET | `/api/hello` | 어느 Pod가 응답했는지. 여러 번 호출해서 Service가 Pod들에 나눠 보내는지 확인 |
| GET | `/api/version` | 앱 버전, 빌드 시각, 이미지 태그. 롤링 업데이트 중에 v1/v2가 섞이는 모습 확인 |
| GET | `/api/config` | 프로필, ConfigMap 값, Secret이 "들어왔는지" (값은 절대 안 보여 줌) |
| GET | `/actuator/health/liveness` | livenessProbe · startupProbe용 |
| GET | `/actuator/health/readiness` | readinessProbe용 |
| POST | `/api/chaos/liveness/broken` | liveness를 실패시킴 → 컨테이너 재시작 관찰 |
| POST | `/api/chaos/readiness/off` · `/on` | 트래픽 대상에서 뺐다 넣기 → `kubectl get endpoints` 관찰 |
| POST | `/api/chaos/cpu-load?seconds=60&threads=1` | CPU 부하 → HPA 스케일 아웃 관찰 |

## 환경변수 (ConfigMap · Secret · Helm values로 넣을 것)

| 환경변수 | 기본값 | 용도 |
|---|---|---|
| `GREETING` | `Hello from deploy-demo` | ConfigMap 실습 |
| `DB_PASSWORD` | (빈 값) | Secret 실습. `/api/config`에서 `dbPasswordConfigured`로만 확인 |
| `IMAGE_TAG` | `unknown` | 지금 떠 있는 이미지 태그를 넣어 주면 `/api/version`에 표시 |
| `STARTUP_DELAY_SECONDS` | `0` | 기동을 일부러 늦춤 → startupProbe 실습 |
| `CHAOS_ENABLED` | `true` | `/api/chaos/*` 사용 여부. 운영(prod)에서는 `false` |
| `SPRING_PROFILES_ACTIVE` | (없음) | dev / qa / prod 구분 |

## 로컬에서 실행

```bash
./gradlew clean build        # 테스트 + app.jar 생성
java -jar build/libs/app.jar
curl localhost:8080/api/version
```

## 이미지 빌드

```bash
./gradlew clean build
docker build -t <도커허브계정>/deploy-demo:1.0.0-$(date +%y%m%d.%H%M%S) .
```

- 프로젝트 **최상위 폴더**에서 빌드합니다. `.dockerignore`가 JAR 하나만 빌드 컨텍스트로 보냅니다.
- 컨테이너는 root가 아닌 uid 10001 계정으로 실행됩니다.

## 쿠버네티스 probe 예시

```yaml
startupProbe:
  httpGet: { path: /actuator/health/liveness, port: 8080 }
  periodSeconds: 5
  failureThreshold: 24
livenessProbe:
  httpGet: { path: /actuator/health/liveness, port: 8080 }
  periodSeconds: 10
readinessProbe:
  httpGet: { path: /actuator/health/readiness, port: 8080 }
  periodSeconds: 5
```

## 직접 만들 것 (포트폴리오 범위)

- [ ] Helm 차트 (`values-dev.yaml`, `values-prod.yaml`)
- [ ] Jenkinsfile (빌드 → 이미지 푸시 → 릴리즈 저장소 태그 수정)
- [ ] ArgoCD Application
