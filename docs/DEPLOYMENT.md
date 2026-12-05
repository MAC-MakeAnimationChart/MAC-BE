# 배포 인수인계

기준일: 2026-12-03. 배포 담당(FE팀)이 서버에서 준비할 항목이다. 비밀값은 이 문서나 Git에 적지 않는다.

## 1. AWS 연결

현재 AWS 리소스 현황과 실제 주소·이름은 공개 저장소에 두지 않는다. 백엔드 담당자가 별도로 전달하는 `DEPLOYMENT_HANDOVER.md`를 먼저 확인한다.

- BE EC2는 RDS와 같은 계정·VPC에 두고, RDS 보안 그룹이 허용하는 앱 보안 그룹과 IAM 역할을 붙인다.
- 탄력적 IP를 연결하고 `api` DNS를 맞춘다.

IAM 역할 최소 권한: 버킷의 `s3:ListBucket`(prefix `prod/chart-thumbnails/*`), 객체 `s3:GetObject`, `s3:PutObject`, `s3:DeleteObject`. 액세스 키는 사용하지 않고 `AWS_PROFILE`은 비워 둔다.

## 2. DB (2026-12-03 구성 완료)

| 항목 | 개발 | 운영 |
|---|---|---|
| RDS 주소 | `<RDS_ENDPOINT>:3306` | 같음 |
| DB 이름 | `mac_dev` | `mac_prod` |
| 앱 계정 ID | `mac_dev_app` | `mac_prod_app` |
| 테이블 | 8개 | 8개 |

- 앱 계정은 자기 DB의 SELECT, INSERT, UPDATE, DELETE만 가능하고 TLS가 필수다. RDS 관리 계정은 앱에 사용하지 않는다.
- 비밀번호는 백엔드 담당자 PC의 `secrets/rds-app-accounts.env`(Git 제외)에만 있다. 운영 담당에게는 `mac_prod` 항목만 비밀번호 관리 도구 등 별도 경로로 전달한다.
- DB 생성은 다시 실행하지 않는다. 사용한 스크립트는 `scripts/Initialize-RdsDatabase.ps1`, 스키마는 `sql/09_rds_schema_create.sql`이다.

`sql/06_full_schema_drop_create.sql`은 모든 테이블을 **삭제**하므로 RDS에서 실행하지 않는다.

### RDS 관리 접속 (SSM)

RDS는 private이므로 같은 계정의 관리 접속용 EC2(SSM 전용)을 거쳐 접속한다. SSH 키는 없다. AWS CLI 로그인과 Session Manager 플러그인이 필요하다. 2026-12-03 접속을 확인했다.

```powershell
aws ssm start-session --profile mac-dev --region ap-northeast-2 --target <BASTION_INSTANCE_ID> --document-name AWS-StartPortForwardingSessionToRemoteHost --parameters "host=<RDS_ENDPOINT>,portNumber=3306,localPortNumber=3307"
```

연결을 유지한 채 `127.0.0.1:3307`을 사용한다. 이 EC2는 관리 접속용이며 앱을 배포하지 않는다. 사용하지 않을 때는 중지한다(디스크 요금은 남는다).

## 3. 환경 변수

`SPRING_PROFILES_ACTIVE=prod`를 반드시 설정한다. 빠뜨리면 local 프로필로 실행된다.

| 변수 | 필수 | 설명 |
|---|---|---|
| `DB_URL` | O | `jdbc:mysql://<RDS>:3306/mac_prod?connectionTimeZone=UTC&sslMode=REQUIRED` |
| `DB_USERNAME`, `DB_PASSWORD` | O | 앱 전용 계정 |
| `JWT_SECRET_BASE64` | O | 32바이트 이상 난수의 Base64. 바꾸면 발급된 Access 토큰이 무효가 된다 |
| `AUTH_HMAC_SECRET_BASE64` | O | JWT 키와 다른 32바이트 이상 난수의 Base64 |
| `MAIL_HOST`, `MAIL_FROM` | O | SMTP 서버와 발신 주소. `MAIL_FROM`은 `noreply@example.com` 또는 `MAC Studio <noreply@example.com>` 형식이어야 하며, 아니면 앱이 시작하지 않는다. 로그인 계정이 아닌 주소는 제공사에 발신 주소로 등록해야 한다(아니면 553) |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | O(`MAIL_SMTP_AUTH=false`면 생략) | SMTP 로그인 계정과 비밀번호. Gmail은 계정 비밀번호가 아니라 2단계 인증을 켠 뒤 만든 앱 비밀번호. `MAIL_PORT` 기본 587 |
| `S3_BUCKET` | O | `S3_ENABLED` 기본 true |
| `GOOGLE_`, `KAKAO_`, `NAVER_` + `OAUTH_CLIENT_ID`/`OAUTH_CLIENT_SECRET` | 소셜 사용 시 | 없으면 해당 제공사만 503 |
| `CORS_ALLOWED_ORIGINS` | | 기본 `https://www.studiomac.co.kr` |
| `<제공사>_OAUTH_REDIRECT_URIS` | | 기본 `https://www.studiomac.co.kr/auth/callback/<제공사>`. 제공사 콘솔에도 같은 값을 등록한다 |
| `S3_THUMBNAIL_PREFIX` | | 기본 `prod/chart-thumbnails/` |
| `DATASET_RETENTION_ENABLED`, `S3_ORPHAN_CLEANUP_ENABLED`, `MEMBER_PURGE_ENABLED` | | 기본 false. S3 삭제 확인 후 true. 약관의 90일·3개월 삭제에 필요하다 |

필수 값이 없으면 앱은 `Missing required prod environment variables: ...`로 변수 이름만 출력하고 종료한다.

### 메일 발송 오류 확인

API는 발송 실패를 503 `MAIL_SEND_FAILED`(설정 오류는 `MAIL_NOT_CONFIGURED`)로만 알린다. 원인은 앱 로그의
`인증 메일 발송 실패 (... smtpReplyCode=..., smtpReply=...)` 줄에서 확인한다. 수신자와 인증코드는 남기지 않고, 응답 속 이메일 앞부분은 `***@`로 가린다.

| 응답 | 뜻 | 확인할 것 |
|---|---|---|
| 535 | SMTP 로그인 거부 | `MAIL_USERNAME`이 앱 비밀번호를 만든 계정과 같은지, `MAIL_PASSWORD`가 유효한 앱 비밀번호인지(계정 비밀번호를 바꾸면 기존 앱 비밀번호는 폐기됨), 2단계 인증이 켜져 있는지, 환경 변수 값에 따옴표·줄바꿈이 섞이지 않았는지 |
| 553 | 발신 주소 거부 | `MAIL_FROM`이 로그인 계정 주소이거나 제공사에 등록된 발신 주소인지. 다르면 시작 로그에 경고가 남는다 |

환경 변수를 고친 뒤에는 앱을 재시작해야 반영된다.
미참조 정리 배치는 DB에 없는 썸네일을 S3에서 지운다. 같은 prefix를 서로 다른 DB가 공유하지 않도록 한다.

## 4. nginx

- HTTPS 인증서를 적용하고 `api.studiomac.co.kr`을 `127.0.0.1:8080`으로 프록시한다. Secure 쿠키를 사용하므로 HTTPS가 필수다.
- 8080은 외부에 열지 않는다. 앱은 사설 주소의 프록시가 보낸 `X-Forwarded-For`를 신뢰한다.

```nginx
client_max_body_size 20m;
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

## 5. 실행과 확인

```bash
./gradlew test bootJar --no-daemon
java -jar build/libs/backend-0.0.1-SNAPSHOT.jar
curl https://api.studiomac.co.kr/api/v1/health
```

`/api/v1/health`는 프로세스 상태만, `/actuator/health`는 DB와 메일 연결까지 확인한다.
이후 가입 → 저장 → 썸네일 → 마이페이지 → 다시 열기 → 삭제 → 탈퇴를 화면에서 확인한다.

## 6. FE 연동 참고

2026-12-03 FE `main`(`9141608`) 기준. FE 작업 목록은 FE 저장소의 `docs/TODO.md` 6-9를 따른다.

- FE가 요청한 API가 `develop`에 있다: `GET /datasets/{id}`(표 데이터), `GET /charts/{id}`(figure), `DELETE /datasets/{id}`, `DELETE /charts/{id}`. 모두 `/api/v1` 아래이며 Bearer 인증이 필요하다.
- 운영 기본값은 FE 결정과 같다: CORS `https://www.studiomac.co.kr`, 소셜 콜백 `https://www.studiomac.co.kr/auth/callback/<제공사>`, Secure 쿠키, 약관 버전 `v1`.

## 7. 검증 상태

확인함(2026-12-03, 로컬 백엔드 + RDS `mac_dev` + S3 `dev/`): 가입, 로그인, 데이터셋 저장·조회, 썸네일 업로드·조회·교체·삭제, 탈퇴, UTC 저장. 메일은 로컬 수신기로 대체했다.

아직 확인하지 않음: 실제 SMTP 발송, 소셜 3사, 운영 쿠키, `mac_prod`에서의 앱 실행, EC2 IAM 역할의 S3 권한, 정리 배치의 실제 S3 동작.
