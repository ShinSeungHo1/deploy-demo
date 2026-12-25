# deploy-demo

> 코드 push 한 번으로 쿠버네티스까지 배포되는 GitOps 파이프라인.
> **Jenkins는 빌드만, 배포는 ArgoCD가** 맡고, Jenkins에는 클러스터 접속 권한을 두지 않았습니다.

Spring Boot 앱 하나를 손으로 빌드·배포하는 단계부터 시작해, Docker → Kubernetes YAML → Helm → Jenkins → ArgoCD 순서로 한 단계씩 자동화했습니다. 각 단계에서 막혔던 문제와 그때 내린 설계 결정을 함께 기록했습니다.

| 항목        | 내용                                                                                      |
| ----------- | ----------------------------------------------------------------------------------------- |
| 앱 저장소   | `ShinSeungHo1/deploy-demo` (이 저장소)                                                    |
| 배포 저장소 | [`ShinSeungHo1/deploy-demo-release`](https://github.com/ShinSeungHo1/deploy-demo-release) |
| 이미지      | `seunghoshin/deploy-demo` (Docker Hub)                                                    |
| 결과 확인   | `http://<노드IP>:32500/` 배포 상태 페이지, `/api/version`                                 |

---

## 목차

1. [구조](#1-구조)
2. [기술 스택](#2-기술-스택)
3. [배포 흐름](#3-배포-흐름)
4. [단계별 발전 과정](#4-단계별-발전-과정)
5. [앱과 쿠버네티스 설정](#5-앱과-쿠버네티스-설정)
6. [보안 설계](#6-보안-설계)
7. [설계하면서 내린 결정](#7-설계하면서-내린-결정)
8. [트러블슈팅](#8-트러블슈팅)
9. [재현 방법](#9-재현-방법)
10. [한계와 다음 단계](#10-한계와-다음-단계)

---

## 1. 구조

```mermaid
flowchart LR
    Dev[개발자] -->|git push| App[(deploy-demo<br/>앱 저장소)]
    App -->|checkout| Jenkins[Jenkins<br/>cicd-server]
    Jenkins -->|docker push| Hub[(Docker Hub<br/>seunghoshin/deploy-demo)]
    Jenkins -->|태그 수정 커밋| Release[(deploy-demo-release<br/>배포 저장소)]
    subgraph Cluster[Kubernetes 클러스터]
        Argo[ArgoCD] -->|Sync| NS[demo-dev<br/>Deployment · Service · ConfigMap]
    end
    Release -->|3분마다 감시| Argo
    Hub -->|image pull| NS
```

**저장소를 둘로 나눈 이유**

| 저장소                | 내용                                                  | 바꾸는 주체                        | 감시하는 주체 |
| --------------------- | ----------------------------------------------------- | ---------------------------------- | ------------- |
| `deploy-demo`         | Java 소스, Dockerfile, Jenkinsfile, 배포 상태 페이지  | 개발자                             | Jenkins       |
| `deploy-demo-release` | `helm/` 차트, `argocd/` Application, `k8s/` 원본 YAML | Jenkins(이미지 태그), 개발자(차트) | ArgoCD        |

- 코드 변경 이력과 배포 변경 이력이 섞이지 않습니다. release 저장소의 커밋 목록이 곧 **배포 이력**입니다.
- Jenkins가 태그를 커밋할 때 앱 저장소를 건드리지 않으므로, 자기 커밋 때문에 빌드가 다시 도는 순환이 생기지 않습니다.
- ArgoCD는 소스 코드를 알 필요 없이 배포 설정만 봅니다.

**실습 환경**

| 서버                              | 역할                                                                                |
| --------------------------------- | ----------------------------------------------------------------------------------- |
| `k8s-master` (192.168.56.30, 8GB) | kubeadm 단일 노드 클러스터, containerd, Calico, ArgoCD                              |
| `cicd-server` (192.168.56.20)     | Jenkins, Docker, Helm. 클러스터 노드가 아니고, 7단계 이후 클러스터 접속 정보도 없음 |

---

## 2. 기술 스택

| 구분      | 사용 기술                                                             |
| --------- | --------------------------------------------------------------------- |
| App       | Java 17, Spring Boot 3.5, Spring Boot Actuator, Gradle Wrapper 8.14.3 |
| Container | Docker, `eclipse-temurin:17-jre`, non-root 실행 (uid 10001)           |
| Registry  | Docker Hub                                                            |
| CI        | Jenkins (Declarative Pipeline)                                        |
| CD        | ArgoCD (GitOps, Auto-Sync + Self Heal), Helm 3 차트                   |
| Infra     | Kubernetes (kubeadm), containerd, Calico, VirtualBox VM               |

---

## 3. 배포 흐름

```
1. 개발자가 deploy-demo에 push
2. Jenkins: 테스트 → JAR 빌드 → 이미지 빌드 → Docker Hub push
3. Jenkins: deploy-demo-release의 values-dev.yaml 이미지 태그를 새 태그로 커밋
4. ArgoCD: release 저장소 변화를 감지 → Helm 차트 렌더링 → 무중단 롤링 업데이트
```

```mermaid
sequenceDiagram
    participant D as 개발자
    participant A as deploy-demo
    participant J as Jenkins
    participant H as Docker Hub
    participant R as deploy-demo-release
    participant G as ArgoCD
    participant K as demo-dev
    D->>A: git push
    J->>A: checkout
    J->>J: ./gradlew clean build (테스트 3개)
    J->>H: docker push 1.0.2-YYMMDD.HHMMSS
    J->>R: values-dev.yaml tag 수정 커밋
    G->>R: 변경 감지 (3분 주기)
    G->>K: Sync (helm template 렌더링 → 적용)
    K->>H: 새 이미지 pull
    Note over K: 새 Pod Ready 후 예전 Pod 종료
```

### Jenkins 파이프라인

| Stage                  | 하는 일                                  | 포인트                                                                                            |
| ---------------------- | ---------------------------------------- | ------------------------------------------------------------------------------------------------- |
| 소스빌드               | `./gradlew clean build`                  | 테스트가 실패하면 JAR도 이미지도 만들지 않음. 서버의 Gradle 버전과 무관하게 Wrapper 버전으로 빌드 |
| 이미지 빌드 / 푸시     | `docker build` → `docker push`           | 태그 `버전-빌드시각`. `post { always }`에서 `docker logout`, `docker rmi`                         |
| 릴리즈 저장소 체크아웃 | `dir('release')`에 배포 저장소 checkout  | `changelog: false`, `poll: false`로 Jenkins 자신의 커밋에 반응하지 않음                           |
| 태그 수정 커밋         | `sed`로 `image.tag` 수정 → commit → push | GitHub 토큰은 작은따옴표로 쉘에 넘겨 로그 마스킹, 토큰을 `.git/config`에 남기지 않음              |

이미지 태그 예시: `1.0.1-261226.022526` → 어떤 빌드가 언제 만든 이미지인지 태그만 보고 알 수 있습니다.

### ArgoCD Application

```yaml
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: deploy-demo-dev
  namespace: argo
spec:
  project: default
  source:
    repoURL: https://github.com/ShinSeungHo1/deploy-demo-release.git
    targetRevision: main
    path: helm/deploy-demo
    helm:
      releaseName: deploy-demo # 리소스·Secret 이름 고정
      valueFiles:
        - values-dev.yaml
  destination:
    server: https://kubernetes.default.svc
    namespace: demo-dev
  syncPolicy:
    automated:
      selfHeal: true
```

---

## 4. 단계별 발전 과정

같은 앱을 손 배포부터 GitOps까지 한 단계씩 바꿨습니다. 각 단계에서 손으로 친 명령이 다음 단계 자동화의 재료가 됐습니다.

| 단계 | 방식                                             | 배포하는 주체          | 클러스터 권한 위치     |
| ---- | ------------------------------------------------ | ---------------------- | ---------------------- |
| 1    | PC에서 빌드·실행, 환경 변수로 설정 바꾸기        | 사람                   | -                      |
| 2    | GitHub에 소스 관리                               | 사람                   | -                      |
| 3    | cicd-server에서 JAR → 이미지 → Docker Hub (수동) | 사람                   | -                      |
| 4    | 순수 YAML로 쿠버네티스 배포, probe·장애 실습     | 사람 (`kubectl apply`) | master                 |
| 5    | Helm 차트로 묶기, values 분리, upgrade·rollback  | 사람 (`helm upgrade`)  | master                 |
| 6    | Jenkins가 빌드부터 Helm 배포까지                 | Jenkins                | **Jenkins Credential** |
| 7    | Jenkins는 태그 커밋까지, 배포는 ArgoCD           | **ArgoCD**             | **클러스터 안에만**    |

6단계에서 7단계로 넘어가며 Jenkins의 kubeconfig Credential을 삭제했습니다. 빌드 서버가 뚫려도 클러스터에는 접근할 수 없습니다.

<!-- TODO: 각 단계의 대표 커밋 링크를 붙이면 변화가 코드로 보입니다. 예: [5단계 Helm 차트](https://github.com/ShinSeungHo1/deploy-demo-release/commit/...) -->

---

## 5. 앱과 쿠버네티스 설정

### 엔드포인트

| 경로                                      | 내용                                                                                                                   |
| ----------------------------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| `/`                                       | 배포 상태 페이지. 2초마다 응답한 Pod, 버전, 이미지 태그, Ready 상태를 표시해 롤링 업데이트를 눈으로 확인               |
| `GET /api/hello`                          | 인사 메시지                                                                                                            |
| `GET /api/version`                        | 앱 버전, 빌드 시각, 이미지 태그, Pod 이름                                                                              |
| `GET /api/config`                         | 활성 프로필, greeting, DB 비밀번호 설정 여부 (**값은 절대 노출하지 않음**)                                             |
| `/actuator/health/liveness`, `/readiness` | 쿠버네티스 probe용                                                                                                     |
| `POST /api/chaos/...`                     | 장애 실습용 (liveness 고장, readiness on/off, CPU 부하). `CHAOS_ENABLED=false`로 끌 수 있으며 운영에서는 비활성화 대상 |

### 환경 변수

| 변수                                 | 출처                                           | 용도                           |
| ------------------------------------ | ---------------------------------------------- | ------------------------------ |
| `GREETING`, `SPRING_PROFILES_ACTIVE` | ConfigMap (Helm `config`)                      | 환경별 설정                    |
| `DB_PASSWORD`                        | Secret (`deploy-demo-secret`, Git 밖에서 생성) | 비밀값                         |
| `IMAGE_TAG`                          | Deployment env (Helm `image.tag`)              | 앱이 자기 이미지 버전을 알도록 |
| `STARTUP_DELAY_SECONDS`              | 선택                                           | 기동 지연 실험                 |

### 운영 설정

| 설정                         | 값                                          | 이유                                                            |
| ---------------------------- | ------------------------------------------- | --------------------------------------------------------------- |
| startupProbe                 | 5초 × 24회 (최대 120초), timeout 3초        | 실습 VM에서 기동 약 40초. 느린 기동 중 liveness가 죽이지 않도록 |
| livenessProbe                | 10초 주기, timeout 3초                      | 멈춘 앱은 재시작                                                |
| readinessProbe               | 5초 주기, timeout 3초                       | 준비 안 된 Pod는 트래픽에서 제외                                |
| resources                    | requests 100m / 256Mi, limits CPU 1 / 512Mi | limit 200m에서 JVM 기동이 스로틀링되어 재시작 반복한 경험 반영  |
| replicas                     | 2 (dev)                                     | maxSurge 1, maxUnavailable 0으로 교체 중에도 Ready Pod 2개 유지 |
| `checksum/config` annotation | ConfigMap 내용의 sha256                     | ConfigMap만 바뀌어도 자동 롤링 업데이트                         |
| JVM                          | `-XX:MaxRAMPercentage=75.0`                 | 컨테이너 메모리 limit 기준으로 힙 크기 결정                     |
| graceful shutdown            | 20초                                        | 종료 중인 요청을 끝내고 내려감                                  |

### Helm values 분리

| 파일              | 담는 값                                                                                |
| ----------------- | -------------------------------------------------------------------------------------- |
| `values.yaml`     | 모든 환경 공통 기본값: 이미지 저장소, 컨테이너 포트, probe, securityContext, resources |
| `values-dev.yaml` | dev에서만 다른 값: **이미지 태그**(Jenkins가 수정), replicas, NodePort 32500, config   |

---

## 6. 보안 설계

DevSecOps 관점에서 "뚫렸을 때 피해를 얼마나 줄일 수 있나"를 기준으로 정했습니다.

| 영역          | 적용 내용                                                                                                                                                                         |
| ------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 컨테이너 권한 | Dockerfile `USER 10001` + Pod `runAsNonRoot: true` + 컨테이너 `allowPrivilegeEscalation: false`. 이미지와 쿠버네티스 양쪽에서 한 번씩 막음                                        |
| 이미지        | JDK가 아닌 **JRE** 베이스, `.dockerignore`로 JAR만 이미지에 포함                                                                                                                  |
| 비밀값        | DB 비밀번호는 `kubectl create secret`으로만 생성, 차트는 이름만 참조. Git과 values에 비밀값 없음                                                                                  |
| CI 권한       | Jenkins에서 kubeconfig 제거 (최소 권한). Jenkins Credential은 Docker Hub 토큰과 GitHub 토큰 두 개뿐                                                                               |
| 토큰 범위     | Docker Hub: Read & Write, 만료일 지정 / GitHub: fine-grained, `deploy-demo-release` 한 저장소의 Contents 쓰기만                                                                   |
| 토큰 취급     | `withCredentials` + 작은따옴표로 쉘에 전달 (로그 `****` 마스킹), `docker login --password-stdin`, 작업 후 `docker logout`, push URL에 토큰을 넣어도 `.git/config`에 저장되지 않게 |
| 정보 노출     | Actuator는 `health`, `info`만 공개, `show-details: never`. `/api/config`는 비밀번호 설정 여부만 반환                                                                              |
| 배포 무결성   | Git이 유일한 기준. 클러스터를 손으로 바꿔도 ArgoCD Self Heal이 되돌림                                                                                                             |

---

## 7. 설계하면서 내린 결정

| 결정                          | Before / 문제                                                                                    | After                                                                       |
| ----------------------------- | ------------------------------------------------------------------------------------------------ | --------------------------------------------------------------------------- |
| Jenkins에서 kubeconfig 제거   | 빌드 서버가 뚫리면 클러스터 관리자 권한 노출                                                     | ArgoCD가 클러스터 안에서 Git을 보고 배포                                    |
| 빌드마다 다른 태그            | `latest`는 Pod 템플릿이 안 바뀌어 새 Pod가 안 뜨고, 무엇이 떠 있는지 추적 불가                   | `버전-빌드시각` 태그, release 저장소 커밋 = 배포 이력                       |
| 태그 갱신은 Jenkins 커밋 방식 | 어떤 빌드가 어떤 배포를 일으켰는지 추적 필요                                                     | Jenkins가 `values-dev.yaml` 수정 커밋. ArgoCD Image Updater는 대안으로 검토 |
| 배포 주인은 하나              | Helm과 ArgoCD가 같은 리소스를 관리하면 서로 덮어쓰고, `helm uninstall` 시 ArgoCD 리소스까지 삭제 | `helm uninstall` 후 ArgoCD로 이관, Jenkinsfile의 Helm 배포 stage 삭제       |
| ArgoCD Helm 릴리즈 이름 고정  | 기본값이 Application 이름이라 리소스·Secret 참조가 `deploy-demo-dev-*`로 바뀜                    | `helm.releaseName: deploy-demo`                                             |
| Secret을 Git 밖에             | base64는 암호화가 아님                                                                           | 명령으로 생성, 차트는 이름만 참조                                           |
| 네임스페이스 별도 관리        | 차트가 네임스페이스를 소유하면 uninstall 때 Secret까지 통째로 삭제                               | 차트 밖 YAML로 생성                                                         |
| 환경별 values 분리            | 환경마다 values를 통째로 복사하면 공통 값이 어긋남                                               | 공통은 `values.yaml`, 환경 차이만 `values-dev.yaml`                         |
| ConfigMap 변경 시 자동 롤링   | ConfigMap만 바뀌면 Pod가 재시작되지 않아 Pod마다 설정이 달라짐                                   | `checksum/config` annotation                                                |
| 배포 성공 기준 = Pod Ready    | `--wait` 없이는 YAML 전달만으로 성공 처리 (6단계)                                                | `--wait --timeout 5m`, 7단계부터는 ArgoCD Health                            |
| CPU limit과 request 분리      | limit 200m에서 JVM 기동 지연 → startupProbe 실패 반복                                            | limit 1, request 100m                                                       |
| 줄바꿈 고정                   | Windows에서 커밋한 쉘 스크립트가 CRLF면 리눅스에서 실행 실패                                     | `.gitattributes`로 `gradlew`를 LF로 고정                                    |

---

## 8. 트러블슈팅

직접 겪은 문제 중 다시 마주칠 만한 것을 골랐습니다. 전체 기록은 별도 진행 기록에 있습니다.

> 가장 큰 교훈: **오타와 경로 실수는 대부분 에러 없이 조용히 무시된다.**
> 그래서 `kubectl apply --dry-run=server`, `helm template` 결과 비교, `helm get values`, `git log`의 `origin/main` 위치처럼 **실제로 적용된 값을 확인하는 습관**을 들였습니다.

### 빌드 (3·6단계)

| 증상                                                       | 원인                                                   | 해결                                                                                                      |
| ---------------------------------------------------------- | ------------------------------------------------------ | --------------------------------------------------------------------------------------------------------- |
| `compileJava` 실패: `does not provide ... JAVA_COMPILER`   | cicd-server에 JRE만 설치 (`javac` 없음)                | `java-17-openjdk-devel` 설치                                                                              |
| devel 설치 후에도 같은 에러                                | Gradle 데몬이 예전 확인 결과를 캐시                    | `./gradlew --stop` 후 재빌드                                                                              |
| 이미지 태그가 `1.0.0-null`                                 | `${BUILE_DATE}` 오타. Groovy는 없는 변수를 null로 넣음 | 변수명 수정                                                                                               |
| `docker build` 실패                                        | 빌드 컨텍스트 `.` 누락                                 | `docker build -t ${IMAGE}:${TAG} .`                                                                       |
| `NullPointerException: "key" is null` (credentialsbinding) | `withCredentials` 옵션명 오타 (`usernameVaribale` 등)  | `credentialsId`, `usernameVariable`, `passwordVariable`. 스택 트레이스는 `WorkflowScript:줄번호`부터 확인 |
| `unexpected EOF while looking for matching '`              | 쉘 블록 안 따옴표가 안 닫힘                            | 따옴표 수정. Jenkins는 GitHub의 Jenkinsfile을 읽으므로 push 확인                                          |

### 쿠버네티스 (4단계)

| 증상                                                 | 원인                                                                 | 해결                                                                                  |
| ---------------------------------------------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------------------------- |
| `no matches for kind "Namespace" in version "1.0.0"` | `apiVersion`에 앱 버전을 적음                                        | `apiVersion`은 kind마다 정해진 API 버전 (`v1`, `apps/v1`). `kubectl explain`으로 확인 |
| 보안 설정·probe가 적용 안 됨                         | `runAsNoRoot`, `livenssProbe` 같은 필드명 오타는 Warning만 뜨고 무시 | `--dry-run=server`로 Warning 확인                                                     |
| Startup probe `context deadline exceeded`            | `timeoutSeconds` 기본값 1초                                          | probe 3개에 `timeoutSeconds: 3`. 기본값은 `-o yaml`로 확인                            |
| 프로필이 `dev`로 안 바뀜                             | `SPRING_PROFILE_ACTIVE`(단수) 오타. Spring은 모르는 변수를 무시      | `SPRING_PROFILES_ACTIVE`                                                              |

### Helm (5단계)

| 증상                                                                    | 원인                                                                                               | 해결                                                                                |
| ----------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------- |
| 저장할 때마다 `{{`가 `{ {`로 바뀜                                       | VS Code Prettier가 템플릿을 일반 YAML로 정리                                                       | `files.associations`로 `templates/*.yaml`을 helm 언어로 지정                        |
| `helm create` 기본 차트로 배포하면 연결 실패                            | 기본 차트는 nginx 기준. containerPort가 `service.port`(80)를 따라가고, 지운 values를 템플릿이 참조 | `containerPort` 값 분리(8080), 참조 정리, startupProbe 블록 추가                    |
| 리소스 이름과 Secret 참조가 엉뚱하게 바뀜, `CreateContainerConfigError` | 릴리즈 이름(`demo`, 오타 `dpeloy-demo`)에 따라 fullname이 바뀜                                     | 릴리즈 이름을 `deploy-demo`로 고정. 실패한 릴리즈는 `helm list -a`로 찾아 uninstall |
| greeting을 바꿔도 기존 Pod는 그대로                                     | ConfigMap만 바뀌고 Pod 템플릿은 그대로                                                             | `checksum/config` annotation                                                        |
| `--set`으로 바꿨는데 적용 안 됨                                         | `--set greeting=`은 최상위에 새 키 생성. 템플릿은 `config.greeting`을 읽음                         | `--set config.greeting=`, `helm get values`로 확인                                  |
| 모든 명령에 `metrics.k8s.io` 경고                                       | APIService가 꺼진 `prometheus-adapter`를 가리킴                                                    | `kubectl patch apiservice`로 `metrics-server`에 다시 연결                           |

### GitOps (7단계)

| 증상                                             | 원인                                                                   | 해결                                  |
| ------------------------------------------------ | ---------------------------------------------------------------------- | ------------------------------------- |
| Application의 syncPolicy를 push했는데 반영 안 됨 | ArgoCD는 `path`(차트)만 감시. Application 파일 자체는 감시 대상이 아님 | 수정 후 `kubectl apply -f argocd/...` |
| 앱 코드를 push했는데 ArgoCD가 반응 안 함         | ArgoCD는 release 저장소만 감시. Jenkins 빌드를 돌려야 태그 커밋이 생김 | Jenkins 빌드 (자동화는 다음 단계)     |

### 실습 환경

| 증상                                           | 원인                                                                    | 해결                                                         |
| ---------------------------------------------- | ----------------------------------------------------------------------- | ------------------------------------------------------------ |
| VM soft lockup, containerd `deadline exceeded` | 메모리 무결성과 VBS가 하이퍼바이저를 띄워 VirtualBox가 느린 모드로 동작 | 메모리 무결성 끄기, VBS 비활성화 → VT-x 복귀                 |
| load average 57, kubectl 무응답                | 6GB 노드에 지난 실습 앱과 모니터링 스택이 떠 있어 메모리 부족           | 안 쓰는 namespace 삭제, 모니터링 replicas 0, 노드 메모리 8GB |

---

## 9. 재현 방법

### 사전 준비

- 쿠버네티스 클러스터 + ArgoCD (`argo` namespace)
- Jenkins 서버: JDK 17(**javac 포함**), Docker, Git
- Docker Hub 토큰, GitHub fine-grained 토큰 (배포 저장소 Contents 쓰기)

### 1. 로컬 실행

```bash
./gradlew bootRun
curl localhost:8080/api/version
```

### 2. 네임스페이스와 Secret (차트 밖에서 한 번만)

```bash
kubectl apply -f k8s/01-namespace.yaml        # deploy-demo-release 저장소
read -s -p "DB_PASSWORD: " PW; echo
kubectl create secret generic deploy-demo-secret -n demo-dev --from-literal=DB_PASSWORD="$PW"
unset PW
```

### 3. ArgoCD Application 등록

```bash
kubectl apply -f argocd/deploy-demo-dev.yaml
kubectl get applications -n argo
```

### 4. Jenkins

| 설정       | 값                                                                                                      |
| ---------- | ------------------------------------------------------------------------------------------------------- |
| Credential | `docker_password` (Docker Hub, Username with password), `github-token` (GitHub, Username with password) |
| Tools      | JDK 이름 `jdk-17`                                                                                       |
| Job        | Pipeline script from SCM → `deploy-demo.git`, Branch `*/main`, Script Path `Jenkinsfile`                |

### 5. 확인

```bash
curl http://<노드IP>:32500/api/version
# {"appVersion":"1.0.1","imageTag":"1.0.1-261226.022526", ...}
```

---

## 10. 한계와 다음 단계

| 현재 한계                                               | 개선 방향                                                                                                         |
| ------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| Jenkins 빌드를 손으로 시작 (VM이라 GitHub Webhook 불가) | `pollSCM`으로 push 감지, 사내망이라면 Webhook                                                                     |
| Secret을 명령으로 생성해 클러스터 재구성 시 수동 작업   | Sealed Secrets 또는 External Secrets + Vault                                                                      |
| 이미지 취약점 검사 없음                                 | 파이프라인에 Trivy 스캔 stage, 심각도 기준으로 빌드 실패                                                          |
| 태그 수정을 `sed`로 함                                  | `yq`로 YAML 구조 기준 수정                                                                                        |
| 보안 설정 일부만 적용                                   | `capabilities.drop: [ALL]`, `readOnlyRootFilesystem`(+ `/tmp` emptyDir), Pod Security `restricted`, NetworkPolicy |
| 롤링 업데이트만 사용                                    | Argo Rollouts Canary / Blue-Green                                                                                 |
| dev 환경 하나                                           | prod 환경 추가, PR 승인을 통한 배포 승격                                                                          |
| 모니터링 없음                                           | Prometheus + Grafana로 probe 실패, 재시작, 리소스 사용량 관찰                                                     |

---

인프런 「쿠버네티스 어나더 클래스」 실습에서 배운 내용을 바탕으로, 앱과 파이프라인을 처음부터 직접 구성하며 정리했습니다.
