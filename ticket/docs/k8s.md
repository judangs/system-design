# 11장. Minikube 배포

Mac에서 Docker Desktop을 실행하고 `minikube`, `kubectl`, `openssl`을 사용할 수 있는 셸에서 `ticket/` 디렉터리로 이동한다. Minikube에 CPU 4개와 메모리 6 GiB를 할당하는 예제다. [Minikube Docker 드라이버](https://minikube.sigs.k8s.io/docs/drivers/docker/)

## 배포

```sh
minikube -p minikube start --driver=docker --cpus=4 --memory=6144
minikube -p minikube addons enable metrics-server
minikube -p minikube image build -t ticket-app:k8s ./backend
```

처음 배포할 때 `default` 네임스페이스에 Secret을 만든다. 이미 사용 중인 클러스터와 PVC에는 기존 Secret을 유지한다. PostgreSQL은 빈 PVC를 초기화할 때 비밀번호를 설정한다.

```sh
kubectl --context minikube -n default create secret generic ticket-secrets \
  --from-literal="postgres-password=$(openssl rand -hex 24)" \
  --from-literal="queue-signing-secret=$(openssl rand -hex 32)" \
  --from-literal="mock-payment-token=$(openssl rand -hex 32)"

kubectl --context minikube -n default apply -f deploy/k8s
kubectl --context minikube -n default rollout status statefulset/postgres --timeout=180s
kubectl --context minikube -n default rollout status statefulset/redis --timeout=180s
kubectl --context minikube -n default rollout status deployment/ticket --timeout=180s
```

`ticket` Deployment는 Kubernetes 기본값인 Pod 한 개에서 시작한다. 이후 복제본 수는 HPA가 관리한다. `8080/health`는 앱 프로세스의 응답 여부를 확인하며 startup·liveness 프로브가 사용한다. `9091/health`의 readiness 그룹은 요청을 받을 준비가 됐는지와 PostgreSQL 연결을 확인한다. `ticket` Service는 8080만 제공한다. PostgreSQL과 Redis는 각각 한 개의 StatefulSet Pod와 PVC를 사용한다. 이 배포 범위는 예매 API와 두 저장소이며 Kafka 알림 워커는 10장의 Compose `events` 프로필로 실행한다. [Kubernetes HPA와 Deployment 적용](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/#migrating-deployments-and-statefulsets-to-horizontal-autoscaling) · [Spring Boot 상태 프로브](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.kubernetes-probes) · [10장 예매 알림](events.md)

같은 태그로 애플리케이션 이미지를 다시 빌드하면 Deployment를 재시작해 새 이미지로 Pod를 교체한다.

```sh
minikube -p minikube image build -t ticket-app:k8s ./backend
kubectl --context minikube -n default rollout restart deployment/ticket
kubectl --context minikube -n default rollout status deployment/ticket --timeout=180s
```

## 접속과 오토스케일링

Mac에서 아래 명령을 실행한 터미널을 열어 둔다. 출력된 URL은 다른 터미널의 HTTP 요청, 스모크 테스트, Locust에 사용한다. [Minikube NodePort 접속](https://minikube.sigs.k8s.io/docs/handbook/accessing/)

```sh
minikube -p minikube service ticket -n default --url
```

`autoscaling/v2` HPA는 Pod의 평균 CPU 사용량을 CPU 요청량 대비 70%로 유지하도록 1~3개 사이에서 조절한다. Kubernetes의 허용 오차와 지표 수집 주기가 적용된다. 부하가 줄면 60초 안정화 구간을 바탕으로 한 개까지 축소한다. [Kubernetes HPA 동작 방식](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/)

```sh
kubectl --context minikube wait --for=condition=Available apiservice/v1beta1.metrics.k8s.io --timeout=180s
kubectl --context minikube -n default top pods
kubectl --context minikube -n default get hpa ticket -w
```

## PostgreSQL 연결 예산

| 항목 | 계산 | 연결 수 |
| --- | --- | ---: |
| PostgreSQL `max_connections` | 설정값 | 100 |
| 슈퍼유저 예약 | 설정값 | 3 |
| Pod당 Hikari 최대 풀 크기 | 설정값 | 10 |
| HPA 최댓값에서 앱 사용량 | 3 Pod × 10 | 30 |
| HPA 최댓값에서 남는 예산 | 100 − 3 − 30 | 67 |
| 롤링 배포의 추가 Pod 한 개까지 포함한 사용량 | (3 + 1) Pod × 10 | 40 |
| 롤링 배포 시 남는 예산 | 100 − 3 − 40 | 57 |

남는 예산은 앱 외 연결과 종료 중인 Pod의 일시적인 중첩에 쓸 수 있다. 이 로컬 구성은 앱과 PostgreSQL 초기화에 `ticket` 슈퍼유저를 사용한다. 예약 3개는 앱도 접근할 수 있어 표에서 운영 여유분으로 따로 뺐다. [PostgreSQL 연결 설정](https://www.postgresql.org/docs/17/runtime-config-connection.html) · [Kubernetes 롤링 업데이트](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/#rolling-update-deployment)

## Spring 검증

```sh
./backend/gradlew -p backend test --tests 'org.study.k8s.*'
TICKET_TEST_K8S=1 ./backend/gradlew -p backend story_report
```

스모크 테스트는 기본으로 Kubernetes의 Service 프록시를 사용한다. Mac 터널까지 함께 확인하려면 `TICKET_K8S_BASE_URL`에 `minikube service`가 출력한 URL을 지정한다. 기본 컨텍스트와 네임스페이스는 `minikube`, `default`이며 필요한 경우 `TICKET_K8S_CONTEXT`, `TICKET_K8S_NAMESPACE`로 바꿀 수 있다. 스모크는 Service를 통해 대기열 입장권, 좌석맵, 홀드, 모의 결제와 판매 좌석 상태를 확인한다.

구현 전에는 매니페스트 정적 검사 4건이 실패했다. 같은 실행에서 스모크는 Minikube 컨텍스트가 없어 중단됐다. [RED 로그](../verification/chapter-11-red.txt) · [SHA-256](../verification/chapter-11-red.sha256)
