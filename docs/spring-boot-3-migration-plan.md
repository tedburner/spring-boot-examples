# Spring Boot 2.7.18 → 3.5.16 迁移方案

> 适用仓库：spring-boot-examples（17 个业务模块 + 根聚合 pom）
> 目标基线：Spring Boot **3.5.16**（3.x 最后一个版本线）、Java 17（当前已是 17）、Jakarta EE 10
> 说明：Boot 3.5 的 OSS 支持也已进入尾声，若目标是长期安全，建议把 3.5 作为过渡，最终落到 Boot 4.x。本方案只覆盖 2.7 → 3.x。

---

## 1. 影响面结论

| 项 | 现状 | 迁移影响 |
|---|---|---|
| `javax.*` import | 约 90 处：persistence 41、websocket 20、servlet 34、annotation 12、validation 1 | 机械替换为 `jakarta.*`，量不大 |
| Spring Security | `WebSecurityConfigurerAdapter` + `authorizeRequests/antMatchers` | 必须重写为 `SecurityFilterChain` |
| 自动配置 | `spring-boot-sample-starter` 用 `spring.factories` 注册 | Boot 3 需改为 `AutoConfiguration.imports` |
| JPA | 7 个实体类使用 `javax.persistence` | 改 `jakarta.persistence`，并检查 Hibernate 6 方言/命名策略 |
| WebSocket | 2 个 `@ServerEndpoint` 使用 `javax.websocket` | 改 `jakarta.websocket`，Tomcat 10.1 提供实现 |
| 配置键 | 4 个模块使用 `spring.redis.*` | 改为 `spring.data.redis.*`，否则静默不生效 |
| 第三方依赖 | mybatis 1.3.2、mybatis-plus 3.5.1、rocketmq 2.1.0、elasticjob 3.0.2、xxl-job 3.3.2 等 | 需要按第 3 节矩阵升级 |

---

## 2. 版本基线

| 组件 | 当前 | 目标 | 说明 |
|---|---|---|---|
| spring-boot-starter-parent | 2.7.18 | **3.5.16** | 17 个 pom 都要改（模块不继承根 pom） |
| Java | 17 | 17 | 不变 |
| Spring Framework | 5.3.31 | 6.2.x | 由 Boot 管理 |
| Spring Security | 5.7.11 | 6.5.x | 配置重写 |
| Tomcat | 9.0.83 | 10.1.x | Jakarta Servlet 6 |
| Hibernate | 5.6.x | 6.6.x | JPA 包名 + 方言 |
| Jackson | 2.18.11（手工 pin） | Boot 3.5 管理（2.19.x） | **删除 `jackson-bom.version` 覆盖**，否则会降级 |
| Gson | 2.10.1（手工 pin） | Boot 3.5 管理（2.13.x） | **删除 `gson.version` 覆盖** |
| mybatis-spring-boot-starter | 1.3.2 / 2.2.2 / 2.3.2 | **3.0.5** | job / fluent-mybatis / sample |
| mybatis-plus | 3.5.1 | **mybatis-plus-spring-boot3-starter 3.5.19** | 换 artifactId |
| pagehelper | 2.1.0 | **2.1.1** | Boot 3 线 |
| fluent-mybatis | 1.9.4.1 | **1.10.1** | 需验证 mybatis-spring 3.0 兼容 |
| rocketmq-spring-boot-starter | 2.1.0 | **2.3.6** | 已确认自带 `AutoConfiguration.imports`，无 javax 引用 |
| elasticjob-lite-spring-boot-starter | 3.0.2 | **3.0.4** | 已确认带 imports，仅 `javax.sql`（JDK 自带，不影响） |
| xxl-job-core | 3.3.2 | **3.5.0** | 已确认使用 `jakarta.annotation` |
| redisson-spring-boot-starter | 3.45.1 | **3.52.0** | 需确认 spring-data 3.5 适配模块 |
| jOOQ | 由 Boot 2.7 管理 | Boot 3.5 管理（3.19/3.20 代） | 重新生成代码 |
| Elasticsearch | 7.17 client | 8.x Java Client | 该模块目前无 ES 代码，仅依赖替换 |
| jjwt | 0.11.5 | 0.11.5 | 可保留，非阻塞 |
| guava / commons-collections4 | 33.8.0 / 4.5.0 | 不变 | 可继续保留 |
| mysql-connector-j | 8.4.0 | Boot 3.5 管理的 9.x | 建议删除显式版本；如要兼容旧库可保留 8.4.0 |

---

## 3. 分阶段实施

### 阶段 0：准备

```bash
git switch -c feature/spring-boot-3
mvn clean package -DskipTests   # 记录迁移前基线
```

- 给每个模块补一个最小启动冒烟测试（`@SpringBootTest` + 启动上下文），后续每步都跑。
- 确认本地/CI 有 MySQL、Redis、MongoDB、RabbitMQ、Kafka、RocketMQ、ZooKeeper、Elasticsearch 的 docker-compose（迁移验收要用）。

### 阶段 1：构建层升级（先让编译失败暴露问题）

1. 17 个 pom 的 `<parent><version>2.7.18</version>` 全部改为 `3.5.16`。
2. 删除所有模块的 `<jackson-bom.version>`、`<gson.version>` 属性（15 处），交给 Boot 3.5 BOM；否则会降级到 2.18.11 / 2.10.1。
3. `common-kit` 删除显式 Jackson（6 个 artifact）和 gson 版本 pin，保留 guava 33.8.0-jre、javassist 3.29.2-GA、commons-collections4 4.5.0。
4. `common-kit` 的 maven-compiler-plugin source/target 1.8 改为 17（或删除显式配置，继承 parent）。
5. 各模块 `mysql-connector-j` 的 `<version>8.4.0</version>` 删除（改用 Boot 管理）；若要保留驱动大版本，可暂不动。

```bash
mvn -DskipTests clean compile   # 预期大量报错，作为改造清单
```

### 阶段 2：Jakarta 机械迁移

优先用 OpenRewrite 一次性处理，再手工修剩余：

```bash
mvn -U org.openrewrite.maven:rewrite-maven-plugin:run \
  -Drewrite.recipeArtifactCoordinates=org.openrewrite.recipe:rewrite-spring:6.14.0 \
  -Drewrite.activeRecipes=org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_5
```

覆盖内容：`javax.*` → `jakarta.*`、部分 Boot 属性重命名、部分依赖版本调整。

需要人工确认的点：

- `spring-boot-websocket/.../config/WebMvcConfig.java`：删除已不存在的 `WebMvcConfigurerAdapter` import（当前类实现的是 `WebMvcConfigurer`）。
- `javax.websocket.*` → `jakarta.websocket.*`（`WebSocketEndpoint`、`WebSocketServer`、`MessageEncoder`）。
- `javax.servlet.*` → `jakarta.servlet.*`（`CORSFilter`、`JwtRequestFilter`）。
- `javax.annotation.PostConstruct/Resource` → `jakarta.annotation.*`。
- `javax.validation.constraints.NotNull` → `jakarta.validation.constraints.NotNull`。
- `javax.persistence.*` → `jakarta.persistence.*`（7 个实体）。

```bash
grep -rn "javax\." --include='*.java' . | grep -v 'javax.sql'
```

### 阶段 3：Spring Security 6 重写

`spring-boot-security/src/main/java/com/sample/security/config/SecurityConfig.java` 目前继承 `WebSecurityConfigurerAdapter`，Boot 3 下无法编译。改为：

```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtRequestFilter jwtRequestFilter) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/authenticate", "/register", "/").permitAll()
                .anyRequest().authenticated())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
}
```

- 确认 `UserServiceImpl` 是 `UserDetailsService` 的 Spring Bean，Boot 3 会自动装配 `DaoAuthenticationProvider`。
- 如显式配置，则新增 `DaoAuthenticationProvider` Bean：
  ```java
  @Bean
  DaoAuthenticationProvider daoAuthenticationProvider(UserServiceImpl uds, PasswordEncoder pe) {
      DaoAuthenticationProvider p = new DaoAuthenticationProvider();
      p.setUserDetailsService(uds);
      p.setPasswordEncoder(pe);
      return p;
  }
  ```
- `JwtRequestFilter` 里的 `javax.servlet` 改 `jakarta.servlet`。
- jjwt 0.11.5 可继续使用，不强制升 0.12.x（有 API 变更）。

### 阶段 4：自动配置迁移（sample-starter）

`spring-boot-sample-starter` 的 `spring.factories` 在 Boot 3 中对 `EnableAutoConfiguration` 不再生效，必须新增：

`src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`

```text
com.springboot.sample.starter.config.MonitorAutoConfiguration
```

并把 `MonitorAutoConfiguration` 的 `@Configurable` 改为 `@AutoConfiguration`（`@Configurable` 是 AspectJ 注解，不是配置类注解）：

```java
@AutoConfiguration
@ConditionalOnBean(SampleMarkerConfiguration.Marker.class)
@EnableConfigurationProperties(MonitorProperties.class)
public class MonitorAutoConfiguration { ... }
```

`spring.factories` 可以删除。

### 阶段 5：第三方依赖升级

按第 2 节矩阵逐模块替换；重点：

- **job**：`mybatis-spring-boot-starter` 1.3.2 → 3.0.5；`elasticjob` 3.0.2 → 3.0.4；`xxl-job-core` 3.3.2 → 3.5.0。
- **mq**：`rocketmq-spring-boot-starter` 2.1.0 → 2.3.6；升级后跑 `dependency:tree` 确认 `fastjson 1.2.61`、`log4j 1.2.17`、`commons-beanutils 1.9.2` 已消失，否则加 exclusion。
- **mybatis-plus**：`mybatis-plus-boot-starter` → `mybatis-plus-spring-boot3-starter` 3.5.19。
- **fluent-mybatis**：`fluent-mybatis` 1.9.4.1 → 1.10.1，`mybatis-spring-boot-starter` 2.2.2 → 3.0.5；若 1.10.1 不兼容 mybatis-spring 3.0，该演示模块可暂缓或改用原生 MyBatis。
- **sample**：mybatis 2.3.2 → 3.0.5，pagehelper 2.1.0 → 2.1.1，redisson 3.45.1 → 3.52.0。
- **jooq**：Boot 3.5 管理的 jOOQ 版本与当前生成代码可能不兼容，重新执行 codegen；同时把 `<directory>/src/main/java</directory>` 修正为 `${project.basedir}/src/main/java`。
- **elasticsearch**：模块内只有启动类，直接切 Boot 3.5 的 ES 8 client；如后续要写 ES 代码，用 `ElasticsearchClient`，不要用已移除的 `RestHighLevelClient`。
- **docker**：`com.spotify:docker-maven-plugin:1.1.1` 已停止维护，建议改用 `spring-boot:build-image` 或 `jib-maven-plugin`；不影响运行期。

### 阶段 6：配置与运行时迁移

1. `spring.redis.*` → `spring.data.redis.*`，涉及：
   - `simple-sample/src/main/resources/application.yml`
   - `spring-boot-cache/src/main/resources/application.yml`
   - `spring-boot-websocket/src/main/resources/application.yml`
   - `spring-boot-sample/src/main/resources/application.yml`
2. `spring.elasticsearch.rest.*`（如有）→ `spring.elasticsearch.uris/username/password`。
3. Prometheus：`management.metrics.export.prometheus.enabled` → `management.prometheus.metrics.export.enabled`（当前 yml 未使用，新增时注意）。
4. JPA/Hibernate 6：
   - 显式 `spring.jpa.properties.hibernate.dialect` 若为 `MySQL8Dialect`，改为 `org.hibernate.dialect.MySQLDialect`。
   - 复核表名/列名：Boot 3 默认命名策略为 `CamelCaseToUnderscoresNamingStrategy`。
5. 检查 profile 文件：Boot 2.4+ 后 `spring.profiles` 在 profile-specific 文档中应改为 `spring.config.activate.on-profile`。
6. ElasticJob / XXL-Job 的配置键在 3.0.4 / 3.5.0 下逐一核对（启动日志 + 官方示例），不要沿用旧键默认值。
7. Redisson：确认 3.52.0 的 `redisson-spring-data-3x` 与 Spring Data Redis 3.5 匹配；不匹配时排除并显式依赖对应 `redisson-spring-data-35`（或保留自定义 `RedissonConfig`，绕过 starter 自动配置）。

---

## 4. 模块迁移顺序

低风险 → 高风险，每个模块独立提交：

1. `common-kit`（纯库，无 Web）
2. `spring-boot-sample-starter`（自动配置）
3. `spring-boot-mongodb`、`spring-boot-prometheus`、`spring-boot-docker`
4. `spring-boot-cache`（JPA + Redis + Ehcache + memcached）
5. `spring-boot-mybatis-plus`、`spring-boot-fluent-mybatis`、`spring-boot-jooq`
6. `spring-boot-sample`（最大模块：mybatis/pagehelper/redisson/kafka/okhttp）
7. `simple-sample`（JPA + Redisson + 自定义 starter）
8. `spring-boot-mq`（RabbitMQ/Kafka/RocketMQ）
9. `spring-boot-websocket`（Jakarta WebSocket）
10. `spring-boot-security`（Security 6 重写）
11. `spring-boot-job`（MyBatis + ElasticJob + XXL-Job + ZooKeeper）
12. `spring-boot-elasticsearch`（ES 8 client）
13. `spring-boot-webflux`

---

## 5. 风险清单

| 风险 | 影响 | 处理 |
|---|---|---|
| `spring.redis.*` 未改 | Redis 连接配置静默失效，应用启动即报连接错误 | 阶段 6 全量替换后用 `--debug` 检查绑定 |
| sample-starter 自动配置未迁移 | monitor bean 不注册，隐性功能缺失 | 新增 imports 文件并写测试断言 bean 存在 |
| Security 5 旧 API | 编译失败 | 按阶段 3 重写，跑登录/鉴权用例 |
| ElasticJob 3.0.4 与 Boot 3.5 未验证 | 调度任务不启动 | 用 ZK 3.9 起真实任务；不兼容则退回 `ScheduleJobBootstrap` 手工装配（elasticjob-core 与 Spring 解耦） |
| jOOQ 版本跨度 | 生成代码编译失败 | 重新执行 codegen，禁止手改生成目录 |
| Hibernate 6 命名/方言变化 | 表名/列名不一致、SQL 报错 | 复核实体映射，固定 `physical-strategy` |
| Redisson 3.52 与 Spring Data 3.5 | `RedissonConnectionFactory` 类型不匹配 | 对齐 `redisson-spring-data-3x`，或走自定义配置 |
| fluent-mybatis 1.10.1 不兼容 mybatis-spring 3 | 模块无法启动 | 该演示模块延后，或改原生 MyBatis |
| 一次性全量合并 | 问题难定位、回滚困难 | 按第 4 节模块顺序分批 PR，每批独立验证 |

---

## 6. 验收清单

每个模块迁移完成后至少执行：

```bash
# 1. 编译与依赖收敛
mvn -pl <module> -am clean package -DskipTests
mvn -pl <module> dependency:tree | grep -E "javax\.|spring-boot:2\.|spring:5\."

# 2. 残留 javax 检查（javax.sql 除外）
grep -rn "javax\." --include='*.java' . | grep -v 'javax.sql'

# 3. 启动冒烟（有外部依赖的模块先起 docker-compose）
java -jar <module>/target/*.jar --spring.profiles.active=test

# 4. 关键接口回归
#    security: /authenticate /register 与 JWT 拦截
#    websocket: ws://.../websocket/{sid}
#    mq: RabbitMQ / Kafka / RocketMQ 收发
#    job: ElasticJob、XXL-Job 各触发一次
#    cache/sample/simple-sample: Redis、MySQL、Mongo 读写
#    elasticsearch: 上下文启动 + ES 8 client 连接
```

全量完成后：

```bash
mvn clean package -DskipTests
# 再用 OSV/Trivy 扫描，确认 Tomcat 10.1 / Spring 6.2 的旧告警消失
```

---

## 7. 提交策略建议

- `chore: bump spring boot parent to 3.5.16`（仅 pom 父版本 + 删除 jackson/gson 覆盖）
- `refactor: migrate javax to jakarta`（OpenRewrite + 手工修正）
- `feat: rewrite security config for spring security 6`
- `feat: migrate custom starter to auto-configuration imports`
- 每个第三方依赖升级独立提交（mybatis、rocketmq、elasticjob、xxl-job、jooq、redisson 等）
- 每个模块的运行时修复独立提交，便于按模块回滚
