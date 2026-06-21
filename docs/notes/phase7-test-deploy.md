# Phase 7 — 통합테스트(Testcontainers) + 배포

## ① Testcontainers — "내 PC에선 됨" 문제 제거

### 문제
Phase 3~6의 Redis/Kafka 테스트는 **내가 docker compose 로 띄운 로컬 인프라**(localhost:6379/9092)에 의존했다.
→ CI 서버나 동료 PC 에선 인프라를 따로 띄워야만 GREEN. 환경이 다르면 깨진다.

### 해결
**테스트가 직접 컨테이너를 띄운다.** Testcontainers 가 테스트 시작 시 Redis/Kafka 컨테이너를 기동하고,
뜬 컨테이너의 (랜덤 매핑된) host/port 를 `@DynamicPropertySource` 로 앱에 주입한다.
→ Docker 데몬만 있으면 **어디서 돌려도 동일 환경**. CI 친화적.

```
@Testcontainers
@Container static GenericContainer redis = new GenericContainer("redis:7-alpine").withExposedPorts(6379);
@Container static KafkaContainer  kafka = new KafkaContainer("apache/kafka:3.8.0");

@DynamicPropertySource
static void props(registry) {
  registry.add("spring.data.redis.host", redis::getHost);
  registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
  registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
}
```
- `spring.data.redis.*` 한 쌍이 **StringRedisTemplate + Redisson**(RedisProperties 재사용) 둘 다에 적용 → 한 컨테이너로 통일.
- `@DynamicPropertySource` 는 application.yml 보다 우선 → 로컬 localhost 설정을 덮어쓴다.
- `@Container static` = 클래스당 1회 기동, 끝나면 자동 정리.

### 검증 — `ContainerIntegrationTest`
전 Phase 관통 경로를 컨테이너 위에서: 예매(HOLD)→결제(CONFIRMED)→Kafka 브리지 발행→통계 컨슈머 비동기 집계.
**로컬 redis/kafka 불필요**(테스트가 자체 기동). Docker Desktop 만 떠 있으면 됨.

### 남은 일(노트)
- 현재는 대표 IT 1개. 전체 스위트를 컨테이너 기반으로 통일하려면 공유 베이스(@ServiceConnection 또는
  공통 컨테이너 컨텍스트)로 묶으면 된다 → CI 에서 로컬 인프라 0 으로 전체 GREEN.

## ② 배포 (산출물만, 실제 AWS 기동은 보류)
> deploy-strategy: AWS 계정생성·라이브는 취업 막바지로. 산출물(Dockerfile/CI/EC2 레시피)은 작성하되 기동은 상의 후.
- *(작성 예정)* 멀티스테이지 Dockerfile, GitHub Actions CI(빌드+테스트), EC2 t3.micro 프리티어 배포 레시피, 프리티어 메모리 제약(Kafka+Redis+앱) 경량화.
