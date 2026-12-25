# 重症医学专业调查表（NCIS P01）独立项目

将原 ICU 质控看板中的「专业调查表」拆为独立服务，技术栈：

| 层 | 技术 |
|----|------|
| 后端 | **Java 15** + **Spring Boot 2.7.18** |
| 存储 | **MongoDB**（集合 `icu_survey_form`） |
| 前端 | **Angular 20.3.x** |

> 本机当前 JDK 为 27；`pom.xml` 已固定 `maven.compiler.release=15`，用 JDK 15+ 均可编译。若使用 JDK 27 构建 2.7.18，偶发 lombok/字节码差异时可换 JDK 15/17 构建。

## 目录

```
icu-survey-form/
├── backend/                          # Spring Boot
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/icu/survey/
│       │   ├── SurveyFormApplication.java
│       │   ├── config/
│       │   ├── model/
│       │   ├── service/              # 定义加载 / Mongo CRUD / 自动填充
│       │   └── web/SurveyController.java
│       └── resources/
│           ├── application.yml
│           └── survey-form-definition.json   # 153 字段 / 5 分区
└── frontend/                         # Angular 20
    ├── package.json
    ├── angular.json
    └── src/app/                      # 表单页（进度/分区/自动填充/导入导出）
```

## 表单定义

- 来源：`icu-quality-dashboard/src/config/surveyForm.js`（NCIS 导出）
- 结构：5 分区 S1–S5，共 **153** 字段
  - S1 科室设置 1
  - S2 ICU 综合质量指标 73
  - S3 脓毒症休克 28
  - S4 ARDS 46
  - S5 填报信息 5
- 接口：`GET /api/survey-form/definition`

## API 契约（与原看板一致）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/api/survey-form?form_id=P01&dept_code=all&period=YYYY-MM` | 读取该月填报（按月存取） |
| POST | `/api/survey-form` | 保存（`_id = form_id\|dept_code\|period` upsert，按月一份） |
| GET | `/api/survey-form/autofill?period=YYYY-MM&icu_unit=all&nocache=` | 自动填充 |
| GET | `/api/survey-form/indicator/{code}/detail?period=YYYY-MM&dept_code=all` | 指标明细：纳入条件+算法参数+病人清单+已确认快照 |
| PUT | `/api/survey-form/indicator/{code}/algorithm` | 修改指标算法参数（版本递增，存 `icu_survey_indicator_algorithm`） |
| POST | `/api/survey-form/indicator/{code}/confirm` | 确认纳入快照（纳入/排除清单+算法版本，存 `icu_survey_indicator_snapshot`） |
| GET | `/api/survey-form/definition` | 字段定义 |

**GET 响应**

```json
{
  "form_id": "P01",
  "dept_code": "all",
  "values": { "P01.S1.I001": "是" },
  "auto_sources": { "P01.S2.I001": "report:11.1+11.2" },
  "updated_at": "2026-...",
  "updated_by": "",
  "db_ready": true
}
```

**POST body**

```json
{
  "form_id": "P01",
  "dept_code": "all",
  "period": "2026-12",
  "values": { "P01.S1.I001": "是" },
  "auto_sources": {},
  "updated_by": "张三"
}
```

**Autofill 响应**

```json
{
  "period": "2026-11",
  "icu_unit": "all",
  "has_data": true,
  "values": { "P01.S2.I001": 120 },
  "sources": { "P01.S2.I001": "report:11.1+11.2" },
  "notes": { "P01.S2.I012": "全院抗菌药物使用人数暂无系统数据源，请人工填报" },
  "cached": false
}
```

规则：

- `values[code] = null` / 空 → 系统无数据，**不编造**，人工填写
- `notes` 解释无数据源字段
- 自动项带 `auto_sources`，手工修改后去掉「自动」标记

## 自动填充策略（直连 MongoDB，不依赖质控 HTTP）

后端 `SurveyAutofillService` **只查库**，不调用 `icu-quality-backend` 接口：

| 用途 | 库.集合 |
|------|---------|
| 指标分子/分母 | `SmartCare.icu_monthly_summary` |
| 科室列表（`all` 拼 `dept_code`） | `SmartCare.department` |
| 填报表读写 | `SmartCare.icu_survey_form` |

逻辑：

1. 按 `period` + `dept_code` 读预聚合指标（与看板汇总表同源）
2. 用 `FIELD_MAP` 把调查表字段映射到 `indicator:numerator|denominator`
3. 汇总表**没有**的拆分（微生物/G·GM、DVT 分项、脓毒症年龄、ARDS 人口学等）**不填**，`notes` 提示人工
4. 结果缓存 5 分钟（`nocache=true` 跳过）

`all` 的 `dept_code` 与质控 rebuild 相同：`department` 全部 code 逗号拼接。

> 前提：质控侧已跑过汇总重建，`icu_monthly_summary` 有对应月份数据。  
> 本服务**不需要**启动 `icu-quality-backend`（8000）。

## 打成单个 JAR（前后端一体）

Angular 产物会拷入 `classpath:/static/`，与 API 同在一个可执行 JAR：

```powershell
# 一键：ng build → mvn package
powershell -ExecutionPolicy Bypass -File build-all.ps1
```

产物路径示例：

```text
backend/target/icu-survey-form-1.0.0.jar
```

运行（只需 JAR + 可连的 MongoDB）：

```bash
java -jar icu-survey-form-1.0.0.jar
# 浏览器打开 http://127.0.0.1:8081/
```

| 环境变量 / 配置 | 默认 | 说明 |
|-----------------|------|------|
| `mongo.host` | `127.0.0.1` | Mongo 主机 |
| `mongo.port` | `27017` | Mongo 端口 |
| `mongo.database` | `SmartCare` | 主库（汇总表 + 填报表） |
| `mongo.username` | `""` | 用户名（空则不鉴权） |
| `mongo.password` | `""` | 密码 |
| `mongo.authSource` | `admin` | 鉴权库 |
| `mongo.center.database` | `DataCenter` | 第二库（VI_ICU_EXAM* / VI_ICU_ZYBR） |
| `server.port` / `--server.port` | `8081` | HTTP 端口 |

配置文件：`backend/src/main/resources/application.yml`

```yaml
mongo:
  host: 127.0.0.1
  port: 27017
  database: SmartCare
  username: ""
  password: ""
  authSource: admin
  center:
    database: DataCenter
```

手动分步（等价）：

```powershell
cd frontend
npm.cmd run build          # → dist/icu-survey-form/browser/
cd ../backend
mvn -DskipTests package    # 复制 static + 打 fat jar
```

## 运行（开发：前后端分离）

### 1. MongoDB

按 `application.yml` 中 `mongo.*` 连接（默认 `127.0.0.1:27017/SmartCare`，无账号密码）。

### 2. 后端

```bash
cd backend
mvn -DskipTests package
# 或
mvn spring-boot:run
```

端口：**8081**（`server.port`）

### 4. 前端

> Windows 下请用 `npm.cmd`（避免 PowerShell 执行策略拦 `npm.ps1`）

```bash
cd frontend
npm.cmd install
npm.cmd start
# 开发默认 ng serve → 访问 http://localhost:4200
```

构建：

```bash
npm.cmd run build
# 产物 dist/icu-survey-form
```

开发时建议把前端代理到后端。在 `frontend/proxy.conf.json`：

```json
{
  "/api": {
    "target": "http://127.0.0.1:8081",
    "secure": false,
    "changeOrigin": true
  }
}
```

然后：

```bash
ng serve --proxy-config proxy.conf.json
```

（若使用 `@angular-devkit/build-angular:application`，也可在 `angular.json` 的 serve options 中配置 `proxyConfig`。）

## 环境变量 / 配置

见上文 `mongo.*`（`application.yml`）。覆盖示例：

```bash
java -jar icu-survey-form-1.0.0.jar --mongo.host=127.0.0.1 --mongo.port=27017 --mongo.database=SmartCare
```

## 与原看板关系

- 原 Vue 页面 `icu-quality-dashboard/src/views/SurveyForm.vue` **保留不动**，直至你确认迁移完成后再下线。
- 本项目不写回 NCIS xlsx；仅 Mongo `icu_survey_form`。
- 表单字段 code 以 `survey-form-definition.json` 为准，勿手改 code。
- **不依赖** `icu-quality-backend` HTTP；指标来自同库 `icu_monthly_summary`（需质控侧已重建汇总）。

## 测试

```bash
cd backend
mvn test
```

覆盖：153 字段/5 分区定义、FIELD_MAP 核心映射、数值取整、dept_key 解析、Mongo autofill。
