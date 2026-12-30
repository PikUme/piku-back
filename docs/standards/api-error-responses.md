# API Error Responses

- Status: Active
- Audience: Engineers
- Source of Truth: Yes
- Last Reviewed: 2026-12-26

## 적용 범위

`piku-back`은 API 실패 응답에 RFC 9457 Problem Details와 미디어 타입 `application/problem+json`을 사용한다. 성공 응답은 이 기준의 적용 대상에서 제외한다.

신규·변경 API에 문자열 오류 본문이나 모듈별 오류 DTO를 새로 도입하지 않는다. 기존 클라이언트와의 호환 때문에 기존 형식을 일시적으로 유지할 때는 그 이유와 Problem Details로 전환할 방법을 문서화한다.

## 응답 생성 책임

각 Context의 Web Adapter는 Domain과 Application에서 발생한 오류의 의미를 해석해 HTTP 상태와 문제 유형을 선택한다. Domain과 Application은 HTTP 응답을 조립하지 않는다.

모든 Web Adapter는 `ProblemDetailFactory`를 통해 응답 본문을 생성한다. 모듈별 팩토리를 추가하거나 공통 필드를 직접 조립하지 않는다.

| 구분 | 공용 생성 경로 | 응답 본문 |
| --- | --- | --- |
| 일반 오류 | `create` | 선택한 문제 유형에 맞는 `ProblemDetail`을 반환한다. `fieldErrors`는 포함하지 않는다. |
| 필드 검증 오류 | `validation` | `ProblemDetail`을 확장한 `ValidationProblemDetail`에 필드별 오류를 담아 HTTP 400으로 반환한다. |

## 공통 응답 필드

다음 다섯 필드는 프로젝트의 모든 Problem Details 응답에 필수다. 문제 유형이 `type`, `title`, `status`를 결정하고, Web Adapter가 요청에 맞는 `detail`과 `instance`를 제공한다.

| 필드 | OpenAPI 타입과 형식 | 의미 |
| --- | --- | --- |
| `type` | 문자열, `uri` | 클라이언트가 문제 유형을 식별하는 공개 URI |
| `title` | 문자열 | 문제 유형을 요약한 제목 |
| `status` | 정수 | 실제 HTTP 응답 상태 코드와 같은 값 |
| `detail` | 문자열 | 해당 요청이 실패한 이유를 설명하는 공개 메시지 |
| `instance` | 문자열, `uri-reference` | 오류가 발생한 요청 경로. `/api/auth/signup` 같은 상대 경로를 허용한다. |

## 필드 검증 오류와 OpenAPI

`fieldErrors`는 요청 필드 경로를 키로, 검증 메시지를 값으로 갖는 최상위 객체다. 중첩된 입력도 경로 전체를 하나의 키로 사용한다. 예를 들어 회원가입 요청에서 이용약관 동의가 빠지면 `agreements.terms`에 ‘이용약관에 동의해 주세요.’를 담는다.

- `ValidationProblemDetail`의 전용 필드로만 직렬화한다. Spring의 확장 맵에 같은 값을 다시 넣거나 응답을 `properties`로 감싸지 않는다.
- 같은 HTTP 400이라도 요청 본문을 해석할 수 없는 경우에는 일반 오류를 반환한다. 상태 코드만으로 필드 오류의 유무를 판단하지 않는다.
- Swagger가 사용하는 OpenAPI 스키마는 `ValidationProblemDetail`을 참조한다. 다섯 공통 필드는 필수이며, `fieldErrors`는 값이 문자열인 선택적 객체로 표시한다. 내부 확장 맵은 스키마에서 숨긴다.

## 예상하지 못한 기술 장애

저장소 연결 실패, 타임아웃, 외부 시스템 장애처럼 업무상 의미가 정해지지 않은 기술 장애가 앞선 처리 단계에서 해결되지 않으면 전역 예외 처리기가 HTTP 500과 공통 Problem Details를 반환한다.

- 기술적 원인과 내부 메시지를 응답에 노출하지 않는다. 서버 로그와 설정된 운영 알림으로 장애를 전달하며, 알림 전송이 실패해도 응답을 작성한다.
- 전역 예외 처리기에 검증, 비즈니스 분기, 재시도, 보상 처리를 맡기지 않는다. 기술 장애의 이름만 바꾸기 위해 Context 전용 오류 코드를 추가하지 않는다.

## 보안 필터의 인증·인가 오류

Spring Security 필터, `AuthenticationEntryPoint`, `AccessDeniedHandler` 등 MVC 예외 처리 밖에서 발생하는 오류도 `ProblemDetailFactory`를 사용한다. Security 모듈의 직렬화는 `SecurityProblemResponseWriter`가 전담한다.

- 응답에 `application/problem+json`, UTF-8, `Cache-Control: no-store`를 적용한다. 이미 커밋된 응답에는 본문을 다시 쓰지 않는다.
- Spring 내부 예외, 저장소 장애 원인, 원본 자격 증명을 `detail`에 노출하지 않는다.
- Admin Application 오류 코드를 Security Web 문제 유형으로 변환할 때 공개 `type` URI와 HTTP 상태 코드를 유지한다.

## 변경 시 검증

응답 계약이 바뀌면 이 기준과 API 오류 응답 테스트를 함께 갱신한다. 실제 HTTP 응답과 생성된 OpenAPI 문서를 대조해 다음 항목을 확인한다.

- HTTP 상태 코드와 본문의 `status`가 일치하고, 미디어 타입과 다섯 공통 필드의 값·자료형·형식이 계약에 맞는가?
- 필드 검증 오류에는 정확한 경로와 메시지가 `fieldErrors`에 한 번만 나타나고, 일반 오류에는 이 필드가 없는가?
- 응답과 스키마에 내부 `properties` 객체가 노출되지 않고, OpenAPI가 공통 필드와 선택 필드를 구분하는가?
