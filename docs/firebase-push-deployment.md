# 관리자 푸시 기능과 Firebase 배포 설정

## 관리자 API 활성화

회원 검색·기기 조회·직접 발송 API는 `/api/admin/wook-push-test/**`입니다.
`WookMemberPushTestController`에 적용한 `AdminPushToolsCondition`은 다음 경우에만 컨트롤러를 등록합니다.

- 기존 `local` 프로필이 활성화되어 있는 경우.
- `app.push.admin-tools.enabled=true`로 설정한 경우. `application.properties`에서 `PUSH_ADMIN_TOOLS_ENABLED` 환경변수를 읽습니다.

운영 기본값은 `false`이며, EC2의 `/etc/chagok/spring.env`에 다음 설정을 추가합니다.

```properties
PUSH_ADMIN_TOOLS_ENABLED=true
FCM_PROJECT_ID=REPLACE_WITH_FIREBASE_PROJECT_ID
GOOGLE_APPLICATION_CREDENTIALS=/etc/chagok/firebase-admin.json
```

JWT의 `ROLE_ADMIN` 검사와 서비스의 실제 관리자 DB 조회는 그대로 사용합니다.
기존 `/api/admin/push/test/**` 및 `/api/me/push-installations/{installationId}/test`는 `LocalPushTestController`에 있으므로 여전히 `local` 전용입니다.
이 설정을 위해 운영 서버 전체를 `local` 프로필로 실행하지 않습니다.

## Firebase 서버 자격 증명

1. Flutter와 같은 Firebase 프로젝트를 사용합니다. 프로젝트 설정 → 일반에서 프로젝트 ID를 확인합니다.
2. Firebase Cloud Messaging API 사용 설정과 서비스 계정의 FCM 발송 권한을 확인합니다. Google Cloud IAM에서 해당 서비스 계정에 `Firebase Cloud Messaging API Admin` (`roles/firebasecloudmessaging.admin`) 역할을 연결할 수 있습니다.
3. 기존 발송용 서비스 계정 JSON이 있으면 재사용합니다. 새 파일은 Firebase 콘솔 → 프로젝트 설정 → 서비스 계정 → Firebase Admin SDK → 새 비공개 키 생성에서 받습니다.
4. EC2에서 파일을 준비하고, JSON 내용 전체를 저장합니다.

```bash
sudo touch /etc/chagok/firebase-admin.json
sudo chown root:chagok /etc/chagok/firebase-admin.json
sudo chmod 640 /etc/chagok/firebase-admin.json
sudo nano /etc/chagok/firebase-admin.json
```

파일은 저장소, 웹 S3 버킷, Flutter 공개 설정에 업로드하지 않습니다.
EC2 서비스는 `chagok` 사용자로 실행하며, 위 권한으로 파일을 읽습니다.
`FirebasePushConfig`는 `GoogleCredentials.getApplicationDefault()`로 해당 JSON을 읽습니다.
프로젝트 ID가 비어 있거나 자격 증명을 읽지 못하면 발송 기능이 비활성화됩니다.
AWS EC2 역할과 Google 서비스 계정은 서로 다른 인증입니다.

## Flutter Web CD

`chagok_deploy` 저장소 → Settings → Secrets and variables → Actions → Variables의
`FLUTTER_FIREBASE_PUSH_CONFIG_JS`에 Flutter 저장소의 `config/firebase-push-config.js.example` 형식 전체를 넣습니다.

- Firebase 콘솔 → 프로젝트 설정 → 일반 → 웹 앱에서 공개 `firebaseConfig`를 복사합니다.
- Android appId가 아닌 `:web:`이 포함된 웹 appId를 사용합니다.
- 프로젝트 설정 → 클라우드 메시징 → 웹 푸시 인증서의 VAPID 공개키를 설정합니다.
- SDK 버전 값은 Flutter 저장소 예제에 맞춥니다.
- 서버의 `FCM_PROJECT_ID`와 웹의 `firebase.projectId`가 같아야 합니다.
- 서비스 계정 JSON, private_key, 회원 JWT는 이 Variable에 넣지 않습니다.

기존 Flutter CD는 이 Variable로 `web/firebase-push-config.js`를 다시 작성하고 `/app/`에 배포합니다.
Firebase 설정을 바꿨다면 `CHAGOK Flutter Web CD`를 실행합니다.
CloudFront의 `/app`, `/app/*`, `/firebase-messaging-sw.js`, `/firebase-push-config.js` 동작이
기존 Flutter S3 원본과 Function에 연결되어 있어야 합니다.

## 코드 배포와 회원 기기 등록

1. Java와 React 수정사항을 각 저장소의 main에 반영합니다.
2. 각 소스 CI 성공 후 기존 AWS CD로 Spring과 React를 배포합니다. 새 환경변수만 추가한 경우 Spring 재시작으로 적용합니다.
3. 기존 `spring.env`와 Firebase JSON은 `/opt/chagok/releases` 외부에 두므로 코드 배포 사이에 유지됩니다.
4. `https://d10flxe5dvbaox.cloudfront.net/app/`에서 회원으로 로그인합니다.
5. 알림 탭 → 브라우저 알림 허용 및 등록을 누릅니다. 배포 주소는 localhost와 저장소·권한이 다르므로 다시 등록합니다.
6. 회원 JWT로 `PUT /api/me/push-installations/{installationId}`가 성공하면 RDS의 `push_installation`이 갱신됩니다.

설치 UUID는 클라이언트에서 만들고 Firebase FID는 등록 콜백에서 받습니다. 기기별 값을 서버 환경파일에 직접 작성하지 않습니다.
관리자 화면의 발송 성공은 Firebase의 요청 수락이며 실제 기기 표시 완료를 보장하지 않습니다.

## 오류 구분

| 증상 | 확인할 설정 |
| --- | --- |
| 관리자 회원 조회가 404 | 수정된 Spring 배포 여부, `PUSH_ADMIN_TOOLS_ENABLED`, API 경로와 CloudFront/NGINX 전달 |
| Firebase 발송 비활성화 | `FCM_PROJECT_ID`, ADC JSON 경로·읽기 권한, Spring 재시작 |
| 등록 기기 없음 | 배포된 Flutter의 Firebase 공개 설정, 알림 권한, 회원 기기 등록 |
| Firebase 등록 403 | 동일 프로젝트, VAPID 공개키, FCM Registration API 및 웹 API 키 제한 |
| 서버 발송 거절 | Cloud Messaging API 활성화, Google 서비스 계정 발송 권한, 프로젝트 일치 |

서버 로그는 `sudo journalctl -u chagok-spring.service -n 100 --no-pager`로 확인합니다.
서버 설정을 바꾼 뒤 `sudo systemctl restart chagok-spring.service`로 적용합니다.
실제 키나 FID를 로그·채팅·저장소에 공개하지 않습니다.

## 공식 참고

- [Firebase Admin SDK 서버 설정](https://firebase.google.com/docs/admin/setup#initialize_the_sdk_in_non-google_environments)
- [Firebase 발송 권한](https://firebase.google.com/docs/cloud-messaging/control-access)
- [Firebase Flutter 웹과 VAPID 설정](https://firebase.google.com/docs/cloud-messaging/flutter/get-started#web)
- [Firebase FID 등록과 발송](https://firebase.google.com/docs/cloud-messaging/migrate/tokens-to-fids)
